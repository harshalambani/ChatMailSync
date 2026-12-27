package com.chatmailsync.app

import android.content.Context
import android.net.Uri
import com.chatmailsync.core.mail.ChunkSize
import com.chatmailsync.core.mail.IMAP_PROVIDERS
import com.chatmailsync.core.mail.MAX_BUNDLE_DB_BYTES
import com.chatmailsync.core.mail.MAX_BUNDLE_MEMBER_BYTES
import com.chatmailsync.core.mail.retiredProviderLanding
import org.json.JSONObject
import java.io.File
import java.io.InputStream

/**
 * Moving an install to a new phone.
 *
 * The decision this exists to serve: the app is write-only and the mailbox *is*
 * the archive, so a new phone starting from nothing would still work -- it would
 * simply mail every message a second time, into a mailbox that has no conflict
 * resolution because we deliberately have none. What cannot be rebuilt from the
 * mailbox is the record of which messages have already been sent. That record,
 * plus the handful of preferences worth retyping, is what crosses.
 *
 * The app owns the file and the core owns the contents. SAF hands us a content://
 * URI, which the core cannot open, so the shape below is always the same: copy
 * between the URI and a cache file, and let the core's Migration do everything that
 * involves knowing what a bundle is. That keeps one implementation of the merge
 * rules rather than two that agree until they don't.
 */
/**
 * The most a picked backup may be before it is staged: the core's database
 * member limit plus room for the other (small) members and zip overhead.
 */
internal const val MAX_STAGED_BACKUP_BYTES: Long =
    MAX_BUNDLE_DB_BYTES + 8L * MAX_BUNDLE_MEMBER_BYTES

/**
 * Copy [input] to [dest], stopping as soon as more than [maxBytes] have been
 * read. Returns false when the cap was exceeded (the partial file is deleted).
 */
internal fun copyBounded(input: InputStream, dest: File, maxBytes: Long): Boolean {
    var total = 0L
    var withinCap = true
    dest.outputStream().use { out ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) {
                withinCap = false
                break
            }
            out.write(buf, 0, n)
        }
    }
    if (!withinCap) dest.delete()
    return withinCap
}

/**
 * F-01: the restored settings that are safe to write. Each value is checked against what the app
 * itself offers; an invalid one is simply absent from the result, so the phone keeps its own.
 * Keys are the bundle's setting names; values are typed (String, Long, Int, Boolean).
 */
internal fun validateRestoredSettings(raw: Map<String, Any?>): Map<String, Any> {
    val out = LinkedHashMap<String, Any>()
    fun plainText(v: Any?, maxLen: Int): String? {
        val t = (v as? String)?.trim() ?: return null
        if (t.length > maxLen || t.any { it.code < 0x20 || it.code == 0x7F }) return null
        return t
    }

    (raw["chunk_size"] as? String)?.trim()?.lowercase()?.let { t ->
        // The parser falls back to "day" for anything unknown, so "day" itself is the one case to name.
        if (t == "day" || parseChunkSize(t) != ChunkSize.Day) out["chunk_size"] = t
    }
    // SEC-30: only an interval the settings screen offers is taken over (a value below the minimum becomes the
    // minimum, as before); anything else is left out, so the phone keeps its own.
    (raw["watch_interval_minutes"] as? Number)?.let {
        val minutes = it.toLong()
        if (it.toDouble() == minutes.toDouble()) {
            val offered = minutes.coerceAtLeast(AppPrefs.MIN_WATCH_INTERVAL_MINUTES)
            if (WATCH_INTERVAL_LABELS.any { (m, _) -> m == offered }) out["watch_interval_minutes"] = offered
        }
    }
    (raw["synced_file_policy"] as? String)?.let {
        if (it in SYNCED_FILE_POLICY_LABELS.keys) out["synced_file_policy"] = it
    }
    (raw["theme_mode"] as? String)?.let { if (it in RESTORABLE_THEME_MODES) out["theme_mode"] = it }
    (raw["dry_run_default"] as? Boolean)?.let { out["dry_run_default"] = it }
    (raw["mail_backend"] as? String)?.let { if (it == AppPrefs.MAIL_BACKEND_IMAP) out["mail_backend"] = it }
    (raw["imap_provider"] as? String)?.let { key ->
        val landing = if (key in IMAP_PROVIDERS) key else retiredProviderLanding(key)
        if (landing.isNotEmpty()) out["imap_provider"] = landing
    }
    plainText(raw["imap_host"], 255)?.let { if (it.none { c -> c.isWhitespace() }) out["imap_host"] = it }
    val port = when (val v = raw["imap_port"]) {
        is Int -> v.toLong()
        is Long -> v
        is String -> v.trim().toLongOrNull()
        else -> null
    }
    if (port != null && port in 1L..65535L) out["imap_port"] = port.toInt()
    plainText(raw["imap_email"], 254)?.let { out["imap_email"] = it }
    return out
}

