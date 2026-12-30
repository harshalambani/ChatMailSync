package com.chatmailsync.core.mail

import java.io.File

/**
 * Port of `_recover_pending` / `_recover_run` from `src/sync_manager.py`:
 * finish the runs a crash left in the `pending` state before any new file is
 * started.
 *
 * UX-19: what is still to send is decided exactly as a fresh sync of the same file would decide it
 * ([SyncManager.filterFor]): the same hash check, the same overlap mark (the chat's baseline, with the
 * at-the-mark and linked-name handling of BUG-23 and BUG-24) and the same cutoff, plus the messages the user
 * already answered "add" for. Before this, recovery applied only the hash check and the cutoff, so a resumed
 * export also sent older messages nobody had asked for, and sent filed ones again when their fingerprint had
 * drifted. A crashed FIRST sync still resumes and sends everything left (there is no mark yet), and a crashed
 * later sync still sends every remaining new message exactly once.
 *
 * Python behaviour kept on purpose, not as a fix (named in a test):
 *  - recovery does not add to `filesSynced` or `messagesParsed`, only to
 *    `messagesSynced` / `messagesCutoff` / `filesFailed` / the omission lists.
 */
internal fun SyncManager.recoverPendingRuns(stats: SyncStats): Int {
    val pending = repo.getPendingRuns()
    if (pending.isEmpty()) return 0
    var recovered = 0
    for (run in pending) {
        if (recoverRun(run, stats)) recovered += 1
    }
    return recovered
}

