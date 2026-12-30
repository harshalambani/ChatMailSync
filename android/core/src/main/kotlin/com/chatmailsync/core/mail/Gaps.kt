package com.chatmailsync.core.mail

import java.io.File

/*
 * UX-19: the repository-facing half of "fill in missing messages": what a chat's dedup mark is, the
 * gaps of one export, and the core functions the question screen of PR 2 will call. Nothing here
 * opens a mailbox, and nothing is wired to a screen yet.
 *
 * Fingerprints and times only: no name, number or message text is stored, returned or logged.
 */

/**
 * Dedup baseline: the newest non-empty time across completed runs (BUG-07). A chat that has
 * names linked into it also honours the newest archived message, because the other party's
 * label changed with the rename and so those messages carry new fingerprints.
 * One place, so a normal sync, a crash recovery and the gap finder all use the same mark.
 */
internal fun baselineTsFor(repo: StateRepository, chatId: String): String? {
    val runTs = repo.getLastSyncedTs(chatId)
    if (!repo.hasAliases(chatId)) return runTs
    val archived = repo.newestArchivedTs(chatId)
    return listOfNotNull(runTs, archived).maxOrNull()
}

/**
 * BUG-49: [findClockShift] with this chat's sender labels and cutoff read from [repo]. [rawMark] is the chat's mark as
 * stored; the BUG-35 and BUG-36 corrections are applied first. The one call, for the plan, recovery and the question.
 */
internal fun clockShiftFor(
    repo: StateRepository,
    chatId: String,
    messages: List<ParsedMessage>,
    rawMark: String?,
    appCutoff: String?,
    rows: List<StateRepository.ArchivedRow>,
    misread: MisreadResult,
    placeholders: PlaceholderResult,
    oldWording: OldWordingResult,
): ClockShiftResult {
    val mark = rawMark?.let { correctedMarkOf(it, misread, placeholders) }
    if (chatId == LEGACY_CHAT_ID || rows.isEmpty()) return ClockShiftResult.none(mark)
    return findClockShift(
        chatId = chatId,
        messages = messages,
        rows = rows,
        labels = repo.listChatSenders(chatId).map { it.sender },
        mark = mark,
        cutoff = effectiveCutoff(repo, chatId, appCutoff),
        misread = misread,
        placeholders = placeholders,
        oldWording = oldWording,
    )
}

/**
 * The gaps of [messages] (one export of [chatId], parsed under that chat's id): what [findGaps] decides,
 * with this chat's archived rows, sender labels, mark, cutoff and stored answers read from [repo].
 * Empty for [LEGACY_CHAT_ID], a chat with nothing archived, or a chat with no mark yet.
 */
internal fun gapReportFor(
    repo: StateRepository,
    chatId: String,
    messages: List<ParsedMessage>,
    appCutoff: String?,
    knownRows: List<StateRepository.ArchivedRow>? = null,
    knownMisread: MisreadResult? = null,
    knownPlaceholders: PlaceholderResult? = null,
    noteTimes: List<String> = emptyList(),
    oldNotes: List<DroppedNote> = emptyList(),
    knownOld: OldWordingResult? = null,
    knownClock: ClockShiftResult? = null,
): GapReport {
    if (chatId == LEGACY_CHAT_ID) return GapReport.EMPTY
    val rawBaseline = baselineTsFor(repo, chatId)
    val rows = knownRows ?: repo.archivedRows(chatId)
    if (rows.isEmpty()) return GapReport.EMPTY
    // BUG-35: messages filed under the exchanged date count as filed; a mark that is such a row's time is a wrong date.
    val misread = knownMisread ?: findMisreadMessages(chatId, messages, rows)
    val old = knownOld ?: oldWordingOf(repo, chatId, messages, oldNotes, misread, rows)
    val placeholders = knownPlaceholders ?: findPlaceholderMessages(chatId, messages, rows, misread, old)
    val baseline = rawBaseline?.let { correctedMarkOf(it, misread, placeholders) }
    val clock = knownClock ?: clockShiftFor(repo, chatId, messages, rawBaseline, appCutoff, rows, misread, placeholders, old)
    // BUG-46: a held photo needs no mark: a first run that stopped partway leaves rows without one. BUG-49: so does a doubt.
    if (baseline == null && !old.hasHeld && !clock.hasDoubt) return GapReport.EMPTY
    return findGaps(
        chatId = chatId,
        messages = messages,
        rows = rows,
        labels = repo.listChatSenders(chatId).map { it.sender },
        baseline = baseline,
        cutoff = effectiveCutoff(repo, chatId, appCutoff),
        answers = effectiveGapAnswers(repo, chatId, messages, misread),
        misread = misread,
        placeholders = placeholders,
        noteTimes = noteTimes,
        oldWording = old,
        clock = clock,
    )
}