/** D166: true when applying [restored] would switch "Delete after import" on from a phone that has it off. */
internal fun restoreWouldEnableDelete(restored: String?, current: String): Boolean =
    restored == "delete" && current != "delete"

internal val RESTORABLE_THEME_MODES = setOf("system", "light", "dark")

/**
 * F-01: true when the account the phone points at after a restore differs from the one before it.
 * SEC-29: the Mail account screen's "Save & connect" uses the same rule ([decideSavePassword]) to
 * decide whether a blank password field may reuse the saved password.
 */
internal fun restoreChangesAccount(
    oldProvider: String, oldEmail: String, oldHost: String,
    newProvider: String, newEmail: String, newHost: String,
): Boolean =
    oldProvider.trim() != newProvider.trim() ||
        !oldEmail.trim().equals(newEmail.trim(), ignoreCase = true) ||
        !oldHost.trim().equals(newHost.trim(), ignoreCase = true)

object Migration {

    /** The extension the file picker suggests; the bundle is a zip underneath. */
    const val SUFFIX = ".cmsbackup"

    /** The MIME type for CreateDocument/OpenDocument. Deliberately generic:
     *  a custom type would leave the file un-openable by anything, including
     *  the picker the user restores from. */
    const val MIME_TYPE = "application/octet-stream"

    fun suggestedFileName(): String {
        val stamp = android.text.format.DateFormat.format("yyyy-MM-dd-HHmm", System.currentTimeMillis())
        return "chat-mail-sync-$stamp$SUFFIX"
    }

    private fun api(context: Context) = ChatMailApplication.core(context)

    /**
     * The preferences worth carrying, as the JSON string the bridge takes.
     *
     * Read this list against the core Migration's portable-settings list:
     * that is the allow-list, and anything not on it is dropped there even if it
     * is offered here. The password is not offered here either -- it lives in
     * the Keystore, sealed to *this* device, and a portable copy of it would be
     * a plaintext password in a file people mail to themselves.
     */
    private fun currentSettings(context: Context): String = JSONObject().apply {
        put("chunk_size", AppPrefs.getChunkSize(context))
        put("watch_interval_minutes", AppPrefs.getWatchIntervalMinutes(context))
        put("synced_file_policy", AppPrefs.getSyncedFilePolicy(context))
        put("theme_mode", AppPrefs.getThemeMode(context))
        put("dry_run_default", AppPrefs.isDryRunDefault(context))
        put("mail_backend", AppPrefs.resolveMailBackend(context))
        put("imap_provider", AppPrefs.getImapProvider(context))
        put("imap_host", AppPrefs.getImapHost(context))
        put("imap_port", AppPrefs.getImapPort(context))
        put("imap_email", AppPrefs.getImapEmail(context))
    }.toString()

    /** How old a backup has to be before the app stops treating it as cover.
     *
     * Thirty days is a judgement, not a rule: it is long enough that someone
     * who keeps up is never nagged, and short enough that the re-mailing a
     * lost record would cause is bounded by roughly a month of chats. */
    const val BACKUP_STALE_AFTER_DAYS = 30L

    fun backupIsStale(atMillis: Long, now: Long = System.currentTimeMillis()): Boolean =
        atMillis <= 0L || now - atMillis > BACKUP_STALE_AFTER_DAYS * 24L * 60L * 60L * 1000L