private fun SyncManager.recoverRun(run: SyncRun, stats: SyncStats): Boolean {
    val runId = run.runId
    val chatId = run.chatId

    val chat = repo.getChat(chatId)
    if (chat == null) {
        repo.failSyncRun(runId, "chat record missing")
        return false
    }
    // SEC-33: the stored name is only ever one plain file name, and a regular file directly in the inbox.
    val sourceName = StoredValue.fileName(chat.sourceFilename)
    val sourceFile = sourceName?.let { File(inboxDir, it) }
    if (sourceName == null || sourceFile == null || !sourceFile.isFile) {
        repo.failSyncRun(runId, clean(if (sourceName == null) "source file not found" else "source file not found: $sourceName"))
        return false
    }

    val allMessages: List<ParsedMessage>
    var unreadable = 0
    var badDates = false
    var noteTimes: List<String> = emptyList()
    var oldNotes: List<DroppedNote> = emptyList()
    try {
        val read = readChat(sourceFile, chatId)
        allMessages = read.messages
        unreadable = read.unreadable
        badDates = read.badDates
        noteTimes = read.noteTimes
        oldNotes = read.oldNotes
    } catch (exc: Exception) {
        repo.failSyncRun(runId, clean("parse error: ${exc.message.orEmpty()}"))
        stats.filesFailed += 1
        return false
    }

    // BUG-43: an export refused because its dates make no sense is not finished here. The run is closed as failed and
    // the file stays; the normal sync of the same pass follows, judges it and counts it. A test run writes nothing.
    // Only the refused export is covered: one in which no message is found for any other reason goes on as before.
    if (badDates) {
        if (!dryRun) repo.failSyncRun(runId, "closed: the dates in this export do not make sense, so it is not finished")
        return false
    }

    // BUG-35: an older version filed this chat with day and month exchanged. Continuing this run would send
    // messages the new reading cannot match to what was filed, so it is closed here and the file is left
    // as it is; the normal sync of the same pass follows and judges the whole export anew. A test run writes nothing.
    val misread = misreadFor(chatId, allMessages)
    if (misread.count > 0) {
        if (!dryRun) repo.failSyncRun(runId, "closed: the rest of this export is sent by the next run")
        return false
    }

    // BUG-46: the same for a run whose chat has rows under an old wording: the normal sync judges, and asks.
    if (oldWordingOf(repo, chatId, allMessages, oldNotes, misread).hasRows) {
        if (!dryRun) repo.failSyncRun(runId, "closed: the rest of this export is sent by the next run")
        return false
    }

    // Remaining = what a fresh sync of this file would send now. A message delivered earlier in this run is
    // already in the ledger (hashes are written per chunk), so the hash check skips it; the overlap mark
    // skips older ones; a cutoff set after the run was interrupted still holds.
    val baseline = baselineTs(chatId)
    val approved = repo.gapAnswers(chatId).filterValues { it == StateRepository.GAP_ADD }.keys
    val decided = filterFor(chatId, allMessages, baseline, approved, misread)
    val remaining: List<ParsedMessage> = decided.newMessages
    val nCutoff = decided.cutoff

    val priorSynced = run.messagesSynced
    stats.messagesCutoff += nCutoff

    // Nothing left: close the run and delete the file (PRIV-03).
    if (remaining.isEmpty()) {
        repo.completeSyncRun(
            runId,
            // This run may have pushed nothing of its own, so carry the chat's
            // previous time forward instead of closing the run with a blank one.
            run.lastSyncedTs?.takeIf { it.isNotEmpty() } ?: repo.getLastSyncedTs(chatId),
            run.lastSyncedHash,
            allMessages.size,
            priorSynced,
            allMessages.size - priorSynced - nCutoff,
            nCutoff,
        )
        recordChatSendersFor(repo, chatId, allMessages, emptyList())
        stats.filesUnmatched += countUnmatchedFiles(sourceFile, allMessages) // BUG-37: counted before the export goes
        finishRecoveredExport(sourceFile, chatId, allMessages, noteTimes, oldNotes, stats, unreadable)
        return true
    }

    if (dryRun) return true

    // Hashes are recorded per chunk, so a second interruption loses nothing.
    // BUG-11: the same transaction also saves the chat's mail ids and this email's
    // sender counts, so a second interruption resumes in the same thread.
    var accepted: PushResult? = null
    var acceptedLabel: String? = null
    val onAccepted: OnAccepted = { r, label -> accepted = r; acceptedLabel = label }
    val onChunk: OnChunk = { _, _, _, _, chunkMsgs ->
        repo.recordChunkDelivered(
            chatId, buildHashEntries(chunkMsgs, runId), senderCounts(chunkMsgs),
            accepted?.threadId, acceptedLabel, accepted?.messageId,
        )
    }

    val results: List<PushResult>
    val labelId: String?
    val threadId: String?
    var stoppedByUser = false
    try {
        val mail = transport ?: throw IllegalStateException("no mail transport configured")
        val pushed = pushChat(
            transport = mail,
            displayName = chat.displayName,
            messages = remaining,
            chunkSize = chunkSize,
            labelId = chat.gmailLabelId,
            anchorMessageId = chat.anchorMessageId,
            threadId = chat.gmailThreadId,
            dryRun = false,
            sourcePath = sourceFile,
            onChunk = onChunk,
            onAccepted = onAccepted,
            selfSender = resolveSelfSenderFor(repo, chat.displayName, allMessages),
            sleeper = sleeper,
            shouldStop = shouldStop,
        )
        results = pushed.results
        labelId = pushed.labelId
        threadId = pushed.threadId
        stoppedByUser = pushed.stopped
    } catch (exc: Exception) {
        repo.failSyncRun(runId, clean("recovery push failed: ${exc.message.orEmpty()}"))
        stats.filesFailed += 1
        return false
    }

    collectOmissions(stats, chat.displayName, results)

    val newAnchor =
        if (chat.anchorMessageId.isNullOrEmpty() && results.isNotEmpty()) results[0].messageId else chat.anchorMessageId
    if (!stoppedByUser || results.isNotEmpty()) {
        repo.updateChatGmailIds(chatId, threadId, labelId, newAnchor)
    }
    if (stoppedByUser) {
        // Cancelled between two emails (BUG-01): the run stays pending, its hashes
        // are recorded, and the next run recovers the rest. BUG-16: flag it stopped with
        // its real count so it does not read "Still running" until then.
        val delivered = repo.getHashesForRun(runId).size
        repo.markPendingRunStopped(runId, delivered, allMessages.size - nCutoff)
        return false
    }

    val totalSynced = priorSynced + remaining.size
    val last = remaining.last()
    val lastHash = StateRepository.computeMessageHash(last.chatId, last.timestampIso, last.sender, last.body, last.occurrence)
    repo.completeSyncRun(
        runId,
        // UX-19: an approved older message must not move the overlap mark back.
        if (baseline != null && baseline > last.timestampIso) baseline else last.timestampIso,
        lastHash,
        allMessages.size,
        totalSynced,
        allMessages.size - totalSynced - nCutoff,
        nCutoff,
    )
    // BUG-11: pushed counts were added per email; only the zero-count rows are ensured here.
    recordChatSendersFor(repo, chatId, allMessages, emptyList())
    stats.filesUnmatched += countUnmatchedFiles(sourceFile, allMessages) // BUG-37: counted before the export goes
    finishRecoveredExport(sourceFile, chatId, allMessages, noteTimes, oldNotes, stats, unreadable)
    stats.messagesSynced += remaining.size
    return true
}

/**
 * PRIV-03 and UX-19: the recovered export is deleted, unless gap detection is on and it still holds gaps
 * nobody has answered; then it stays and is counted as kept for gaps.
 */
private fun SyncManager.finishRecoveredExport(
    file: File,
    chatId: String,
    all: List<ParsedMessage>,
    noteTimes: List<String>,
    oldNotes: List<DroppedNote>,
    stats: SyncStats,
    unreadable: Int = 0,
) {
    val open = if (detectGaps) gapReportFor(repo, chatId, all, cutoffDate, noteTimes = noteTimes, oldNotes = oldNotes).open.size else 0
    if (open > 0) {
        forgetPrescan(file)
        noteKeptForGaps(file, open, stats)
        noteUnreadableDates(file, unreadable, all.size, false, stats)
        return
    }
    if (unreadable > 0) {
        // BUG-35: also after crash recovery, an export with unreadable dates is moved, not deleted.
        forgetPrescan(file)
        noteUnreadableDates(file, unreadable, all.size, moveKeptExport(file), stats)
        return
    }
    removeDeliveredExport(file)
}
