package com.chatmailsync.core.mail

import java.util.Locale

/**
 * Kotlin port of the decision half of `src/sync_manager.py`: which messages of
 * a parsed file are new, who "me" is, and what a pushed chunk records.
 *
 * Every function takes the [StateRepository] it reads and writes; nothing here
 * opens a mailbox or touches the file system.
 */

/** What [filterMessages] decided: the messages to push and the two counts. */
class FilterResult(
    val newMessages: List<ParsedMessage>,
    /** Deduped or overlapping: the app had already sent these. */
    val skipped: Int,
    /** Withheld because they predate the cutoff date. */
    val cutoff: Int,
    /**
     * UX-21: how many messages rule 2 passed over by their time alone (older than the mark, not filed, not answered "add"),
     * not counting those that rule 3 would hold back by the cutoff date in any case. Nothing in the archive explains these;
     * only the gap finder can say they were asked about.
     */
    val passedByTime: Int = 0,
)

/**
 * Mirrors `_effective_cutoff`: a chat's own override if it has one, otherwise
 * the app-wide cutoff, otherwise null. A per-chat row wins outright rather
 * than being combined with the global one (an override exists to ask for older
 * history than the app-wide floor allows).
 */
fun effectiveCutoff(repo: StateRepository, chatId: String, appCutoff: String?): String? =
    repo.getChatCutoff(chatId) ?: appCutoff

/**
 * Mirrors `_filter_messages`, with one deliberate difference (BUG-23). Rules, in this order:
 *  1. hash already in message_hashes -> skipped (exact duplicate);
 *  2. timestamp <  [lastSyncedTs]    -> skipped (re-export overlap);
 *  3. timestamp <  cutoff            -> withheld (before the user's date).
 *
 * The order is load-bearing. A chat already synced to March with a January
 * cutoff must not be dragged back to January, so rule 2 runs first and the
 * later of the two always wins; a message failing both counts as skipped, not
 * withheld.
 *
 * BUG-23: Python's rule 2 is `<=`. [lastSyncedTs] is the time of the last message the app
 * filed, and WhatsApp stamps to the minute, so a NEW message in that same minute (or a photo
 * stamped exactly then) was thrown away unseen. A message exactly at the mark is now left to
 * rule 1: if the app filed it, its hash is stored and it is skipped there; if not, it is new.
 * That rests on every filed message having a stored hash, which holds because hashes are
 * written in the same transaction as each delivered email and are only ever deleted together
 * with the chat's runs (reset, delete). Pass [exactMarkIsSkipped] = true to get Python's `<=`
 * back; [SyncManager] does that for a chat with linked (renamed) names, whose mark can come
 * from an archived message that is stored under its old fingerprint, so the hash cannot vouch
 * for it. BUG-24: with [atMarkIsFiled] given, a message exactly at the mark is skipped only
 * when that says the ledger already holds it (under its old fingerprint); a different text in
 * the same minute is new, so a Stop between two emails of a renamed chat no longer drops it.
 * Rule 3 stays `<`: the cutoff names an instant, and a message stamped exactly at
 * midnight of the chosen day is on the day the user asked for.
 *
 * UX-19: [approvedGaps] holds the fingerprints the user answered "add" for. Rule 2 alone does not skip
 * such a message; it is judged by the cutoff like any other. Empty (the default) changes nothing.
 *
 * BUG-35: [filedAsMisread] says a message is already filed under the exchanged day and month (an older
 * version read its export the wrong way round); it counts as filed, also above the mark. [skipAnswers] holds
 * the fingerprints (the messages' OWN ones) the user answered "No, skip" for: such a message is not sent, also when a
 * corrected mark would let it through. An answer stored under the exchanged fingerprint is brought over by
 * [effectiveGapAnswers] only in a chat known to be misread; this function looks at own fingerprints only.
 */
