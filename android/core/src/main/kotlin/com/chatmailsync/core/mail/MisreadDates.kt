package com.chatmailsync.core.mail

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.IdentityHashMap

/*
 * BUG-35: a chat that an older version filed with day and month exchanged. Up to 3.0.9 the app could read
 * an export written month first as day first (nothing in its first 50 messages said otherwise); a message
 * from the 13th or later of a month could not be read and was left out, and the others were filed under
 * the exchanged date. The new reading is right, so the same message now has another fingerprint than its
 * filed row. This file says which messages of an export are ALREADY filed under the exchanged date, so
 * they are not sent again.
 *
 * Pure: the caller hands in what it read. Fingerprints and times only; nothing here keeps or logs a text.
 * Nothing in the database is rewritten: the answer is worked out anew at every sync.
 */

private val MISREAD_TS_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

/** A message sent this many days before the run that filed its exchanged twin ended cannot be that twin's misreading. */
private const val MISREAD_RUN_SLACK_DAYS = 2L

/** The exchanged form of [t] (day and month swapped), or null when it is not a message that could be one. */
internal fun exchangedDayAndMonth(t: LocalDateTime): LocalDateTime? {
    if (t.dayOfMonth > 12 || t.dayOfMonth == t.monthValue) return null
    return try {
        t.withMonth(1).withDayOfMonth(1).withMonth(t.dayOfMonth).withDayOfMonth(t.monthValue)
    } catch (_: Exception) {
        null
    }
}

/** A time as the app writes it into the archive. */
internal fun storedTimeText(t: LocalDateTime): String = t.format(MISREAD_TS_FORMAT)

/** The time of [m] with day and month exchanged, as the app writes it, or null when it is not a message that could be misread. */
internal fun exchangedTimeText(m: ParsedMessage): String? = exchangedDayAndMonth(m.timestamp)?.let { storedTimeText(it) }

/** The fingerprint [m] would have with day and month exchanged, or null when it has none. */
internal fun exchangedHashOf(hasher: FastHasher, m: ParsedMessage): String? {
    val swapped = exchangedDayAndMonth(m.timestamp) ?: return null
    return hasher.hash(m.chatId, storedTimeText(swapped), m.sender, m.body, m.occurrence)
}

/** Which messages of one export are filed under the exchanged date, and what that says about the chat's mark. */
internal class MisreadResult(
    private val flags: BooleanArray,
    private val rowHashes: Array<String?>,
    /** Stored times of the rows that were explained as misread: a mark equal to one of them is a wrong date. */
    val wrongTimes: Set<String>,
    /** The newest time among this export's messages that are filed, under their own fingerprint or as misread (with their right time). Never null when messages are misread. */
    val newestRightTs: String?,
    /** The runs accepted as having filed with day and month exchanged. */
    private val acceptedRuns: Set<Long> = emptySet(),
) {
    val count: Int = flags.count { it }

    fun isMisread(i: Int): Boolean = i < flags.size && flags[i]

    /** The fingerprint of the row that message [i] is filed under, when [isMisread]. */
    fun rowOf(i: Int): String? = rowHashes[i]

    /** An identity predicate over the very message objects this was worked out for. */
    fun asPredicate(messages: List<ParsedMessage>): (ParsedMessage) -> Boolean {
        if (count == 0) return { false }
        val set = IdentityHashMap<ParsedMessage, Boolean>()
        for (i in messages.indices) if (isMisread(i)) set[messages[i]] = true
        return { m -> set.containsKey(m) }
    }

    /** The mark to use for this export: a mark that is the time of a misread row is a wrong date and is replaced. */
    fun correctedMark(mark: String?): String? = if (count > 0 && mark != null && mark in wrongTimes) newestRightTs else mark

    /** True when the run that filed [row] is an accepted one and can have filed a message sent at [sent] (rule 3). */
    fun couldHaveFiled(row: StateRepository.ArchivedRow, sent: LocalDateTime): Boolean {
        if (row.runId !in acceptedRuns) return false
        val end = StoredTime.parse(row.runEnd) ?: return true
        return !end.isBefore(sent.minusDays(MISREAD_RUN_SLACK_DAYS))
    }

    companion object {
        val EMPTY = MisreadResult(BooleanArray(0), arrayOfNulls(0), emptySet(), null)
    }
}

private fun secondsOf(t: LocalDateTime): Long = t.toEpochSecond(ZoneOffset.UTC)

private class Twin(val index: Int, val row: StateRepository.ArchivedRow)

