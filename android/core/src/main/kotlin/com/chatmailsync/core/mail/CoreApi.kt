package com.chatmailsync.core.mail

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.util.concurrent.atomic.AtomicBoolean

/** BUG-35: preview line for messages whose date or time cannot be read. */
fun previewUnreadableLine(n: Long): String = if (n == 1L) "1 more message could not be read: its date is not valid." else "$n more messages could not be read: their dates are not valid."

/** UX-08: preview line for an export with no photos or files and no "omitted" markers. */
const val PREVIEW_NO_MEDIA_LINE = "No photos or files in this export."

/** UX-08: preview line for an export whose text says N photos or files were left out. */
fun previewWithoutMediaLine(n: Long): String =
    "Exported without media: $n ${if (n == 1L) "photo or file" else "photos or files"} left out."

/**
 * BUG-37: preview line for photos or files of an export that no message names. Only said when
 * [n] is above 0.
 */
fun previewUnmatchedLine(n: Long): String = if (n == 1L) {
    "1 photo or file in this export is not linked to a message, so it would be left out."
} else {
    "$n photos or files in this export are not linked to a message, so they would be left out."
}

/** BUG-37: the second preview line, said only when no photo or file at all was linked. */
fun previewUnmatchedHint(n: Long): String {
    val them = if (n == 1L) "it" else "them"
    return "This usually means WhatsApp was not set to English. To include $them, " +
        "remove this file, set WhatsApp to English and export the chat again."
}

/**
 * Kotlin port of the former Python facade `src/android_api.py`: one public function per
 * Python function, same arguments, same result shapes. The app calls this directly.
 *
 * Result shapes. Every function that returns a dict in Python returns a
 * `Map<String, Any?>` here whose keys are exactly Python's, in Python's order; a list of
 * dicts is a `List<Map<String, Any?>>`. Values are `null`, [Boolean], [Int], [Long],
 * [Double], [String], [List] and [Map] only, so [CoreApiJson.render] gives each result a
 * JSON form with Python's key names and the swap in `:app` is a change of caller, not of
 * parsing.
 *
 * This is a straight port of today's behaviour. Nothing here fixes a Python quirk (the
 * stop request is now also honoured between emails of one file, BUG-01, for one). The deliberate
 * differences are few and each is marked "Difference from Python" below.
 *
 * Error text boundary (the `:core` half of SEC-06(3)): every error string in a result and
 * every exception that leaves this class has [redact] (the app password) removed with
 * [stripSecret] first -- raw and IMAP-quoted form both. Exceptions leave as
 * [CoreApiException], which has no cause, so a wrapped exception cannot bring the secret
 * back. Python let the raw exception through.
 *
 * Root setup: the constructor is what `config.set_root()` is today. [root] holds
 * `data/inbox`, `data/processed` and `data/sync_state.db`; [openDb] opens the state store
 * at a given path (the Android build passes its SQLite opener, the tests the JDBC one).
 */