fun filterMessages(
    repo: StateRepository,
    messages: List<ParsedMessage>,
    chatId: String,
    lastSyncedTs: String?,
    appCutoff: String?,
    exactMarkIsSkipped: Boolean = false,
    atMarkIsFiled: ((ParsedMessage) -> Boolean)? = null,
    approvedGaps: Set<String> = emptySet(),
    filedAsMisread: ((ParsedMessage) -> Boolean)? = null,
    skipAnswers: Set<String> = emptySet(),
): FilterResult {
    val hasher = if (skipAnswers.isEmpty()) null else FastHasher()
    val cutoff = effectiveCutoff(repo, chatId, appCutoff)
    // BUG-44: the ledger is asked once for the whole list, and read afresh on every call.
    val filed = repo.filedAmong(messages)
    val new = mutableListOf<ParsedMessage>()
    var skipped = 0
    var nCutoff = 0
    var passedByTime = 0
    for (msg in messages) {
        if (msg in filed || filedAsMisread?.invoke(msg) == true) {
            skipped++
            continue
        }
        if (hasher != null) {
            val own = hasher.hash(msg.chatId, msg.timestampIso, msg.sender, msg.body, msg.occurrence)
            if (own in skipAnswers) {
                skipped++
                continue
            }
        }
        if (!lastSyncedTs.isNullOrEmpty() &&
            (
                msg.timestampIso < lastSyncedTs ||
                    (exactMarkIsSkipped && msg.timestampIso == lastSyncedTs && (atMarkIsFiled?.invoke(msg) ?: true))
                ) &&
            // UX-19: the one thing that lets rule 2 pass a message: the user answered "add" for exactly this fingerprint.
            // It is not filed (rule 1 ran), and the cutoff below still applies to it.
            !(approvedGaps.isNotEmpty() && StateRepository.computeMessageHash(msg.chatId, msg.timestampIso, msg.sender, msg.body, msg.occurrence) in approvedGaps)
        ) {
            skipped++
            // UX-21: a message before the cutoff date is held back by the user's own date, so it is explained.
            if (cutoff.isNullOrEmpty() || msg.timestampIso >= cutoff) passedByTime++
            continue
        }
        if (!cutoff.isNullOrEmpty() && msg.timestampIso < cutoff) {
            nCutoff++
            continue
        }
        new.add(msg)
    }
    return FilterResult(new, skipped, nCutoff, passedByTime)
}

/**
 * Mirrors the chat filter in `SyncManager.run`: matches when the lower-cased
 * filter equals the chat id or the lower-cased display name. A null or empty
 * filter matches every chat.
 */
fun matchesChatFilter(chatFilter: String?, chatId: String, displayName: String): Boolean {
    if (chatFilter.isNullOrEmpty()) return true
    val f = chatFilter.lowercase(Locale.ROOT)
    return f == chatId || f == displayName.lowercase(Locale.ROOT)
}

/**
 * Mirrors `_resolve_self_sender`: the owner's name for this chat, learned from
 * the file when it can be. Called with every parsed message of the file, not
 * just the new ones: the one-to-one rule needs to see both people speak.
 */
fun resolveSelfSenderFor(repo: StateRepository, displayName: String, messages: List<ParsedMessage>): String {
    val override = repo.getAppState(StateRepository.SELF_SENDER_OVERRIDE)
    val learned = repo.getAppState(StateRepository.SELF_SENDER_LEARNED)

    val resolved = resolve(
        override = override,
        learned = learned,
        displayName = displayName,
        senders = messages.map { it.sender },
    )

    val derived = resolved.newlyDerived
    if (derived != null) {
        repo.setAppState(StateRepository.SELF_SENDER_LEARNED, derived)
        if (!(override != null && pythonStrip(override).isNotEmpty())) {
            repo.setAppState(StateRepository.SELF_SENDER_LEARNED_PENDING, derived)
        }
    }
    return resolved.name
}

/** Per-sender message counts for one email's messages (BUG-11). */
fun senderCounts(messages: List<ParsedMessage>): Map<String, Int> =
    messages.groupingBy { it.sender }.eachCount()

/**
 * Mirrors `_record_chat_senders`: tally per-sender counts over every parsed
 * message, with the exact pushed count for senders that contributed and 0 for
 * the rest. Best effort: a failure here never fails a sync, so any exception
 * is swallowed (Python logs it and drops it).
 */
fun recordChatSendersFor(
    repo: StateRepository,
    chatId: String,
    allMessages: List<ParsedMessage>,
    pushedMessages: List<ParsedMessage>,
) {
    if (allMessages.isEmpty()) return
    try {
        val pushedCounts = pushedMessages.groupingBy { it.sender }.eachCount()
        val counts = LinkedHashMap<String, Int>()
        for (m in allMessages) counts.getOrPut(m.sender) { pushedCounts[m.sender] ?: 0 }
        repo.recordChatSenders(chatId, counts)
    } catch (_: Exception) {
        // best effort, see above
    }
}

/** Mirrors `_build_hash_entries`. */
fun buildHashEntries(messages: List<ParsedMessage>, runId: Long): List<StateRepository.HashEntry> =
    messages.map {
        StateRepository.HashEntry(
            hash = StateRepository.computeMessageHash(it.chatId, it.timestampIso, it.sender, it.body, it.occurrence),
            chatId = it.chatId,
            messageTs = it.timestampIso,
            runId = runId,
        )
    }
