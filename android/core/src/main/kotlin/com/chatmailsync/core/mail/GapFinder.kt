package com.chatmailsync.core.mail

import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/*
 * UX-19: finding the messages of an export that the app never filed, and are older than the
 * chat's newest filed message (so [filterMessages] rule 2 skips them), or sit between filed ones.
 *
 * Pure functions: no database, no mailbox, no file. The caller hands in what it read. Fingerprints
 * and times only; nothing here reads, keeps or logs a message text beyond hashing it, and nothing
 * returned carries a name or a number.
 *
 * The app cannot delete mail, so a message sent twice is the worst outcome. Every doubt therefore
 * resolves to [GapKind.MAYBE] ("may already be filed"), never to a certain gap.
 */

/** Gaps are found in steps of this many minutes: time zones and daylight saving move a clock by quarter hours. */
const val GAP_SHIFT_STEP_MINUTES = 15

/** The largest whole-chat shift tried, each way: the widest real zone difference is 26 hours (UTC-12 to UTC+14). */
const val GAP_SHIFT_MAX_MINUTES = 26 * 60

/**
 * A shift is accepted only when at least this many export messages, each of which fits exactly one shift and
 * one archived row, agree on it. A shift needs several independent confirmations: one matching line can be a
 * coincidence, and a text repeated at quarter-hour distances ("ok") fits many shifts, so it fits none uniquely.
 */
const val GAP_MIN_SHIFT_EVIDENCE = 4

/** ... and the agreeing messages must show at least this many different texts, so one repeated line cannot make a shift. */
const val GAP_MIN_SHIFT_TEXTS = 3

/** Most different shifts accepted in one chat: one zone change, two with a daylight-saving change, plus margin. */
const val GAP_MAX_SHIFTS = 4

/**
 * Archived rows still unexplained after every match, inside the export's own time span, at which something
 * drifted that was not recognised (deleted messages, an unknown rename, an odd clock). From here every
 * in-between candidate is "may already be filed". Three is deliberately below [GAP_MIN_SHIFT_EVIDENCE]: a
 * drifted stretch too short to prove a shift still leaves at least three rows behind, so it cannot pass as
 * certain. Isolated losses (one or two deleted messages) do not poison a whole chat.
 */
const val GAP_LEFTOVER_MANY = 3

/**
 * ... and in a long chat the threshold grows with it: the larger of [GAP_LEFTOVER_MANY] and this percentage of
 * the archived rows inside the export's span. A few messages deleted in WhatsApp over several years are normal in a
 * 10,000-message chat and must not turn every in-between gap into "may already be filed" (the 26-hour rule around
 * each unexplained row already covers ordinary drift). The catch-all is for odd drift that moves many rows far,
 * such as day and month swapped, where a fifth or more of the rows go unexplained; two percent leaves a wide margin
 * below that and above isolated deletions.
 */
const val GAP_LEFTOVER_PERCENT = 2

private fun ceilPercent(n: Int, percent: Int): Int = (n.toLong() * percent + 99L).div(100L).toInt()

/**
 * Most hash computations the shift search may spend in one call. The search is cheap on real chats (a time
 * pre-check discards nearly every try); this bound only matters when a chat has a message in almost every
 * minute. Running out is safe: the messages not searched yet are never matched, so their rows stay
 * unexplained and everything near them reads as "may already be filed".
 */
const val GAP_HASH_BUDGET = 600_000

enum class GapKind {
    /** Earlier than the archive's first row, and not close enough to be a drifted copy of it. */
    BEFORE,

    /** Inside the archived span (or after its last row), certainly never filed as far as the fingerprints can tell. */
    BETWEEN,

    /** May already be filed: something archived sits where it would be, or the chat has drifted. */
    MAYBE,
}

/** One message the app never filed. [answer] is the stored answer ("add" or "skip") or null while unanswered. */
class Gap(
    /** Position in the list passed to [findGaps] (file order). */
    val index: Int,
    val message: ParsedMessage,
    /** The message's fingerprint: the key its answer is stored under. */
    val hash: String,
    val kind: GapKind,
    val answer: String?,
    /** BUG-46: already in the mailbox under its old wording, without this photo or file. */
    val withoutPhoto: Boolean = false,
)