/**
 * BUG-35: the stored answers of [chatId] as they apply to [messages], keyed by each message's OWN fingerprint. This is
 * the only place that knows about the exchanged fingerprint. Stored answers under own fingerprints come first and
 * always win. With none stored it returns at once and hashes nothing. Only when [misread] holds messages (the chat is
 * known to have been filed with day and month exchanged), a message without an answer of its own takes the answer
 * stored under its exchanged fingerprint, and only if (i) no message of this export has that fingerprint as its own
 * and (ii) the answer was given no earlier than 2 days before the message was sent (a time that cannot be used does
 * not count). In an honest chat an answer for one message is never taken for another.
 */
internal fun effectiveGapAnswers(
    repo: StateRepository,
    chatId: String,
    messages: List<ParsedMessage>,
    misread: MisreadResult,
): Map<String, String> {
    val stored = repo.gapAnswers(chatId)
    if (stored.isEmpty() || misread.count == 0) return stored
    val times = repo.gapAnswerTimes(chatId)
    val hasher = FastHasher()
    val own = arrayOfNulls<String>(messages.size)
    val ownSet = HashSet<String>(messages.size * 2)
    for (i in messages.indices) {
        val m = messages[i]
        val h = hasher.hash(m.chatId, m.timestampIso, m.sender, m.body, m.occurrence)
        own[i] = h
        ownSet.add(h)
    }
    val out = LinkedHashMap(stored)
    for (i in messages.indices) {
        val ownHash = own[i]!!
        if (ownHash in stored) continue
        val m = messages[i]
        val ex = exchangedHashOf(hasher, m) ?: continue
        val answer = stored[ex] ?: continue
        if (ex in ownSet) continue
        val at = StoredTime.parse(times[ex]) ?: continue
        if (at.isBefore(m.timestamp.minusDays(2))) continue
        out[ownHash] = answer
    }
    return out
}

/**
 * One question for the user about one chat: how many messages the app never filed, in how sure a way.
 * [before] and [between] are certain; [maybe] may already be filed.
 */
data class GapQuestion(
    val chatId: String,
    val displayName: String,
    /** Time of the archive's first message, and of the first message of the oldest export that holds a gap. */
    val archiveStartTs: String,
    val exportStartTs: String,
    val before: Int,
    val between: Int,
    val maybe: Int,
    /** Names of the inbox exports that hold these gaps (for the Home queue row); never shown as a chat name. */
    val fileNames: List<String> = emptyList(),
    /** BUG-46: how many of [before] and [between] are in the mailbox already, without their photo or file. */
    val withoutPhoto: Int = 0,
)

/** What answering a chat did: how many messages are now approved to be added, and how many are to be left out. */
data class GapAnswerCounts(val added: Int, val skipped: Int)

private fun moreCautious(a: GapKind, b: GapKind): GapKind = when {
    a == GapKind.MAYBE || b == GapKind.MAYBE -> GapKind.MAYBE
    a == GapKind.BETWEEN || b == GapKind.BETWEEN -> GapKind.BETWEEN
    else -> GapKind.BEFORE
}

/** The open (unanswered) gaps of every export waiting in [inboxDir], per chat, merged by fingerprint. */
private class ChatGaps(val chatId: String, var archiveStart: String, var exportStart: String) {
    val kinds = LinkedHashMap<String, GapKind>()
    val files = LinkedHashSet<String>()
    val withoutPhoto = HashSet<String>()
}

