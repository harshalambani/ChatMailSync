package com.chatmailsync.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.chatmailsync.core.mail.AccountedFor
import com.chatmailsync.core.mail.ChunkSize
import com.chatmailsync.core.mail.ImapTransport
import com.chatmailsync.core.mail.UnreadableDates
import com.chatmailsync.core.mail.stripSecret
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Phase A4: runs one real (non-dry-run) sync pass — inbox -> parse -> dedup
 * -> mail insert/append -> processed — via the shared Kotlin core, as a foreground
 * service so Android doesn't kill it mid-sync.
 *
 * Phase A5: reports live progress by polling CoreApi.progressState() on a
 * timer while sync() runs on another thread. (The poll keeps WorkManager
 * writes to one per change.)
 *
 * The IMAP password deliberately never travels through inputData.
 * WorkManager persists a request's Data to an on-disk Room database
 * (WorkDatabase) for the lifetime of the request, unencrypted — not
 * acceptable for a durable account password. Instead, only the backend name
 * goes in KEY_MAIL_BACKEND; this worker reads host/port/email from AppPrefs
 * and the password from SecretStore (Keystore-encrypted) itself, inside
 * withDispatcherIO, each time it runs.
 */
class SyncWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_MAIL_BACKEND = "mail_backend"
        const val KEY_DRY_RUN = "dry_run"
        const val KEY_CHUNK_SIZE = "chunk_size"
        const val KEY_TRIGGER = "trigger"
        const val KEY_CHAT_FILTER = "chat_filter"
        const val KEY_RESULT = "result"
        /** BUG-15: true when the user's Stop ended the run, so the progress screen can say so. */
        const val KEY_STOPPED = "stopped"
        /** UX-09: how many messages the run filed, as a number, so the progress screen
         *  never has to parse the formatted result text. */
        const val KEY_MESSAGES_SYNCED = "messages_synced_count"
        /** UX-09: true when the run was a test (dry) run. Separate from the input KEY_DRY_RUN. */
        const val KEY_RESULT_DRY_RUN = "result_dry_run"
        const val KEY_ERROR = "error"
        const val KEY_PROGRESS_TEXT = "progress_text"

        /** UX-16: "Overall: 849 / 3434 messages, chat 1 of 4", or "" when unknown. */
        const val KEY_PROGRESS_OVERALL = "progress_overall"
        const val KEY_PROGRESS_FRACTION = "progress_fraction"
        /** The same fraction as a whole number, or -1 when there is no honest
         * one yet. Rounded in the core's ProgressTracker rather than here so the
         * collapsed sync bar and the full progress screen can never disagree
         * by a percentage point. */
        const val KEY_PROGRESS_PERCENT = "progress_percent"
        const val KEY_LOG_LINES = "log_lines"
        /** UX-03: who "Me" is right now, as [selfSenderStamp]. Rides on every
         * progress update so Home can re-read the Me row the moment the engine
         * works the name out (just before it sends), not when the sync ends. */
        const val KEY_SELF_SENDER_STAMP = "self_sender_stamp"
        const val NOTIFICATION_CHANNEL_ID = "sync_channel"
        const val NOTIFICATION_ID = 1001
        /** BUG-13: the final result. Never the foreground id, never WatchFolderWorker's 1002. */
        const val RESULT_NOTIFICATION_ID = 1003
        /** BUG-13: a new channel; NOTIFICATION_CHANNEL_ID above is frozen and never renamed. */
        const val RESULT_CHANNEL_ID = "sync_results_channel"
        const val RESULT_CHANNEL_NAME = "Sync results"
        /** UX-02: a chat is waiting for the user's answer. Its own id, so it updates, never stacks. */
        const val HELD_NOTIFICATION_ID = 1004
        /** Unique work name for a manual Home-triggered sync (real or dry
         * run) — lets MainActivity/SyncProgressScreen re-find this run's
         * WorkInfo by name after a process restart, instead of relying on
         * an in-memory UUID that's lost the moment the process dies. */
        const val UNIQUE_WORK_NAME_MANUAL_SYNC = "manual_sync"
    }

    override suspend fun doWork(): Result {
        // BUG-02: if the user tapped Stop on this exact work and the process
        // was then killed, WorkManager re-runs it with the same id. Honour the
        // Stop: do not start the engine. Result.success is terminal (never
        // re-run) and matches how a normal Stop already finishes; it writes
        // no sync_runs row because the engine is never started.
        val stopMark = AppPrefs.stopMark(applicationContext)
        val myId = id.toString()
        if (stopMark.consumeIfStopped(myId)) {
            return Result.success(workDataOf(KEY_RESULT to "Stopped before it started", KEY_STOPPED to true))
        }
        try {
            return runSync()
        } finally {
            stopMark.clearOnFinish(myId)
        }
    }

    private suspend fun runSync(): Result {
        val dryRun = inputData.getBoolean(KEY_DRY_RUN, false)
        val backend = inputData.getString(KEY_MAIL_BACKEND)
            ?: AppPrefs.resolveMailBackend(applicationContext)
        // A dry run touches no mail server, so no credentials are needed at
        // all — only a real sync requires them. Previously Home's dry-run
        // button called android_api.sync() directly on the click handler
        // (blocking the UI thread for however long a large export took, no
        // Stop button, no progress); routing it through this same Worker
        // fixes that for free, same as the real-sync path.
        if (backend == AppPrefs.MAIL_BACKEND_IMAP && !dryRun) {
            val host = AppPrefs.getImapHost(applicationContext)
            val email = AppPrefs.getImapEmail(applicationContext)
            val password = SecretStore.getSecret(applicationContext, AppPrefs.getImapPasswordSecretKey())
            if (host.isBlank() || email.isBlank() || password.isNullOrEmpty()) {
                return Result.failure(
                    workDataOf(
                        KEY_ERROR to "No saved IMAP app password — open Settings -> Mail account and save your email app password.",
                    )
                )
            }
        }
        val chunkSize = inputData.getString(KEY_CHUNK_SIZE)
        val trigger = inputData.getString(KEY_TRIGGER) ?: "manual"
        val chatFilter = inputData.getString(KEY_CHAT_FILTER)

        // BUG-13: a new sync clears the previous run's result, so results never stack.
        clearResultNotification()
        setForeground(createForegroundInfo(if (dryRun) "Starting test run…" else "Starting sync…"))

        return coroutineScope {
            val core = ChatMailApplication.core(applicationContext)
            // What was last handed to WorkManager/the notification, as
            // distinct from what the last event said. The poll below runs on a
            // fixed 250ms tick whether or not any event arrived, and it used
            // to re-post the identical payload every time: setProgress() is a
            // Data write into WorkManager's Room database and notify()
            // rebuilds a system notification, so a single chat sitting on one
            // chunk for 3.5 minutes cost ~840 disk writes and as many
            // notification updates to say nothing new. Measured on device
            // 2026-08-07 via WM-WorkProgressUpdater in logcat.
            //
            // NaN rather than -1f as the "nothing posted yet" fraction, so the
            // first comparison is always unequal (NaN != NaN) without
            // colliding with a value an event could legitimately produce.
            var postedText: String? = null
            var postedOverall = ""
            var postedFraction = Float.NaN
            var postedLog: String? = null
            var postedSelfStamp: String? = null
            // BUG-13: false once the final result is being posted, so a poll tick still in
            // flight can never put a stale "Syncing..." back on the progress id.
            val progressOpen = java.util.concurrent.atomic.AtomicBoolean(true)
            val pollJob = launch(Dispatchers.IO) {
                // Check immediately (not delay-then-check): a quick sync —
                // e.g. all files already up to date, nothing but dedup
                // checks to do — can finish inside the first poll interval,
                // and a leading delay meant its progress was never read
                // before the job completed.
                //
                // What comes back is the whole state of the run so far, not
                // the events since the last look, so a slow tick can't drop
                // anything: the status line, the monotonic fraction and the
                // milestone log are all derived in the core's ProgressTracker. The app's
                // job here is to move those three strings onto the
                // notification and into WorkManager's Data — not to decide
                // what they say.
                while (isActive) {
                    val state = try {
                        core.progressState()
                    } catch (_: Exception) {
                        null
                    }
                    val text = state?.str("line")?.takeIf { it.isNotBlank() }
                    // UX-16: the overall line is its own key; KEY_PROGRESS_TEXT is unchanged.
                    val overall = state?.str("overall") ?: ""
                    if (text != null) {
                        val fraction = state.str("fraction")?.toFloatOrNull() ?: -1f
                        val percent = state.str("percent")?.toIntOrNull() ?: -1
                        val log = state.str("log") ?: ""
                        // UX-03: two app_state reads on a tick that already
                        // exists; a failed read just reports "no stamp".
                        val selfStamp = try {
                            core.getSelfSender().let { selfSenderStamp(it.str("source"), it.str("name")) }
                        } catch (_: Exception) {
                            ""
                        }
                        val changed = text != postedText || overall != postedOverall ||
                            fraction != postedFraction || log != postedLog ||
                            selfStamp != postedSelfStamp
                        if (progressOpen.get() && changed) {
                            notify(text)
                            setProgress(
                                workDataOf(
                                    KEY_PROGRESS_TEXT to text,
                                    KEY_PROGRESS_OVERALL to overall,
                                    KEY_PROGRESS_FRACTION to fraction,
                                    KEY_PROGRESS_PERCENT to percent,
                                    KEY_LOG_LINES to log,
                                    KEY_SELF_SENDER_STAMP to selfStamp,
                                )
                            )
                            postedSelfStamp = selfStamp
                            postedText = text
                            postedOverall = overall
                            postedFraction = fraction
                            postedLog = log
                        }
                    }
                    delay(250)
                }
            }
            try {
                val statsResult =
                    withDispatcherIO(backend, chunkSize, dryRun, trigger, chatFilter, core)
                        .copy(
                            filesUnreadable = core.lastSyncFilesUnreadable,
                            filesUnmatched = core.lastSyncFilesUnmatched,
                            unreadableDates = core.lastSyncUnreadableDates,
                            accounted = core.lastSyncAccounted,
                            dryRun = dryRun,
                        )
                progressOpen.set(false)
                pollJob.cancel()
                postResult(
                    syncResultNotice(
                        dryRun, statsResult.stopped, statsResult.messagesSynced, statsResult.filesFailed,
                        statsResult.filesUnreadable,
                        statsResult.unreadableDates,
                        statsResult.filesUnmatched,
                    )
                )
                heldNotice(core.lastSyncFilesHeld, trigger, dryRun, core.lastSyncFilesKeptForGaps)?.let { postHeld(it) }
                Result.success(
                    workDataOf(
                        KEY_RESULT to scrubSecret(
                            statsResult.format() +
                                withHeldLine(manualHeldLine(core.lastSyncFilesHeld, trigger, dryRun, core.lastSyncFilesKeptForGaps)),
                            currentSecret(),
                        ),
                        KEY_STOPPED to statsResult.stopped,
                        KEY_MESSAGES_SYNCED to statsResult.messagesSynced,
                        KEY_RESULT_DRY_RUN to dryRun,
                    )
                )
            } catch (e: CancellationException) {
                // WorkManager stopped us (system stop, REPLACE enqueue, cancelUniqueWork).
                // Not a failure: quiet notice, then rethrow so coroutine cancellation works
                // and the finally block below still runs.
                progressOpen.set(false)
                pollJob.cancel()
                postResult(syncCancelledNotice(dryRun))
                throw e
            } catch (e: Exception) {
                progressOpen.set(false)
                pollJob.cancel()
                // SEC-06(3): the password is never put into Data, the notification or the result.
                // CoreApi already strips it from its own errors; this covers everything else
                // (transport set-up, the OS, anything that echoes the login).
                val safe = scrubSecret(e.message ?: e.toString(), currentSecret())
                postResult(syncFailedNotice(safe))
                Result.failure(workDataOf(KEY_ERROR to safe))
            } finally {
                pollJob.cancel()
                // Reconcile watched-folder synced_file_policy against
                // whatever actually made it to processed/ this attempt (or
                // an earlier one) — a dry run never touches inbox/, so
                // there's nothing to reconcile. Best-effort: a failure here
                // must never turn a successful/failed sync result into
                // something else.
                if (!dryRun) {
                    try {
                        WatchFolderWorker.applyPendingSyncedFilePolicies(applicationContext)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private suspend fun withDispatcherIO(
        backend: String,
        chunkSize: String?,
        dryRun: Boolean,
        trigger: String,
        chatFilter: String?,
        core: com.chatmailsync.core.mail.CoreApi,
    ): SyncStatsResult = kotlinx.coroutines.withContext(Dispatchers.IO) {
        // CUT-02: the engine asks this before every email. A Stop persisted for this work (set
        // before the engine started, or while it waited its turn) and a cancelled worker (REPLACE,
        // system stop) both stop the run themselves, so a cancelled worker's blocking sync() winds
        // down after the email in flight instead of running on beside its replacement.
        val workJob = currentCoroutineContext().job
        val stopMark = AppPrefs.stopMark(applicationContext)
        val myId = id.toString()
        val externalStop = { stopMark.isStopped(myId) || !workJob.isActive }
        // Built fresh on every run, never held past this function — the IMAP
        // password is read from SecretStore here (not passed in), so it
        // never sits in a field, a log, or WorkManager's Data.
        val transport = when {
            dryRun -> null
            backend == AppPrefs.MAIL_BACKEND_IMAP -> {
                val host = AppPrefs.getImapHost(applicationContext)
                val port = AppPrefs.getImapPort(applicationContext)
                val email = AppPrefs.getImapEmail(applicationContext)
                val password = SecretStore.getSecret(applicationContext, AppPrefs.getImapPasswordSecretKey())
                ImapTransport(
                    host, port, email, password.orEmpty(),
                    diagLog = { android.util.Log.i("CmsImap", it) },
                )
            }
            else -> null
        }
        try {
            // Read here rather than passed in: every run this app starts has
            // to obey the same floor, and a parameter is one more place for
            // a future call site to forget it.
            //
            // Handed over raw. SyncManager normalises it and raises on a date
            // it cannot compare, and that is the behaviour we want: a corrupt
            // preference should fail the run, not silently drop the floor and
            // mail out messages the user asked never to receive. A failed sync
            // can be retried; a sent email cannot be unsent.
            val cutoff = AppPrefs.getCutoffDate(applicationContext)
            val result = core.sync(
                transport = transport,
                chunkSize = parseChunkSize(chunkSize),
                dryRun = dryRun,
                chatFilter = chatFilter,
                onProgress = null,
                trigger = trigger,
                cutoffDate = cutoff,
                externalStop = externalStop,
            )
            SyncStatsResult.from(result)
        } finally {
            if (backend == AppPrefs.MAIL_BACKEND_IMAP && transport != null) {
                try {
                    transport.close()
                } catch (_: Exception) {
                    // Best-effort logout — the sync result itself is unaffected.
                }
            }
        }
    }

    /** The saved app password, read at the moment it is needed to scrub a text. */
    private fun currentSecret(): String? =
        try {
            SecretStore.getSecret(applicationContext, AppPrefs.getImapPasswordSecretKey())
        } catch (_: Exception) {
            null
        }

    private fun notify(text: String) {
        val manager =
            applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String) =
        NotificationCompat.Builder(applicationContext, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("Chat Mail Sync")
            .setContentText(text)
            // UX-11: the MB line is the second line of the same text.
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setContentIntent(openAppIntent())
            .build()

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            applicationContext,
            0,
            Intent(applicationContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun clearResultNotification() {
        try {
            (applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .cancel(RESULT_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }

    /**
     * BUG-13: the final result goes out under its OWN id and channel. It used to reuse the
     * foreground id, so when the worker ended WorkManager removed it together with the
     * progress notification. Dismissable, auto-cancelled, taps open the app. Never throws:
     * with POST_NOTIFICATIONS denied (Android 13+) the system silently drops the post.
     */
    private fun postResult(notice: ResultNotice) {
        try {
            val manager =
                applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(RESULT_CHANNEL_ID, RESULT_CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val builder = NotificationCompat.Builder(applicationContext, RESULT_CHANNEL_ID)
                .setContentTitle("Chat Mail Sync")
                .setContentText(notice.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setOngoing(false)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent())
            // A plain success stays quiet (no sound, no pop-up) but is still kept in the shade.
            if (!notice.alert) builder.setSilent(true)
            manager.notify(RESULT_NOTIFICATION_ID, builder.build())
        } catch (_: Exception) {
        }
    }

    /**
     * UX-02: one small notification when a background sync held an export for a "same chat?"
     * answer. Generic text only (it shows on the lock screen), private on the lock screen, same
     * id every time so it updates. Cleared when the app is opened (MainActivity.onResume). Never throws, never retries: with POST_NOTIFICATIONS denied
     * the post is skipped.
     */
    private fun postHeld(notice: HeldNotice) {
        try {
            val manager =
                applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.createNotificationChannel(
                    NotificationChannel(RESULT_CHANNEL_ID, RESULT_CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            if (!NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) return
            val builder = NotificationCompat.Builder(applicationContext, RESULT_CHANNEL_ID)
                .setContentTitle(notice.title)
                .setContentText(notice.text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOngoing(false)
                .setAutoCancel(true)
                .setSilent(true)
                .setContentIntent(openAppIntent())
            manager.notify(HELD_NOTIFICATION_ID, builder.build())
        } catch (_: Exception) {
        }
    }

    private fun createForegroundInfo(text: String): ForegroundInfo {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager =
                applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "Sync",
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        }
        val notification = buildNotification(text)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }
}

/**
 * Mirrors SyncStats.__str__ (src/sync_manager.py) so the Android result
 * screen shows a readable breakdown instead of a raw Python dict repr.
 */
internal data class SyncStatsResult(
    val filesFound: Int,
    val filesSynced: Int,
    val filesSkipped: Int,
    val filesFailed: Int,
    val messagesParsed: Int,
    val messagesSynced: Int,
    val messagesSkipped: Int,
    // Its own number, never folded into messagesSkipped: "skipped" means the
    // app had already sent it, and being told 4,000 messages were skipped when
    // the real answer is "your cutoff held them back" is the one explanation
    // this feature exists to give. Mirrors SyncStats.messages_cutoff.
    val messagesCutoff: Int,
    val chatsRecovered: Int,
    val errors: List<String>,
    // Files a single email could never carry. Deliberately separate from
    // `errors`: nothing failed, the message and its text were archived, and
    // only the media stayed behind -- permanently, on this and every future
    // run. Mirrors SyncStats.media_omitted.
    val mediaOmitted: List<String>,
    val stopped: Boolean,
    // BUG-19: how many of the failed files were moved to the Cannot be read list.
    val filesUnreadable: Int = 0,
    // BUG-37: photos or files of finished exports that no message names.
    val filesUnmatched: Int = 0,
    // BUG-35: messages with a date or time that cannot be read, and what became of their exports.
    val unreadableDates: UnreadableDates = UnreadableDates.NONE,
    // UX-21: whether every message of the exports this run read is accounted for.
    val accounted: AccountedFor = AccountedFor.NONE,
    val dryRun: Boolean = false,
) {
    fun format(): String {
        val lines = mutableListOf<String>()
        // BUG-35: first, so it is not buried under the counts.
        unreadableDatesLine(unreadableDates, dryRun)?.let { lines.add(it) }
        // BUG-12: a failure line first, so it is not buried under the counts.
        exportsKeptLine(filesFailed, filesUnreadable)?.let { lines.add(it) }
        lines.add(
            if (stopped) "Stopped by you \u2014 $messagesSynced message(s) synced" else "Done"
        )
        lines.addAll(listOf(
            "Files   : found=$filesFound  synced=$filesSynced  skipped=$filesSkipped  failed=$filesFailed",
            "Messages: parsed=$messagesParsed  synced=$messagesSynced  skipped=$messagesSkipped",
        ))
        // UX-21: directly under "Messages:". Never beside BUG-35's warning (that one means some messages were not read).
        if (unreadableDates.messages <= 0) accountedLine(accounted, stopped, dryRun)?.let { lines.add(it) }
        if (messagesCutoff > 0) {
            lines.add("Held back $messagesCutoff message(s) from before your cutoff date")
        }
        if (chatsRecovered > 0) lines.add("Recovered $chatsRecovered interrupted run(s)")
        unmatchedFilesLine(filesUnmatched)?.let { lines.add(it) }
        if (mediaOmitted.isNotEmpty()) {
            lines.add("Media too large to email (archived without the file - it stays in your WhatsApp export):")
            mediaOmitted.forEach { lines.add("  - $it") }
        }
        if (errors.isNotEmpty()) {
            lines.add("Errors:")
            errors.forEach { lines.add("  - $it") }
        }
        return lines.joinToString("\n")
    }

    companion object {
        fun from(result: Map<String, Any?>): SyncStatsResult {
            fun intOf(key: String): Int = result.long(key)?.toInt() ?: 0

            fun stringsOf(key: String): List<String> =
                (result[key] as? List<*>)?.map { it.toString() } ?: emptyList()

            val errors = stringsOf("errors")
            // A dry run, or a result from an older build, simply has no such key -- and
            // stringsOf answers with an empty list rather than throwing, so an
            // app paired with a build that predates media_omitted still works.
            val mediaOmitted = stringsOf("media_omitted")

            return SyncStatsResult(
                filesFound = intOf("files_found"),
                filesSynced = intOf("files_synced"),
                filesSkipped = intOf("files_skipped"),
                filesFailed = intOf("files_failed"),
                messagesParsed = intOf("messages_parsed"),
                messagesSynced = intOf("messages_synced"),
                messagesSkipped = intOf("messages_skipped"),
                messagesCutoff = intOf("messages_cutoff"),
                stopped = result.flag("stopped"),
                chatsRecovered = intOf("chats_recovered"),
                errors = errors,
                mediaOmitted = mediaOmitted,
            )
        }
    }
}

/**
 * BUG-12: the plain line telling the user how many exports could not be read and were kept in
 * the inbox, or null when none failed. Never carries a chat name.
 */
internal fun exportsKeptLine(filesFailed: Int, filesUnreadable: Int = 0): String? {
    if (filesFailed <= 0) return null
    val moved = filesUnreadable.coerceIn(0, filesFailed)
    val kept = filesFailed - moved
    val keptLine = when {
        kept <= 0 -> null
        kept == 1 -> "1 export could not be read and was kept - see Sync log"
        else -> "$kept exports could not be read and were kept - see Sync log"
    }
    // BUG-19: an unreadable export leaves the queue; say where it went and how to clear it.
    val movedLine = when {
        moved <= 0 -> null
        moved == 1 -> "1 export could not be read and was moved out of the queue to Cannot be read on Home - Remove clears it"
        else -> "$moved exports could not be read and were moved out of the queue to Cannot be read on Home - Remove clears them"
    }
    return listOfNotNull(keptLine, movedLine).joinToString("; ")
}

/**
 * UX-21: "All 600 messages are accounted for.", or null. Only for a real run that was not stopped and read at least one export,
 * and only when every export it read is fully accounted for. Result text only: no notification and no alert.
 */
internal fun accountedLine(a: AccountedFor, stopped: Boolean, dryRun: Boolean): String? {
    if (dryRun || stopped || a.exportsHandled <= 0 || a.exportsAccounted != a.exportsHandled || a.messages <= 0) return null
    return if (a.messages == 1) "1 message is accounted for." else "All ${a.messages} messages are accounted for."
}

/**
 * BUG-35: the plain line telling how many messages had a date or time that cannot be read and what became
 * of their exports, or null when none. Never carries a chat name. A test run only gives the first sentence.
 */
internal fun unreadableDatesLine(u: UnreadableDates, dryRun: Boolean = false): String? {
    if (u.messages <= 0) return null
    val first = "${u.messages} of ${u.total} messages could not be read."
    if (dryRun) return first
    val moved = (u.exports - u.inQueue).coerceAtLeast(0)
    val parts = mutableListOf(first)
    fun sentence(count: Int, tail: String): String = when {
        u.exports == 1 -> "The export was kept$tail."
        count == 1 -> "1 export was kept$tail."
        else -> "$count exports were kept$tail."
    }
    if (moved > 0) parts.add(sentence(moved, ": see \"Cannot be read\" on Home"))
    if (u.inQueue > 0) parts.add(sentence(u.inQueue, " in the queue"))
    return parts.joinToString(" ")
}

/**
 * BUG-37: the plain line telling how many photos or files of the finished exports no message names (WhatsApp
 * was probably set to a language the app cannot link files in), or null for none. A count only: no chat name,
 * no file name.
 */
internal fun unmatchedFilesLine(n: Int): String? = when {
    n <= 0 -> null
    n == 1 -> "1 photo or file could not be linked to a message and is left out - see Help"
    else -> "$n photos or files could not be linked to a message and are left out - see Help"
}

/** The finish notification: the existing text, plus the kept-export line when any failed. */
internal fun syncNotificationText(
    label: String,
    messagesSynced: Int,
    filesFailed: Int,
    filesUnreadable: Int = 0,
    unreadableDates: UnreadableDates = UnreadableDates.NONE,
    dryRun: Boolean = false,
    filesUnmatched: Int = 0,
): String {
    val base = "$label — $messagesSynced message(s) synced"
    val parts = listOfNotNull(
        exportsKeptLine(filesFailed, filesUnreadable),
        unreadableDatesLine(unreadableDates, dryRun),
        unmatchedFilesLine(filesUnmatched),
    )
    if (parts.isEmpty()) return base
    return "$base; ${parts.joinToString("; ")}"
}

/** What the final notification says, and whether it should alert (sound/pop-up) or stay quiet. */
internal data class ResultNotice(val text: String, val alert: Boolean)

/**
 * BUG-13: a finished run. A failed or kept export alerts; a plain success (and a user's own
 * Stop) is quiet. Carries no chat name.
 */
internal fun syncResultNotice(
    dryRun: Boolean,
    stopped: Boolean,
    messagesSynced: Int,
    filesFailed: Int,
    filesUnreadable: Int = 0,
    unreadableDates: UnreadableDates = UnreadableDates.NONE,
    filesUnmatched: Int = 0,
): ResultNotice {
    val label = when {
        stopped -> if (dryRun) "Test run stopped" else "Sync stopped"
        else -> if (dryRun) "Test run complete" else "Sync complete"
    }
    return ResultNotice(
        syncNotificationText(label, messagesSynced, filesFailed, filesUnreadable, unreadableDates, dryRun, filesUnmatched),
        alert = filesFailed > 0 || unreadableDates.messages > 0,
    )
}

internal fun syncFailedNotice(message: String?): ResultNotice =
    ResultNotice("Sync failed: $message", alert = true)

/** UX-02: what the "a chat is waiting" notification says. Generic: no chat name, file or email. */
internal data class HeldNotice(val title: String, val text: String)

/**
 * UX-02 (D60): the notice for a sync that held exports for a "same chat?" answer, or null when
 * there is nothing to say: nothing held, a dry run, or a sync the user started by hand (the app
 * is open and shows the question itself). Only a background sync (any trigger but "manual")
 * returns one.
 */
internal fun heldNotice(filesHeld: Int, trigger: String, dryRun: Boolean, filesKeptForGaps: Int = 0): HeldNotice? {
    if ((filesHeld <= 0 && filesKeptForGaps <= 0) || dryRun || trigger == "manual") return null
    return HeldNotice(
        title = HELD_NOTICE_TITLE,
        text = waitingNoticeText(filesHeld, filesKeptForGaps),
    )
}

/** BUG-13: WorkManager cancelled the worker. Never a failure, never an alert; no stats on this path. */
internal fun syncCancelledNotice(dryRun: Boolean): ResultNotice =
    ResultNotice(if (dryRun) "Test run stopped" else "Sync stopped", alert = false)

/**
 * SEC-06(3): [text] with [secret] (the saved app password) taken out. Applied where the worker
 * writes a text that leaves it: the failure message in Data, the notification, the result.
 */
internal fun scrubSecret(text: String, secret: String?): String = stripSecret(text, secret)

/**
 * The saved chunk-size text ("day", "hour", "week", or a message count) as the core's type.
 * Anything unknown falls back to a day, the core's default.
 */
internal fun parseChunkSize(text: String?): ChunkSize = when (text?.trim()?.lowercase()) {
    "hour" -> ChunkSize.Hour
    "week" -> ChunkSize.Week
    null, "", "day" -> ChunkSize.Day
    else -> text.trim().toIntOrNull()?.takeIf { it > 0 }?.let { ChunkSize.Count(it) } ?: ChunkSize.Day
}
