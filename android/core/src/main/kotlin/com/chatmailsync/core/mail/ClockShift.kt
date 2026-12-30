package com.chatmailsync.core.mail

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * BUG-49: WhatsApp writes every message of an export in the phone's PRESENT time zone, and the text names no zone. After a
 * trip every message the app has filed stands at another time, so its fingerprint no longer matches.
 *
 * The one place that recognises such messages. The plan, a normal sync, crash recovery, the pre-scan and the question all
 * go through it. Pure: no database, no mailbox. Times, offsets and fingerprints only; nothing here keeps or logs a text.
 */

/**
 * The phone's time zone, set by the app once. The default is "not known", so a test never depends on the machine it runs
 * on. Only the GMT offset is ever stored, never the zone's name.
 */
object PhoneZone {
    @Volatile
    var provider: () -> ZoneId? = { null }

    fun current(): ZoneId? = try {
        provider()
    } catch (e: RuntimeException) {
        null
    }
}

/** The widest GMT offset that is believed, in minutes, each way. */
const val MAX_UTC_OFFSET_MINUTES = 18 * 60

/** A stored offset as it is believed: a whole number from -1080 to 1080, else null (not known). */
internal fun storedUtcOffset(value: Any?): Int? {
    if (value !is Long && value !is Int && value !is Short && value !is Byte) return null
    val minutes = (value as Number).toLong()
    return if (minutes >= -MAX_UTC_OFFSET_MINUTES && minutes <= MAX_UTC_OFFSET_MINUTES) minutes.toInt() else null
}

/** The GMT offset of [zone], in minutes, at the local time [at]. */
internal fun offsetMinutes(zone: ZoneId, at: LocalDateTime): Int = zone.rules.getOffset(at).totalSeconds / 60

internal class ClockShiftResult(
    private val filed: BooleanArray,
    private val rowHashes: Array<String?>,
    private val doubt: BooleanArray,
    /** The shifts found, as the minutes added to an export time to reach the archived time. */
    val shiftsMinutes: List<Int>,
    /** The mark as this export's clock shows it; the mark handed in unless a shift is proven around it. */
    val mark: String?,
    val budgetExhausted: Boolean,
) {
    /** True when message [i] is filed under another clock. */
    fun isFiled(i: Int): Boolean = i < filed.size && filed[i]

    /** The fingerprint of the row that message [i] is filed under, when [isFiled]. */
    fun rowOf(i: Int): String? = if (i < rowHashes.size) rowHashes[i] else null

    /** True when message [i] may be filed under another clock: it is not sent without a yes. */
    fun isDoubt(i: Int): Boolean = i < doubt.size && doubt[i]

    val hasDoubt: Boolean = doubt.any { it }

    /**
     * True for a message that must not go out: one filed under another clock, and (with [holdDoubts]) one in doubt
     * unless the user answered "add" for its own fingerprint. Null when there is none.
     */
    fun asPredicate(messages: List<ParsedMessage>, approved: Set<String>, holdDoubts: Boolean): ((ParsedMessage) -> Boolean)? {
        val out = java.util.IdentityHashMap<ParsedMessage, Boolean>()
        for (i in messages.indices) {
            val m = messages[i]
            val held = holdDoubts && isDoubt(i) && computeMessageHash(m.chatId, m.timestampIso, m.sender, m.body, m.occurrence) !in approved
            if (isFiled(i) || held) out[m] = true
        }
        if (out.isEmpty()) return null
        return { m -> out.containsKey(m) }
    }

    companion object {
        fun none(mark: String?) = ClockShiftResult(BooleanArray(0), arrayOfNulls(0), BooleanArray(0), emptyList(), mark, false)
    }
}

private class Hit(val shiftMinutes: Int, val rowHash: String)

private const val REACH_SECONDS = GAP_SHIFT_MAX_MINUTES * 60L

private fun seconds(t: LocalDateTime): Long = t.toEpochSecond(ZoneOffset.UTC)