private fun openGapsByChat(repo: StateRepository, inboxDir: File, appCutoff: String?): LinkedHashMap<String, ChatGaps> {
    val out = LinkedHashMap<String, ChatGaps>()
    for (file in listInboxFiles(inboxDir)) {
        try {
            val info = chatInfoFor(repo, file)
            val chatId = repo.resolveChatId(info.chatId)
            if (repo.getChat(chatId) == null) continue
            val read = readChat(file, chatId)
            val report = gapReportFor(repo, chatId, read.messages, appCutoff, noteTimes = read.noteTimes, oldNotes = read.oldNotes)
            val open = report.open
            if (open.isEmpty()) continue
            val acc = out.getOrPut(chatId) { ChatGaps(chatId, report.archiveFirstTs ?: "", report.exportFirstTs ?: "") }
            acc.files.add(file.name)
            if (report.exportFirstTs != null && report.exportFirstTs < acc.exportStart) acc.exportStart = report.exportFirstTs
            for (g in open) {
                // The same message in two exports is one question; if the exports disagree on how sure it is, the doubtful reading wins.
                if (g.withoutPhoto) acc.withoutPhoto.add(g.hash)
                val seen = acc.kinds[g.hash]
                acc.kinds[g.hash] = if (seen == null) g.kind else moreCautious(seen, g.kind)
            }
        } catch (_: Exception) {
            // An unreadable export is reported by the sync itself, not here.
        }
    }
    return out
}

/**
 * Every open question for the exports waiting in [inboxDir], one per chat. Read-only: nothing is written.
 * Several exports of one chat are merged by fingerprint, so a message in two files is counted once.
 */
fun listGapQuestions(repo: StateRepository, inboxDir: File, appCutoff: String? = null): List<GapQuestion> = openGapsByChat(repo, inboxDir, appCutoff).values.map { c ->
    GapQuestion(
        chatId = c.chatId,
        displayName = repo.getChat(c.chatId)?.displayName ?: c.chatId,
        archiveStartTs = c.archiveStart,
        exportStartTs = c.exportStart,
        before = c.kinds.values.count { it == GapKind.BEFORE },
        between = c.kinds.values.count { it == GapKind.BETWEEN },
        maybe = c.kinds.values.count { it == GapKind.MAYBE },
        fileNames = c.files.toList(),
        withoutPhoto = c.withoutPhoto.count { c.kinds[it] != GapKind.MAYBE },
    )
}

/**
 * Stores the answer for every open gap of [chatId]. With [add] false they are all stored as "skip". With
 * [add] true the certain ones (before and between) are stored as "add"; the may-already-be-filed group is
 * "add" only when [includeMaybe] is also true, otherwise "skip". Gaps that are not open stay as they were.
 * One transaction. Does not itself check that no sync is running: [CoreApi] does, before it calls this.
 */
fun answerGaps(repo: StateRepository, inboxDir: File, appCutoff: String?, chatId: String, add: Boolean, includeMaybe: Boolean): GapAnswerCounts {
    val gaps = openGapsByChat(repo, inboxDir, appCutoff)[chatId] ?: return GapAnswerCounts(0, 0)
    val answers = LinkedHashMap<String, String>()
    for ((hash, kind) in gaps.kinds) {
        val yes = add && (kind != GapKind.MAYBE || includeMaybe)
        answers[hash] = if (yes) StateRepository.GAP_ADD else StateRepository.GAP_SKIP
    }
    repo.setGapAnswers(chatId, answers)
    return GapAnswerCounts(answers.values.count { it == StateRepository.GAP_ADD }, answers.values.count { it == StateRepository.GAP_SKIP })
}

/** How many messages of [chatId] the user chose to leave out. */
fun countSkippedGaps(repo: StateRepository, chatId: String): Int = repo.countGapAnswers(chatId, StateRepository.GAP_SKIP)

/** Forgets the "leave out" answers of [chatId], so those messages are asked about again. Returns how many. */
fun clearSkippedGaps(repo: StateRepository, chatId: String): Int = repo.clearGapAnswers(chatId, StateRepository.GAP_SKIP)
