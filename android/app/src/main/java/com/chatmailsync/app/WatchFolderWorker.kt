package com.chatmailsync.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Optional background counterpart to the manual "Import a WhatsApp export"
 * button (Home feedback: "can we set an input folder, so you can keep
 * looking for changes there"). Off by default — user opts in per Settings,
 * since periodic background work has a real battery cost that's their call,
 * not ours, to make (per user's explicit "leave it as a user option").
 *
 * WorkManager's PeriodicWorkRequest has a hard 15-minute floor — this cannot
 * poll more often than that regardless of interval requested.
 */
class WatchFolderWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {

    companion object {
        const val UNIQUE_WORK_NAME = "watch_folder"
        const val UNIQUE_WORK_NAME_ONCE = "watch_folder_once"
        /** Unique name for the chained SyncWorker request triggered after an
         * import (see triggerAutoSync) — shared by both the manual "Sync
         * now" path and the periodic background watcher, so MainActivity can
         * observe live sync progress for either one the same way, whenever
         * the app happens to be open while one is running. */
        const val UNIQUE_WORK_NAME_AUTO_SYNC = "watch_folder_auto_sync"
        const val NOTIFICATION_CHANNEL_ID = "watch_folder_channel"
        const val NOTIFICATION_ID = 1002

        /** Own id so the skip notice never replaces the other watcher notification. */
        const val OVERSIZE_NOTIFICATION_ID = 1005

        /** Own id again: the lost-folder notice never replaces the other two. */
        const val FOLDER_LOST_NOTIFICATION_ID = 1006
        const val KEY_IMPORTED_COUNT = "imported_count"
        const val KEY_RESULT_TEXT = "result_text"

        /** True in a failed run's output when the watched folder could not be read. */
        const val KEY_FOLDER_LOST = "folder_lost"

        /** [intervalMinutes] is clamped to WorkManager's 15-minute floor
         * regardless of what's passed in — Android enforces this
         * platform-side, not just as a WorkManager default. Uses UPDATE
         * (not KEEP) so changing the interval in Settings takes effect on
         * the existing periodic work rather than being ignored because a
         * request under this unique name already exists. */
        fun enqueue(context: Context, intervalMinutes: Long = AppPrefs.MIN_WATCH_INTERVAL_MINUTES) {
            val request = PeriodicWorkRequestBuilder<WatchFolderWorker>(
                maxOf(intervalMinutes, AppPrefs.MIN_WATCH_INTERVAL_MINUTES),
                TimeUnit.MINUTES,
            )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        /**
         * N-08: after a restore, the check schedule is set again only when the restored interval differs from the
         * one in use and Auto-import is on. A failed, cancelled or already-imported restore changes nothing, so the
         * two intervals are equal and nothing is scheduled.
         */
        internal fun shouldRescheduleAfterRestore(was: Long, now: Long, autoOn: Boolean): Boolean = autoOn && now != was

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME)
        }

        /** "Check now" — runs immediately regardless of the periodic
         * schedule or whether auto-watch is even turned on, as long as a
         * folder is chosen. REPLACE means tapping it again while one run is
         * still in flight restarts rather than queuing a second one. */
        fun enqueueOnce(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                UNIQUE_WORK_NAME_ONCE,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<WatchFolderWorker>().build(),
            )
        }

        /** Called from SyncWorker after every real (non-dry-run) sync attempt,
         * success or failure — reconciles AppPrefs' pending_synced_files ledger
         * against what's actually still sitting in inbox/. A pending entry
         * whose file is no longer in inbox/ was moved to processed/ by
         * the core's SyncManager, which only ever does that on confirmed delivery or
         * a dedup-skip (never on a parse failure) — so "gone from inbox/" is
         * the same ground truth already relied on elsewhere as "delivered",
         * not a new invented signal. Only once that's true do we act on
         * synced_file_policy for that file's original watched-folder source.
         *
         * A pending entry whose file is still in inbox/ (sync failed, was
         * skipped, or hasn't run yet) is left untouched — safe to retry on
         * the next call, and never mistaken for "must have delivered by now". */
        /** BUG-19: a name counts as delivered only when it is in neither the queue nor the
         * unreadable folder. A file moved to the unreadable folder was never sent, so the
         * original in the watched folder must not be moved or deleted on its account. */
        internal fun deliveredPendingNames(names: Collection<String>, inboxDir: java.io.File, unreadableDir: java.io.File): List<String> =
            names.filter { name -> !inboxDir.resolve(name).exists() && !unreadableDir.resolve(name).exists() }

        fun applyPendingSyncedFilePolicies(context: Context) {
            val pending = AppPrefs.getPendingSyncedFiles(context)
            if (pending.isEmpty()) return

            val delivered = deliveredPendingNames(
                pending.keys,
                ChatMailApplication.inboxDir(context),
                ChatMailApplication.unreadableDir(context),
            )
            if (delivered.isEmpty()) return

            val policy = AppPrefs.getSyncedFilePolicy(context)
            // Resolve the watched folder once per call, not once per file —
            // there is only ever one global watched folder, not one per
            // pending entry (see AppPrefs.getPendingSyncedFiles' doc comment).
            val folder = if (policy != "leave") {
                AppPrefs.getWatchedFolderUri(context)?.let { uriString ->
                    try {
                        DocumentFile.fromTreeUri(context, Uri.parse(uriString))
                    } catch (_: Exception) {
                        null
                    }
                }
            } else {
                null
            }

            for (name in delivered) {
                val sourceUri = pending.getValue(name)
                // Always clear the ledger entry regardless of what follows —
                // the file is confirmed delivered either way, and leaving a
                // resolved entry around would just mean re-attempting a
                // move/delete against a doc that may no longer exist next time.
                AppPrefs.removePendingSyncedFile(context, name)

                if (policy == "leave" || folder == null) continue
                val doc = try {
                    DocumentFile.fromSingleUri(context, Uri.parse(sourceUri))
                } catch (_: Exception) {
                    null
                }
                // SAF permission revoked, source already gone, etc. — nothing
                // more to do; the file is safely delivered either way.
                if (doc == null || !doc.exists()) continue
                // BUG-41: only the version that was imported may be deleted or moved; a replaced file is imported by the next check.
                val now = ImportLedger.Stamp(doc.length(), doc.lastModified(), sourceUri)
                if (!shouldApplySyncedPolicy(policy, now, AppPrefs.getImportedStamps(context))) continue
                applySyncedFilePolicy(context, policy, folder, doc)
            }
        }

        /** Best-effort — a failure here (e.g. the user granted only read access
         * to the watched tree before write-permission persistence was added)
         * must not affect the sync result itself; the file is already safely
         * delivered by this point regardless. */
        private fun applySyncedFilePolicy(context: Context, policy: String, folder: DocumentFile, doc: DocumentFile) {
            try {
                when (policy) {
                    "delete" -> doc.delete()
                    "move" -> {
                        val syncedDir = folder.findFile("synced")?.takeIf { it.isDirectory }
                            ?: folder.createDirectory("synced")
                            ?: return
                        try {
                            DocumentsContract.moveDocument(
                                context.contentResolver,
                                doc.uri,
                                folder.uri,
                                syncedDir.uri,
                            )
                        } catch (_: Exception) {
                            // Some SAF providers don't support moveDocument;
                            // fall back to a manual copy + delete of the source.
                            val copy = syncedDir.createFile(
                                doc.type ?: "application/octet-stream",
                                doc.name ?: "export",
                            )
                            if (copy != null) {
                                context.contentResolver.openInputStream(doc.uri)?.use { input ->
                                    context.contentResolver.openOutputStream(copy.uri)?.use { output ->
                                        input.copyTo(output)
                                    }
                                }
                                doc.delete()
                            }
                        }
                    }
                    // "leave" (default): nothing to do.
                }
            } catch (_: Exception) {
                // Leave the file in place; it's already delivered either way.
            }
        }
    }

    override suspend fun doWork(): Result {
        val folderWasSet = AppPrefs.getWatchedFolderUri(applicationContext) != null
        val result = checkFolder()
        // Every run that got past "no folder set" counts, the lost-folder failure included.
        val previous = AppPrefs.getWatchLastCheckedAt(applicationContext)
        val stamp = lastCheckedAfterRun(folderWasSet, System.currentTimeMillis(), previous)
        if (stamp != previous) AppPrefs.setWatchLastCheckedAt(applicationContext, stamp)
        return result
    }

    private suspend fun checkFolder(): Result {
        val folderUriString = AppPrefs.getWatchedFolderUri(applicationContext)
            ?: return Result.success()

        val treeUri = Uri.parse(folderUriString)
        val folder = try {
            DocumentFile.fromTreeUri(applicationContext, treeUri)
        } catch (_: Exception) {
            null
        }
        // A folder that was removed, or whose saved permission was revoked, used to end here as
        // a plain success, which looked the same as "nothing new". It is a failed check now, and
        // the user is told once per loss. Failure, not retry: the loss is permanent until the
        // user picks the folder again, and the periodic schedule keeps running either way.
        val lost = folderIsLost(folder, treeUri)
        val step = lostFolderStep(lost, AppPrefs.isFolderLostNotified(applicationContext))
        if (step.notifiedAfter != AppPrefs.isFolderLostNotified(applicationContext)) {
            AppPrefs.setFolderLostNotified(applicationContext, step.notifiedAfter)
        }
        if (lost || folder == null) {
            if (step.noticeText != null) postQuietNotice(step.noticeText, FOLDER_LOST_NOTIFICATION_ID)
            return Result.failure(
                workDataOf(
                    KEY_IMPORTED_COUNT to 0,
                    KEY_RESULT_TEXT to FOLDER_LOST_TEXT,
                    KEY_FOLDER_LOST to true,
                ),
            )
        }

        val listing = folder.listFiles()
        migrateImportedLedgerOnce(listing)
        val alreadyImported = AppPrefs.getImportedStamps(applicationContext)
        var importedCount = 0
        var oversizeSkipped = 0
        var waitingNewer = 0
        val oversizeIdentities = mutableListOf<String>()

        // listFiles() only sees the watched tree's immediate children, not
        // recursing into subfolders — this is what already keeps a "move to
        // synced/" policy from re-scanning its own destination folder on the
        // next run without any extra filtering needed.
        for (doc in listing) {
            if (!doc.isFile) continue
            // The picker hides anything that is not a .txt or .zip and says so
            // on screen. This loop used to import those same files regardless,
            // so the attachments sitting beside an export -- the JPEGs and PDFs
            // WhatsApp writes next to it -- were queued as if they were chats.
            // Same rule, same source, both paths.
            if (!ExportFiles.looksLikeExport(doc.name ?: continue)) continue
            val docId = doc.uri.toString()
            val stamp = ImportLedger.Stamp(doc.length(), doc.lastModified(), docId)
            if (ImportLedger.isAlreadyImported(stamp, alreadyImported)) continue

            // Too big for a sync to read: skip it without opening it. Not
            // ledgered, so a smaller re-export under the same name is still
            // picked up. A length of 0 means the size is unknown; that goes
            // through the bounded copy as before.
            if (shouldSkipOversizeWatchedFile(doc.length())) {
                oversizeSkipped++
                oversizeIdentities.add(oversizeIdentity(docId, doc.length()))
                continue
            }

            val outcome = ImportManager.importUri(applicationContext, doc.uri)
            val step = watchedImportStep(outcome, stamp)
            if (step.waiting) waitingNewer++
            if (step.record) AppPrefs.addImportedStamp(applicationContext, ImportLedger.entryFor(stamp))
            if (outcome != null) {
                if (step.pending) {
                    importedCount++
                    // synced_file_policy is applied only once this file is
                    // actually delivered (see applyPendingSyncedFilePolicies),
                    // not here at import time — applying "move"/"delete" right
                    // after import would relocate/erase the user's source zip
                    // even if delivery never happens (e.g. no mail account
                    // configured yet, see the importedCount==0 fallback below).
                    AppPrefs.addPendingSyncedFile(applicationContext, outcome.file.name, docId)
                }
            }
        }

        // Tell the user once per set of skipped files, so a periodic run does not repeat it.
        val notice = oversizeNoticeFor(oversizeIdentities, AppPrefs.getOversizeNoticeKey(applicationContext))
        if (notice.key != AppPrefs.getOversizeNoticeKey(applicationContext)) {
            AppPrefs.setOversizeNoticeKey(applicationContext, notice.key)
        }
        notice.text?.let { postOversizeNotice(it) }

        if (importedCount == 0) {
            // Nothing new this run, but inbox/ can still hold files that a
            // *previous* run already imported (and ledgered in
            // imported_doc_ids) yet never actually delivered — e.g. imported
            // before a mail account was configured. Without this check, every
            // subsequent "Sync now" reported a false "No new files found"
            // forever, since alreadyImported skips them here unconditionally.
            if (!ChatMailApplication.hasPendingInboxFiles(applicationContext)) {
                return Result.success(
                    workDataOf(
                        KEY_IMPORTED_COUNT to 0,
                        KEY_RESULT_TEXT to withOversizeNote(withWaitingNote("No new files found", waitingNewer), oversizeSkipped),
                    )
                )
            }
        }

        val resultText = triggerAutoSync(importedCount)
        return Result.success(
            workDataOf(
                KEY_IMPORTED_COUNT to importedCount,
                KEY_RESULT_TEXT to withOversizeNote(withWaitingNote(resultText, waitingNewer), oversizeSkipped),
            )
        )
    }

    /** One-time conversion of the old URI-only ledger (D271). Deferred, losing nothing, when the
     * folder listing is empty, because an unreadable folder looks the same and would drop every
     * entry. Never makes a present file look new: a present file is recorded as imported. */
    private fun migrateImportedLedgerOnce(listing: Array<DocumentFile>) {
        val ctx = applicationContext
        if (AppPrefs.isImportedLedgerMigrated(ctx)) return
        val legacy = AppPrefs.getImportedDocIds(ctx)
        if (legacy.isNotEmpty() && listing.isEmpty()) return
        val present = listing.filter { it.isFile }.associate {
            val uri = it.uri.toString()
            uri to ImportLedger.Stamp(it.length(), it.lastModified(), uri)
        }
        val result = ImportLedger.migrate(legacy, present, AppPrefs.getImportedStamps(ctx))
        AppPrefs.finishImportedLedgerMigration(ctx, result.entries)
    }

    /** Imported files sit in the local inbox until actually pushed to the
     * user's mailbox — Home feedback made clear watched-folder automation should be
     * hands-off end to end, not "import automatically, then still have to
     * open the app and tap Sync now." This runs headless (no Activity, and
     * possibly after the app process was killed), so it checks only that a
     * usable IMAP account is saved and lets SyncWorker read the password
     * from SecretStore itself. If nothing is saved it skips the auto-sync
     * and says so in a notification, instead of enqueuing a run that is
     * guaranteed to fail. */
    private suspend fun triggerAutoSync(importedCount: Int): String {
        // "Imported N new file(s)" only makes sense when this run actually
        // imported something — when it's 0 and we're only here because
        // doWork() found an undelivered backlog from a previous run, say so
        // instead of the misleading "Imported 0 new file(s)".
        val lead = if (importedCount > 0) "Imported $importedCount new file(s)" else "Syncing previously imported file(s)"
        // "Rehearse without sending ... stays on until you turn it off" has to
        // mean every path, not just the Sync now button. This one was pinned to
        // false, so importing anything while the toggle was on quietly mailed it
        // for real -- the one promise the toggle makes, broken by the one path
        // the user is not watching.
        val dryRun = AppPrefs.isDryRunDefault(applicationContext)
        val backend = AppPrefs.resolveMailBackend(applicationContext)
        val dataBuilder = Data.Builder()
            .putBoolean(SyncWorker.KEY_DRY_RUN, dryRun)
            .putString(SyncWorker.KEY_CHUNK_SIZE, AppPrefs.getChunkSize(applicationContext))
            .putString(SyncWorker.KEY_TRIGGER, "watched_folder")
            .putString(SyncWorker.KEY_MAIL_BACKEND, backend)

        if (dryRun) {
            // A rehearsal never opens a connection, so it needs no password
            // -- and must not be blocked by the absence of one.
        } else if (backend == AppPrefs.MAIL_BACKEND_IMAP) {
            // SyncWorker reads host/email from AppPrefs and the password
            // from SecretStore itself. Only check here that
            // *something* is saved, so a clear notification fires instead of
            // silently enqueuing a run that's guaranteed to fail.
            if (!AppPrefs.hasImapPassword(applicationContext) || AppPrefs.getImapHost(applicationContext).isBlank()) {
                notify("$lead — open Settings -> Mail account and save your IMAP app password to sync")
                return "$lead — save an IMAP app password in Settings -> Mail account to sync"
            }
        }

        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(dataBuilder.build())
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        // Unique (not plain enqueue): lets MainActivity observe this run's
        // live progress via getWorkInfosForUniqueWorkFlow(), the same way
        // Home already observes its own manual real-sync — REPLACE means a
        // later auto-sync (e.g. the next periodic tick) simply supersedes
        // whatever the last one's WorkInfo showed.
        WorkManager.getInstance(applicationContext).enqueueUniqueWork(
            UNIQUE_WORK_NAME_AUTO_SYNC,
            ExistingWorkPolicy.REPLACE,
            request,
        )
        // SyncWorker's own foreground-service notification covers the actual
        // sync result ("Sync complete — N synced" / "Sync failed: ...") —
        // no separate notification needed here.
        // Not "syncing to Gmail": this line is reached on both branches, so an
        // IMAP user archiving into Fastmail was being told their mail was on its
        // way to Gmail. The backend-specific messages above are the place to
        // name a provider; this one is shared.
        return if (dryRun) "$lead — test run only, nothing will be sent"
        else "$lead — syncing to your mailbox…"
    }

    /** One quiet notification about skipped over-cap files. Count only, no names (it shows on the
     * lock screen). Never throws; with notifications off the post is dropped. */
    private fun postOversizeNotice(text: String) = postQuietNotice(text, OVERSIZE_NOTIFICATION_ID)

    private fun postQuietNotice(text: String, id: Int) {
        try {
            val manager =
                applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(NOTIFICATION_CHANNEL_ID, "Watched folder", NotificationManager.IMPORTANCE_DEFAULT)
            )
            if (!androidx.core.app.NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return
            val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
                .setContentTitle("Chat Mail Sync")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setSilent(true)
                .build()
            manager.notify(id, notification)
        } catch (_: Exception) {
        }
    }

    /** Reads the folder's state through the provider. Any provider error (a revoked grant throws
     * SecurityException) counts as lost. */
    private fun folderIsLost(folder: DocumentFile?, treeUri: Uri): Boolean {
        if (folder == null) return true
        return try {
            val grants = applicationContext.contentResolver.persistedUriPermissions
                .map { it.uri.toString() to it.isReadPermission }
            !isWatchedFolderReadable(
                folderPresent = true,
                exists = folder.exists(),
                canRead = folder.canRead(),
                hasReadGrant = hasPersistedReadGrant(grants, treeUri.toString()),
            )
        } catch (_: Exception) {
            true
        }
    }

    private fun notify(text: String) {
        val manager =
            applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "Watched folder",
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
        val notification = NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("Chat Mail Sync")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }
}