    /**
     * The status pill shown on Settings' "Backup & restore" nav row.
     *
     * Pure so it can be unit-tested without Compose or a Context:
     * [lastBackupAt] is [AppPrefs.getLastBackupAt], [now] defaults to the
     * real clock but is overridable for the exactly-30-days boundary test.
     * The "no backup at all" case is checked before [backupIsStale] so its
     * own `atMillis <= 0L` branch is never what answers it here -- the two
     * still agree (both call it BAD/stale), this just picks the more
     * specific label ("No backup" vs "Backup due").
     *
     * A future [lastBackupAt] (clock skew, or a restored device with a
     * clock behind the backup's own timestamp) is deliberately treated as
     * GOOD rather than crashing or reporting "due"/"No backup": the backup
     * demonstrably exists, so understating that would be its own kind of
     * lie.
     */
    fun backupPillState(lastBackupAt: Long, now: Long = System.currentTimeMillis()): BackupPillInfo = when {
        lastBackupAt <= 0L -> BackupPillInfo("No backup", BackupPillTone.BAD)
        backupIsStale(lastBackupAt, now) -> BackupPillInfo("Backup due", BackupPillTone.WARN)
        else -> BackupPillInfo(
            "Backed up " + java.text.SimpleDateFormat(
                "d MMM", java.util.Locale.getDefault(),
            ).format(java.util.Date(lastBackupAt)),
            BackupPillTone.GOOD,
        )
    }

    /** "Last backup: 28 Aug 2026", or the plain fact that there isn't one. */
    fun describeLastBackup(atMillis: Long): String =
        if (atMillis <= 0L) "No backup saved yet."
        else "Last backup: " + java.text.SimpleDateFormat(
            "d MMM yyyy", java.util.Locale.getDefault(),
        ).format(java.util.Date(atMillis))

    /** Write a backup to the picked [uri]. Returns the line to show the user. */
    fun exportTo(context: Context, uri: Uri): String {
        val staged = File(context.cacheDir, "backup-out$SUFFIX")
        try {
            val result = api(context).exportBackup(
                staged.absolutePath,
                currentSettings(context),
                BuildConfig.VERSION_NAME,
            )
            if (!result.flag("ok")) {
                return result.str("error").toString()
            }
            context.contentResolver.openOutputStream(uri)?.use { out ->
                staged.inputStream().use { it.copyTo(out) }
            } ?: return "That location could not be written to."

            // Only here, where the bytes are known to have reached the file
            // the user picked -- a stamp written on "Save a backup" being
            // tapped would tell them they are protected when they are not.
            AppPrefs.setLastBackupAt(context)

            val counts = result["counts"] as? Map<*, *>
            val chats = (counts?.get("chats") as? Number)?.toInt() ?: 0
            val hashes = (counts?.get("hashes") as? Number)?.toInt() ?: 0
            return "Backup saved — ${plural(chats, "chat")}, ${plural(hashes, "message")} " +
                "already sent. Your mail password is not in it; the restored device asks once."
        } catch (e: Exception) {
            return "The backup could not be saved: ${e.message}"
        } finally {
            staged.delete()
        }
    }