class GapReport(
    /** Every gap, in file order, answered or not. */
    val gaps: List<Gap>,
    /** Time of the archive's first and last row, or null when nothing is archived or no archived row has a usable time. */
    val archiveFirstTs: String?,
    val archiveLastTs: String?,
    /** Time of the export's first and last message. */
    val exportFirstTs: String?,
    val exportLastTs: String?,
    /** Archived rows inside the export's span that no message accounted for, after every match. */
    val leftoverRows: Int,
    /** True when [leftoverRows] reached the many-unexplained threshold ([GAP_LEFTOVER_MANY], [GAP_LEFTOVER_PERCENT]): the chat drifted in a way not recognised. */
    val drifted: Boolean,
    /** Whole-chat shifts that were accepted, in minutes, as the amount added to an export time to reach the archived time (an export 5:30 ahead gives -330). */
    val shiftsMinutes: List<Int>,
    /** Messages matched to an archived row under another known sender label. */
    val renamedMatches: Int,
    /** True when the shift search ran out of [GAP_HASH_BUDGET]. */
    val budgetExhausted: Boolean,
    /** Messages matched to an archived row whose day and month are exchanged (a file read in the other date order). Not part of [shiftsMinutes]. */
    val swappedDateMatches: Int = 0,
) {
    val open: List<Gap> get() = gaps.filter { it.answer == null }
    val approved: List<Gap> get() = gaps.filter { it.answer == StateRepository.GAP_ADD }
    fun count(kind: GapKind, openOnly: Boolean = true): Int = gaps.count { it.kind == kind && (!openOnly || it.answer == null) }

    companion object {
        val EMPTY = GapReport(emptyList(), null, null, null, null, 0, false, emptyList(), 0, false)
    }
}

private val GAP_TS_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

/** Same bytes and result as [computeMessageHash], without a format call per byte (the finder hashes tens of thousands). */
internal class FastHasher {
    private val md = MessageDigest.getInstance("SHA-256")
    private val sb = StringBuilder(128)
    private val hex = "0123456789abcdef".toCharArray()

    fun hash(chatId: String, ts: String, sender: String, body: String, occurrence: Int): String {
        sb.setLength(0)
        sb.append(chatId).append('\u0000').append(ts).append('\u0000').append(sender).append('\u0000').append(body)
        if (occurrence >= 2) sb.append('\u0000').append(occurrence)
        val d = md.digest(sb.toString().toByteArray(Charsets.UTF_8))
        val out = CharArray(d.size * 2)
        for (i in d.indices) {
            val v = d[i].toInt() and 0xff
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0f]
        }
        return String(out)
    }
}

/** A set of longs with open addressing: the shift search asks it millions of times, so no boxing. */
internal class LongSet(expected: Int) {
    private var cap = Integer.highestOneBit(maxOf(16, expected * 2)) * 2
    private var keys = LongArray(cap)
    private var used = BooleanArray(cap)
    private var size = 0

    private fun slot(k: Long): Int {
        var h = (k * -7046029254386353131L)
        h = h xor (h ushr 32)
        return (h.toInt()) and (cap - 1)
    }

    fun add(k: Long) {
        if (size * 2 >= cap) grow()
        var i = slot(k)
        while (used[i]) {
            if (keys[i] == k) return
            i = (i + 1) and (cap - 1)
        }
        used[i] = true
        keys[i] = k
        size++
    }

    operator fun contains(k: Long): Boolean {
        var i = slot(k)
        while (used[i]) {
            if (keys[i] == k) return true
            i = (i + 1) and (cap - 1)
        }
        return false
    }

    private fun grow() {
        val oldK = keys
        val oldU = used
        cap *= 2
        keys = LongArray(cap)
        used = BooleanArray(cap)
        size = 0
        for (i in oldK.indices) if (oldU[i]) add(oldK[i])
    }
}

private fun epoch(ts: String): Long? = try {
    LocalDateTime.parse(ts).toEpochSecond(ZoneOffset.UTC)
} catch (_: Exception) {
    null
}