/** True only for a watched file known to be larger than the shared-export cap. A length of 0
 * (size unknown) and a file exactly at the cap are not skipped. */
internal fun shouldSkipOversizeWatchedFile(length: Long, maxBytes: Long = MAX_SHARED_EXPORT_BYTES): Boolean =
    length > maxBytes

/** The plain line added to a run's result when watched files were skipped for size. */
internal fun oversizeSkipNote(count: Int, maxBytes: Long = MAX_SHARED_EXPORT_BYTES): String {
    if (count <= 0) return ""
    val mb = maxBytes / 1_048_576L
    return if (count == 1) {
        "1 file in the watched folder is larger than $mb MB, more than a sync can read, so it was skipped."
    } else {
        "$count files in the watched folder are larger than $mb MB, more than a sync can read, so they were skipped."
    }
}

/** BUG-41: what the worker does with one watched file after its copy was tried. */
internal class WatchedFileStep(val record: Boolean, val pending: Boolean, val waiting: Boolean)

/**
 * BUG-41: the per-file step. A file copied now is recorded and pending. A file whose name is already queued is
 * recorded only when the queued file is the same file ([ImportLedger.mayRecord]); otherwise it is a newer export
 * that waits: nothing is recorded or made pending, and the next check looks at it again. A failed copy does nothing.
 */