    /**
     * Merge the backup at [uri] into this install, then apply its preferences.
     *
     * Merge, never replace: an older backup must not be able to delete newer
     * history, because deleting history here does not lose data, it re-sends it.
     */
    fun importFrom(context: Context, uri: Uri): RestoreOutcome {
        val staged = File(context.cacheDir, "backup-in$SUFFIX")
        try {
            var tooLarge = false
            context.contentResolver.openInputStream(uri)?.use { input ->
                tooLarge = !copyBounded(input, staged, MAX_STAGED_BACKUP_BYTES)
            } ?: return RestoreOutcome("That file could not be opened.", success = false)
            if (tooLarge) {
                return RestoreOutcome(
                    "That file is too large to be a Chat Mail Sync backup.",
                    success = false,
                )
            }

            val result = api(context).importBackup(staged.absolutePath)
            if (!result.flag("ok")) {
                return RestoreOutcome(result.str("error").toString(), success = false)
            }
            // Recorded before the early return as well as after it: a bundle
            // that was already restored here still covers this device's
            // history, and the second attempt is exactly when someone is
            // checking whether they are protected.
            recordCoverFrom(context, result)

            if (result.flag("already_imported")) {
                return RestoreOutcome(
                    "That backup has already been restored on this phone. Nothing changed.",
                    success = false,
                )
            }

            val settingsJson = result.str("settings_json").toString()
            // F-01 / D166: a backup that would switch "Delete after import" ON is not applied
            // here; the screen asks first (see RestoreOutcome.confirmDeleteAfterImport).
            val deleteHeld = applySettings(context, settingsJson)

            val chats = result.long("chats_added")?.toInt() ?: 0
            val hashes = result.long("hashes_added")?.toInt() ?: 0
            // Named only when there are any. A per-chat floor is a decision the
            // user made by hand and would not think to make again, so it has to
            // be visible that it survived -- but a phone that never set one
            // should not be told about a feature it does not use.
            val cutoffs = result.long("cutoffs_added")?.toInt() ?: 0
            val carried =
                if (cutoffs == 0) ""
                else " ${plural(cutoffs, "per-chat cutoff date")} came with it."
            // SEC-33: named only when the backup held damaged entries that were left out.
            val leftOut = result.long("left_out")?.toInt() ?: 0
            val damaged = damagedEntriesSentence(leftOut)
            // "Enter your mail password once to finish" is a next step, not a
            // fact -- and it is only a next step when there is no password yet.
            // Restoring onto a phone that is already connected was telling the
            // user to supply something the app already had.
            val connected =
                if (AppPrefs.resolveMailBackend(context) == AppPrefs.MAIL_BACKEND_IMAP)
                    AppPrefs.hasImapPassword(context)
                else AppPrefs.getConnectedAccountEmail(context) != null
            val finish = if (connected) "" else " Enter your mail password once to finish."
            val message = "Restored ${plural(chats, "chat")} and ${plural(hashes, "message")} of " +
                "history — those will not be sent again.$carried$damaged$finish"

            val summary = restoreSummary(
                chats = chats,
                hashes = hashes,
                cutoffs = cutoffs,
                appliedSettings = appliedSettingsFor(settingsJson)
                    .let { if (deleteHeld) it - "synced_file_policy" else it },
                passwordSaved = connected,
                providerLabels = currentProviderLabels(context),
                deleteAfterImportHeld = deleteHeld,
                leftOut = leftOut,
            )
            return RestoreOutcome(
                message = message,
                success = true,
                restoredLines = summary.restored,
                notRestoredLines = summary.notRestored,
                confirmDeleteAfterImport = deleteHeld,
            )
        } catch (e: Exception) {
            return RestoreOutcome("That backup could not be restored: ${e.message}", success = false)
        } finally {
            staged.delete()
        }
    }

    /** Provider key -> display label, read fresh from the core (the
     *  same IMAP provider table MainActivity's own provider picker
     *  reads), for [restoreSummary]'s "Mail account" line. */
    private fun currentProviderLabels(context: Context): Map<String, String> =
        api(context).imapProviders().associate { entry ->
            entry.str("key").toString() to entry.str("label").toString()
        }

    /**
     * The subset of a restored settings bundle [restoreSummary] can turn into
     * a confirmation line, typed and present only for keys the bundle
     * actually carried -- mirrors [applySettings]'s own `obj.has(...)` guards
     * so "only list settings the bundle actually carried" and "only apply
     * settings the bundle actually carried" can never disagree.
     *
     * Deliberately narrower than [RESTORABLE_SETTINGS_KEYS]: `imap_host` and
     * `mail_backend` are applied but never surfaced here (imap_host is not a
     * fact a person reads meaning into, and mail_backend has no line of its
     * own in the D7/D8 settings vocabulary this reuses).
     */
    private fun appliedSettingsFor(json: String): Map<String, Any?> {
        val valid = try {
            val obj = JSONObject(json)
            val raw = HashMap<String, Any?>()
            for (k in obj.keys()) raw[k] = obj.opt(k)
            validateRestoredSettings(raw).keys
        } catch (e: Exception) {
            emptySet()
        }
        return parseAppliedSettings(json).filterKeys { it in valid }
    }