/**
 * The messages of [messages] (one export of [chatId]) that are already filed in [rows] under the exchanged
 * date. A message M (day of 12 or lower, day not equal to month, not filed under its own fingerprint) is such
 * a message when there is a row R with:
 *  1. the fingerprint of M with day and month exchanged (same sender, text and copy number; a row filed before
 *     copies were numbered stands for all copies);
 *  2. no message of this export has R's fingerprint as its own;
 *  3. the run that filed R ended no earlier than 2 days before M was sent;
 *  4. that run holds no row with a day above 12;
 *  5. in that run more rows are explained by the exchanged date than by their own fingerprint (only rows with
 *     day not equal to month count).
 * When the run's end is unusable, rule 3 cannot be checked: then at least [GAP_MIN_SHIFT_EVIDENCE] such messages
 * with [GAP_MIN_SHIFT_TEXTS] different texts are needed.
 *
 * Speed: times are looked at first, and only a message whose exchanged time is the time of some row is hashed. When
 * no message has such a twin the answer is [MisreadResult.EMPTY] without any own fingerprint being worked out. Own
 * fingerprints are then worked out only for messages whose own time is the time of some row.
 *
 * The result's [MisreadResult.newestRightTs] counts the misread messages too, with their RIGHT time (the time in
 * this export), so it is never null when [MisreadResult.count] is above 0.
 */
internal fun findMisreadMessages(
    chatId: String,
    messages: List<ParsedMessage>,
    rows: List<StateRepository.ArchivedRow>,
): MisreadResult {
    if (chatId == LEGACY_CHAT_ID || rows.isEmpty() || messages.isEmpty()) return MisreadResult.EMPTY
    val n = messages.size
    val hasher = FastHasher()
    val byHash = HashMap<String, StateRepository.ArchivedRow>(rows.size * 2)
    for (r in rows) byHash[r.hash] = r

    // Time first: only a message whose exchanged time is the time of some row is hashed.
    val rowSecs = LongSet(rows.size)
    var rowWithoutTime = false
    for (r in rows) {
        val t = StoredTime.parse(r.ts)
        if (t == null) rowWithoutTime = true else rowSecs.add(secondsOf(t))
    }
    val candidates = ArrayList<Twin>()
    for (i in 0 until n) {
        val m = messages[i]
        val swapped = exchangedDayAndMonth(m.timestamp) ?: continue
        if (secondsOf(swapped) !in rowSecs) continue
        val iso = storedTimeText(swapped)
        var row = byHash[hasher.hash(m.chatId, iso, m.sender, m.body, m.occurrence)]
        if (row == null && m.occurrence >= 2) {
            val r1 = byHash[hasher.hash(m.chatId, iso, m.sender, m.body, 1)]
            if (r1?.legacy == true) row = r1
        }
        // BUG-46: then the wordings of an older version, at the exchanged time too.
        if (row == null) {
            row = oldWordingsOf(m, withBare = m.attachmentFilename != null).firstNotNullOfOrNull { (body, occurrence) ->
                byHash[hasher.hash(m.chatId, iso, m.sender, body, occurrence)]
                    ?: byHash[hasher.hash(m.chatId, iso, m.sender, body, 1)]?.takeIf { occurrence >= 2 && it.legacy }
            }
        }
        if (row != null) candidates.add(Twin(i, row))
    }
    if (candidates.isEmpty()) return MisreadResult.EMPTY

    // Own fingerprints: only a message whose time is the time of some row can own a row's fingerprint
    // (every message when a row has no usable time, because such a row is not found by its time).
    val ownSet = HashSet<String>()
    val ownFiled = BooleanArray(n)
    for (i in 0 until n) {
        val m = messages[i]
        if (!rowWithoutTime && secondsOf(m.timestamp) !in rowSecs) continue
        val h = hasher.hash(m.chatId, m.timestampIso, m.sender, m.body, m.occurrence)
        ownSet.add(h)
        if (byHash.containsKey(h)) {
            ownFiled[i] = true
        } else if (m.occurrence >= 2) {
            val h1 = hasher.hash(m.chatId, m.timestampIso, m.sender, m.body, 1)
            if (byHash[h1]?.legacy == true) ownFiled[i] = true
        }
        // BUG-46: a row at its own time under an old wording is its own row too.
        for ((body, occurrence) in oldWordingsOf(m)) {
            val old = hasher.hash(m.chatId, m.timestampIso, m.sender, body, occurrence)
            ownSet.add(old)
            if (byHash.containsKey(old)) ownFiled[i] = true
        }
    }
    val twins = candidates.filter { !ownFiled[it.index] && it.row.hash !in ownSet } // rule 2
    if (twins.isEmpty()) return MisreadResult.EMPTY

    // Per run that has a twin: rules 4 and 5.
    val runIds = twins.mapNotNull { it.row.runId }.toSet()
    val dayAbove12 = HashSet<Long>()
    val ownExplained = HashMap<Long, Int>()
    for (r in rows) {
        val run = r.runId ?: continue
        if (run !in runIds) continue
        val t = StoredTime.parse(r.ts) ?: continue
        if (t.dayOfMonth > 12) dayAbove12.add(run)
        if (t.dayOfMonth != t.monthValue && r.hash in ownSet) ownExplained.merge(run, 1, Int::plus)
    }
    val swapExplained = HashMap<Long, MutableSet<String>>()
    for (tw in twins) {
        val run = tw.row.runId ?: continue
        val t = StoredTime.parse(tw.row.ts) ?: continue
        if (t.dayOfMonth != t.monthValue) swapExplained.getOrPut(run) { HashSet() }.add(tw.row.hash)
    }
    val runOk = HashSet<Long>()
    for (run in runIds) {
        if (run in dayAbove12) continue
        if ((swapExplained[run]?.size ?: 0) <= (ownExplained[run] ?: 0)) continue
        runOk.add(run)
    }

    // Rule 3, or the evidence needed when a run's end cannot be told.
    val flags = BooleanArray(n)
    val rowHashes = arrayOfNulls<String>(n)
    val accepted = HashSet<Long>()
    val noEnd = HashMap<Long, MutableList<Twin>>()
    for (tw in twins) {
        val run = tw.row.runId ?: continue
        if (run !in runOk) continue
        val end = StoredTime.parse(tw.row.runEnd)
        if (end == null) {
            noEnd.getOrPut(run) { ArrayList() }.add(tw)
            continue
        }
        if (end.isBefore(messages[tw.index].timestamp.minusDays(MISREAD_RUN_SLACK_DAYS))) continue
        flags[tw.index] = true
        rowHashes[tw.index] = tw.row.hash
        accepted.add(run)
    }
    for ((run, list) in noEnd) {
        if (list.size < GAP_MIN_SHIFT_EVIDENCE) continue
        if (list.map { messages[it.index].body }.distinct().size < GAP_MIN_SHIFT_TEXTS) continue
        for (tw in list) {
            flags[tw.index] = true
            rowHashes[tw.index] = tw.row.hash
        }
        accepted.add(run)
    }
    if (accepted.isEmpty()) return MisreadResult.EMPTY

    // A wrong mark is also recognised when its message is no longer in the export: one export was read in one
    // order, so every row of an accepted run that no message of this export owns has a wrong date too.
    val wrong = HashSet<String>()
    for (r in rows) {
        val run = r.runId ?: continue
        if (run !in accepted) continue
        val t = StoredTime.parse(r.ts) ?: continue
        if (t.dayOfMonth == t.monthValue || r.hash in ownSet) continue
        wrong.add(r.ts)
    }

    // The newest time of what is filed in this export, misread messages with their right time.
    var newestRight: String? = null
    for (i in 0 until n) {
        if (!ownFiled[i] && !flags[i]) continue
        val ts = messages[i].timestampIso
        if (newestRight == null || ts > newestRight) newestRight = ts
    }
    return MisreadResult(flags, rowHashes, wrong, newestRight, accepted)
}