/**
 * Which of [messages] (one export of [chatId]) are filed in [rows] under another clock, which are in doubt, and the mark
 * on this export's clock. Exact fingerprints and the results of the earlier steps come first, so only a row that no
 * message accounts for ("leftover") is matched under a shift, one row to one message. In order:
 *
 *  b. A leftover row whose run stored its GMT offset stands, on the present clock, at its time plus (the offset of
 *     [zone] at the message's date minus the run's offset). One message with the same sender, text and copy number at
 *     exactly that minute is that row. A run whose offset is what [zone] had when it ran was made in this zone: then the
 *     difference at another date is only summer time, which an export already writes by the date, so it proves nothing.
 *  c. Else the messages prove the shift: [GAP_SHIFT_STEP_MINUTES] steps up to [GAP_SHIFT_MAX_MINUTES], accepted on
 *     [GAP_MIN_SHIFT_EVIDENCE] messages with [GAP_MIN_SHIFT_TEXTS] texts, each fitting one shift only. A message at or
 *     after the mark is filed by such a shift only when that evidence is complete among the messages before the mark: in
 *     a chat cleared in WhatsApp the same words at the same minutes a day later fit a shift as well. Without a mark no
 *     message is before it.
 *  d. Doubt: a message at or after the mark, not filed, with a leftover row of the same text (under any sender of the
 *     chat) a whole number of steps away, at most [GAP_SHIFT_MAX_MINUTES]. A row that may have moved counts at any
 *     such distance: one without an offset, or whose run had another offset than [zone] had at that time. A row that
 *     has not moved counts only at exactly a shift that b, or c with its evidence before the mark, found in this same
 *     export: a file exported before a trip and synced after it stored its rows under the new offset. It is a doubt
 *     and never "filed", since the row may be right about its clock and the message new.
 *  e. The mark: when b matched, or c with its evidence before the mark, and no leftover row lies within
 *     [GAP_SHIFT_MAX_MINUTES] of [mark], the mark is the
 *     time of the newest filed message of this export. It is read from the matched messages, so no offset of the mark
 *     itself is needed: a mark and the run that wrote it need not belong together.
 *
 * Nothing is matched for [LEGACY_CHAT_ID].
 */