class CoreApi(
    root: File,
    private val openDb: OpenDb,
    /** The app password, or any secret, to remove from every error text. Read per call. */
    private val redact: () -> String? = { null },
    clock: () -> String = { StateRepository.now() },
    private val sleeper: Sleeper = SystemSleeper,
    /** CUT-02: the app's version, stamped into every archived email's index (Python: set_app_version). */
    private val appVersion: String = UNKNOWN_VERSION,
    /** UX-19: whether a sync looks for older messages the app never filed and leaves such an export for a question. Off unless the app asks. */
    private val detectGaps: Boolean = false,
) {
    val paths: RootPaths = RootPaths(root)

    private val repo: StateRepository = StateRepository(clock) { openDb(paths.stateDbPath) }

    private val progressLock = Any()
    private val progressTracker = ProgressTracker()
    private val stopFlag = AtomicBoolean(false)

    /**
     * CUT-02 single-flight: at most one [sync] runs at a time. Two overlapping passes over the
     * same database and inbox would send the same mail twice. A second caller waits its turn
     * (WorkManager's REPLACE cancels the old worker but its blocking sync keeps running until
     * it stops), and gives up without sending anything if its own stop request arrives first.
     */
    internal val syncLock = java.util.concurrent.locks.ReentrantLock()

    // ------------------------------------------------------------------
    // Error text boundary
    // ------------------------------------------------------------------

    private fun clean(text: String): String = stripSecret(text, redact())

    private fun cleanOrNull(text: String?): String? = text?.let { clean(it) }

    /** Runs [block]; any exception leaves as a [CoreApiException] with the secret removed. */
    private inline fun <T> guarded(block: () -> T): T =
        try {
            block()
        } catch (e: CoreApiException) {
            throw e
        } catch (e: SyncAbortedException) {
            throw e
        } catch (e: Exception) {
            throw CoreApiException(clean("${e::class.simpleName}: ${e.message.orEmpty()}"))
        }

    /** Opens (and brings up to date) the state store; twin of `init_db(config.STATE_DB_PATH)`. */
    private fun ready(): StateRepository {
        paths.dataDir.mkdirs()
        // BUG-25: the migrations run once per database file, not once per call. The app's 250 ms
        // progress poll reaches this through getSelfSender, and every re-run made SQLite log a
        // "duplicate column" error for each ALTER TABLE that had already been applied. A file
        // that has gone (a wiped data folder) is brought up again on the next call.
        synchronized(initLock) {
            if (!paths.stateDbPath.exists()) initialised = false
            if (!initialised) {
                repo.initDb()
                initialised = true
            }
        }
        return repo
    }

    private val initLock = Any()
    private var initialised = false

    // ------------------------------------------------------------------
    // Progress (android_api.py:86-100)
    // ------------------------------------------------------------------

    /** `progress_state` (android_api.py:90): the current sync as a rendered snapshot. */
    fun progressState(): Map<String, Any?> = synchronized(progressLock) { progressTracker.state.asDict() }

    private fun publishProgress(event: Map<String, Any?>) {
        synchronized(progressLock) { progressTracker.feed(event) }
    }

    // ------------------------------------------------------------------
    // ping / inbox / providers
    // ------------------------------------------------------------------

    /**
     * `ping` (android_api.py:103). Difference from Python: it says Kotlin, not the Python
     * version. The app never calls it.
     */
    fun ping(): String = "android_api.ping() OK \u2014 Kotlin core"

    /** `list_inbox` (android_api.py:109): `[{"name", "size_bytes"}]`, sorted by name. */
    fun listInbox(): List<Map<String, Any?>> = guarded {
        val inbox = paths.inboxDir
        if (!inbox.exists()) return@guarded emptyList()
        (inbox.listFiles() ?: emptyArray())
            .filter { it.isFile }
            .sortedWith { a, b -> CodePointOrder.compare(a.name, b.name) }
            .map { linkedMapOf<String, Any?>("name" to it.name, "size_bytes" to it.length()) }
    }

    /** `remove_from_inbox` (android_api.py:126): `{"ok", "error"}`. A file that is not there is fine. */
    fun removeFromInbox(name: String): Map<String, Any?> = removeFrom(paths.inboxDir, name)

    /** BUG-19: `[{"name", "size_bytes"}]` for the exports that could not be read, sorted by name. */
    fun listUnreadable(): List<Map<String, Any?>> = guarded {
        listUnreadableFiles(paths.unreadableDir)
            .map { linkedMapOf<String, Any?>("name" to it.name, "size_bytes" to it.length()) }
    }

    /** BUG-19: removes one file from the unreadable folder; same answer shape as [removeFromInbox]. */
    fun removeFromUnreadable(name: String): Map<String, Any?> = removeFrom(paths.unreadableDir, name)

    private fun removeFrom(dir: File, name: String): Map<String, Any?> = guarded {
        val base = name.split('/').lastOrNull { it.isNotEmpty() && it != "." } ?: ""
        val path = if (base.isEmpty()) dir else File(dir, base)
        try {
            if (Files.isDirectory(path.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                return@guarded linkedMapOf("ok" to false, "error" to clean("Is a directory: ${path.name}"))
            }
            Files.delete(path.toPath())
        } catch (_: NoSuchFileException) {
            // Already gone: the goal is met.
        } catch (e: IOException) {
            return@guarded linkedMapOf("ok" to false, "error" to clean(e.message.orEmpty()))
        }
        linkedMapOf("ok" to true, "error" to null)
    }

    /** `imap_providers` (android_api.py:139): the preset table; a missing host comes through as "". */
    fun imapProviders(): List<Map<String, Any?>> =
        IMAP_PROVIDERS.map { (key, info) ->
            linkedMapOf<String, Any?>("key" to key, "label" to info.label, "host" to (info.host ?: ""), "port" to info.port)
        }

    // ------------------------------------------------------------------
    // preview
    // ------------------------------------------------------------------

    /** `_preview_cutoff` (android_api.py:150): the floor this file would meet, as a plain day. */
    private fun previewCutoff(chatId: String, appCutoff: String): String? {
        val own: String? = try {
            ready().let { it.getChatCutoff(it.resolveChatId(chatId)) }
        } catch (_: Exception) {
            null
        }
        if (!own.isNullOrEmpty()) return own.take(10)
        return try {
            (comparableCutoff(appCutoff) ?: "").take(10).ifEmpty { null }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * `preview` (android_api.py:174): parse one export file without touching the mailbox, and
     * report its size and date range. Keys: ok, display_name, message_count,
     * participant_count, media_count, first_message_ts, last_message_ts, cutoff_date, error.
     */
    fun preview(filePath: String, cutoff: String = ""): Map<String, Any?> = guarded {
        val file = File(filePath)
        fun empty(): LinkedHashMap<String, Any?> = linkedMapOf(
            "ok" to false,
            "display_name" to null,
            "message_count" to 0,
            "participant_count" to 0,
            "media_count" to 0,
            "first_message_ts" to null,
            "last_message_ts" to null,
            "cutoff_date" to null,
            "error" to null,
        )

        var chatId = ""
        var displayName = ""
        var messages: List<ParsedMessage> = emptyList()
        var unreadable = 0
        var badDates = false
        try {
            val state = try {
                ready()
            } catch (_: Exception) {
                null
            }
            val info = chatInfoFor(state, file)
            chatId = info.chatId
            displayName = info.displayName
            val read = readChat(file, chatId)
            messages = read.messages
            unreadable = read.unreadable
            badDates = read.badDates
        } catch (e: Exception) {
            return@guarded empty().also { it["error"] = clean(e.message.orEmpty()) }
        }

        if (messages.isEmpty()) {
            return@guarded empty().also {
                it["ok"] = true
                it["display_name"] = displayName
                it["error"] = if (badDates) {
                    "The dates in this export do not make sense, so nothing would be sent."
                } else {
                    "No messages could be parsed from this file."
                }
            }
        }

        val out = linkedMapOf<String, Any?>(
            "ok" to true,
            "display_name" to displayName,
            "message_count" to messages.size,
            "participant_count" to messages.map { it.sender }.toSet().size,
            "media_count" to messages.count { !it.attachmentFilename.isNullOrEmpty() },
            // UX-08: "media omitted" lines the parser drops; counted from the text, parse untouched.
            "media_omitted_count" to countMediaOmittedMarkers(file),
            "first_message_ts" to messages.minOf { it.timestampIso },
            "last_message_ts" to messages.maxOf { it.timestampIso },
            "cutoff_date" to previewCutoff(chatId, cutoff),
            "error" to null,
        )
        // BUG-35: only present when some messages have a date that cannot be read.
        if (unreadable > 0) out["unreadable_count"] = unreadable
        // BUG-37: only present when the zip holds files that no message names.
        val unmatched = countUnmatchedFiles(file, messages)
        if (unmatched > 0) out["files_unmatched"] = unmatched
        out
    }

    /** Count of WhatsApp "media omitted" lines in the export's text; 0 if it cannot be read. */
    private fun countMediaOmittedMarkers(file: File): Int = try {
        val lines = pythonSplitlines(readChatText(file))
        val detected = detectAnyFormat(lines.filter { pythonStrip(it).isNotEmpty() }.take(FORMAT_DETECTION_LINES))
        if (detected == null) {
            0
        } else {
            val lineRe = detected.lineRegex
            val words = wordsFor(detected.formatKey, file.nameWithoutExtension) { innerChatStem(file) }
            lines.count { raw ->
                val m = lineRe.matcher(cleanText(raw))
                if (!(m.lookingAt() && m.matches())) return@count false
                val content = cleanText(m.group(3))
                val sep = content.indexOf(": ")
                if (sep < 0) return@count false
                val body = content.substring(sep + 2)
                isMediaOmittedBody(if (words.isEmpty()) body else englishFirstLine(body, words))
            }
        }
    } catch (_: Exception) {
        0
    }

    /** `format_preview` (android_api.py:228): [preview]'s map as the few lines a person reads. */
    fun formatPreview(info: Map<String, Any?>): String {
        if (!truthy(info["ok"])) {
            return info["error"]?.takeIf { truthy(it) }?.toString() ?: "This file could not be read."
        }
        val name = info["display_name"]?.takeIf { truthy(it) }?.toString() ?: "This chat"
        val lines = mutableListOf(name)

        if (truthy(info["error"])) {
            // ok=true with an error means the file parsed but held nothing.
            lines.add(info["error"].toString())
            return lines.joinToString("\n")
        }

        val messageCount = (info["message_count"] as Number).toLong()
        val participantCount = (info["participant_count"] as Number).toLong()
        val parts = mutableListOf(
            "$messageCount message${if (messageCount == 1L) "" else "s"}",
            "$participantCount participant${if (participantCount == 1L) "" else "s"}",
        )
        if (truthy(info["media_count"])) parts.add("${info["media_count"]} media")
        lines.add(parts.joinToString(", "))
        // UX-08: say so when there are no photos or files. BUG-37: not when the zip holds files that
        // no message names (the lines below say that instead).
        val unmatched = (info["files_unmatched"] as Number?)?.toLong() ?: 0L
        if (!truthy(info["media_count"])) {
            val omitted = (info["media_omitted_count"] as Number?)?.toLong() ?: 0L
            if (omitted > 0L) {
                lines.add(previewWithoutMediaLine(omitted))
            } else if (unmatched == 0L) {
                lines.add(PREVIEW_NO_MEDIA_LINE)
            }
        }
        if (unmatched > 0L) {
            lines.add(previewUnmatchedLine(unmatched))
            if (!truthy(info["media_count"])) lines.add(previewUnmatchedHint(unmatched))
        }

        val unreadable = (info["unreadable_count"] as Number?)?.toLong() ?: 0L
        if (unreadable > 0L) lines.add(previewUnreadableLine(unreadable))

        val first = info["first_message_ts"] as String?
        val last = info["last_message_ts"] as String?
        if (!first.isNullOrEmpty() && !last.isNullOrEmpty()) {
            lines.add("${first.take(10)} to ${last.take(10)}")
        }

        val day = info["cutoff_date"] as String?
        if (!day.isNullOrEmpty() && !last.isNullOrEmpty() && last.take(10) < day) {
            lines.add("All of this is older than your cutoff date, $day, so none of it would be sent.")
        } else if (!day.isNullOrEmpty() && !first.isNullOrEmpty() && first.take(10) < day) {
            lines.add("Your cutoff date, $day, holds back the part of this that is older than it.")
        }
        return lines.joinToString("\n")
    }

    /** `preview_text` (android_api.py:283): [preview] + [formatPreview] in one call. */
    fun previewText(filePath: String, cutoff: String = ""): String = formatPreview(preview(filePath, cutoff))

    // ------------------------------------------------------------------
    // sync
    // ------------------------------------------------------------------

    /**
     * `request_stop` (android_api.py:297): ask the in-flight [sync] to stop. Difference from
     * Python (BUG-01): it is honoured between two emails of the file in progress, not only between
     * files. The email being sent finishes and is recorded, nothing further is sent, and the rest
     * of the file goes out on the next run.
     */
    fun requestStop() {
        stopFlag.set(true)
        // BUG-26 / D182: also cut an upload that is in progress. Closing a TLS socket writes to the
        // network, and this is called on the UI thread (Android refuses network I/O there), so the
        // cut runs on its own short-lived daemon thread. The flag above is already set, so the
        // run ends as stopped either way.
        val transport = activeTransport ?: return
        val cutter = Thread({
            try {
                transport.abort()
            } catch (_: Throwable) {
                // a connection that is already gone is exactly what Stop wants
            }
        }, "cms-abort")
        cutter.isDaemon = true
        cutter.start()
    }

    /** BUG-26: the transport of the run in progress, so [requestStop] can cut its live connection. */
    @Volatile
    private var activeTransport: MailTransport? = null

    /** UX-02: exports the last [sync] held for a "same chat?" answer (0 before any sync). */
    @Volatile
    var lastSyncFilesHeld: Int = 0
        private set

    /** BUG-19: exports the last [sync] moved to the unreadable folder (0 before any sync). */
    @Volatile
    var lastSyncFilesUnreadable: Int = 0
        private set

    /** BUG-37: photos or files of finished exports that no message names, in the last [sync] (0 before any sync). */
    @Volatile
    var lastSyncFilesUnmatched: Int = 0
        private set

    /** BUG-35: what the last [sync] found about messages whose date or time cannot be read. */
    @Volatile
    var lastSyncUnreadableDates: UnreadableDates = UnreadableDates.NONE
        private set

    /** UX-21: whether every message of the exports the last [sync] read is accounted for. */
    @Volatile
    var lastSyncAccounted: AccountedFor = AccountedFor.NONE
        private set

    /** UX-19: exports the last [sync] left in the inbox because they hold missing older messages to ask about (0 before any sync). */
    @Volatile
    var lastSyncFilesKeptForGaps: Int = 0
        private set

    /**
     * `sync` (android_api.py:302): one full pass over the inbox. [onProgress] gets the
     * files_total / total_messages / syncing / chunk / file_done events, with the secret
     * already removed from every string in them. Returns the [SyncStats.asMap] keys plus
     * `stopped`.
     */
    fun sync(
        transport: MailTransport? = null,
        chunkSize: ChunkSize? = null,
        dryRun: Boolean = false,
        chatFilter: String? = null,
        onProgress: ((Map<String, Any?>) -> Unit)? = null,
        trigger: String = "manual",
        cutoffDate: String? = null,
        /**
         * CUT-02: an extra stop signal the caller owns (the app's persisted Stop mark, and the
         * worker being cancelled). Asked before every email, like the in-memory flag, and
         * also while this call waits for an earlier sync to finish. This closes the race where
         * a Stop arrives before this call has reset the flag.
         */
        externalStop: (() -> Boolean)? = null,
    ): Map<String, Any?> {
        // Wait for any earlier sync, but never past our own stop request.
        while (!syncLock.tryLock(100, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            if (externalStop?.invoke() == true) {
                lastSyncFilesHeld = 0
                lastSyncFilesUnreadable = 0
                lastSyncFilesUnmatched = 0
                lastSyncFilesKeptForGaps = 0
                lastSyncUnreadableDates = UnreadableDates.NONE
                lastSyncAccounted = AccountedFor.NONE
                return stoppedBeforeStart()
            }
        }
        try {
            lastSyncFilesHeld = 0
            lastSyncFilesUnreadable = 0
            lastSyncFilesUnmatched = 0
            lastSyncFilesKeptForGaps = 0
            lastSyncUnreadableDates = UnreadableDates.NONE
            lastSyncAccounted = AccountedFor.NONE
            return runLocked(transport, chunkSize, dryRun, chatFilter, onProgress, trigger, cutoffDate, externalStop)
        } finally {
            syncLock.unlock()
        }
    }

    /** What a sync that was stopped before it began returns: nothing sent, `stopped` true. */
    private fun stoppedBeforeStart(): Map<String, Any?> =
        LinkedHashMap(SyncStats().asMap()).also { it["stopped"] = true }

    private fun runLocked(
        transport: MailTransport?,
        chunkSize: ChunkSize?,
        dryRun: Boolean,
        chatFilter: String?,
        onProgress: ((Map<String, Any?>) -> Unit)?,
        trigger: String,
        cutoffDate: String?,
        externalStop: (() -> Boolean)?,
    ): Map<String, Any?> {
        val relay: (Map<String, Any?>) -> Unit = { event ->
            publishProgress(event)
            onProgress?.invoke(event)
        }

        synchronized(progressLock) { progressTracker.reset() }
        stopFlag.set(false)
        // Latched: once a stop is seen it stays seen, so the result says `stopped`.
        val stopSeen = AtomicBoolean(false)
        val shouldStop = {
            if (stopFlag.get() || externalStop?.invoke() == true) stopSeen.set(true)
            stopSeen.get()
        }
        paths.dataDir.mkdirs()
        val mgr = guarded {
            SyncManager(
                repo = repo,
                transport = transport,
                inboxDir = paths.inboxDir,
                processedDir = paths.processedDir,
                unreadableDir = paths.unreadableDir,
                chunkSize = chunkSize ?: ChunkSize.Day,
                dryRun = dryRun,
                trigger = trigger,
                cutoffDate = cutoffDate,
                onProgress = relay,
                shouldStop = shouldStop,
                redact = redact(),
                sleeper = sleeper,
                appVersion = appVersion,
                detectGaps = detectGaps,
            )
        }
        activeTransport = transport
        val stats = try {
            guarded { mgr.run(chatFilter) }
        } finally {
            activeTransport = null
        }
        val stopped = shouldStop()
        // `stopped` travels with the event so the final headline says "Stopped", not "Done".
        publishProgress(linkedMapOf("type" to "done", "stopped" to stopped))
        // UX-02: kept out of the result map (it must match Python's keys); the app reads it here.
        lastSyncFilesHeld = stats.filesHeld
        lastSyncFilesUnreadable = stats.filesUnreadable
        lastSyncFilesUnmatched = stats.filesUnmatched
        lastSyncFilesKeptForGaps = stats.filesKeptForGaps
        lastSyncUnreadableDates = stats.unreadableDates()
        lastSyncAccounted = stats.accountedFor()
        return LinkedHashMap(stats.asMap()).also { it["stopped"] = stopped }
    }

    // ------------------------------------------------------------------
    // status / sync log
    // ------------------------------------------------------------------

    /** `status` (android_api.py:357): the per-chat summary. */
    fun status(): List<Map<String, Any?>> = guarded {
        ready().getSyncSummary().map { r ->
            linkedMapOf<String, Any?>(
                "chat_id" to r.chatId,
                "display_name" to r.displayName,
                "source_filename" to r.sourceFilename,
                "gmail_thread_id" to r.gmailThreadId,
                // SQLite gives Python 1 or 0 here, so this stays an Int.
                "has_thread" to (if (r.hasThread) 1 else 0),
                "last_run_status" to r.lastRunStatus,
                "last_synced_ts" to r.lastSyncedTs,
                "messages_synced" to r.messagesSynced,
                "last_run_at" to r.lastRunAt,
                // UX-08: the total filed across all runs; messages_synced stays the last run's count.
                "total_filed" to r.totalFiled,
            )
        }
    }

    /** `sync_log` (android_api.py:363): runs of the last [days] days, newest first, plus `uneventful`. */
    fun syncLog(days: Int = 90): List<Map<String, Any?>> = guarded {
        val r = ready()
        r.getRecentRuns(days).map { run ->
            linkedMapOf<String, Any?>(
                "run_id" to run.runId,
                "chat_id" to run.chatId,
                "status" to (if (run.stopped) "stopped" else run.status),
                "trigger" to run.trigger,
                "last_synced_ts" to run.lastSyncedTs,
                "last_synced_hash" to run.lastSyncedHash,
                "messages_parsed" to run.messagesParsed,
                "messages_synced" to run.messagesSynced,
                "messages_skipped" to run.messagesSkipped,
                "messages_cutoff" to run.messagesCutoff,
                "error_message" to cleanOrNull(run.errorMessage),
                "started_at" to run.startedAt,
                "completed_at" to run.completedAt,
                "display_name" to run.displayName,
                "uneventful" to r.isUneventfulRun(run.status, run.messagesSynced),
            )
        }
    }

    /** `sync_status` (android_api.py:378): the last finished run and the failure count. */
    fun syncStatus(days: Int = 90): Map<String, Any?> = guarded {
        val s = ready().summarizeRecentRuns(days)
        linkedMapOf(
            "window_days" to s.windowDays,
            "total_runs" to s.totalRuns,
            "failed_runs" to s.failedRuns,
            "running_runs" to s.runningRuns,
            "last_run_id" to s.lastRunId,
            "last_status" to s.lastStatus,
            "last_display_name" to s.lastDisplayName,
            "last_started_at" to s.lastStartedAt,
            "last_completed_at" to s.lastCompletedAt,
            "last_messages_synced" to s.lastMessagesSynced,
            "last_messages_skipped" to s.lastMessagesSkipped,
        )
    }

    // ------------------------------------------------------------------
    // reset / delete
    // ------------------------------------------------------------------

    // The target is scrubbed before it is quoted: quoting doubles a backslash, which would
    // turn the secret into a third form that no later scrub recognises.
    private fun noChat(target: String): String = clean("No chat found matching ${pyRepr(clean(target))}")

    /** `reset_preview` (android_api.py:386): what a reset would cost. Changes nothing. */
    fun resetPreview(chatIdOrName: String): Map<String, Any?> = guarded {
        val r = ready()
        val chat = r.resolveChat(chatIdOrName)
            ?: return@guarded linkedMapOf(
                "ok" to false,
                "chat_id" to null,
                "display_name" to null,
                "archived_count" to 0,
                "mailbox_folder" to null,
                "requires_confirmation" to false,
                "error" to noChat(chatIdOrName),
            )
        val archived = r.countArchivedMessages(chat.chatId)
        linkedMapOf(
            "ok" to true,
            "chat_id" to chat.chatId,
            "display_name" to chat.displayName,
            "archived_count" to archived,
            "mailbox_folder" to mailboxFolderFor(chat.displayName),
            "requires_confirmation" to (archived > 0),
            "error" to null,
        )
    }

    /**
     * `reset` (android_api.py:419): reset one chat's sync state (PRIV-03: the export is no longer put
     * back in the inbox; the user shares a fresh one). `needs_confirmation` true means nothing was changed.
     */
    fun reset(chatIdOrName: String, confirmedMailboxCleared: Boolean = false): Map<String, Any?> = guarded {
        // UX-18: never reset under a running sync (it would write its records back). Never waits.
        if (!syncLock.tryLock()) return@guarded syncRunningResult()
        try {
            resetLocked(chatIdOrName, confirmedMailboxCleared)
        } finally {
            syncLock.unlock()
        }
    }

    /** What a reset says when a sync holds the lock: nothing was changed. */
    private fun syncRunningResult(): Map<String, Any?> = linkedMapOf(
        "ok" to false,
        "sync_running" to true,
        "needs_confirmation" to false,
        "error" to "A sync is running. Wait for it to finish, or stop it, then try again.",
    )

    private fun resetLocked(chatIdOrName: String, confirmedMailboxCleared: Boolean): Map<String, Any?> {
        val r = ready()
        val chat = r.resolveChat(chatIdOrName)
            ?: return linkedMapOf(
                "ok" to false,
                "chat_id" to null,
                "display_name" to null,
                "file_restored" to false,
                "archived_count" to 0,
                "needs_confirmation" to false,
                "error" to noChat(chatIdOrName),
            )

        try {
            r.resetChat(chat.chatId, confirmedMailboxCleared)
        } catch (e: StateRepository.MailboxNotClearedError) {
            return linkedMapOf(
                "ok" to false,
                "chat_id" to chat.chatId,
                "display_name" to chat.displayName,
                "file_restored" to false,
                "archived_count" to e.archivedCount,
                "needs_confirmation" to true,
                "error" to clean(
                    "${e.archivedCount} message(s) from this chat are already in " +
                        "${mailboxFolderFor(chat.displayName)}. Delete them there " +
                        "first, or resetting will file a second copy of every one.",
                ),
            )
        }

        // PRIV-03: no kept copy exists any more, so nothing is moved back. The next export
        // comes fresh from WhatsApp. "file_restored" stays in the result, always false, so the
        // result keeps its shape. A file already waiting in the inbox is left alone.
        return linkedMapOf(
            "ok" to true,
            "chat_id" to chat.chatId,
            "display_name" to chat.displayName,
            "file_restored" to false,
            "archived_count" to 0,
            "needs_confirmation" to false,
            "error" to null,
        )
    }

    /** UX-18: what resetting every chat would cost. Changes nothing. */
    fun resetAllPreview(): Map<String, Any?> = guarded {
        val (chats, archived) = ready().countChatsAndArchived()
        linkedMapOf(
            "ok" to true,
            "chat_count" to chats,
            "archived_count" to archived,
            "requires_confirmation" to (archived > 0),
            "error" to null,
        )
    }

    /**
     * UX-18: reset every chat in one transaction, all or none. Refuses at once, changing nothing,
     * while a sync holds the lock (never waits). With archived mail and no confirmation it also
     * changes nothing and asks. It opens no mail connection and keeps cutoffs, senders and links.
     */
    fun resetAll(confirmedMailboxCleared: Boolean = false): Map<String, Any?> = guarded {
        if (!syncLock.tryLock()) return@guarded syncRunningResult() + mapOf("chat_count" to 0, "archived_count" to 0)
        try {
            val r = ready()
            try {
                val (chats, archived) = r.resetAllChats(confirmedMailboxCleared)
                linkedMapOf(
                    "ok" to true,
                    "chat_count" to chats,
                    "archived_count" to archived,
                    "needs_confirmation" to false,
                    "error" to null,
                )
            } catch (e: StateRepository.MailboxNotClearedError) {
                linkedMapOf(
                    "ok" to false,
                    "chat_count" to 0,
                    "archived_count" to e.archivedCount,
                    "needs_confirmation" to true,
                    "error" to clean(
                        "${e.archivedCount} message(s) are already in your mailbox. Delete them there " +
                            "first, or resetting will file a second copy of every one.",
                    ),
                )
            }
        } finally {
            syncLock.unlock()
        }
    }

    /** `delete_chat` (android_api.py:491): remove a chat and its history entirely. */
    fun deleteChat(chatIdOrName: String): Map<String, Any?> = guarded {
        // BUG-34: like reset, never delete under a running sync (it would write its records back). Never waits.
        if (!syncLock.tryLock()) return@guarded syncRunningResult()
        try {
            val r = ready()
            val chat = r.resolveChat(chatIdOrName)
                ?: return@guarded linkedMapOf(
                    "ok" to false,
                    "chat_id" to null,
                    "display_name" to null,
                    "error" to noChat(chatIdOrName),
                )
            r.deleteChat(chat.chatId)
            linkedMapOf("ok" to true, "chat_id" to chat.chatId, "display_name" to chat.displayName, "error" to null)
        } finally {
            syncLock.unlock()
        }
    }

    // ------------------------------------------------------------------
    // BUG-05 / BUG-06: "is this the same chat under a new name?"
    // ------------------------------------------------------------------

    private fun proposalMap(p: LinkProposal): Map<String, Any?> = linkedMapOf(
        "new_chat_id" to p.newChatId,
        "new_display_name" to p.newDisplayName,
        "old_chat_id" to p.oldChatId,
        "old_display_name" to p.oldDisplayName,
        "matched" to p.matched,
        "kind" to p.kind.name.lowercase(),
        "file_name" to p.fileName,
    )

    /** Every open question for the exports in the inbox. Read-only; matching reads fingerprints only. */
    fun linkProposals(): List<Map<String, Any?>> = guarded {
        scanLinkProposals(ready(), paths.inboxDir).map(::proposalMap)
    }

    private fun findOpenProposal(r: StateRepository, newChatId: String, oldChatId: String, fileName: String): LinkProposal? {
        val base = File(fileName).name
        val file = File(paths.inboxDir, base)
        if (base.isEmpty() || !file.isFile) return null
        return findLinkProposals(r, file, chatInfoFor(r, file))
            .firstOrNull { it.newChatId == newChatId && it.oldChatId == oldChatId }
    }

    /**
     * The user said "yes, same chat". The export is read as the old chat from now on, so nothing
     * already archived is mailed again. `{"ok", "carried", "error"}`.
     */
    fun confirmLink(newChatId: String, oldChatId: String, fileName: String): Map<String, Any?> = guarded {
        syncLock.lock()
        try {
            val r = ready()
            val proposal = findOpenProposal(r, newChatId, oldChatId, fileName)
                ?: return@guarded linkedMapOf("ok" to false, "carried" to 0, "error" to "That question is no longer open.")
            val carried = applyLink(r, proposal, File(paths.inboxDir, File(fileName).name))
            linkedMapOf("ok" to true, "carried" to carried, "error" to null)
        } finally {
            syncLock.unlock()
        }
    }

    /** The user said "no, different chat": the pair stays separate and is never asked about again. */
    fun declineLink(newChatId: String, oldChatId: String): Map<String, Any?> = guarded {
        ready().declineChatLink(newChatId, oldChatId)
        linkedMapOf("ok" to true, "error" to null)
    }

    // ------------------------------------------------------------------
    // UX-19: messages of an export that the app never filed (not on any screen yet)
    // ------------------------------------------------------------------

    /**
     * Every open question about missing messages for the exports in the inbox, one per chat; several exports
     * of one chat are merged by fingerprint. Read-only. [cutoffDate] is the app-wide floor, as for [sync].
     */
    fun gapQuestions(cutoffDate: String? = null): List<Map<String, Any?>> = guarded {
        listGapQuestions(ready(), paths.inboxDir, comparableCutoff(cutoffDate)).map {
            linkedMapOf<String, Any?>(
                "chat_id" to it.chatId,
                "display_name" to it.displayName,
                "archive_start" to it.archiveStartTs,
                "export_start" to it.exportStartTs,
                "before" to it.before,
                "between" to it.between,
                "maybe" to it.maybe,
                "file_names" to it.fileNames,
                "without_photo" to it.withoutPhoto,
            )
        }
    }

    /**
     * Answers one chat's open gaps: "add" (with or without the may-already-be-filed group) or "skip". Refused at
     * once, changing nothing, while a sync holds the lock (never waits), like [reset]. `{"ok", "added", "skipped", "error"}`.
     */
    fun answerGaps(chatIdOrName: String, add: Boolean, includeMaybe: Boolean = false, cutoffDate: String? = null): Map<String, Any?> = guarded {
        if (!syncLock.tryLock()) return@guarded syncRunningResult() + mapOf("added" to 0, "skipped" to 0)
        try {
            val r = ready()
            val chat = r.resolveChat(chatIdOrName)
                ?: return@guarded linkedMapOf("ok" to false, "added" to 0, "skipped" to 0, "error" to noChat(chatIdOrName))
            val counts = com.chatmailsync.core.mail.answerGaps(r, paths.inboxDir, comparableCutoff(cutoffDate), chat.chatId, add, includeMaybe)
            linkedMapOf("ok" to true, "added" to counts.added, "skipped" to counts.skipped, "error" to null)
        } finally {
            syncLock.unlock()
        }
    }

    /** How many messages of this chat the user chose to leave out. `{"ok", "skipped", "error"}`. */
    fun skippedGapCount(chatIdOrName: String): Map<String, Any?> = guarded {
        val r = ready()
        val chat = r.resolveChat(chatIdOrName)
            ?: return@guarded linkedMapOf("ok" to false, "skipped" to 0, "error" to noChat(chatIdOrName))
        linkedMapOf("ok" to true, "skipped" to com.chatmailsync.core.mail.countSkippedGaps(r, chat.chatId), "error" to null)
    }

    /** Forgets this chat's "leave out" answers so they are asked about again. Refused while a sync runs. */
    fun clearSkippedGaps(chatIdOrName: String): Map<String, Any?> = guarded {
        if (!syncLock.tryLock()) return@guarded syncRunningResult() + mapOf("cleared" to 0)
        try {
            val r = ready()
            val chat = r.resolveChat(chatIdOrName)
                ?: return@guarded linkedMapOf("ok" to false, "cleared" to 0, "error" to noChat(chatIdOrName))
            linkedMapOf("ok" to true, "cleared" to com.chatmailsync.core.mail.clearSkippedGaps(r, chat.chatId), "error" to null)
        } finally {
            syncLock.unlock()
        }
    }

    // ------------------------------------------------------------------
    // Per-chat cutoff override
    // ------------------------------------------------------------------

    /**
     * `_cutoff_chat_id` (android_api.py:527): resolve to a chat_id, falling back to the argument
     * as given. An unknown chat is not an error: a cutoff can be set from the import preview,
     * before the chat has ever synced.
     */
    private fun cutoffChatId(r: StateRepository, chatIdOrName: String): String =
        r.resolveChat(chatIdOrName)?.chatId ?: chatIdOrName

    /** `get_cutoff` (android_api.py:541): `{"chat_id", "cutoff_date"}`, the date as a plain day. */
    fun getCutoff(chatIdOrName: String): Map<String, Any?> = guarded {
        val r = ready()
        val chatId = cutoffChatId(r, chatIdOrName)
        val stored = r.getChatCutoff(chatId)
        linkedMapOf("chat_id" to chatId, "cutoff_date" to (if (!stored.isNullOrEmpty()) stored.take(10) else null))
    }

    /** `set_cutoff` (android_api.py:557): set this chat's own cutoff, or clear it when empty. */
    fun setCutoff(chatIdOrName: String, cutoffDate: String? = null): Map<String, Any?> = guarded {
        val r = ready()
        val chatId = cutoffChatId(r, chatIdOrName)
        val text = pythonStrip(cutoffDate ?: "")
        if (text.isEmpty()) {
            r.clearChatCutoff(chatId)
            return@guarded linkedMapOf("ok" to true, "chat_id" to chatId, "cutoff_date" to null, "error" to null)
        }
        try {
            r.setChatCutoff(chatId, text)
        } catch (_: IllegalArgumentException) {
            return@guarded linkedMapOf(
                "ok" to false,
                "chat_id" to chatId,
                "cutoff_date" to null,
                "error" to clean("${pyRepr(clean(cutoffDate ?: ""))} is not a date. Use YYYY-MM-DD."),
            )
        }
        linkedMapOf("ok" to true, "chat_id" to chatId, "cutoff_date" to (comparableCutoff(text) ?: text).take(10), "error" to null)
    }

    /** `list_cutoffs` (android_api.py:589): every per-chat override as `[{"chat_id", "cutoff_date"}]`. */
    fun listCutoffs(): List<Map<String, Any?>> = guarded {
        ready().listChatCutoffs().entries
            .sortedWith { a, b -> CodePointOrder.compare(a.key, b.key) }
            .map { linkedMapOf<String, Any?>("chat_id" to it.key, "cutoff_date" to it.value.take(10)) }
    }

    // ------------------------------------------------------------------
    // Which name in an export is yours
    // ------------------------------------------------------------------

    /** `get_self_sender` (android_api.py:617): name, source, summary, detail, override, learned. */
    fun getSelfSender(): Map<String, Any?> = guarded {
        val r = ready()
        val override = r.getAppState(StateRepository.SELF_SENDER_OVERRIDE)
        val learned = r.getAppState(StateRepository.SELF_SENDER_LEARNED)
        val d = describe(override, learned)
        linkedMapOf(
            "name" to d.name,
            "source" to d.source,
            "summary" to d.summary,
            "detail" to d.detail,
            "override" to override,
            "learned" to learned,
        )
    }

    /** `get_pending_self_sender_banner` (android_api.py:636): the name to announce on Home, or null. */
    fun getPendingSelfSenderBanner(): String? = guarded {
        ready().getAppState(StateRepository.SELF_SENDER_LEARNED_PENDING)
    }

    /** `clear_self_sender_banner` (android_api.py:647). */
    fun clearSelfSenderBanner() {
        guarded { ready().setAppState(StateRepository.SELF_SENDER_LEARNED_PENDING, null) }
    }

    /** `list_chat_senders` (android_api.py:653): senders seen in exports, most active first. */
    fun listChatSenders(chatId: String? = null): List<Map<String, Any?>> = guarded {
        ready().listChatSenders(chatId).map {
            linkedMapOf<String, Any?>(
                "chat_id" to it.chatId,
                "sender" to it.sender,
                "first_seen" to it.firstSeen,
                "last_seen" to it.lastSeen,
                "msg_count" to it.msgCount,
            )
        }
    }

    /** `set_self_sender` (android_api.py:663): set your name by hand, or clear it when empty. */
    fun setSelfSender(name: String? = null): Map<String, Any?> = guarded {
        ready().setAppState(StateRepository.SELF_SENDER_OVERRIDE, name)
        getSelfSender()
    }

    // ------------------------------------------------------------------
    // Device migration
    // ------------------------------------------------------------------

    /**
     * `export_backup` (android_api.py:688): write a restore bundle to [destPath]. Only the
     * allow-listed keys of [settingsJson] survive into the bundle; a credential passed in is
     * dropped. Keys on success: ok, path, bundle_id, counts, settings_keys.
     */
    fun exportBackup(destPath: String, settingsJson: String = "{}", appVersion: String = ""): Map<String, Any?> = guarded {
        var settings: Map<String, Any?> = emptyMap()
        try {
            val parsed = parseBundleJson(settingsJson.ifEmpty { "{}" })
            @Suppress("UNCHECKED_CAST")
            if (parsed is Map<*, *>) settings = parsed as Map<String, Any?>
        } catch (_: BundleJsonException) {
            // Unreadable settings are treated as none, as Python does.
        }
        try {
            val result = exportBundle(paths.projectRoot, File(destPath), openDb, settings, appVersion)
            linkedMapOf(
                "ok" to true,
                "path" to result.path,
                "bundle_id" to result.bundleId,
                "counts" to result.counts.toJson(),
                "settings_keys" to result.settingsKeys,
            )
        } catch (e: BundleError) {
            linkedMapOf("ok" to false, "error" to clean(e.message.orEmpty()))
        } catch (e: IOException) {
            linkedMapOf("ok" to false, "error" to clean("That backup could not be written: ${e.message.orEmpty()}"))
        }
    }

    /** `describe_backup` (android_api.py:711): what is in the bundle, for showing before restoring. */
    fun describeBackup(sourcePath: String): Map<String, Any?> = guarded {
        val notABackup = "That file is not a Chat Mail Sync backup."
        val manifest = try {
            readManifest(File(sourcePath))
        } catch (e: BundleError) {
            return@guarded linkedMapOf("ok" to false, "error" to clean(e.message.orEmpty()))
        }
        try {
            val counts = manifest["counts"].let { if (truthy(it)) it else emptyMap<String, Any?>() }
            if (counts !is Map<*, *>) throw IllegalArgumentException("counts")
            linkedMapOf(
                "ok" to true,
                "error" to null,
                "created_at" to textOrEmpty(manifest["created_at"]),
                "app_version" to textOrEmpty(manifest["app_version"]),
                "chats" to pyInt(counts["chats"]),
                "runs" to pyInt(counts["runs"]),
                "hashes" to pyInt(counts["hashes"]),
                // A bundle written before per-chat cutoffs existed has no such key and carries none.
                "cutoffs" to pyInt(counts["cutoffs"]),
            )
        } catch (_: IllegalArgumentException) {
            // Difference from Python: a manifest whose counts are not numbers made Python raise.
            linkedMapOf("ok" to false, "error" to notABackup)
        }
    }

    /**
     * `import_backup` (android_api.py:733): merge the bundle into this install. On success the
     * map also carries `settings_json` (the portable settings, JSON-encoded) and
     * `created_at_epoch_ms`.
     */
    fun importBackup(sourcePath: String): Map<String, Any?> = guarded {
        val result = importBundle(paths.projectRoot, File(sourcePath), openDb)
        if (!result.ok) {
            return@guarded linkedMapOf("ok" to false, "error" to clean(result.error.orEmpty()))
        }
        val reply = linkedMapOf<String, Any?>(
            "ok" to true,
            "already_imported" to result.alreadyImported,
            "settings" to result.settings,
            "manifest" to result.manifest,
            "created_at" to result.createdAt,
            "chats_added" to result.chatsAdded,
            "runs_added" to result.runsAdded,
            "hashes_added" to result.hashesAdded,
            "cutoffs_added" to result.cutoffsAdded,
            "senders_added" to result.sendersAdded,
            "settings_json" to CoreApiJson.render(result.settings),
            "created_at_epoch_ms" to createdAtEpoch(result.createdAt) * 1000,
        )
        // SEC-33: only when something was left out, so the reply for a good backup stays as it was.
        if (result.leftOut > 0) reply["left_out"] = result.leftOut
        reply
    }
}

/**
 * What leaves [CoreApi] when a call fails. The text has the secret removed and no cause is
 * attached, so nothing wrapped can bring it back.
 */
class CoreApiException(message: String) : RuntimeException(message)

/** The JSON form of a [CoreApi] result: Python's key names, `json.dumps` value shapes. */
object CoreApiJson {
    fun render(value: Any?): String = StringBuilder().also { write(it, value) }.toString()

    private fun write(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (v) "true" else "false")
            is Int, is Long -> sb.append(v.toString())
            is Double -> sb.append(if (v == Math.rint(v) && Math.abs(v) < 1e15) v.toString() else v.toString())
            is Number -> sb.append(v.toString())
            is String -> sb.append(jsonQuote(v))
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, x) in v) {
                    if (!first) sb.append(", ")
                    first = false
                    sb.append(jsonQuote(k as String)).append(": ")
                    write(sb, x)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (x in v) {
                    if (!first) sb.append(", ")
                    first = false
                    write(sb, x)
                }
                sb.append(']')
            }
            else -> throw IllegalArgumentException("not a JSON value: ${v::class.simpleName}")
        }
    }
}