    private fun parseAppliedSettings(json: String): Map<String, Any?> {
        val obj = try {
            JSONObject(json)
        } catch (e: Exception) {
            return emptyMap()
        }
        val map = mutableMapOf<String, Any?>()
        if (obj.has("imap_provider")) map["imap_provider"] = obj.optString("imap_provider")
        if (obj.has("imap_email")) map["imap_email"] = obj.optString("imap_email")
        if (obj.has("theme_mode")) map["theme_mode"] = obj.optString("theme_mode")
        if (obj.has("chunk_size")) map["chunk_size"] = obj.optString("chunk_size")
        if (obj.has("watch_interval_minutes")) {
            map["watch_interval_minutes"] = obj.optLong("watch_interval_minutes")
        }
        if (obj.has("synced_file_policy")) map["synced_file_policy"] = obj.optString("synced_file_policy")
        if (obj.has("dry_run_default")) map["dry_run_default"] = obj.optBoolean("dry_run_default")
        return map
    }

    /**
     * Date this install's cover from the bundle just restored.
     *
     * A restore leaves the phone protected by the file it was restored from,
     * so the last-backup stamp moves to that file's own creation date. Without
     * this, a phone that had just been rebuilt from a backup was told "No
     * backup yet -- a reset makes the app mail every chat again" directly
     * above the fifty messages the restore had stopped it from re-mailing.
     *
     * Never moved backwards: restoring an old bundle onto a device that has a
     * newer one must not make it look less protected than it is.
     */
    private fun recordCoverFrom(context: Context, result: Map<String, Any?>) {
        val made = result.long("created_at_epoch_ms") ?: 0L
        if (made > 0L && made > AppPrefs.getLastBackupAt(context)) {
            AppPrefs.setLastBackupAt(context, made)
        }
    }

    /** What is in a backup, without restoring it. Null if it cannot be read. */
    fun describe(context: Context, uri: Uri): String? {
        val staged = File(context.cacheDir, "backup-peek$SUFFIX")
        try {
            var tooLarge = false
            context.contentResolver.openInputStream(uri)?.use { input ->
                tooLarge = !copyBounded(input, staged, MAX_STAGED_BACKUP_BYTES)
            } ?: return null
            if (tooLarge) return null
            val info = api(context).describeBackup(staged.absolutePath)
            if (!info.flag("ok")) return null
            val made = info.str("created_at").toString().take(10)
            val chats = info.long("chats")?.toInt() ?: 0
            return "From $made — ${plural(chats, "chat")}"
        } catch (e: Exception) {
            return null
        } finally {
            staged.delete()
        }
    }