internal fun findClockShift(
    chatId: String,
    messages: List<ParsedMessage>,
    rows: List<StateRepository.ArchivedRow>,
    labels: Collection<String>,
    mark: String?,
    cutoff: String? = null,
    zone: ZoneId? = PhoneZone.current(),
    misread: MisreadResult = MisreadResult.EMPTY,
    placeholders: PlaceholderResult = PlaceholderResult.EMPTY,
    oldWording: OldWordingResult = OldWordingResult.EMPTY,
): ClockShiftResult {
    if (chatId == LEGACY_CHAT_ID || rows.isEmpty() || messages.isEmpty()) return ClockShiftResult.none(mark)
    val n = messages.size
    val hasher = FastHasher()
    val byHash = HashMap<String, StateRepository.ArchivedRow>(rows.size * 2)
    for (r in rows) byHash[r.hash] = r
    val leftover = HashMap<String, StateRepository.ArchivedRow>(byHash)
    // Filed already, by whichever step: never matched again, never in doubt.
    val known = BooleanArray(n)

    // The message's row under [ts] and [sender], or null: its own fingerprint, or the one row a text filed before copies
    // were numbered stands for.
    fun rowFor(rowsBy: Map<String, StateRepository.ArchivedRow>, m: ParsedMessage, ts: String, sender: String): String? {
        val h = hasher.hash(m.chatId, ts, sender, m.body, m.occurrence)
        if (rowsBy.containsKey(h)) return h
        if (m.occurrence < 2) return null
        val first = hasher.hash(m.chatId, ts, sender, m.body, 1)
        return if (byHash[first]?.legacy == true && rowsBy.containsKey(first)) first else null
    }

    // a. Exact fingerprints first, then what BUG-35, BUG-46 and BUG-36 explain.
    for (i in 0 until n) {
        val m = messages[i]
        val row = rowFor(byHash, m, m.timestampIso, m.sender) ?: continue
        known[i] = true
        leftover.remove(row)
    }
    for (i in 0 until n) {
        if (misread.count > 0 && misread.isMisread(i)) {
            known[i] = true
            misread.rowOf(i)?.let { leftover.remove(it) }
        }
    }
    for (row in oldWording.rows) leftover.remove(row)
    for (i in 0 until n) if (oldWording.isFiled(i)) known[i] = true
    if (placeholders !== PlaceholderResult.EMPTY) {
        for (i in 0 until n) {
            if (placeholders.isFiled(i) && !known[i]) {
                known[i] = true
                placeholders.rowOf(i)?.let { leftover.remove(it) }
            }
            placeholders.captionRowOf(i)?.let { leftover.remove(it) }
        }
    }
    // A renamed sender at the very same time: that row is explained, so no shift may take it.
    val labelList = (labels + messages.map { it.sender }).distinct()
    if (leftover.isNotEmpty() && labelList.size > 1) {
        val leftoverTs = leftover.values.mapTo(HashSet()) { it.ts }
        for (i in 0 until n) {
            val m = messages[i]
            if (known[i] || oldWording.isHeld(i) || m.timestampIso !in leftoverTs) continue
            for (label in labelList) {
                if (label == m.sender) continue
                val row = rowFor(leftover, m, m.timestampIso, label) ?: continue
                leftover.remove(row)
                known[i] = true
                break
            }
        }
    }
    if (leftover.isEmpty()) return ClockShiftResult.none(mark)

    val filed = BooleanArray(n)
    val rowOf = arrayOfNulls<String>(n)
    val shifts = LinkedHashSet<Int>()
    fun take(i: Int, row: String, shiftMinutes: Int) {
        leftover.remove(row)
        filed[i] = true
        known[i] = true
        rowOf[i] = row
        shifts.add(shiftMinutes)
    }

    // True when [r]'s run stored its offset and [zone] had another one when it ran.
    fun moved(r: StateRepository.ArchivedRow): Boolean {
        val stored = r.utcOffsetMin ?: return false
        val started = StoredTime.parse(r.runStart) ?: return false
        return zone != null && offsetMinutes(zone, started) != stored
    }
    // The shifts found by b, or by c with its evidence before the mark. Only on one of these may the mark move.
    val provenShifts = LinkedHashSet<Int>()

    // b. The offset of the run says where its rows stand now.
    if (zone != null) {
        val movedRows = HashSet<String>()
        val offsets = LinkedHashSet<Int>()
        for (r in leftover.values) {
            if (!moved(r)) continue
            movedRows.add(r.hash)
            r.utcOffsetMin?.let { offsets.add(it) }
        }
        if (movedRows.isNotEmpty()) {
            for (i in 0 until n) {
                if (known[i] || oldWording.isHeld(i)) continue
                val m = messages[i]
                val present = offsetMinutes(zone, m.timestamp)
                for (offset in offsets) {
                    val later = present - offset
                    if (later == 0) continue
                    val then = storedTimeText(m.timestamp.minusMinutes(later.toLong()))
                    val row = rowFor(leftover, m, then, m.sender) ?: continue
                    if (row !in movedRows || byHash[row]?.utcOffsetMin != offset) continue
                    take(i, row, -later)
                    provenShifts.add(-later)
                    break
                }
            }
        }
    }

    // c. The messages prove the shift.
    var budgetLeft = GAP_HASH_BUDGET
    var budgetExhausted = false
    val steps = GAP_SHIFT_MAX_MINUTES / GAP_SHIFT_STEP_MINUTES
    fun rowSeconds(of: Map<String, StateRepository.ArchivedRow>): LongSet {
        val set = LongSet(of.size)
        for (r in of.values) StoredTime.parse(r.ts)?.let { set.add(seconds(it)) }
        return set
    }
    fun beforeMark(i: Int): Boolean = !mark.isNullOrEmpty() && messages[i].timestampIso < mark
    if (leftover.size >= GAP_MIN_SHIFT_EVIDENCE) {
        val rowSecs = rowSeconds(leftover)
        val hits = arrayOfNulls<MutableList<Hit>>(n)
        search@ for (i in 0 until n) {
            if (known[i] || oldWording.isHeld(i)) continue
            val m = messages[i]
            val sec = seconds(m.timestamp)
            for (k in -steps..steps) {
                if (k == 0) continue
                val t = sec + k.toLong() * GAP_SHIFT_STEP_MINUTES * 60L
                if (t !in rowSecs) continue
                if (budgetLeft-- <= 0) {
                    // This message was only partly searched, so it must not count as "fits one shift only".
                    hits[i] = null
                    budgetExhausted = true
                    break@search
                }
                val h = hasher.hash(m.chatId, storedTimeText(LocalDateTime.ofEpochSecond(t, 0, ZoneOffset.UTC)), m.sender, m.body, m.occurrence)
                if (leftover.containsKey(h)) {
                    val list = hits[i] ?: ArrayList<Hit>(2).also { hits[i] = it }
                    list.add(Hit(k * GAP_SHIFT_STEP_MINUTES, h))
                }
            }
        }
        run {
            val tried = HashSet<Int>()
            repeat(GAP_MAX_SHIFTS) {
                val byShift = HashMap<Int, MutableList<Int>>()
                for (i in 0 until n) {
                    val list = hits[i] ?: continue
                    if (known[i]) continue
                    val live = list.filter { leftover.containsKey(it.rowHash) }
                    if (live.map { it.shiftMinutes }.distinct().size != 1) continue
                    byShift.getOrPut(live[0].shiftMinutes) { ArrayList() }.add(i)
                }
                var best: Int? = null
                var bestCount = 0
                for ((s, idx) in byShift) {
                    if (s in tried || idx.size < GAP_MIN_SHIFT_EVIDENCE) continue
                    if (idx.map { messages[it].body }.distinct().size < GAP_MIN_SHIFT_TEXTS) continue
                    if (idx.size > bestCount || (idx.size == bestCount && best != null && kotlin.math.abs(s) < kotlin.math.abs(best!!))) {
                        best = s
                        bestCount = idx.size
                    }
                }
                val chosen = best ?: return@repeat
                tried.add(chosen)
                val early = byShift.getValue(chosen).filter { beforeMark(it) }
                val proven = early.size >= GAP_MIN_SHIFT_EVIDENCE && early.map { messages[it].body }.distinct().size >= GAP_MIN_SHIFT_TEXTS
                for (i in 0 until n) {
                    if (known[i] || (!proven && !beforeMark(i))) continue
                    val hit = hits[i]?.firstOrNull { it.shiftMinutes == chosen && leftover.containsKey(it.rowHash) } ?: continue
                    take(i, hit.rowHash, chosen)
                    if (proven) provenShifts.add(chosen)
                }
            }
        }
    }

    // The sorted times of [of], for "is one near?".
    fun sortedSeconds(of: Map<String, StateRepository.ArchivedRow>): LongArray = of.values.mapNotNull { r -> StoredTime.parse(r.ts)?.let { seconds(it) } }.sorted().toLongArray()
    fun near(nearSecs: LongArray, sec: Long): Boolean {
        var lo = 0
        var hi = nearSecs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (nearSecs[mid] < sec - REACH_SECONDS) lo = mid + 1 else hi = mid
        }
        return lo < nearSecs.size && nearSecs[lo] <= sec + REACH_SECONDS
    }

    // e. The mark on this export's clock.
    var markNow = mark
    val markTime = StoredTime.parse(mark)
    if (provenShifts.isNotEmpty() && markTime != null && !near(sortedSeconds(leftover), seconds(markTime))) {
        var newest: String? = null
        for (i in 0 until n) {
            if (!known[i]) continue
            val ts = messages[i].timestampIso
            if (newest == null || ts > newest) newest = ts
        }
        markNow = newest ?: mark
    }

    // d. Doubt.
    val doubt = BooleanArray(n)
    // Rows that may have moved: the offset is not known, or they were filed under another one.
    val suspect = leftover.filterValues { r -> zone == null || r.utcOffsetMin == null || StoredTime.parse(r.runStart) == null || moved(r) }
    // The others stand where their run says. They count only at a shift this export has proven.
    val settled = if (provenShifts.isEmpty()) emptyMap() else leftover.filterKeys { it !in suspect }
    if (suspect.isNotEmpty() || settled.isNotEmpty()) {
        val rowSecs = rowSeconds(suspect)
        val suspectSecs = sortedSeconds(suspect)
        val settledSecs = rowSeconds(settled)

        // True when [of] holds [m]'s text at [t], under any label. Also when the budget ends before the search does: a row
        // is at that time, so the message stays in doubt.
        fun holds(of: Map<String, StateRepository.ArchivedRow>, m: ParsedMessage, t: Long, wordings: List<Pair<String, Int>>): Boolean {
            val then = storedTimeText(LocalDateTime.ofEpochSecond(t, 0, ZoneOffset.UTC))
            for (label in labelList) {
                for ((body, occurrence) in wordings) {
                    for (copy in 1..occurrence) {
                        if (budgetLeft-- <= 0) {
                            budgetExhausted = true
                            return true
                        }
                        if (of.containsKey(hasher.hash(m.chatId, then, label, body, copy))) return true
                    }
                }
            }
            return false
        }
        for (i in 0 until n) {
            val m = messages[i]
            if (known[i] || oldWording.isHeld(i)) continue
            val ts = m.timestampIso
            if (!markNow.isNullOrEmpty() && ts < markNow) continue
            if (!cutoff.isNullOrEmpty() && ts < cutoff) continue
            val sec = seconds(m.timestamp)
            val wordings = listOf(m.body to m.occurrence) + oldWordingsOf(m)
            doubt[i] = provenShifts.any { shift ->
                val t = sec + shift * 60L
                t in settledSecs && holds(settled, m, t, wordings)
            }
            if (doubt[i] || !near(suspectSecs, sec)) continue
            for (k in -steps..steps) {
                if (k == 0) continue
                val t = sec + k.toLong() * GAP_SHIFT_STEP_MINUTES * 60L
                if (t !in rowSecs || !holds(suspect, m, t, wordings)) continue
                doubt[i] = true
                break
            }
        }
    }
    return ClockShiftResult(filed, rowOf, doubt, shifts.toList(), markNow, budgetExhausted)
}