private fun isoOf(epochSecond: Long): String = LocalDateTime.ofEpochSecond(epochSecond, 0, ZoneOffset.UTC).format(GAP_TS_FORMAT)

private class Hit(val shiftMinutes: Int, val rowHash: String)

/**
 * The messages of [messages] that the app never filed although rule 2 of [filterMessages] skips them.
 *
 * Inputs are everything the caller read: the parsed [messages] (file order), the chat's archived [rows],
 * the chat's known sender [labels], the dedup [baseline] (the mark rule 2 compares with), the effective
 * [cutoff], and the stored [answers] (fingerprint to "add" or "skip").
 *
 * A candidate is a message that is older than [baseline], is not filed (by the same test as
 * [StateRepository.isMessageFiled]) and is not before the cutoff. Messages before the cutoff are never
 * counted. Then, in order:
 *  a. Every archived row is "accounted for" when an export message has its fingerprint. A row filed before
 *     copies were numbered stands for all its copies.
 *  b. A candidate that fits a still-unaccounted row under ANOTHER known sender label is that filed message,
 *     renamed. Unlike [matchedOldHashes] this also covers a label that was renamed earlier and has since been
 *     recorded as the chat's own.
 *  c. Whole-chat clock shifts in [GAP_SHIFT_STEP_MINUTES] steps up to [GAP_SHIFT_MAX_MINUTES] each way: an
 *     export made abroad carries every time in the phone's current zone. A shift counts only on strong
 *     evidence ([GAP_MIN_SHIFT_EVIDENCE], [GAP_MIN_SHIFT_TEXTS], each message fitting one shift only).
 *  d. Whatever b and c matched is filed, not a gap.
 *     Before e, each of [noteTimes] (a left-out or deleted line, UX-22) accounts for at most one still-unaccounted row
 *     at exactly its time. It files no message and offers none; the row just stops putting others in doubt.
 *     A row whose minute holds a message that is still open is not taken: that message may be its text, edited since.
 *  e. A remaining candidate is [GapKind.MAYBE] when a still-unaccounted row sits in its minute, or an
 *     already-filed message with the same sender, minute and text exists (identical copies cannot be told
 *     apart by time). When any unaccounted row remains inside the export's span, every candidate within
 *     26 hours of it is MAYBE, even for a single row; when [GAP_LEFTOVER_MANY] or more remain, every
 *     candidate from 26 hours before the archive's first row onward is MAYBE.
 *  f. The rest are certain: [GapKind.BEFORE] when earlier than the archive's first row, otherwise [GapKind.BETWEEN].
 *
 * SEC-30: an archived row whose time is unusable (empty, short, not a real date; [StoredTime]) never fails the finder.
 * It still accounts for its message by fingerprint (step a). If it stays unaccounted for, its time is unknown, so every
 * candidate is [GapKind.MAYBE], never certain. It never sets the archive's first or last time (all rows unusable: null).
 *
 * Nothing is offered for [LEGACY_CHAT_ID] (several chats share that record), for a chat with nothing archived,
 * or without a [baseline] (a first sync: there is nothing older than a mark).
 */