    /**
     * Apply restored preferences, key by key rather than in a loop.
     *
     * Each one has its own typed setter with its own clamping (the watch
     * interval has a platform floor of 15 minutes; the port is an Int), and a
     * generic "write whatever came in" loop would bypass all of it on data that
     * arrived from a file anyone can edit.
     */
    internal fun applySettings(context: Context, json: String): Boolean {
        val obj = try {
            JSONObject(json)
        } catch (e: Exception) {
            return false
        }
        val raw = HashMap<String, Any?>()
        for (k in obj.keys()) raw[k] = obj.opt(k)
        // F-01: only values that pass validation are written; anything else leaves the phone's own value.
        val valid = validateRestoredSettings(raw)

        val oldProvider = AppPrefs.getImapProvider(context)
        val oldEmail = AppPrefs.getImapEmail(context)
        val oldHost = AppPrefs.getImapHost(context)

        (valid["chunk_size"] as? String)?.let { AppPrefs.setChunkSize(context, it) }
        (valid["watch_interval_minutes"] as? Long)?.let { AppPrefs.setWatchIntervalMinutes(context, it) }
        // D166: "leave" and "move" restore as before. Switching deletion ON from anything else
        // waits for the user's confirmation; until then the phone keeps its own policy.
        val restoredPolicy = valid["synced_file_policy"] as? String
        val deleteHeld = restoreWouldEnableDelete(restoredPolicy, AppPrefs.getSyncedFilePolicy(context))
        if (restoredPolicy != null && !deleteHeld) AppPrefs.setSyncedFilePolicy(context, restoredPolicy)
        (valid["theme_mode"] as? String)?.let { AppPrefs.setThemeMode(context, it) }
        (valid["dry_run_default"] as? Boolean)?.let { AppPrefs.setDryRunDefault(context, it) }
        (valid["mail_backend"] as? String)?.let { AppPrefs.setMailBackend(context, it) }
        (valid["imap_provider"] as? String)?.let { AppPrefs.setImapProvider(context, it) }
        (valid["imap_host"] as? String)?.let { AppPrefs.setImapHost(context, it) }
        (valid["imap_port"] as? Int)?.let { AppPrefs.setImapPort(context, it) }
        (valid["imap_email"] as? String)?.let { AppPrefs.setImapEmail(context, it) }

        // A saved password belongs to the account it was typed for. If the restore points the
        // phone at a different provider, address or host, the password must not travel with it.
        if (AppPrefs.hasImapPassword(context) &&
            restoreChangesAccount(
                oldProvider, oldEmail, oldHost,
                AppPrefs.getImapProvider(context), AppPrefs.getImapEmail(context), AppPrefs.getImapHost(context),
            )
        ) {
            SecretStore.clearSecret(context, AppPrefs.getImapPasswordSecretKey())
        }
        // Not restored, on purpose: the mail password stays on the old device,
        // so any saved verdict about a connection would be a green light on a
        // phone that cannot connect yet.
        AppPrefs.clearLastConnectionResult(context)
        return deleteHeld
    }

    /**
     * The exact prefs [applySettings] can change on a restore -- and so the
     * exact prefs MainActivity's post-restore reload must re-read.
     *
     * The bug this exists to prevent: MainActivity holds each of these in a
     * `remember { mutableStateOf(AppPrefs.getX(context)) }` read once at
     * first composition (imapProvider, imapEmail, chunk size, watch
     * interval, synced-file policy, theme mode, dry-run default, mail
     * backend, host and port). [applySettings] writes straight to AppPrefs
     * and never told any of that remembered state to re-read, so after a
     * real restore (verified: force-stop and relaunch showed the restored
     * Yahoo account correctly) the still-live Compose state kept showing
     * the pre-restore values -- Mail account showed "Gmail" with a blank
     * email, and Save & connect there would have overwritten the just-
     * restored settings with form defaults.
     *
     * One list, used by both sides ([RestorableSettingsTest] asserts
     * MainActivity's own reload key list equals this one), so a key added
     * to [applySettings] and not to the reload fails a test instead of
     * quietly reintroducing this bug for that one field.
     */
    val RESTORABLE_SETTINGS_KEYS: List<String> = listOf(
        "chunk_size",
        "watch_interval_minutes",
        "synced_file_policy",
        "theme_mode",
        "dry_run_default",
        "mail_backend",
        "imap_provider",
        "imap_host",
        "imap_port",
        "imap_email",
    )

    /** The values behind [RESTORABLE_SETTINGS_KEYS], read fresh. */
    data class RestorableSettings(
        val chunkSize: String,
        val watchIntervalMinutes: Long,
        val syncedFilePolicy: String,
        val themeMode: String,
        val dryRunDefault: Boolean,
        val mailBackend: String,
        val imapProvider: String,
        val imapHost: String,
        val imapPort: Int,
        val imapEmail: String,
    )

