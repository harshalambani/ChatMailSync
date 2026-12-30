package com.chatmailsync.core.mail

import java.io.File
import java.nio.file.Files

/**
 * Kotlin port of `SyncManager` and `ProgressSyncManager` from
 * `src/sync_manager.py`, merged into one class: the Python split exists only
 * because the progress subclass was added later, and the one production caller
 * (`android_api.sync`) always uses the subclass. Passing no [onProgress] and
 * the default [shouldStop] gives the plain base behaviour for events and
 * stopping; the pre-scan that sizes the progress bar runs either way.
 *
 * Nothing here is Android specific: the state store,
 * the mail transport and the two folders are handed in.
 *
 * Error text boundary: every string that leaves this class, whether stored in
 * `sync_runs.error_message`, put in [SyncStats.errors], sent to [onProgress] or
 * carried by the exception [run] can throw, has [redact] (the app password)
 * removed with [stripSecret] first. Python stored the raw exception text.
 */
class SyncManager(
    internal val repo: StateRepository,
    internal val transport: MailTransport?,
    internal val inboxDir: File,
    internal val processedDir: File,
    internal val chunkSize: ChunkSize = ChunkSize.Day,
    internal val dryRun: Boolean = false,
    internal val trigger: String = "manual",
    cutoffDate: String? = null,
    private val onProgress: ((Map<String, Any?>) -> Unit)? = null,
    internal val shouldStop: () -> Boolean = { false },
    /** The app password (or any secret) to remove from error text; never logged. */
    internal val redact: String? = null,
    internal val sleeper: Sleeper = SystemSleeper,
    /** Removes a delivered export from inbox/ (PRIV-03); injectable so tests can make it fail. */
    internal val exportDeleter: (File) -> Unit = { Files.delete(it.toPath()) },
    /** CUT-02: the running app's version, stamped into every archived email's index. */
    internal val appVersion: String = UNKNOWN_VERSION,
    /** BUG-05: hold an export that looks like a renamed chat until the user answers. Always on in the app. */
    internal val detectRenames: Boolean = true,
    /**
     * BUG-19: where an export whose chat text cannot be read is moved after its one failed run,
     * so it stops being retried. Null (the default) keeps the file in the inbox exactly as before.
     * A dry run never moves anything.
     */
    internal val unreadableDir: File? = null,
    /**
     * UX-19: look for messages of an export that the app never filed and that rule 2 would skip (see
     * [findGaps]). Off by default and off in the app until the question screen exists. With it on, an export
     * that still holds unanswered gaps is kept instead of deleted, and answered "add" gaps are sent in one
     * ascending push once nothing is left unanswered. With it off nothing about a normal sync changes.
     */
    internal val detectGaps: Boolean = false,
) {
    /** The app-wide floor; a per-chat override beats it for that chat. */
    internal val cutoffDate: String? = comparableCutoff(cutoffDate)

    private var filesTotal = 0
    private var filesDone = 0
    private var totalNewMessages = 0
    private var priorMsgsDone = 0

    /** What parsing and filtering one file decided; the pre-scan caches these. */
    private class Planned(
        /** BUG-38: the chat id the plan was made under; a plan made under another id is not used. */
        val chatId: String,
        val all: List<ParsedMessage>,
        val new: List<ParsedMessage>,
        val skipped: Int,
        val cutoff: Int,
        /** UX-19: gaps in this export that the user has not answered (always 0 with gap detection off). */
        val openGaps: Int = 0,
        /** BUG-35: messages whose date or time cannot be read. */
        val unreadable: Int = 0,
        /** BUG-35: the mark this export is judged and filed by (a wrong date among the filed rows is replaced). */
        val mark: String? = null,
        /**
         * UX-21: messages passed over by their time alone where the gap finder could not look (so nobody was asked); 0 when it
         * looked, where each of them is explained by an archived row or is an open question (counted in [openGaps]).
         */
        val unexplained: Int = 0,
        /** BUG-43: the export is refused because its dates make no sense; [all] is then empty. */
        val badDates: Boolean = false,
    )

    private val prescanCache = HashMap<String, Planned>()

    /**
     * UX-19: a plan made before crash recovery went out is stale once recovery has sent part of the export. When
     * recovery leaves the export in the inbox (it still holds unanswered gaps), the file is planned afresh.
     */
    private val keptForGaps = HashSet<String>()

    /** BUG-35: exports already counted for unreadable dates in this run. */
    private val unreadableNoted = HashSet<String>()

    /**
     * BUG-35: counts an export that was kept because [unreadable] of its messages have a date or time that
     * cannot be read, once per run. [readCount] is how many were read. Not a failure of the file.
     */
    internal fun noteUnreadableDates(file: File, unreadable: Int, readCount: Int, moved: Boolean, stats: SyncStats) {
        if (unreadable <= 0 || !unreadableNoted.add(file.path)) return
        stats.messagesUnreadable += unreadable
        stats.messagesUnreadableOf += unreadable + readCount
        stats.exportsUnreadableDates += 1
        if (!moved) stats.exportsUnreadableInQueue += 1
        if (!dryRun) {
            val where = if (moved) "moved to Cannot be read" else "kept in the inbox"
            stats.errors.add(clean("${file.name}: $unreadable of ${unreadable + readCount} messages could not be read - $where"))
        }
    }

    /** BUG-35: moves a kept export to the "Cannot be read" list; false when it stays (no folder, test run, refused). */
    internal fun moveKeptExport(file: File): Boolean {
        val dest = unreadableDir ?: return false
        if (dryRun) return false
        return try {
            moveUnreadableExport(file, inboxDir, dest)
        } catch (_: Exception) {
            false
        }
    }

    /** Counts an export kept for its gaps once per run, however many steps of the run look at it. */
    internal fun noteKeptForGaps(file: File, openGaps: Int, stats: SyncStats) {
        if (!keptForGaps.add(file.path)) return
        stats.filesKeptForGaps += 1
        stats.gapsOpen += openGaps
    }

    internal fun forgetPrescan(file: File) {
        prescanCache.remove(file.path)
    }

    /** BUG-05: per export path, whether it waits on a rename question. Decided once per run. */
    private val heldCache = HashMap<String, Boolean>()

    /**
     * BUG-40: the chats an export of this run has been filed into (also a push that failed partway: it filed
     * something), each with its mark from before the first of those exports (null when it had none). The pre-scan
     * plans were made before the first file went out, so for a second export of such a chat the plan is out of
     * date. Never filled in a dry run, which files nothing. Cleared at the start of a run.
     */
    private val markBeforeRun = HashMap<String, String?>()

    /**
     * BUG-38: the plan for [file] if it was made under [chatId]; it is taken out of the cache either way.
     * BUG-40: no plan for a chat that an earlier export of this run was filed into: the file is planned afresh.
     */
    private fun takePlan(file: File, chatId: String): Planned? {
        val plan = prescanCache.remove(file.path)
        return if (chatId in markBeforeRun) null else plan?.takeIf { it.chatId == chatId }
    }

    /**
     * BUG-40: the questions of this run whose "not held" answer was dropped, so that asking one of them is asking
     * again. Such an answer needs more than a few shared messages (see [mostlyArchived]): the chats of one queue
     * are compared with each other then, and a greeting sent to several people must not hold them.
     */
    private val askedAgain = HashSet<String>()

    /** BUG-40: drops the "not held" answers; a file that is held stays held, and the others are asked again when their turn comes. */
    private fun forgetNotHeld() {
        askedAgain.addAll(heldCache.filterValues { !it }.keys)
        heldCache.entries.removeIf { !it.value }
    }

    /** The chat an export belongs to: its own id unless the user confirmed a rename. */
    private fun effectiveId(info: ChatInfo): String = repo.resolveChatId(info.chatId)

    /**
     * BUG-05: true when [file] looks like a renamed chat that is already archived under another
     * name and the user has not answered yet. Such a file is held in the inbox untouched: sending
     * it now would mail the whole history again under a second chat.
     */
    private fun isHeld(file: File, info: ChatInfo): Boolean {
        val key = file.path + "\u0000" + info.chatId
        return detectRenames && heldCache.getOrPut(key) {
            try {
                val found = findLinkProposals(repo, file, info)
                if (key in askedAgain && found.isNotEmpty()) {
                    mostlyArchived(repo, file, info.chatId, found.map { it.oldChatId })
                } else {
                    found.isNotEmpty()
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * The name to show for [info]: the export's own name, except an export still carrying the
     * chat's OLD name after a confirmed rename, which must not rename the chat back.
     */
    private fun shownName(info: ChatInfo, chatId: String): String {
        if (info.chatId == chatId && repo.hasAliases(chatId)) {
            repo.getChat(chatId)?.let { return it.displayName }
        }
        return info.displayName
    }

    /**
     * Dedup baseline: the newest non-empty time across completed runs (BUG-07). A chat that has
     * names linked into it also honours the newest archived message, because the other party's
     * label changed with the rename and so those messages carry new fingerprints.
     */
    internal fun baselineTs(chatId: String): String? = baselineTsFor(repo, chatId)

    init {
        repo.initDb()
        processedDir.mkdirs()
        // PRIV-03: clear the copies older versions kept in processed/. A real run only (a
        // dry run deletes nothing); a failure here never fails startup or a sync.
        if (!dryRun) {
            try {
                sweepKeptCopies(processedDir, inboxDir)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * PRIV-03: delete the export of a run that just completed. Never fails the run: mail is
     * already delivered and recorded, so if the file cannot be removed it stays in inbox/ and
     * the next run re-parses it (the hash check sends nothing twice). The only trace is one
     * progress event, `export_not_deleted`, with no file name, chat name or error text.
     */
    internal fun removeDeliveredExport(file: File) {
        if (dryRun) return
        try {
            if (!deleteCompletedExport(file, inboxDir, exportDeleter)) emit(mapOf("type" to "export_not_deleted"))
        } catch (_: Exception) {
            emit(mapOf("type" to "export_not_deleted"))
        }
    }

    // ------------------------------------------------------------------
    // Public entry point
    // ------------------------------------------------------------------

    /**
     * Run one full incremental sync. [chatFilter], when given, limits the run
     * to chats whose id or display name equals it (case-insensitive).
     *
     * A failure of one file is recorded and the run goes on. Anything else
     * (a broken store, a folder that cannot be written) ends the run with a
     * [SyncAbortedException] whose text has [redact] removed and which carries
     * no cause, so no wrapped exception can bring the secret back.
     */
    fun run(chatFilter: String? = null): SyncStats {
        try {
            return runInner(chatFilter)
        } catch (e: Exception) {
            throw SyncAbortedException(clean("${e::class.simpleName}: ${e.message.orEmpty()}"))
        }
    }

    private fun runInner(chatFilter: String?): SyncStats {
        val files = listInboxFiles(inboxDir)
        filesTotal = files.size
        emit(mapOf("type" to "files_total", "n" to filesTotal))

        // BUG-40: what the pre-scan asks is asked for the first time, also when this manager runs again.
        askedAgain.clear()

        // Local-only pre-scan (parse and dedup, no network) so the progress
        // screen can show one real percentage for the whole sync's workload.
        totalNewMessages = estimateTotalNewMessages(files, chatFilter)
        priorMsgsDone = 0
        emit(mapOf("type" to "total_messages", "n" to totalNewMessages))

        val stats = SyncStats()
        keptForGaps.clear()
        markBeforeRun.clear()
        unreadableNoted.clear()

        // Step 1: recover interrupted runs before starting new ones.
        val hadPending = repo.getPendingRuns().isNotEmpty()
        stats.chatsRecovered = recoverPending(stats)
        // BUG-31: the pre-scan plans were made before recovery sent anything. Whether recovery finished or failed partway, they are
        // stale now (a resend of what it delivered), so each file is planned again. With nothing to recover they are kept as they are.
        // BUG-40: so are the "not held" answers the pre-scan gave, because recovery filed messages of a chat that an export in the queue may share.
        if (hadPending) {
            prescanCache.clear()
            forgetNotHeld()
        }

        // Step 2: sync every file currently in the inbox.
        val inbox = listInboxFiles(inboxDir)
        stats.filesFound = inbox.size
        if (inbox.isEmpty()) return stats

        for (file in inbox) {
            val info = chatInfoFor(repo, file)
            val chatId = effectiveId(info)
            if (!matchesFilter(chatFilter, info, chatId)) continue
            stats.exportsHandled += 1
            if (isHeld(file, info)) {
                // BUG-05: waits for the user's answer; left in the inbox, nothing sent.
                stats.filesHeld += 1
                // BUG-40: the pre-scan counted this file (it was not held then); its share is done for the progress bar.
                priorMsgsDone += prescanCache.remove(file.path)?.takeIf { it.chatId == chatId }?.new?.size ?: 0
                emit(mapOf("type" to "link_pending"))
                continue
            }
            syncFile(file, chatId, shownName(info, chatId), stats)
        }
        return stats
    }

    private fun matchesFilter(chatFilter: String?, info: ChatInfo, chatId: String): Boolean =
        matchesChatFilter(chatFilter, info.chatId, info.displayName) ||
            (chatId != info.chatId && matchesChatFilter(chatFilter, chatId, info.displayName))

    /** Finish the runs a crash left pending; see SyncRecovery.kt. */
    internal fun recoverPending(stats: SyncStats): Int = recoverPendingRuns(stats)

    // ------------------------------------------------------------------
    // Pre-scan
    // ------------------------------------------------------------------

    private fun estimateTotalNewMessages(files: List<File>, chatFilter: String?): Int {
        var total = 0
        for (file in files) {
            val info = chatInfoFor(repo, file)
            val chatId = effectiveId(info)
            if (!matchesFilter(chatFilter, info, chatId)) continue
            try {
                if (isHeld(file, info)) continue
                val lastTs = baselineTs(chatId)
                val planned = parseAndFilter(file, chatId, lastTs)
                prescanCache[file.path] = planned
                total += planned.new.size
            } catch (_: Exception) {
                continue
            }
        }
        return total
    }

    /**
     * BUG-24: for a chat with linked names, the export messages whose OLD fingerprint (before the
     * rename relabelled a party) is already in the ledger. Only those may be skipped at the mark.
     */
    internal fun filedUnderOldFingerprint(chatId: String, all: List<ParsedMessage>): ((ParsedMessage) -> Boolean)? {
        if (!repo.hasAliases(chatId)) return null
        val filed = java.util.IdentityHashMap<ParsedMessage, Boolean>()
        val matched = matchedOldHashes(repo, chatId, all, repo.hashesForChat(chatId))
        // BUG-44: asked for all matched first copies at once.
        val legacy = repo.legacyRowsAmong(matched.filterValues { it.message.occurrence == 1 }.keys)
        for ((oldHash, match) in matched) {
            val m = match.message
            filed[m] = true
            // BUG-24: an old pair filed before copies were numbered is ONE row under the first copy's
            // old fingerprint; the later copies of that text are filed with it.
            if (m.occurrence == 1 && oldHash in legacy) {
                for (c in all) {
                    if (c.occurrence >= 2 && c.timestampIso == m.timestampIso && c.sender == m.sender && c.body == m.body) filed[c] = true
                }
            }
        }
        return { m -> filed.containsKey(m) }
    }

    /**
     * The one decision of which messages of [all] are new, used by a normal sync and by crash recovery alike.
     * BUG-23: a message exactly at the mark goes to the hash check, except in a chat with linked names,
     * where the mark may be an archived message under its old fingerprint. UX-19: [approvedGaps] are the
     * fingerprints the user answered "add" for, which rule 2 then lets through.
     */
    internal fun filterFor(
        chatId: String,
        all: List<ParsedMessage>,
        lastSyncedTs: String?,
        approvedGaps: Set<String> = emptySet(),
        misread: MisreadResult = misreadFor(chatId, all),
        answers: Map<String, String> = effectiveGapAnswers(repo, chatId, all, misread),
        oldWording: OldWordingResult = oldWordingOf(repo, chatId, all, emptyList(), misread),
        placeholders: PlaceholderResult = placeholdersFor(chatId, all, misread, oldWording = oldWording),
        clock: ClockShiftResult = clockFor(chatId, all, lastSyncedTs, misread, placeholders, oldWording),
    ): FilterResult = filterMessages(
        repo,
        all,
        chatId,
        // BUG-35: a mark that is the time of a misread row is a wrong date; the export's newest right time stands in.
        // BUG-49: after a time zone change the mark is read on this export's clock.
        clock.mark,
        cutoffDate,
        exactMarkIsSkipped = repo.hasAliases(chatId),
        atMarkIsFiled = filedUnderOldFingerprint(chatId, all),
        approvedGaps = approvedGaps,
        filedAsMisread = either(
            either(
                filedUnderAnotherReading(all, misread, placeholders),
                // BUG-46: filed under the old wording, or a photo that waits for its answer.
                oldWording.asPredicate(all, approvedGaps),
            ),
            // BUG-49: filed under another clock, or in doubt and waiting for its answer. Without gap detection (only
            // tests; the app passes true) nobody can be asked, so a doubtful message is sent.
            clock.asPredicate(all, approvedGaps, holdDoubts = detectGaps),
        ),
        skipAnswers = answers.filterValues { it == StateRepository.GAP_SKIP }.keys,
    )

    /** BUG-35 and BUG-36: a message already filed under the exchanged date, or as the other reading of its photo, counts as filed. */
    private fun filedUnderAnotherReading(all: List<ParsedMessage>, misread: MisreadResult, placeholders: PlaceholderResult): ((ParsedMessage) -> Boolean)? {
        val a = if (misread.count > 0) misread.asPredicate(all) else null
        val b = if (placeholders.count > 0) placeholders.asPredicate(all) else null
        return either(a, b)
    }

    private fun either(a: ((ParsedMessage) -> Boolean)?, b: ((ParsedMessage) -> Boolean)?): ((ParsedMessage) -> Boolean)? {
        if (a == null || b == null) return a ?: b
        return { m -> a(m) || b(m) }
    }

    /** The mark [rawMark] as this export is judged by it, worked out on the archive as it is now. */
    private fun presentMark(chatId: String, all: List<ParsedMessage>, rawMark: String?): String? {
        val misread = misreadFor(chatId, all)
        val oldWording = oldWordingOf(repo, chatId, all, emptyList(), misread)
        return clockFor(chatId, all, rawMark, misread, placeholdersFor(chatId, all, misread, oldWording = oldWording), oldWording).mark
    }

    /** BUG-49: which messages of [all] are filed under another clock, and the mark on this export's clock. */
    private fun clockFor(
        chatId: String,
        all: List<ParsedMessage>,
        rawMark: String?,
        misread: MisreadResult,
        placeholders: PlaceholderResult,
        oldWording: OldWordingResult,
        rows: List<StateRepository.ArchivedRow>? = null,
    ): ClockShiftResult = clockShiftFor(
        repo, chatId, all, rawMark, cutoffDate,
        rows ?: if (chatId == LEGACY_CHAT_ID) emptyList() else repo.archivedRows(chatId),
        misread, placeholders, oldWording,
    )

    /** BUG-36: which photos of [all] are filed under another reading. Nothing is read when no message could be one. */
    internal fun placeholdersFor(
        chatId: String,
        all: List<ParsedMessage>,
        misread: MisreadResult,
        rows: List<StateRepository.ArchivedRow>? = null,
        oldWording: OldWordingResult = oldWordingOf(repo, chatId, all, emptyList(), misread, rows),
    ): PlaceholderResult = if (chatId == LEGACY_CHAT_ID || !anyPlaceholderCandidate(all)) {
        PlaceholderResult.EMPTY
    } else {
        findPlaceholderMessages(chatId, all, rows ?: repo.archivedRows(chatId), misread, oldWording)
    }

    /** BUG-35: which messages of [all] are already filed under the exchanged day and month. Worked out anew every time. */
    internal fun misreadFor(chatId: String, all: List<ParsedMessage>, rows: List<StateRepository.ArchivedRow>? = null): MisreadResult = if (chatId == LEGACY_CHAT_ID) MisreadResult.EMPTY else findMisreadMessages(chatId, all, rows ?: repo.archivedRows(chatId))

    /** Test seam (BUG-31): how many times an export has been parsed and planned. */
    internal var plansMade = 0
        private set

    private fun parseAndFilter(file: File, chatId: String, lastSyncedTs: String?): Planned {
        plansMade++
        val read = readChat(file, chatId)
        val all = read.messages
        // UX-19: with detection on, the gaps decide which older messages may go out (only once every one is answered).
        val rows = if (chatId == LEGACY_CHAT_ID) emptyList() else repo.archivedRows(chatId)
        val misread = misreadFor(chatId, all, rows)
        val oldWording = oldWordingOf(repo, chatId, all, read.oldNotes, misread, rows)
        val placeholders = placeholdersFor(chatId, all, misread, rows, oldWording)
        val clock = clockFor(chatId, all, lastSyncedTs, misread, placeholders, oldWording, rows)
        // BUG-46: a held photo is asked about also when the chat has no mark yet. BUG-49: so is a doubt.
        val report = if (detectGaps && (!lastSyncedTs.isNullOrEmpty() || oldWording.hasHeld || clock.hasDoubt)) {
            gapReportFor(repo, chatId, all, cutoffDate, rows, misread, placeholders, read.noteTimes, read.oldNotes, oldWording, clock)
        } else {
            GapReport.EMPTY
        }
        val approved = if (report.open.isEmpty()) report.approved.map { it.hash }.toSet() else emptySet()
        val f = filterFor(chatId, all, lastSyncedTs, approved, misread, oldWording = oldWording, placeholders = placeholders, clock = clock)
        // UX-21: GapReport.EMPTY (the same object) is what the finder returns when it did not look, or was not asked.
        val unexplained = if (report === GapReport.EMPTY) f.passedByTime else 0
        val mark = clock.mark
        return Planned(chatId, all, f.newMessages, f.skipped, f.cutoff, report.open.size, read.unreadable, mark, unexplained, read.badDates)
    }

    /** UX-21: counts the export as accounted for when every one of its messages is explained and none is unreadable. */
    private fun noteAccounted(planned: Planned, stats: SyncStats) {
        if (planned.all.isEmpty() || planned.openGaps > 0 || planned.unreadable > 0 || planned.unexplained > 0) return
        stats.exportsAccounted += 1
        stats.messagesAccounted += planned.all.size
    }

    /**
     * PRIV-03 and UX-19: deletes a delivered export, unless it still holds gaps nobody has answered. Then
     * it stays in the inbox and is counted apart from [SyncStats.filesHeld].
     */
    private fun finishExport(file: File, openGaps: Int, stats: SyncStats, unreadable: Int = 0, readCount: Int = 0) {
        if (detectGaps && openGaps > 0) {
            noteKeptForGaps(file, openGaps, stats)
            emit(mapOf("type" to "gaps_pending"))
            // BUG-35: it stays in the queue until answered, and moves out afterwards.
            noteUnreadableDates(file, unreadable, readCount, false, stats)
            return
        }
        if (unreadable > 0) {
            // BUG-35: some messages could not be read, so the export is not deleted: it moves to "Cannot be read".
            noteUnreadableDates(file, unreadable, readCount, moveKeptExport(file), stats)
            return
        }
        removeDeliveredExport(file)
    }

    // ------------------------------------------------------------------
    // File-level sync
    // ------------------------------------------------------------------

    private fun syncFile(file: File, chatId: String, displayName: String, stats: SyncStats) {
        // A stop request is honoured here (the file is never started) and again
        // before every email of the push (BUG-01), so Cancel does not wait for a
        // whole export.
        if (shouldStop()) return
        emit(mapOf("type" to "syncing", "name" to displayName))
        // Read before the work runs: parseOrCached() removes the entry.
        val planned = prescanCache[file.path]?.takeIf { it.chatId == chatId }?.new?.size ?: 0
        val markBefore = baselineTs(chatId)
        syncFileCore(file, chatId, displayName, stats)
        if (!dryRun) {
            // BUG-40: later plans and "not held" answers of this run are out of date now; a file that is held stays held.
            if (chatId !in markBeforeRun) markBeforeRun[chatId] = markBefore
            forgetNotHeld()
        }
        filesDone += 1
        // Messages accounted for, not messages delivered: a file that failed
        // its push still used up its share of the pre-scan total, so keying the
        // bar off messagesSynced alone would leave it short for the rest of the
        // run. max() so a file that delivered more than planned still advances.
        priorMsgsDone = maxOf(stats.messagesSynced, priorMsgsDone + planned)
        emit(mapOf("type" to "file_done", "done" to filesDone, "total" to filesTotal))
    }

    /** The chat record for this file: created or refreshed, and renamed when the export's name changed. */
    private fun recordChat(file: File, chatId: String, displayName: String) {
        repo.upsertChat(chatId, displayName, file.name)
        // BUG-05: upsert never touches the name, so a rename (or a capitals-only change)
        // would leave the app showing the old one. Update it here.
        val existing = repo.getChat(chatId)
        if (existing != null && existing.displayName != displayName) {
            repo.setChatDisplayName(chatId, displayName, file.name)
        }
    }

    /**
     * BUG-19: after the failed run is recorded, moves an unreadable export out of the queue.
     * Only the read failures and the zero-message exports call this. Never in a dry run, and
     * never throws. Returns true only when the file really was moved; false in every other case
     * (no unreadable folder, dry run, move refused or failed), where the file stays in the inbox.
     */
    private fun moveOutOfQueue(file: File, stats: SyncStats): Boolean {
        val dest = unreadableDir ?: return false
        if (dryRun) return false
        val moved = moveUnreadableExport(file, inboxDir, dest)
        if (moved) stats.filesUnreadable += 1
        return moved
    }

    private fun syncFileCore(file: File, chatId: String, displayName: String, stats: SyncStats) {
        // BUG-19: with an unreadable folder in use, the chat record waits until the text has been
        // read, so a file that never reads leaves no empty chat behind. The run row below still
        // points at the chat id; the Sync log falls back to that id for the name.
        val deferChat = unreadableDir != null
        if (!dryRun && !deferChat) recordChat(file, chatId, displayName)

        val rawMark = baselineTs(chatId)
        // BUG-40: without gap detection nobody can be asked, so a second export of a chat is planned with the
        // mark from before this run (the hash check removes what was filed); linked names keep the fresh mark.
        val planTs = if (!detectGaps && chatId in markBeforeRun && !repo.hasAliases(chatId)) markBeforeRun[chatId] else rawMark

        // UX-19 (detection on only): an export with nothing new that still has unanswered gaps is left exactly
        // as it is: no run row, nothing sent, nothing deleted. It is parsed here, before a run row exists.
        var peeked: Planned? = null
        if (detectGaps) {
            peeked = takePlan(file, chatId) ?: try {
                parseAndFilter(file, chatId, rawMark)
            } catch (_: Exception) {
                null
            }
            if (peeked != null && peeked.all.isNotEmpty() && peeked.new.isEmpty() && peeked.openGaps > 0) {
                finishExport(file, peeked.openGaps, stats, peeked.unreadable, peeked.all.size)
                return
            }
        }

        var runId: Long? = null
        if (!dryRun) {
            repo.markOccurrenceSince() // BUG-24: before the first run that numbers copies
            runId = repo.startSyncRun(chatId, trigger)
        }

        val planned = try {
            peeked ?: takePlan(file, chatId) ?: parseAndFilter(file, chatId, planTs)
        } catch (exc: Exception) {
            val raw = exc.message.orEmpty()
            stats.filesFailed += 1
            stats.errors.add(clean("${file.name}: parse error — ${scrubPaths(clean(raw))}"))
            if (runId != null) repo.failSyncRun(runId, clean(raw))
            // BUG-19: decided by the error type, never by its text. Anything else (an I/O error,
            // for instance) leaves the file where it is.
            if (exc is ChatTextReadException) moveOutOfQueue(file, stats)
            return
        }
        // BUG-35: the mark this export is judged by; the same one goes into the run this sync writes.
        // BUG-40: a plan made with the mark from before the run still files by the chat's present mark.
        val lastTs = if (planTs == rawMark) planned.mark else presentMark(chatId, planned.all, rawMark)
        val all = planned.all
        val new = planned.new
        val nSkipped = planned.skipped
        val nCutoff = planned.cutoff

        stats.messagesParsed += all.size
        stats.messagesSkipped += nSkipped
        stats.messagesCutoff += nCutoff

        // BUG-12: an export that reads as zero messages is NOT a finished sync. It is counted as
        // a failed file and reported, never deleted without a word. BUG-32: the error line follows
        // what really happened to the file: moved to the Cannot be read list when that folder is
        // in use and the move worked, otherwise kept in inbox/.
        if (all.isEmpty()) {
            stats.filesFailed += 1
            // BUG-43: a refused export reads as no messages too, with its own reason.
            val reason = if (planned.badDates) "the dates in this export do not make sense" else "no messages found in this export"
            if (runId != null) repo.failSyncRun(runId, reason)
            val moved = moveOutOfQueue(file, stats)
            val where = if (moved) "moved to Cannot be read" else "kept in the inbox"
            if (planned.badDates) {
                stats.errors.add(clean("${file.name}: the dates in this export do not make sense - $where"))
            } else {
                stats.errors.add(clean("${file.name}: no messages found - $where"))
            }
            return
        }
        if (!dryRun && deferChat) recordChat(file, chatId, displayName)

        // D29: a renamed chat's server folder follows its new name even when nothing is sent now.
        if (!dryRun) renameFolderIfNeeded(chatId, displayName)

        // Nothing new to push (everything already sent, or before the cutoff).
        if (new.isEmpty()) {
            stats.filesSkipped += 1
            if (runId != null) {
                repo.completeSyncRun(runId, lastTs, null, all.size, 0, nSkipped, nCutoff)
                recordChatSendersFor(repo, chatId, all, emptyList())
            }
            stats.filesUnmatched += countUnmatchedFiles(file, all) // BUG-37: counted before the export goes
            finishExport(file, planned.openGaps, stats, planned.unreadable, all.size)
            noteAccounted(planned, stats)
            return
        }

        // Dry run: report and stop here, nothing is written or sent.
        if (dryRun) {
            stats.filesSynced += 1
            stats.messagesSynced += new.size
            stats.filesUnmatched += countUnmatchedFiles(file, all) // BUG-37
            noteUnreadableDates(file, planned.unreadable, all.size, false, stats)
            return
        }
        val rid = runId ?: error("no run row in a real run")

        // Cached mail ids. The columns are still named gmail_*; on the IMAP
        // backend they hold that transport's folder and thread identifiers.
        val chatRow = repo.getChat(chatId)
        var labelId = chatRow?.gmailLabelId
        var threadId = chatRow?.gmailThreadId
        val anchorMid = chatRow?.anchorMessageId

        // Hashes are recorded per chunk as each one is confirmed delivered, not
        // in one insert after the push: if the process dies partway, the store
        // then matches exactly what reached the mailbox, and a recovery run does
        // not re-push the whole chat.
        //
        // BUG-11: the same transaction also saves the chat's mail ids (thread, label,
        // first anchor) and this email's sender counts, so a push that fails or is
        // stopped at email k resumes in the SAME thread under the SAME anchor, and the
        // first k emails' senders are already counted.
        var deliveredMsgs = 0
        var accepted: PushResult? = null
        var acceptedLabel: String? = null
        val onAccepted: OnAccepted = { r, label -> accepted = r; acceptedLabel = label }
        val onChunk: OnChunk = { i, total, done, tmsgs, chunkMsgs ->
            deliveredMsgs = done
            repo.recordChunkDelivered(
                chatId, buildHashEntries(chunkMsgs, rid), senderCounts(chunkMsgs),
                accepted?.threadId, acceptedLabel, accepted?.messageId,
            )
            onChunkProgress(displayName, i, total, done, tmsgs)
        }

        val results: List<PushResult>
        var pushedStopped = false
        try {
            val mail = transport ?: throw IllegalStateException("no mail transport configured")
            val pushed = pushChat(
                transport = mail,
                displayName = displayName,
                messages = new,
                chunkSize = chunkSize,
                labelId = labelId,
                anchorMessageId = anchorMid,
                threadId = threadId,
                dryRun = false,
                sourcePath = file,
                onChunk = onChunk,
                onAccepted = onAccepted,
                selfSender = resolveSelfSenderFor(repo, displayName, all),
                sleeper = sleeper,
                shouldStop = shouldStop,
                appVersion = appVersion,
                onFolderRenamed = { ok -> emit(mapOf("type" to "folder_renamed", "ok" to ok)) },
                allowFolderRename = chatId != LEGACY_CHAT_ID,
                pendingUploads = repo,
                pendingChatId = chatId,
                onUpload = { u -> onUploadProgress(displayName, u) },
            )
            results = pushed.results
            labelId = pushed.labelId
            threadId = pushed.threadId
            pushedStopped = pushed.stopped
        } catch (exc: Exception) {
            val raw = exc.message.orEmpty()
            stats.filesFailed += 1
            stats.errors.add(clean("$displayName: Mail push failed — ${scrubPaths(clean(raw))}"))
            repo.failSyncRun(rid, clean(raw))
            return
        }

        collectOmissions(stats, displayName, results)

        // Persist mail ids (thread id, and the anchor Message-ID from the first chunk).
        // BUG-11: each email already saved these; this end-of-push write is kept as an
        // idempotent safety net (same values on a clean run).
        val newAnchor = if (anchorMid == null && results.isNotEmpty()) results[0].messageId else anchorMid
        if (!pushedStopped || results.isNotEmpty()) {
            repo.updateChatGmailIds(chatId, threadId, labelId, newAnchor)
        }

        if (pushedStopped) {
            // Cancelled between two emails (BUG-01). Left exactly as an interrupted
            // run is: the emails already sent have their hashes recorded, the run
            // is closed as not complete, and the file stays in the inbox, so the
            // next run sends only what is still missing. Not a failure of the
            // file, so no error is added.
            stats.messagesSynced += deliveredMsgs
            // BUG-15: kept as a stopped run with its real count, not a failed one.
            repo.stopSyncRun(rid, deliveredMsgs, new.size)
            return
        }

        val last = new.last()
        val lastHash = StateRepository.computeMessageHash(last.chatId, last.timestampIso, last.sender, last.body, last.occurrence)
        // UX-19: a push made of approved older messages must not move the overlap mark back. (Every other
        // push holds only messages at or after the mark, so there the larger of the two is the message's own time.)
        val markTs = if (lastTs != null && lastTs > last.timestampIso) lastTs else last.timestampIso
        repo.completeSyncRun(rid, markTs, lastHash, all.size, new.size, nSkipped, nCutoff)
        // BUG-11: pushed counts were added per email; only the zero-count rows for
        // senders with nothing new are ensured here (INSERT OR IGNORE).
        recordChatSendersFor(repo, chatId, all, emptyList())

        // Delete the export only after everything succeeded (PRIV-03); UX-19: unless it still holds unanswered gaps.
        stats.filesUnmatched += countUnmatchedFiles(file, all) // BUG-37: counted before the export goes
        finishExport(file, planned.openGaps, stats, planned.unreadable, all.size)
        noteAccounted(planned, stats)

        stats.filesSynced += 1
        stats.messagesSynced += new.size
    }

    /**
     * D29: when the shown name no longer matches the stored folder, rename the folder now. A
     * refusal keeps the old folder (nothing is created, nothing lost). Never fails the sync:
     * the push repeats the attempt, and a network problem surfaces there.
     */
    private fun renameFolderIfNeeded(chatId: String, displayName: String) {
        val mail = transport ?: return
        if (chatId == LEGACY_CHAT_ID) return
        val stored = repo.getChat(chatId)?.gmailLabelId ?: return
        if (!stored.startsWith("$LABEL_PARENT/") || stored == fullLabelName(displayName)) return
        try {
            val label = folderForPush(mail, stored, displayName, { ok -> emit(mapOf("type" to "folder_renamed", "ok" to ok)) })
            if (label != stored) repo.updateChatGmailIds(chatId, null, label, null)
        } catch (_: Exception) {
        }
    }

    private val uploadThrottle = UploadThrottle()

    /** UX-11: one throttled "upload" event per tick while an email goes out; the end signal always passes. */
    private fun onUploadProgress(displayName: String, u: UploadProgress) {
        if (u.total > 0L) {
            if (!uploadThrottle.allow()) return
        } else {
            uploadThrottle.reset()
        }
        emit(
            mapOf(
                "type" to "upload",
                "name" to displayName,
                "email" to u.emailNumber,
                "total_emails" to u.totalEmails,
                "email_msgs" to u.emailMsgs,
                "sent" to u.sent,
                "total" to u.total,
                "global_before" to priorMsgsDone + u.msgsBefore,
                "global_total" to totalNewMessages,
            ),
        )
    }

    private fun onChunkProgress(displayName: String, chunk: Int, totalChunks: Int, msgsDone: Int, totalMsgs: Int) {
        emit(
            mapOf(
                "type" to "chunk",
                "name" to displayName,
                "chunk" to chunk,
                "total_chunks" to totalChunks,
                "msgs_done" to msgsDone,
                "total_msgs" to totalMsgs,
                "global_done" to priorMsgsDone + msgsDone,
                "global_total" to totalNewMessages,
            ),
        )
    }

    // ------------------------------------------------------------------
    // Boundary helpers
    // ------------------------------------------------------------------

    /** [text] with [redact] removed. Everything stored or surfaced goes through this. */
    internal fun clean(text: String): String = stripSecret(text, redact)

    private fun emit(event: Map<String, Any?>) {
        val sink = onProgress ?: return
        sink(event.mapValues { (_, v) -> if (v is String) clean(v) else v })
    }
}

/**
 * Thrown by [SyncManager.run] when a failure is not one file's own: the text
 * has the app password removed and no cause is attached.
 */
class SyncAbortedException(message: String) : RuntimeException(message)