internal fun watchedImportStep(outcome: ImportOutcome?, stamp: ImportLedger.Stamp): WatchedFileStep {
    if (outcome == null) return WatchedFileStep(record = false, pending = false, waiting = false)
    if (!outcome.alreadyQueued) return WatchedFileStep(record = true, pending = true, waiting = false)
    return if (ImportLedger.mayRecord(stamp, true, outcome.file.length())) {
        WatchedFileStep(record = true, pending = false, waiting = false)
    } else {
        WatchedFileStep(record = false, pending = false, waiting = true)
    }
}

/**
 * BUG-41: whether the "delete" or "move" policy may act on the watched document now. Only on the version that was
 * imported ([ImportLedger.isAlreadyImported]); a file replaced since (another size or time) is left for the next
 * check to import. An unknown size or time acts, as before. "leave" never acts.
 */
internal fun shouldApplySyncedPolicy(policy: String, current: ImportLedger.Stamp, entries: Set<String>): Boolean {
    if (policy == "leave") return false
    if (current.unknown) return true
    return ImportLedger.isAlreadyImported(current, entries)
}

/** BUG-41: the plain line added to a run's result when newer exports wait behind a queued file of the same name. */
internal fun waitingNewerNote(count: Int): String = when {
    count <= 0 -> ""
    count == 1 -> "1 newer export is waiting: a file with the same name is still in the queue. It is picked up after that one is synced."
    else -> "$count newer exports are waiting: files with the same names are still in the queue. They are picked up after those are synced."
}