    /**
     * Builds [RestorableSettings] from a generic key -> value [reader]
     * rather than a Context directly, so it can be unit-tested with a fake
     * map standing in for AppPrefs (see RestorableSettingsTest) with no
     * Robolectric involved. [readRestorableSettings] below is the real,
     * AppPrefs-backed caller MainActivity uses after a restore.
     *
     * Never reads the password: [AppPrefs.getImapPasswordSecretKey]'s key
     * is not in [RESTORABLE_SETTINGS_KEYS], and this function has no path
     * to SecretStore at all to read it even by mistake.
     */
    fun buildRestorableSettings(reader: (String) -> Any?): RestorableSettings = RestorableSettings(
        chunkSize = reader("chunk_size") as? String ?: "",
        watchIntervalMinutes = (reader("watch_interval_minutes") as? Long)
            ?: AppPrefs.MIN_WATCH_INTERVAL_MINUTES,
        syncedFilePolicy = reader("synced_file_policy") as? String ?: "",
        themeMode = reader("theme_mode") as? String ?: "system",
        dryRunDefault = (reader("dry_run_default") as? Boolean) ?: false,
        mailBackend = reader("mail_backend") as? String ?: "",
        imapProvider = reader("imap_provider") as? String ?: "",
        imapHost = reader("imap_host") as? String ?: "",
        imapPort = (reader("imap_port") as? Int) ?: 993,
        imapEmail = reader("imap_email") as? String ?: "",
    )

    /** [buildRestorableSettings], reading today's real AppPrefs values --
     *  what MainActivity calls after every restore attempt (success,
     *  failure or already-imported alike) to re-seed its remembered state.
     *  Harmless when nothing changed: reading unchanged AppPrefs back into
     *  the same state is a no-op, not a wipe to defaults. */
    fun readRestorableSettings(context: Context): RestorableSettings = buildRestorableSettings { key ->
        when (key) {
            "chunk_size" -> AppPrefs.getChunkSize(context)
            "watch_interval_minutes" -> AppPrefs.getWatchIntervalMinutes(context)
            "synced_file_policy" -> AppPrefs.getSyncedFilePolicy(context)
            "theme_mode" -> AppPrefs.getThemeMode(context)
            "dry_run_default" -> AppPrefs.isDryRunDefault(context)
            "mail_backend" -> AppPrefs.resolveMailBackend(context)
            "imap_provider" -> AppPrefs.getImapProvider(context)
            "imap_host" -> AppPrefs.getImapHost(context)
            "imap_port" -> AppPrefs.getImapPort(context)
            "imap_email" -> AppPrefs.getImapEmail(context)
            else -> null
        }
    }
}

/** Named for meaning, not colour -- a pill's tone is never the only thing
 *  that says what it means, its label already does, but this is what a
 *  renderer maps to an actual colour pair. */
enum class BackupPillTone { GOOD, WARN, BAD }

/** What [Migration.backupPillState] returns: the words for the pill and the
 *  tone to render them in. */
data class BackupPillInfo(val label: String, val tone: BackupPillTone)

/**
 * What [Migration.importFrom] reports back, in place of the plain String it
 * used to return.
 *
 * [message] is the existing one-line result (unchanged wording, unchanged
 * callers -- Settings' save flow and every existing `migrationStatus`
 * consumer keep working exactly as before). [success] replaces sniffing that
 * message for a "Restored " prefix (see [restoreOutcomeIsSuccess] in
 * MainActivity), which broke the moment the message below it needed to carry
 * more than one sentence. [restoredLines]/[notRestoredLines] are empty for
 * every non-success outcome (already-imported, failure) on purpose (batch
 * 7b's "For already_imported or failure: no list, just the existing
 * message.") -- callers never need to branch on success to decide whether to
 * draw them, an empty list already draws nothing.
 */
data class RestoreOutcome(
    val message: String,
    val success: Boolean,
    val restoredLines: List<String> = emptyList(),
    val notRestoredLines: List<String> = emptyList(),
    /** D166: the backup asked for "Delete after import" and the phone did not have it on; ask first. */
    val confirmDeleteAfterImport: Boolean = false,
)

/** SEC-33: the sentence for damaged backup entries that were left out, with a leading space; empty when there are none. */
internal fun damagedEntriesSentence(leftOut: Int): String = when {
    leftOut <= 0 -> ""
    leftOut == 1 -> " 1 damaged entry in the backup was left out."
    else -> " $leftOut damaged entries in the backup were left out."
}

/** The two lists [restoreSummary] builds: what a successful restore actually
 *  carried, and what it could not carry regardless. */
internal data class RestoreSummaryLines(val restored: List<String>, val notRestored: List<String>)