// ---------------------------------------------------------------------------
// Python semantics the facade leans on
// ---------------------------------------------------------------------------

/** Python truthiness for the loosely typed values a result map holds. */
private fun truthy(v: Any?): Boolean = when (v) {
    null -> false
    is Boolean -> v
    is String -> v.isNotEmpty()
    is Number -> v.toDouble() != 0.0
    is Collection<*> -> v.isNotEmpty()
    is Map<*, *> -> v.isNotEmpty()
    else -> true
}

/** `str(v)` of a manifest value used as `v or ""`. */
private fun textOrEmpty(v: Any?): String = if (!truthy(v)) "" else if (v is String) v else v.toString()

/** `int(v or 0)` for a manifest count; a value Python could not turn into an int is refused. */
private fun pyInt(v: Any?): Long = when {
    !truthy(v) -> 0L
    v is Boolean -> 1L
    v is Long -> v
    v is Int -> v.toLong()
    v is Double -> v.toLong()
    v is String -> v.trim().toLongOrNull() ?: throw IllegalArgumentException("not a number")
    else -> throw IllegalArgumentException("not a number")
}

/** Python's `repr()` of a string, which the "No chat found" and "is not a date" texts embed. */
internal fun pyRepr(s: String): String {
    val quote = if ('\'' in s && '"' !in s) '"' else '\''
    val sb = StringBuilder().append(quote)
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        i += Character.charCount(cp)
        when {
            cp == quote.code -> sb.append('\\').append(quote)
            cp == '\\'.code -> sb.append("\\\\")
            cp == 9 -> sb.append("\\t")
            cp == 10 -> sb.append("\\n")
            cp == 13 -> sb.append("\\r")
            cp < 0x20 || cp == 0x7F -> sb.append(String.format("\\x%02x", cp))
            cp < 0x7F -> sb.append(cp.toChar())
            isPyPrintable(cp) -> sb.appendCodePoint(cp)
            cp <= 0xFF -> sb.append(String.format("\\x%02x", cp))
            cp <= 0xFFFF -> sb.append(String.format("\\u%04x", cp))
            else -> sb.append(String.format("\\U%08x", cp))
        }
    }
    return sb.append(quote).toString()
}

private fun isPyPrintable(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
    Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
    Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SPACE_SEPARATOR,
    -> false
    else -> true
}