/**
 * BUG-35: for a renamed chat. The export's messages whose fingerprint under [oldChatId] is in [rows] when the export
 * is read the way an old version read it: only messages with a day of 12 or lower, day and month exchanged. Times are
 * looked at first, so only what fits a stored time is hashed. Keyed by the stored fingerprint, like [matchedOldHashes].
 * [LEGACY_CHAT_ID] is left out.
 */
internal fun matchedExchanged(
    oldChatId: String,
    messages: List<ParsedMessage>,
    rows: List<StateRepository.ArchivedRow>,
): Map<String, ParsedMessage> {
    val out = LinkedHashMap<String, ParsedMessage>()
    if (oldChatId == LEGACY_CHAT_ID || rows.isEmpty() || messages.isEmpty()) return out
    val stored = HashSet<String>(rows.size * 2)
    val rowSecs = LongSet(rows.size)
    for (r in rows) {
        stored.add(r.hash)
        StoredTime.parse(r.ts)?.let { rowSecs.add(secondsOf(it)) }
    }
    for (m in messages) {
        val swapped = exchangedDayAndMonth(m.timestamp) ?: continue
        if (secondsOf(swapped) !in rowSecs) continue
        // The wording as read now, then (BUG-46) those of an older version.
        val wordings = listOf(m.body to m.occurrence) + oldWordingsOf(m)
        val h = wordings.map { (body, occurrence) -> StateRepository.computeMessageHash(oldChatId, storedTimeText(swapped), m.sender, body, occurrence) }
            .firstOrNull { it in stored }
        if (h != null) out.putIfAbsent(h, m)
    }
    return out
}