/**
 * The restore-confirmation detail lines shown under a successful restore's
 * one-line result, on both the first-run welcome step and the Backup &
 * restore screen (batch 7b: "and some confirmation - that what all got
 * restored").
 *
 * Pure -- no Context, no core call -- so every combination of what a bundle did
 * and did not carry is a plain JUnit test rather than something only a
 * manual restore-and-look would catch. [appliedSettings] mirrors exactly
 * what [Migration.applySettings] wrote (see [Migration.parseAppliedSettings]
 * for how it is built from the same settings_json), so a setting only
 * appears here when the bundle actually carried it -- a fresh install's
 * settings_json with no `theme_mode` key produces no "Theme: ..." line, not
 * one guessing at the platform default.
 *
 * Every value that has a label map elsewhere in the app (theme, chunk size,
 * synced-file policy, watch interval) is translated through that same map
 * rather than printed raw, so this never shows someone a pref key's on-disk
 * spelling ("system", "delete", "day") in place of the words Settings/
 * Advanced already uses for it.
 *
 * [providerLabels] is passed in rather than read here (there is no core
 * to call from a pure function) -- [Migration.currentProviderLabels]
 * is what a real restore supplies; tests supply a small fake map instead.
 *
 * `imap_host` is deliberately never read from [appliedSettings]: it is
 * carried and applied ([Migration.RESTORABLE_SETTINGS_KEYS]), but it is not
 * a fact this summary states -- the provider name already says which host,
 * and the raw host string is not something a person reads meaning into.
 */
internal fun restoreSummary(
    chats: Int,
    hashes: Int,
    cutoffs: Int,
    appliedSettings: Map<String, Any?>,
    passwordSaved: Boolean,
    providerLabels: Map<String, String>,
    deleteAfterImportHeld: Boolean = false,
    leftOut: Int = 0,
): RestoreSummaryLines {
    val restored = mutableListOf<String>()
    restored += "Chats: $chats"
    restored += "Messages already sent: $hashes (won't be sent again)"
    // Named only when there are any -- same reasoning as the one-line
    // message above it: a phone that never set a per-chat cutoff should not
    // be told about a feature it does not use.
    if (cutoffs > 0) restored += "Per-chat cutoff dates: $cutoffs"

    val provider = appliedSettings["imap_provider"] as? String
    val email = appliedSettings["imap_email"] as? String
    if (!provider.isNullOrBlank() || !email.isNullOrBlank()) {
        val providerName = provider?.let { providerLabels[it] ?: it } ?: "Unknown provider"
        restored += "Mail account: $providerName – ${email.orEmpty()}"
    }

    (appliedSettings["theme_mode"] as? String)?.let {
        restored += "Theme: ${THEME_LABELS[it] ?: it}"
    }
    (appliedSettings["chunk_size"] as? String)?.let {
        restored += "Email grouping: ${CHUNK_LABELS[it] ?: it}"
    }
    (appliedSettings["watch_interval_minutes"] as? Long)?.let { minutes ->
        val label = WATCH_INTERVAL_LABELS.firstOrNull { it.first == minutes }?.second
            ?: "Every $minutes min"
        restored += "Check interval: $label"
    }
    (appliedSettings["synced_file_policy"] as? String)?.let {
        restored += "After import: ${SYNCED_FILE_POLICY_LABELS[it] ?: it}"
    }
    (appliedSettings["dry_run_default"] as? Boolean)?.let {
        restored += "Rehearse without sending: ${if (it) "On" else "Off"}"
    }

    val notRestored = mutableListOf<String>()
    // Only when there is not already one saved -- restoring onto a phone
    // that is already connected has nothing left to ask for here either,
    // same reasoning as the one-line message's own "Enter your mail
    // password once to finish."
    if (!passwordSaved) notRestored += "Your app password (enter it once)"
    // Always -- Android's SAF folder permission is granted per-device and
    // cannot travel in a backup file regardless of what the bundle carries.
    notRestored += "Watched folder (choose it again in Settings -> Advanced)"
    if (deleteAfterImportHeld) notRestored += "Delete after import (waits for your confirmation)"
    if (leftOut > 0) notRestored += "${plural(leftOut, "damaged entry", "damaged entries")} (left out)"

    return RestoreSummaryLines(restored, notRestored)
}