internal fun findGaps(
    chatId: String,
    messages: List<ParsedMessage>,
    rows: List<StateRepository.ArchivedRow>,
    labels: Collection<String>,
    baseline: String?,
    cutoff: String?,
    answers: Map<String, String> = emptyMap(),
    /** BUG-35: messages already filed under the exchanged date (see [findMisreadMessages]); they count as filed. */
    misread: MisreadResult = MisreadResult.EMPTY,
    /** BUG-36: photos filed under another reading (a left-out photo whose caption row exists), and rows that attached photos account for. */
    placeholders: PlaceholderResult = PlaceholderResult.EMPTY,
    /** UX-22: the times of the export's left-out and deleted lines ([ChatRead.noteTimes]). */
    noteTimes: List<String> = emptyList(),
    oldWording: OldWordingResult = OldWordingResult.EMPTY,
): GapReport {
    if (chatId == LEGACY_CHAT_ID || rows.isEmpty() || messages.isEmpty()) return GapReport.EMPTY
    // BUG-46: a held photo is asked about wherever it stands, also when there is no mark.
    if (baseline.isNullOrEmpty() && !oldWording.hasHeld) return GapReport.EMPTY

    val hasher = FastHasher()
    val byHash = HashMap<String, StateRepository.ArchivedRow>(rows.size * 2)
    for (r in rows) byHash[r.hash] = r
    val n = messages.size
    val filed = BooleanArray(n)
    val ownHash = arrayOfNulls<String>(n)

    // a. Account for archived rows.
    val leftover = HashMap<String, StateRepository.ArchivedRow>(byHash)
    for (i in 0 until n) {
        val m = messages[i]
        val h = hasher.hash(m.chatId, m.timestampIso, m.sender, m.body, m.occurrence)
        ownHash[i] = h
        if (byHash.containsKey(h)) {
            filed[i] = true
            leftover.remove(h)
        } else if (m.occurrence >= 2) {
            val h1 = hasher.hash(m.chatId, m.timestampIso, m.sender, m.body, 1)
            if (byHash[h1]?.legacy == true) {
                filed[i] = true
                leftover.remove(h1)
            }
        }
    }

    // a2. BUG-35: a message filed under the exchanged date is filed, and its row is accounted for. Step b2 stays for what is left.
    var swappedMatches = 0
    if (misread.count > 0) {
        for (i in 0 until n) {
            if (!misread.isMisread(i) || filed[i]) continue
            filed[i] = true
            misread.rowOf(i)?.let { leftover.remove(it) }
            swappedMatches++
        }
    }

    // a2b. BUG-46: a text filed under its old wording is filed. Every old-wording row is accounted for, a held photo's too.
    for (row in oldWording.rows) leftover.remove(row)
    for (i in 0 until n) if (oldWording.isFiled(i)) filed[i] = true

    // a3. BUG-36: a left-out photo whose caption row is in the archive is filed (d); the row of an attached photo's left-out form is
    // accounted for, and that photo stays a gap (e). Exact fingerprints and BUG-35's twins went first, so no row serves two messages.
    if (placeholders !== PlaceholderResult.EMPTY) {
        for (i in 0 until n) {
            if (placeholders.isFiled(i) && !filed[i]) {
                filed[i] = true
                placeholders.rowOf(i)?.let { leftover.remove(it) }
            }
            placeholders.captionRowOf(i)?.let { leftover.remove(it) }
        }
    }

    fun isCandidate(i: Int): Boolean {
        if (filed[i]) return false
        val ts = messages[i].timestampIso
        // BUG-46: a held photo is a candidate at and after the mark too.
        if (!oldWording.isHeld(i) && (baseline.isNullOrEmpty() || ts >= baseline)) return false
        if (!cutoff.isNullOrEmpty() && ts < cutoff) return false
        return true
    }

    // What the finder still has to explain: a held photo is explained, its row is known.
    fun isUnexplained(i: Int): Boolean = isCandidate(i) && !oldWording.isHeld(i)

    // b. A renamed sender, against rows that are still unaccounted for.
    var renamed = 0
    val labelList = (labels + messages.map { it.sender }).distinct()
    if (leftover.isNotEmpty() && labelList.size > 1) {
        val leftoverTs = HashSet<String>(leftover.size * 2)
        for (r in leftover.values) leftoverTs.add(r.ts)
        for (i in 0 until n) {
            if (!isUnexplained(i)) continue
            val m = messages[i]
            if (m.timestampIso !in leftoverTs) continue
            for (label in labelList) {
                if (label == m.sender) continue
                val h = hasher.hash(m.chatId, m.timestampIso, label, m.body, m.occurrence)
                if (leftover.remove(h) != null) {
                    filed[i] = true
                    renamed++
                    break
                }
                if (m.occurrence >= 2) {
                    val h1 = hasher.hash(m.chatId, m.timestampIso, label, m.body, 1)
                    if (byHash[h1]?.legacy == true) {
                        leftover.remove(h1)
                        filed[i] = true
                        renamed++
                        break
                    }
                }
            }
        }
    }

    // b2. A day and month exchanged: a file whose dates all have a day of 12 or lower is read in ONE order for the whole file, so the
    // archive may hold it the other way round (or this export may be the misread one). Needs the same evidence as a time shift.
    val swapMaybe = HashSet<Int>()
    if (leftover.isNotEmpty()) {
        val rowSecs2 = LongSet(leftover.size)
        for (r in leftover.values) epoch(r.ts)?.let { rowSecs2.add(it) }
        val found = ArrayList<IntArray>()
        val foundHash = ArrayList<String>()
        for (i in 0 until n) {
            if (!isUnexplained(i)) continue
            val m = messages[i]
            val t = m.timestamp
            if (t.dayOfMonth > 12 || t.dayOfMonth == t.monthValue) continue
            val swapped = try {
                t.withMonth(1).withDayOfMonth(1).withMonth(t.dayOfMonth).withDayOfMonth(t.monthValue)
            } catch (_: Exception) {
                continue
            }
            if (swapped.toEpochSecond(ZoneOffset.UTC) !in rowSecs2) continue
            val iso = swapped.format(GAP_TS_FORMAT)
            var h = hasher.hash(m.chatId, iso, m.sender, m.body, m.occurrence)
            if (!leftover.containsKey(h) && m.occurrence >= 2) {
                val h1 = hasher.hash(m.chatId, iso, m.sender, m.body, 1)
                h = if (byHash[h1]?.legacy == true && leftover.containsKey(h1)) h1 else h
            }
            if (leftover.containsKey(h)) {
                found.add(intArrayOf(i))
                foundHash.add(h)
            }
        }
        val enough = found.size >= GAP_MIN_SHIFT_EVIDENCE &&
            found.map { messages[it[0]].body }.distinct().size >= GAP_MIN_SHIFT_TEXTS
        for (k in found.indices) {
            val i = found[k][0]
            if (enough) {
                if (leftover.remove(foundHash[k]) != null) {
                    filed[i] = true
                    swappedMatches++
                }
            } else {
                swapMaybe.add(i)
            }
        }
    }

    // c. Whole-chat time shifts.
    val shifts = ArrayList<Int>()
    var budgetLeft = GAP_HASH_BUDGET
    var budgetExhausted = false
    if (leftover.size >= GAP_MIN_SHIFT_EVIDENCE) {
        val rowSecs = LongSet(leftover.size)
        for (r in leftover.values) epoch(r.ts)?.let { rowSecs.add(it) }
        val hits = arrayOfNulls<MutableList<Hit>>(n)
        val steps = GAP_SHIFT_MAX_MINUTES / GAP_SHIFT_STEP_MINUTES
        search@ for (i in 0 until n) {
            if (filed[i] || oldWording.isHeld(i)) continue
            val m = messages[i]
            val sec = m.timestamp.toEpochSecond(ZoneOffset.UTC)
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
                val h = hasher.hash(m.chatId, isoOf(t), m.sender, m.body, m.occurrence)
                if (leftover.containsKey(h)) {
                    val list = hits[i] ?: ArrayList<Hit>(2).also { hits[i] = it }
                    list.add(Hit(k * GAP_SHIFT_STEP_MINUTES, h))
                }
            }
        }
        run {
            repeat(GAP_MAX_SHIFTS) {
                val byShift = HashMap<Int, MutableList<Int>>()
                for (i in 0 until n) {
                    val list = hits[i] ?: continue
                    if (filed[i]) continue
                    val live = list.filter { leftover.containsKey(it.rowHash) }
                    if (live.map { it.shiftMinutes }.distinct().size != 1) continue
                    byShift.getOrPut(live[0].shiftMinutes) { ArrayList() }.add(i)
                }
                var best: Int? = null
                var bestCount = 0
                for ((s, idx) in byShift) {
                    if (idx.size < GAP_MIN_SHIFT_EVIDENCE) continue
                    if (idx.map { messages[it].body }.distinct().size < GAP_MIN_SHIFT_TEXTS) continue
                    if (idx.size > bestCount || (idx.size == bestCount && best != null && kotlin.math.abs(s) < kotlin.math.abs(best!!))) {
                        best = s
                        bestCount = idx.size
                    }
                }
                val chosen = best ?: return@repeat
                for (i in 0 until n) {
                    if (filed[i]) continue
                    val hit = hits[i]?.firstOrNull { it.shiftMinutes == chosen && leftover.containsKey(it.rowHash) } ?: continue
                    leftover.remove(hit.rowHash)
                    filed[i] = true
                }
                shifts.add(chosen)
            }
        }
    }

    // UX-22: a note stands where a filed message was (its file was left out, or it was deleted since). Each note
    // accounts for at most one row still unexplained at exactly its time. No message becomes filed by this and none
    // becomes a gap: it only takes away doubt. It comes after c, so it takes no row that a shifted copy explains.
    // A row in the minute of a still-open message stays: that message may be the row's text, edited since.
    val openMinutes = HashSet<String>()
    for (i in 0 until n) if (isUnexplained(i)) openMinutes.add(messages[i].timestampIso.take(16))
    // BUG-46: a note whose old row was found has had its row already.
    accountForNotes(leftover, oldWording.noteTimesLeft(noteTimes), openMinutes)

    // d is the bookkeeping above: matched messages are filed. e and f classify what is left.
    var exportFirst = messages[0].timestampIso
    var exportLast = exportFirst
    for (m in messages) {
        if (m.timestampIso < exportFirst) exportFirst = m.timestampIso
        if (m.timestampIso > exportLast) exportLast = m.timestampIso
    }
    // SEC-30: only rows with a usable time set the archive's first and last time or count for the span.
    var archiveFirstOrNull: String? = null
    var archiveLast: String? = null
    for (r in rows) {
        if (!StoredTime.isUsable(r.ts)) continue
        if (archiveFirstOrNull == null || r.ts < archiveFirstOrNull) archiveFirstOrNull = r.ts
        if (archiveLast == null || r.ts > archiveLast) archiveLast = r.ts
    }
    val archiveFirst: String = archiveFirstOrNull ?: ""
    val unknownTimeLeft = leftover.values.any { !StoredTime.isUsable(it.ts) }
    val leftoverInSpan = leftover.values.count { StoredTime.isUsable(it.ts) && it.ts >= exportFirst && it.ts <= exportLast }
    val archivedInSpan = rows.count { StoredTime.isUsable(it.ts) && it.ts >= exportFirst && it.ts <= exportLast }
    val drifted = leftoverInSpan >= maxOf(GAP_LEFTOVER_MANY, ceilPercent(archivedInSpan, GAP_LEFTOVER_PERCENT))
    val nearStart: String? = try {
        LocalDateTime.parse(archiveFirst).minusMinutes(GAP_SHIFT_MAX_MINUTES.toLong()).format(GAP_TS_FORMAT)
    } catch (_: Exception) {
        null
    }
    // Any single unexplained row, inside or outside the export's span, puts every candidate within 26 hours of it in doubt.
    // Rows just outside the span count too (an export shifted back lies wholly before its own rows).
    val nearSecs = leftover.values.mapNotNull { epoch(it.ts) }.sorted().toLongArray()
    val reach = GAP_SHIFT_MAX_MINUTES * 60L
    fun nearUnexplained(ts: String): Boolean {
        if (nearSecs.isEmpty()) return false
        val sec = epoch(ts) ?: return true
        var lo = 0
        var hi = nearSecs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (nearSecs[mid] < sec - reach) lo = mid + 1 else hi = mid
        }
        return lo < nearSecs.size && nearSecs[lo] <= sec + reach
    }

    // A date swap together with a time shift is not recognised (neither step matches it). When every date of the export, or every
    // unexplained row, has a day of 12 or lower, a swap is possible, so a candidate lying near an unexplained row WITH ITS DAY AND
    // MONTH EXCHANGED is in doubt (the rows are swapped, not the candidate, so a shift across midnight still lines up).
    fun dayOf(ts: String): Int = if (ts.length < 10) 99 else ts.substring(8, 10).toIntOrNull() ?: 99
    val swapPossible = leftover.isNotEmpty() &&
        (messages.all { it.timestamp.dayOfMonth <= 12 } || leftover.values.all { dayOf(it.ts) <= 12 })
    val swappedSecs: LongArray = if (!swapPossible) {
        LongArray(0)
    } else {
        leftover.values.mapNotNull { r ->
            val t = try {
                LocalDateTime.parse(r.ts)
            } catch (_: Exception) {
                null
            }
            if (t == null || t.dayOfMonth > 12 || t.dayOfMonth == t.monthValue) {
                null
            } else {
                t.withMonth(1).withDayOfMonth(1).withMonth(t.dayOfMonth).withDayOfMonth(t.monthValue).toEpochSecond(ZoneOffset.UTC)
            }
        }.sorted().toLongArray()
    }
    fun swappedNearUnexplained(m: ParsedMessage): Boolean {
        if (swappedSecs.isEmpty() || m.timestamp.dayOfMonth > 12) return false
        val sec = m.timestamp.toEpochSecond(ZoneOffset.UTC)
        var lo = 0
        var hi = swappedSecs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (swappedSecs[mid] < sec - reach) lo = mid + 1 else hi = mid
        }
        return lo < swappedSecs.size && swappedSecs[lo] <= sec + reach
    }
    val leftoverMinutes = HashSet<String>()
    for (r in leftover.values) leftoverMinutes.add(r.ts.take(16))
    var filedKeys: HashSet<String>? = null

    val out = ArrayList<Gap>()
    for (i in 0 until n) {
        if (!isCandidate(i)) continue
        val m = messages[i]
        val ts = m.timestampIso
        val keys = filedKeys ?: HashSet<String>().also { set ->
            for (j in 0 until n) {
                if (filed[j]) set.add(messages[j].timestampIso.take(16) + "\u0000" + messages[j].sender + "\u0000" + messages[j].body)
            }
            filedKeys = set
        }
        val held = oldWording.isHeld(i)
        // A held message without a file is a caption: what is missing is its text, not a photo.
        val withoutPhoto = held && m.attachmentFilename != null
        val kind = when {
            // BUG-46: never "may already be filed": the old row says what the mailbox has, and it lacks this.
            held -> if (ts < archiveFirst) GapKind.BEFORE else GapKind.BETWEEN
            i in swapMaybe -> GapKind.MAYBE
            unknownTimeLeft -> GapKind.MAYBE
            ts.take(16) in leftoverMinutes -> GapKind.MAYBE
            (ts.take(16) + "\u0000" + m.sender + "\u0000" + m.body) in keys -> GapKind.MAYBE
            drifted && (nearStart == null || ts >= nearStart) -> GapKind.MAYBE
            nearUnexplained(ts) -> GapKind.MAYBE
            swappedNearUnexplained(m) -> GapKind.MAYBE
            ts < archiveFirst -> GapKind.BEFORE
            else -> GapKind.BETWEEN
        }
        val h = ownHash[i]!!
        out.add(Gap(i, m, h, kind, answers[h], withoutPhoto))
    }
    return GapReport(
        out, archiveFirstOrNull, archiveLast, exportFirst, exportLast,
        leftoverInSpan, drifted, shifts, renamed, budgetExhausted, swappedMatches,
    )
}

/** UX-22: removes from [leftover] at most one row per note, at exactly the note's time and outside [openMinutes]. */
private fun accountForNotes(
    leftover: MutableMap<String, StateRepository.ArchivedRow>,
    noteTimes: List<String>,
    openMinutes: Set<String>,
) {
    if (noteTimes.isEmpty()) return
    val waiting = HashMap<String, Int>()
    for (t in noteTimes) waiting.merge(t, 1, Int::plus)
    val rows = leftover.values.iterator()
    while (rows.hasNext()) {
        val ts = rows.next().ts
        if (ts.take(16) in openMinutes) continue
        val count = waiting[ts] ?: continue
        if (count == 0) continue
        waiting[ts] = count - 1
        rows.remove()
    }
}