internal fun withWaitingNote(text: String, count: Int): String =
    if (count <= 0) text else text + "\n" + waitingNewerNote(count)

internal fun withOversizeNote(text: String, count: Int, maxBytes: Long = MAX_SHARED_EXPORT_BYTES): String =
    if (count <= 0) text else text + "\n" + oversizeSkipNote(count, maxBytes)

/** What identifies a skipped file: its document id and size. Only ever hashed, never shown. */
internal fun oversizeIdentity(docId: String, length: Long): String = docId + "|" + length

/** Opaque key for a set of skipped files: SHA-256 of the sorted identities, or "" for none. */
internal fun oversizeSetKey(identities: Collection<String>): String {
    if (identities.isEmpty()) return ""
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    for (id in identities.sorted()) {
        digest.update(id.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** The text to post and the key to store. [text] is null when nothing new should be said. */
internal class OversizeNotice(val text: String?, val key: String)

internal fun oversizeNoticeFor(
    identities: Collection<String>,
    storedKey: String,
    maxBytes: Long = MAX_SHARED_EXPORT_BYTES,
): OversizeNotice {
    val key = oversizeSetKey(identities)
    if (key.isEmpty() || key == storedKey) return OversizeNotice(null, key)
    return OversizeNotice(oversizeNoticeText(identities.size, maxBytes), key)
}

/** Count only: no file or chat names. */
internal fun oversizeNoticeText(count: Int, maxBytes: Long = MAX_SHARED_EXPORT_BYTES): String {
    val mb = maxBytes / 1_048_576L
    return if (count == 1) "1 export is over the $mb MB limit and was skipped."
    else "$count exports are over the $mb MB limit and were skipped."
}

/** What the user is told, and what a failed check reports, when the watched folder cannot be read. */
internal const val FOLDER_LOST_TEXT =
    "The watched folder can no longer be read. Pick it again in Settings -> Advanced -> Watched folder."

/** The folder is usable only if it is there, readable, and the saved permission still covers it. */
internal fun isWatchedFolderReadable(
    folderPresent: Boolean,
    exists: Boolean,
    canRead: Boolean,
    hasReadGrant: Boolean,
): Boolean = folderPresent && exists && canRead && hasReadGrant

/** [grants] are (tree uri, read allowed) pairs from the persisted permissions. */
internal fun hasPersistedReadGrant(grants: Collection<Pair<String, Boolean>>, treeUri: String): Boolean = grants.any { it.first == treeUri && it.second }

/** [noticeText] is null when nothing new should be said. [notifiedAfter] is the flag to store. */
internal class LostFolderStep(val noticeText: String?, val notifiedAfter: Boolean)

/** Tell the user on the first run that finds the folder lost, not on every run after it. A
 * readable folder clears the flag, so a later loss is told again. */
internal fun lostFolderStep(lost: Boolean, alreadyNotified: Boolean): LostFolderStep = LostFolderStep(if (lost && !alreadyNotified) FOLDER_LOST_TEXT else null, lost)
