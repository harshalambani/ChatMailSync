package com.chatmailsync.core.mail

import java.io.File
import java.time.DateTimeException
import java.time.LocalDateTime
import java.util.Locale
import java.util.regex.Pattern
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Kotlin port of `src/parser.py` (Phase 2 "parser" of the Kotlin core port —
 * see `2026-09-17-kotlin-core-fdroid-plan-and-windows-audit.md`, sections
 * D/E, which calls this "the fragile one" and lays out the specific
 * regex-flag, date-parsing and file-reading traps this file has to avoid). A
 * faithful behavioural twin of the Python module's public functions, except
 * for one deliberate, explicitly-noted divergence below: replacing
 * `dateutil.parser.parse` with a hand-rolled time-of-day parser that
 * reproduces its answers for exactly the inputs `TIMESTAMP_PATTERNS` can
 * ever hand it.
 *
 * This is the parser the app runs; `src/parser.py` is the reference it was
 * ported from.
 *
 * ## Regex flags: matching Python's Unicode-aware `\s` and `\d`
 *
 * NO regex flag or inline switch that turns on Unicode classes may be used anywhere in core or
 * app (not the Unicode-character-class flag, not its inline switch form, not the canonical-equivalence flag): Android's
 * ICU-backed regex throws IllegalArgumentException for them, the JVM and Robolectric tests run the
 * desktop engine and cannot see it, and the crash only shows on a real phone (found on the Nord).
 * `AndroidRegexSafetyTest` scans the sources and fails the build if one comes back.
 *
 * Every pattern below goes through [pyPattern] (RegexClasses.kt), which spells `\s` and `\d`
 * out as explicit classes (the engine's own Unicode-class flag is rejected by Android's ICU
 * regex), so `\s` and `\d` match the same Unicode-property characters Python's `re`
 * matches in its default (Unicode) mode:
 *  - `\s` matches exactly what Python's `str.isspace()` matches (U+0009-000D, U+001C-0020,
 *    U+0085, U+00A0, U+1680, U+2000-200A, U+2028-2029, U+202F, U+205F, U+3000). That is Unicode
 *    `White_Space` plus the four separators U+001C-001F -- critically including U+202F
 *    NARROW NO-BREAK SPACE, which iOS inserts before AM/PM in exported
 *    timestamps (`[3/4/25, 2:05:33␣PM]` where `␣` is U+202F, not U+0020).
 *    Java's plain `\s` is ASCII-only (a space, tab, newline, form feed or carriage return) and
 *    would silently fail to lock the AM/PM formats against a real iOS
 *    export. See [aNarrowNoBreakSpaceBeforeAmPmMatchesLikePython] in the
 *    test twin.
 *  - `\d` matches any Unicode decimal digit (category `Nd`) — e.g.
 *    Arabic-Indic ٠-٩, Extended Arabic-Indic/Persian ۰-۹, or
 *    Devanagari ०-९ — exactly like Python's `\d` in Unicode mode. An
 *    earlier revision of this file rewrote `\d` to the ASCII-only `[0-9]`
 *    before compiling, reasoning that real WhatsApp exports always use
 *    Western Arabic numerals for timestamps regardless of device locale;
 *    that assumption was wrong (a phone set to a locale with native-script
 *    digits substitutes them into exported timestamps too), and the
 *    ASCII-only rewrite would have silently parsed zero messages from such
 *    an export. `\d` is Unicode-aware here now, matching Python.
 *    `Integer.parseInt`/Kotlin's `String.toIntOrNull()` already convert
 *    Unicode decimal-digit strings the same way Python's `int()` does (both
 *    ultimately decode digit-by-digit via `Character.digit(c, 10)`),
 *    confirmed on JDK 17 -- so no separate digit-conversion helper is
 *    needed once the surrounding regexes accept the characters. Pinned by
 *    the `arabic_indic_digits`/`persian_digits` golden fixtures and by
 *    [aUnicodeDigitTimestampParsesLikePython] in the test twin.
 */

// ---------------------------------------------------------------------------
// Data model
// ---------------------------------------------------------------------------

/** Twin of `parser.py:extract_chat_info`'s `(chat_id, display_name)` tuple. */
data class ChatInfo(val chatId: String, val displayName: String)

/** Twin of `parser.py:_detect_format`'s `(format_key, line_re)` tuple. */
data class DetectedFormat(val formatKey: String, val lineRegex: Pattern)

/**
 * Thrown for the same conditions `parser.py:_read_chat_text` raises
 * `ValueError` for (zip-bomb guard tripped, or no `.txt` entry in the
 * archive). Twin boundary: callers that want Python's "log and skip" outcome
 * for an unparseable *timestamp* should not catch this — that is a distinct,
 * narrower failure handled inside [parseFile] itself (see
 * [TimestampParseException]).
 */
class ChatTextReadException(message: String) : IllegalArgumentException(message)

/**
 * Thrown internally when a `(date_str, time_str)` pair cannot become a valid
 * `LocalDateTime`. Twin of the `ValueError`/`OverflowError` `_parse_timestamp`
 * raises (invalid day/month, invalid hour/minute/second, or an AM/PM marker
 * paired with an hour outside 0..12 — see [parseTimeOfDay]'s KDoc for the
 * `dateutil`-pinned cases this reproduces). [parseFile] catches this the same
 * way `_build_message` catches `(ValueError, OverflowError)`: log and skip
 * that one message, never abort the file.
 */
class TimestampParseException(message: String) : RuntimeException(message)

/**
 * Sink for the two things `parser.py` logs at WARNING (a foreign-format line
 * absorbed into a continuation, and non-empty lines with nothing to attach
 * to) plus one DEBUG summary line. A plain interface rather than a logging
 * framework dependency, matching `:core`'s "stays dependency-free" stance
 * (see `Json.kt`'s KDoc) — `:app` can supply a real sink later; tests supply
 * an in-memory fake (see `RecordingParserLog` in the test twin).
 */
fun interface ParserLog {
    fun warn(message: String)
}

/** [ParserLog] that discards everything — the default for callers that do
 * not care about parse anomalies (mirrors letting Python's `log.warning`
 * go wherever the ambient logging config sends it, unobserved). */
object NoOpParserLog : ParserLog {
    override fun warn(message: String) {}
}

// ---------------------------------------------------------------------------
// Public API
// ---------------------------------------------------------------------------

/**
 * Yield [ParsedMessage]s from a WhatsApp `.txt` export file. Twin of
 * `parser.py:parse_file`.
 *
 * Auto-detects the timestamp format from the first lines of the file, then
 * locks that pattern for all subsequent lines (fast path), exactly like the
 * Python generator.
 *
 * @param filepath Path to the `.txt` export file (or a `.zip` containing one).
 * @param chatId Normalized chat identifier (from [extractChatInfo]).
 * @param dateOrder `"DMY"` or `"MDY"` to override auto-detection, or `null`
 *   to auto-resolve (twin of Python's `date_order: Optional[str] = None`).
 * @param log Receives the same two WARNING-level anomaly messages Python
 *   logs; see [ParserLog].
 */
fun parseFile(
    filepath: File,
    chatId: String,
    dateOrder: String? = null,
    log: ParserLog = NoOpParserLog,
): Sequence<ParsedMessage> = parseFileRaw(filepath, chatId, dateOrder, log, null).withOccurrences()

/**
 * BUG-35: what one export gave: the readable messages, and how many messages had a date or time that cannot be read.
 * BUG-43: [badDates] is true when the export is refused because its dates make no sense; it then has no messages and
 * every message of it counts as unreadable.
 *
 * UX-22: [noteTimes] are the times, in file order and written like [ParsedMessage.timestampIso], of the lines that are
 * only WhatsApp's note for left-out media or a deleted message. No sender and no text is kept for them.
 */
class ChatRead(
    val messages: List<ParsedMessage>,
    val unreadable: Int,
    val badDates: Boolean = false,
    val noteTimes: List<String> = emptyList(),
    val oldNotes: List<DroppedNote> = emptyList(),
)

/**
 * BUG-46: a note for left-out media or a deleted message that is dropped now, but that version 3.0.10 did not know
 * and so filed as a message: its time, sender, the wording it filed it under and the highest copy number it can
 * have filed it as (an export without media has more copies of one left-out line than an export with it).
 */
class DroppedNote(val timestampIso: String, val sender: String, val body: String, val occurrence: Int)

/** Counts messages dropped because their date or time cannot be read, and notes that the dates make no sense (BUG-43). */
internal class UnreadableCounter {
    var count = 0
    var badDates = false

    /** UX-22: see [ChatRead.noteTimes]. */
    val noteTimes = ArrayList<String>()

    /** BUG-46: see [ChatRead.oldNotes]. */
    val oldNotes = ArrayList<DroppedNote>()
}

/**
 * BUG-35: like [parseFile], but also counts the lines that would have started a message ("Sender: text",
 * not a system line) whose date or time cannot be read. The lines below such a line belong to it.
 *
 * BUG-43: an export whose dates make no sense ([datesMakeNoSense]) is refused here, and only here: [parseFile] stays
 * the twin of the Python function.
 */
fun readChat(
    filepath: File,
    chatId: String,
    dateOrder: String? = null,
    log: ParserLog = NoOpParserLog,
    nowMillis: Long = System.currentTimeMillis(),
): ChatRead {
    val counter = UnreadableCounter()
    val msgs = parseFileRaw(filepath, chatId, dateOrder, log, counter, nowMillis).withOccurrences().toList()
    if (counter.badDates) return ChatRead(emptyList(), counter.count + msgs.size, badDates = true)
    return ChatRead(msgs, counter.count, noteTimes = counter.noteTimes, oldNotes = counter.oldNotes)
}

/**
 * BUG-24: numbers identical copies. Within one chat, timestamp, sender and text the first copy in
 * the file keeps [ParsedMessage.occurrence] 1, the next gets 2, and so on. The number comes from the
 * WHOLE file, in file order, so it does not depend on which messages a run later filters out, chunks
 * or resumes. Every path that fingerprints a message reads the number from the message itself.
 */
internal fun Sequence<ParsedMessage>.withOccurrences(): Sequence<ParsedMessage> {
    val seen = HashMap<String, Int>()
    return map { m ->
        val k = seen.merge("${m.chatId}\u0000${m.timestampIso}\u0000${m.sender}\u0000${m.body}", 1, Int::plus)!!
        if (k == 1) m else m.copy(occurrence = k)
    }
}

private fun parseFileRaw(
    filepath: File,
    chatId: String,
    dateOrder: String?,
    log: ParserLog,
    counter: UnreadableCounter?,
    nowMillis: Long = System.currentTimeMillis(),
): Sequence<ParsedMessage> = sequence {
    val text = readChatText(filepath)
    val lines = pythonSplitlines(text)

    // --- Format detection ---
    val detectionLines = lines.filter { pythonStrip(it).isNotEmpty() }.take(FORMAT_DETECTION_LINES)
    // BUG-43: the other date styles are for [readChat] only (it hands in a counter); [parseFile] stays the twin.
    // BUG-48: for [readChat] the first line that starts like a date decides the style; for [parseFile] any line may.
    val detected = if (counter != null) detectAnyFormat(detectionLines) else detectFormat(detectionLines)
    if (detected == null) {
        // Twin of `log.warning("No timestamp pattern matched in %s -- skipping file", ...)`.
        log.warn("No timestamp pattern matched in ${filepath.name} -- skipping file")
        return@sequence
    }
    val (formatKey, lineRe) = detected
    // BUG-46: whose words apply is decided once for the whole export, and for [readChat] only.
    val words = if (counter != null) wordsFor(formatKey, filepath.nameWithoutExtension) { innerChatStem(filepath) } else emptyList()
    val oldCounts = OldCounts()

    // --- Date order resolution ---
    // Every line is cleaned and matched once; the result is used for the date order and for the loop below.
    val cleaned = lines.map { cleanText(it) }
    val hits = scanDateLines(cleaned, lineRe)
    val effectiveOrder = dateOrder ?: resolveDateOrderFrom(
        hits,
        formatKey,
        filepath.lastModified(),
        nowMillis,
        DateOrderRegion.current(),
    )
    if (counter != null) counter.badDates = datesMakeNoSense(hits, formatKey, effectiveOrder, nowMillis)

    // --- Line-by-line parsing ---
    var current: CurrentMessage? = null
    var continuationCount = 0
    var orphanCount = 0
    val foreignHits = linkedMapOf<String, Int>()
    val otherRes = TIMESTAMP_PATTERNS.filter { it.key != formatKey }
        .map { it.key to buildLineRegex(it.pattern) }

    for ((lineIndex, rawLine) in lines.withIndex()) {
        val line = cleaned[lineIndex]
        val hit = hits[lineIndex]

        if (hit != null) {
            // New timestamp line -- emit whatever was accumulated, then start fresh.
            // (Twin of Python's `line_re.match(line)`: matched at the start AND the
            // pattern itself is anchored with a trailing `$`, so `.matches()` after a
            // successful `.lookingAt()` reproduces Python `re.match`'s semantics for
            // this fully-anchored pattern -- see buildLineRegex.)
            current?.let { toEmit ->
                // BUG-36: a WhatsApp note with nothing but blank lines below it is dropped, as before.
                val msg = if (toEmit.isNoteOnly()) null else buildMessage(toEmit, chatId, formatKey, effectiveOrder, words, log)
                val kept = counter?.let { oldCounts.note(toEmit, msg, formatKey, effectiveOrder, it.oldNotes) } ?: msg
                if (kept != null) {
                    yield(kept)
                } else if (!toEmit.isNoteOnly()) {
                    counter?.let { it.count++ }
                }
                counter?.let { toEmit.addNoteTimeTo(it.noteTimes, formatKey, effectiveOrder) }
            }
            current = null

            val dateStr = hit.date
            val timeStr = hit.time
            val content = cleanText(line.substring(hit.contentStart, hit.contentEnd))

            // Bare system messages have no "Sender: body" structure.
            if (!content.contains(": ")) continue

            val sepIndex = content.indexOf(": ")
            val sender = content.substring(0, sepIndex)
            val written = content.substring(sepIndex + 2)
            // BUG-43: "file attached" and "left out" in another language are read as their English forms.
            val body = if (words.isEmpty()) written else englishFirstLine(written, words)
            // BUG-46: the same line as 3.0.10 read it; null when it could not, or no other language's words apply.
            val oldRows = if (words.isEmpty()) null else wordsOf3010(formatKey, dateStr)
            val oldFirst = oldRows?.let { englishFirstLine(written, it) }

            // BUG-36: a line that is one of WhatsApp's own notes ("<Media omitted>", "This message was
            // deleted", a missed call) starts a message like any other; it is dropped when emitted if
            // nothing but blank lines follows it, and kept with its caption when text follows.
            current = CurrentMessage(
                dateStr = dateStr,
                timeStr = timeStr,
                sender = pythonStrip(sender),
                bodyLines = mutableListOf(body),
                note = isWhatsAppNote(body) || isDeletedNoteInAnotherLanguage(body, words),
                oldFirst = oldFirst,
                oldRows = oldRows,
                oldNote = oldRows != null && (isWhatsAppNote(oldFirst!!) || isDeletedNoteInAnotherLanguage(oldFirst, oldRows)),
                // The left-out line of the language whose attached-file words this line ends in.
                leftOut = if (oldFirst == null || oldFirst == body) null else words.firstOrNull { written.trimEnd().endsWith(it.fileAttached, ignoreCase = true) }?.leftOut,
            )
        } else {
            // Continuation line -- append to the previous message body,
            // preserving original whitespace/blank lines.
            if (line.isNotEmpty()) {
                continuationCount++
                // A line that is a valid message line in a *different* timestamp
                // format is the strongest available evidence that this is not
                // prose: the export's shape has moved and the locked pattern no
                // longer describes it.
                for ((otherKey, otherRe) in otherRes) {
                    val om = otherRe.matcher(line)
                    if (om.lookingAt() && om.matches()) {
                        foreignHits[otherKey] = (foreignHits[otherKey] ?: 0) + 1
                        break
                    }
                }
            }

            val cur = current
            if (cur != null) {
                cur.bodyLines.add(rawLine)
            } else if (line.isNotEmpty()) {
                // Nothing to attach to, so the line is discarded outright.
                orphanCount++
            }
        }
    }

    // Emit the final accumulated message.
    current?.let { toEmit ->
        val msg = if (toEmit.isNoteOnly()) null else buildMessage(toEmit, chatId, formatKey, effectiveOrder, words, log)
        val kept = counter?.let { oldCounts.note(toEmit, msg, formatKey, effectiveOrder, it.oldNotes) } ?: msg
        if (kept != null) {
            yield(kept)
        } else if (!toEmit.isNoteOnly()) {
            counter?.let { it.count++ }
        }
        counter?.let { toEmit.addNoteTimeTo(it.noteTimes, formatKey, effectiveOrder) }
    }

    logParseAnomalies(filepath.name, formatKey, continuationCount, orphanCount, foreignHits, log)
}

private data class CurrentMessage(
    val dateStr: String,
    val timeStr: String,
    val sender: String,
    val bodyLines: MutableList<String>,
    /** BUG-36: the first line is one of WhatsApp's own notes ([isWhatsAppNote]). */
    val note: Boolean = false,
    /** BUG-46: the first line as 3.0.10 read it, the words it applied, and whether it dropped the line as a note. */
    val oldFirst: String? = null,
    val oldRows: List<ExportWords>? = null,
    val oldNote: Boolean = false,
    /** BUG-46: the left-out line of the language whose attached-file words the first line ends in. */
    val leftOut: String? = null,
) {
    /** BUG-36: a note with nothing but blank lines below it, which is not a message. */
    fun isNoteOnly(): Boolean = note && bodyLines.drop(1).all { pythonStrip(cleanText(it)).isEmpty() }

    /**
     * UX-22: adds this line's time to [times] when it is only a note for left-out media or a deleted message. A missed
     * call was never filed, so it stands for nothing. A time that cannot be read is left out.
     */
    fun addNoteTimeTo(times: MutableList<String>, formatKey: String, dateOrder: String) {
        if (!isNoteOnly() || isMissedCallNote(bodyLines[0])) return
        val t = try {
            parseTimestamp(dateStr, timeStr, formatKey, dateOrder)
        } catch (_: TimestampParseException) {
            return
        }
        times.add(ParsedMessage("", t, "", "").timestampIso)
    }
}

/**
 * BUG-46: numbers one export's messages as 3.0.10 numbered them, and notes what it filed differently. [note] is
 * called for every message and note in file order. It does nothing when no other language's words apply.
 */
private class OldCounts {
    /** Copies of one old wording, as [withOccurrences] counts them. */
    private val copies = HashMap<String, Int>()

    /** Copies of one left-out line with a caption, over the messages that are one and the attached files that would be. */
    private val leftOutCopies = HashMap<String, Int>()

    /** Copies of one left-out line alone, over every message that is that line in an export without media. */
    private val bareCopies = HashMap<String, Int>()

    fun note(current: CurrentMessage, msg: ParsedMessage?, formatKey: String, dateOrder: String, dropped: MutableList<DroppedNote>): ParsedMessage? {
        val rows = current.oldRows ?: return msg
        val below = current.bodyLines.drop(1)
        // 3.0.10 dropped it as a note too, so it filed nothing.
        if (current.oldNote && below.all { pythonStrip(cleanText(it)).isEmpty() }) return msg
        val iso = msg?.timestampIso ?: try {
            ParsedMessage("", parseTimestamp(current.dateStr, current.timeStr, formatKey, dateOrder), "", "").timestampIso
        } catch (_: TimestampParseException) {
            return msg
        }
        val joined = (listOf(current.oldFirst!!) + below).joinToString("\n")
        val body = englishEditedMark(joined, rows)
        // Read today as 3.0.10 read it: nothing to look up and nothing to count. No message that did change had the
        // same old wording, so nobody's copy number depends on this one.
        if (msg != null && body == msg.body) return msg
        val at = "$iso\u0000${current.sender}\u0000"
        if (msg == null) {
            val count = bareCopies.merge(at + body, 1, Int::plus)!!
            if (current.isNoteOnly()) dropped.add(DroppedNote(iso, current.sender, body, count))
            return null
        }
        val occurrence = copies.merge(at + body, 1, Int::plus)!!
        val rest = body.indexOf('\n').let { if (it < 0) "" else body.substring(it) }
        val captioned = pythonStrip(cleanText(rest)).isNotEmpty()
        var leftOut: String? = null
        var leftOutOccurrence = 1
        var bare: String? = null
        if (msg.attachmentFilename != null) {
            bare = current.leftOut
            if (bare != null && captioned) {
                leftOut = bare + rest
                leftOutOccurrence = leftOutCopies.merge(at + leftOut, 1, Int::plus)!!
            }
        } else if (captioned && isLeftOutMediaNote(current.bodyLines[0]) && current.oldFirst != current.bodyLines[0]) {
            // Its own old wording is the with-caption form.
            leftOutCopies.merge(at + body, 1, Int::plus)
            bare = current.oldFirst
        }
        val bareOccurrence = if (bare == null) 1 else bareCopies.merge(at + bare, 1, Int::plus)!!
        return msg.copy(old = OldForm(body, occurrence, leftOut, leftOutOccurrence, bare, bareOccurrence))
    }
}

/** BUG-46: the name, without its extension, of the text file inside a zip; null for any other file. */
internal fun innerChatStem(filepath: File): String? = tryOpenZip(filepath)?.use { zf ->
    chatTextEntryName(zf.entries().toList().map { it.name })?.let { File(it).nameWithoutExtension }
}

/** Twin of `parser.py:_log_parse_anomalies`. Counts and format names only —
 * chat content is deliberately never logged, matching the Python docstring's
 * reasoning verbatim. */
private fun logParseAnomalies(
    filename: String,
    formatKey: String,
    continuationCount: Int,
    orphanCount: Int,
    foreignHits: Map<String, Int>,
    log: ParserLog,
) {
    if (foreignHits.isNotEmpty()) {
        val total = foreignHits.values.sum()
        val detail = foreignHits.toSortedMap().entries.joinToString(", ") { (k, v) -> "$k=$v" }
        log.warn(
            "$filename: $total line(s) parse as message lines in a timestamp format " +
                "other than the locked '$formatKey' ($detail), and were absorbed into " +
                "the preceding message body. The export format may have changed.",
        )
    }
    if (orphanCount > 0) {
        log.warn(
            "$filename: $orphanCount non-empty line(s) preceded the first message " +
                "line and were discarded.",
        )
    }
    // Python's unconditional `log.debug(...continuation line(s) absorbed...)` has no
    // twin here -- [ParserLog] only carries the WARNING-level sink real callers and
    // tests care about; `continuationCount` is computed identically either way.
}

/**
 * Parse a WhatsApp export filename into (chat_id, display_name). Twin of
 * `parser.py:extract_chat_info`. Handles Android (`WhatsApp Chat with
 * Name.txt`) and iOS (`Name.txt`). Unlike the Python twin, only a short number (one to three digits)
 * in brackets at the end is dropped as a file copy; a year such as "(2024)" stays part of the name (BUG-38).
 */
fun extractChatInfo(filename: String): ChatInfo {
    val stem = pathStem(filename)

    val prefix = "whatsapp chat with "
    var displayName = if (stem.lowercase(Locale.ROOT).startsWith(prefix)) {
        stem.substring(prefix.length)
    } else {
        stem
    }

    // A chat's identity is derived from this name, so a copy that Downloads
    // renamed -- "WhatsApp Chat with Priya Nair (1).txt", which is what you get
    // when the same export arrives a second time -- used to become a second
    // chat with its own thread, and every message mailed again on top of the
    // first copy.
    val stripped = pythonStrip(TRAILING_COUNTER_RE.matcher(displayName).replaceAll(""))
    if (stripped.isNotEmpty()) {
        displayName = stripped
    }

    var chatId = asciiChatId(displayName)
    // BUG-06: a name with no ASCII letter or digit used to collapse to one shared id, so
    // different chats shared one record. Such a name now gets an id derived from the name
    // itself. Any name that already gives a non-empty id keeps it EXACTLY.
    if (chatId.isEmpty()) chatId = nameDerivedChatId(displayName)

    return ChatInfo(chatId, displayName)
}

/**
 * The name as versions up to 3.0.9 read it: without a number of any length in brackets at the end.
 * Null when the name has no such number or nothing is left without it.
 */
internal fun nameWithoutAnyCounter(displayName: String): String? {
    val matcher = ANY_TRAILING_COUNTER_RE.matcher(displayName)
    if (!matcher.find()) return null
    val stripped = pythonStrip(matcher.replaceAll(""))
    return stripped.ifEmpty { null }
}

/**
 * The ASCII part of a chat's id rule: ASCII letters and digits only, spaces collapsed to underscores.
 * Empty when the name has no ASCII letter or digit. Shared by [extractChatInfo] and the chat identity
 * check, so both read the rule from one place.
 */
internal fun asciiChatId(displayName: String): String {
    // Normalize: ASCII alphanumeric only, spaces collapsed to underscores.
    val chatId = NON_ASCII_ALNUM_RE.matcher(displayName.lowercase(Locale.ROOT)).replaceAll("")
    return WHITESPACE_RUN_RE.matcher(pythonStrip(chatId)).replaceAll("_").trim('_')
}

/** "nl_" plus 16 hex of SHA-256 over the NFC-normalised, lower-cased name. Stable and distinct per name. */
internal fun nameDerivedChatId(displayName: String): String {
    val norm = java.text.Normalizer.normalize(displayName, java.text.Normalizer.Form.NFC)
        .lowercase(Locale.ROOT)
    if (norm.isEmpty()) return LEGACY_CHAT_ID
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(norm.toByteArray(Charsets.UTF_8))
    return "nl_" + digest.take(8).joinToString("") { "%02x".format(it) }
}

private val TRAILING_COUNTER_RE: Pattern =
    pyPattern("\\s*\\([0-9]{1,3}\\)$")

/** The rule up to 3.0.9: a number of any length in brackets at the end. */
private val ANY_TRAILING_COUNTER_RE: Pattern =
    pyPattern("\\s*\\([0-9]+\\)$")
private val NON_ASCII_ALNUM_RE: Pattern =
    pyPattern("[^a-z0-9\\s]")
private val WHITESPACE_RUN_RE: Pattern =
    pyPattern("\\s+")

/**
 * Twin of `pathlib.Path(filename).stem`: the filename with its last
 * extension suffix removed (a suffix only counts when there is at least one
 * character before the final dot). Kotlin's `File.nameWithoutExtension`
 * matches this for every filename shape a WhatsApp export uses (a name, or
 * a name with a single `.txt`/`.zip` extension); it is not re-verified
 * against every pathlib edge case (a leading-dot-only filename like `.txt`),
 * since no export or test fixture ever produces one.
 */
private fun pathStem(filename: String): String = File(filename).nameWithoutExtension

// ---------------------------------------------------------------------------
// File reading (plain text or ZIP)
// ---------------------------------------------------------------------------

private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

/**
 * Return the chat text from a file, handling both plain `.txt` and ZIP
 * archives. Twin of `parser.py:_read_chat_text`.
 *
 * WhatsApp on iPhone exports a ZIP containing a `_chat.txt` (or a file named
 * after the contact). The ZIP is detected by attempting to open it as one
 * (Java's [ZipFile] validates the central directory, the same class of check
 * Python's `zipfile.is_zipfile` performs), not by file extension.
 */
fun readChatText(filepath: File): String {
    val zip = tryOpenZip(filepath)
    if (zip != null) {
        zip.use { zf ->
            // Zip-bomb guard: check total uncompressed size before reading anything.
            val entries = zf.entries().toList()
            val totalUncompressed = entries.sumOf { if (it.size >= 0) it.size else 0L }
            if (totalUncompressed > MAX_ZIP_DECOMPRESSED_BYTES) {
                throw ChatTextReadException(
                    "ZIP archive '${filepath.name}' would decompress to " +
                        "${String.format(Locale.ROOT, "%,d", totalUncompressed)} bytes, which exceeds the " +
                        "${String.format(Locale.ROOT, "%,d", MAX_ZIP_DECOMPRESSED_BYTES)}-byte safety limit.",
                )
            }
            // Prefer '_chat.txt'; fall back to the first .txt entry found.
            val target = chatTextEntryName(entries.map { it.name })
                ?: throw ChatTextReadException("ZIP archive '${filepath.name}' contains no .txt file.")
            val entry = zf.getEntry(target)
            if (entry.size > MAX_CHAT_TEXT_BYTES) throw chatTextTooLarge(filepath)
            val raw = zf.getInputStream(entry).use { readAtMost(it, MAX_CHAT_TEXT_BYTES) }
                ?: throw chatTextTooLarge(filepath)
            return decodeZipText(raw)
        }
    }
    // Plain text: twin of `filepath.read_text(encoding="utf-8-sig", errors="replace")`.
    // BUG-21: a hard stop, so a huge file is a read failure rather than an out-of-memory crash.
    if (filepath.length() > MAX_CHAT_TEXT_BYTES) throw chatTextTooLarge(filepath)
    val raw = filepath.inputStream().use { readAtMost(it, MAX_CHAT_TEXT_BYTES) }
        ?: throw chatTextTooLarge(filepath)
    return decodeUtf8SigReplace(raw)
}

/**
 * BUG-37: which entry of a ZIP is the chat text: the first `.txt` name with "_chat" in it, else
 * the first `.txt` name; null when there is none. One place for [readChatText] and the count of
 * files that no message names.
 */
internal fun chatTextEntryName(names: List<String>): String? {
    val txtNames = names.filter { it.lowercase(Locale.ROOT).endsWith(".txt") }
    return txtNames.firstOrNull { "_chat" in it.lowercase(Locale.ROOT) } ?: txtNames.firstOrNull()
}

private fun chatTextTooLarge(filepath: File) = ChatTextReadException(
    "Chat text in '${filepath.name}' is larger than the " +
        "${String.format(Locale.ROOT, "%,d", MAX_CHAT_TEXT_BYTES)}-byte limit.",
)

internal fun tryOpenZip(filepath: File): ZipFile? = try {
    ZipFile(filepath)
} catch (_: ZipException) {
    null
} catch (_: java.io.IOException) {
    null
}

/** Twin of the zip-branch decode fallback chain `("utf-8-sig", "utf-8", "latin-1")`. */
private fun decodeZipText(raw: ByteArray): String {
    val stripped = if (raw.size >= 3 && raw[0] == UTF8_BOM[0] && raw[1] == UTF8_BOM[1] && raw[2] == UTF8_BOM[2]) {
        raw.copyOfRange(3, raw.size)
    } else {
        raw
    }
    strictUtf8Decode(stripped)?.let { return it }
    strictUtf8Decode(raw)?.let { return it }
    return String(raw, Charsets.ISO_8859_1) // latin-1, never raises
}

private fun strictUtf8Decode(bytes: ByteArray): String? {
    val decoder: java.nio.charset.CharsetDecoder = Charsets.UTF_8.newDecoder()
    decoder.onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
    decoder.onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
    return try {
        decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    }
}

/**
 * Twin of `encoding="utf-8-sig", errors="replace"`: strip a leading UTF-8 BOM
 * if present, then decode as UTF-8, replacing malformed/unmappable byte
 * sequences with U+FFFD rather than raising. Python's `errors="replace"`
 * granularity (how many U+FFFD one bad multi-byte sequence becomes) is not
 * guaranteed byte-identical to the JVM decoder's here -- both produce valid,
 * readable text with a replacement marker at the bad spot, which is what a
 * genuinely corrupt/mis-encoded export needs; no test in `tests/test_parser.py`
 * exercises the exact replacement count, so this is not pinned further.
 */
private fun decodeUtf8SigReplace(raw: ByteArray): String {
    val stripped = if (raw.size >= 3 && raw[0] == UTF8_BOM[0] && raw[1] == UTF8_BOM[1] && raw[2] == UTF8_BOM[2]) {
        raw.copyOfRange(3, raw.size)
    } else {
        raw
    }
    val decoder: java.nio.charset.CharsetDecoder = Charsets.UTF_8.newDecoder()
    decoder.onMalformedInput(java.nio.charset.CodingErrorAction.REPLACE)
    decoder.onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPLACE)
    return decoder.decode(java.nio.ByteBuffer.wrap(stripped)).toString()
}

// ---------------------------------------------------------------------------
// Format detection
// ---------------------------------------------------------------------------

/**
 * Wrap a raw timestamp pattern into a full message-line regex. Twin of
 * `parser.py:_build_line_re`. The resulting pattern captures three groups:
 * (1) date_part (2) time_part (3) remainder (sender: body or system text).
 * Compiled through [pyPattern], so the `\d`s already
 * present in [TIMESTAMP_PATTERNS]'s raw pattern strings become Unicode-aware, matching Python's `re` default (Unicode) mode -- see this
 * file's top-level KDoc.
 */
fun buildLineRegex(tsPattern: String): Pattern =
    pyPattern("^$tsPattern - (.+)$")

/**
 * Return (format_key, line_regex) for the first pattern that matches any
 * line. Twin of `parser.py:_detect_format`. Patterns are tried in the
 * priority order defined in [TIMESTAMP_PATTERNS].
 */
fun detectFormat(lines: List<String>): DetectedFormat? {
    for (entry in TIMESTAMP_PATTERNS) {
        val lineRe = buildLineRegex(entry.pattern)
        for (line in lines) {
            val m = lineRe.matcher(cleanText(line))
            if (m.lookingAt() && m.matches()) {
                return DetectedFormat(entry.key, lineRe)
            }
        }
    }
    return null
}

// ---------------------------------------------------------------------------
// Date order resolution
// ---------------------------------------------------------------------------

// The date order is worked out in DateOrder.kt (BUG-35).

// ---------------------------------------------------------------------------
// Timestamp construction
// ---------------------------------------------------------------------------

// `\d` here relies on [pyPattern] (below) to match any
// Unicode decimal digit, exactly like Python's `\d` in default (Unicode)
// mode -- see this file's top-level KDoc. The AM/PM marker also accepts an
// optional trailing period after each letter ("a.m.", "P.M.", ...): real
// `TIMESTAMP_PATTERNS` output never contains periods, but `dateutil.parser`
// accepts the dotted form with the same hour semantics, so this is a
// harmless widening pinned by the `time_of_day_golden.json` sweep.
private val TIME_OF_DAY_RE: Pattern = pyPattern(
    "^(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?:\\s*([AaPp]\\.?[Mm]\\.?))?$",
)

/**
 * Hour/minute/second parsed from a `TIMESTAMP_PATTERNS` time capture group.
 * Twin of the time-of-day half of `dateutil_parser.parse(time_str.strip(),
 * default=datetime(1900, 1, 1))` in `parser.py:_parse_timestamp` -- but
 * hand-rolled instead of a general natural-language date/time library,
 * because the set of strings that can ever reach it is fully constrained by
 * [TIMESTAMP_PATTERNS]'s five capture groups: `H:MM`, `H:MM:SS`, optionally
 * followed by whitespace and a one-letter-then-M AM/PM marker.
 *
 * The AM/PM hour rule was pinned by running `dateutil.parser.parse` once
 * against the open-ended cases and recording its answers (see the plan
 * document, section D, and [parseTimeOfDayAmPmEdgeCasesMatchDateutil] in the
 * test twin for the full pinned table):
 *  - `"12:00 AM"` → 0 (dateutil), `"12:00 PM"` → 12, `"0:30 PM"` → 12 --
 *    i.e. `effectiveHour = hour % 12`, then `+ 12` if PM.
 *  - `"13:00 PM"` and `"14:05:33 PM"` both raise `dateutil.parser.ParserError`
 *    (a `ValueError` subclass) -- an AM/PM marker paired with an hour outside
 *    `0..12` is invalid, not silently reinterpreted.
 * Without an AM/PM marker, the hour is used literally (24-hour clock) and
 * must be `0..23` -- dateutil raises for `"24:00"`/`"25:00"`, reproduced here.
 * Minute and second must each be `0..59` in both cases -- dateutil raises for
 * `"9:41:60"`, reproduced here.
 */
internal fun parseTimeOfDay(raw: String): Triple<Int, Int, Int> {
    val trimmed = pythonStrip(raw)
    val m = TIME_OF_DAY_RE.matcher(trimmed)
    if (!m.matches()) {
        throw TimestampParseException("Unparseable time of day: '$raw'")
    }
    val rawHour = m.group(1).toInt()
    val minute = m.group(2).toInt()
    val second = m.group(3)?.toInt() ?: 0
    val ampm = m.group(4)?.lowercase(Locale.ROOT)

    if (minute !in 0..59) {
        throw TimestampParseException("minute must be in 0..59, not $minute: '$raw'")
    }
    if (second !in 0..59) {
        throw TimestampParseException("second must be in 0..59, not $second: '$raw'")
    }

    val hour = if (ampm != null) {
        if (rawHour !in 0..12) {
            throw TimestampParseException("hour must be in 0..12 with an AM/PM marker, not $rawHour: '$raw'")
        }
        val base = rawHour % 12
        if (ampm.startsWith("p")) base + 12 else base
    } else {
        if (rawHour !in 0..23) {
            throw TimestampParseException("hour must be in 0..23, not $rawHour: '$raw'")
        }
        rawHour
    }

    return Triple(hour, minute, second)
}

/**
 * Build a naive [LocalDateTime] from the two captured regex groups. Twin of
 * `parser.py:_parse_timestamp`. Handles 2-digit years (< 50 → 2000s, ≥ 50 →
 * 1900s); a 3-digit year value passes through unchanged, same as Python (see
 * this file's KDoc note on `_parse_timestamp`'s comment: "replicate, don't
 * fix").
 */
internal fun parseTimestamp(dateStr: String, timeStr: String, formatKey: String, dateOrder: String): LocalDateTime {
    val parts = dateParts(dateStr, formatKey)
    if (parts.size < 3) {
        throw TimestampParseException("Unexpected date string: '$dateStr'")
    }

    val a = parts[0].toIntOrNull() ?: throw TimestampParseException("Unexpected date string: '$dateStr'")
    val b = parts[1].toIntOrNull() ?: throw TimestampParseException("Unexpected date string: '$dateStr'")
    val yearRaw = parts[2].toIntOrNull() ?: throw TimestampParseException("Unexpected date string: '$dateStr'")
    val year = if (yearRaw >= 100) yearRaw else if (yearRaw < 50) 2000 + yearRaw else 1900 + yearRaw

    val (day, month) = if (dateOrder == "DMY") a to b else b to a

    // BUG-46: one style writes the time with a dot; [parseTimeOfDay] stays the twin of Python.
    val (hour, minute, second) = parseTimeOfDay(if (formatKey == SLASH_DOT_24H) timeStr.replace('.', ':') else timeStr)

    return try {
        LocalDateTime.of(year, month, day, hour, minute, second)
    } catch (e: DateTimeException) {
        throw TimestampParseException(e.message ?: "invalid date/time: $dateStr $timeStr")
    }
}

// ---------------------------------------------------------------------------
// System message filtering
// ---------------------------------------------------------------------------

/** UX-08: true if a body is a WhatsApp "media omitted" note, the whole line (BUG-36; see [isLeftOutMediaNote]). */
fun isMediaOmittedBody(body: String): Boolean = isLeftOutMediaNote(body)

/**
 * Return `true` if the body of a "sender: body" line is a system
 * notification. Twin of `parser.py:_is_system_body`. Uses
 * [SYSTEM_BODY_PHRASES] (not the combined list) so that group-event phrases
 * like `" left"` -- which only ever appear on bare system lines with no
 * colon -- cannot false-positive on a real message like "I left my charger".
 *
 * BUG-36: the parser no longer uses this (it dropped any message that only CONTAINED a phrase, and the
 * lines below it); it decides with [isWhatsAppNote]. Kept as the twin of the Python function.
 */
fun isSystemBody(body: String): Boolean {
    val bodyLower = cleanText(body).lowercase(Locale.ROOT)
    return SYSTEM_BODY_PHRASES.any { it in bodyLower }
}

// ---------------------------------------------------------------------------
// Internal helpers
// ---------------------------------------------------------------------------

/**
 * Strip the Unicode artifacts WhatsApp injects into exported text: U+200E
 * (LEFT-TO-RIGHT MARK), U+200F (RIGHT-TO-LEFT MARK), U+FEFF (BOM / ZERO
 * WIDTH NO-BREAK SPACE), U+200B (ZERO WIDTH SPACE). Twin of
 * `parser.py:_clean_text` (`str.maketrans("", "", "\u200E\u200F\uFEFF\u200B")`).
 * Written as `\u` escapes per this repo's "no literal control/invisible
 * characters in Kotlin sources" rule.
 */
fun cleanText(text: String): String {
    fun invisible(c: Char) = c == '\u200E' || c == '\u200F' || c == '\uFEFF' || c == '\u200B'
    // The same string object when there is nothing to remove: a big chat is not held twice.
    return if (text.none { invisible(it) }) text else text.filterNot { invisible(it) }
}

/**
 * Split [text] on every line-boundary character Python's `str.splitlines()`
 * recognises, with terminators removed (Python's default `keepends=False`).
 * Twin of `parser.py`'s use of `text.splitlines()` in `parse_file`. Not
 * Java's `\R`/`String.lines()`, which recognise a different (and, for `\v`
 * `\f` `\x1c`-`\x1e`, non-overlapping) boundary set -- see this file's
 * top-level KDoc and [aFormFeedIsALineBoundaryLikePython] in the test twin.
 *
 * Boundary set (from the CPython `str.splitlines` docs): `\n`, `\r`, `\r\n`
 * (counted once), `\v`/`\x0b`, `\f`/`\x0c`, `\x1c`, `\x1d`, `\x1e`, `\x85`
 * (NEL), `\u2028` (LINE SEPARATOR), `\u2029` (PARAGRAPH SEPARATOR).
 */
fun pythonSplitlines(text: String): List<String> {
    val result = mutableListOf<String>()
    val sb = StringBuilder()
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (isPythonLineBoundary(c)) {
            result.add(sb.toString())
            sb.setLength(0)
            if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') {
                i++ // \r\n counts as a single boundary
            }
        } else {
            sb.append(c)
        }
        i++
    }
    if (sb.isNotEmpty()) {
        result.add(sb.toString())
    }
    return result
}

private fun isPythonLineBoundary(c: Char): Boolean = when (c) {
    '\n', '\r', '\u000B', '\u000C', '\u001C', '\u001D', '\u001E', '\u0085', '\u2028', '\u2029' -> true
    else -> false
}

/**
 * Construct a [ParsedMessage] from an accumulated line's fields. Twin of
 * `parser.py:_build_message`. Returns `null` and logs a warning if the
 * timestamp cannot be parsed -- the message is dropped, the file keeps
 * going.
 */
private fun buildMessage(
    current: CurrentMessage,
    chatId: String,
    formatKey: String,
    dateOrder: String,
    words: List<ExportWords>,
    log: ParserLog,
): ParsedMessage? {
    val ts = try {
        parseTimestamp(current.dateStr, current.timeStr, formatKey, dateOrder)
    } catch (e: TimestampParseException) {
        log.warn(
            "Skipping message with unparseable timestamp '${current.dateStr} " +
                "${current.timeStr}': ${e.message}",
        )
        return null
    }

    val joined = current.bodyLines.joinToString("\n")
    val body = if (words.isEmpty()) joined else englishEditedMark(joined, words)

    // Detect attachment lines (Phase 2.5). The body is kept verbatim for
    // hashing stability; attachmentFilename is a separate field for the HTML
    // renderer to use.
    var attachmentFilename: String? = null
    val strippedBody = pythonStrip(body)
    for (attRe in ATTACHMENT_RES) {
        val m = attRe.matcher(strippedBody)
        if (m.matches()) {
            attachmentFilename = pythonStrip(m.group(1))
            break
        }
    }
    // BUG-14: a photo or file sent with a caption is one message whose body is
    // "<name> (file attached)" on the first line and the caption below it. The
    // whole-body match above cannot see it (the pattern ends at the body's
    // end), so read the FIRST line alone with the same patterns. Only the
    // Android form is evidenced for captions; the iOS pattern is left to the
    // whole-body rule. The body itself is untouched, so the hash is unchanged.
    if (attachmentFilename == null && strippedBody.contains('\n')) {
        val firstLine = pythonStrip(strippedBody.substringBefore('\n'))
        val m = ATTACHMENT_RES[0].matcher(firstLine)
        if (m.matches()) {
            attachmentFilename = pythonStrip(m.group(1))
        }
    }

    return ParsedMessage(
        chatId = chatId,
        timestamp = ts,
        sender = current.sender,
        body = body,
        attachmentFilename = attachmentFilename,
    )
}

/** Compiled once — twin of `parser.py`'s module-level `_ATTACHMENT_RES`
 * (`re.IGNORECASE`). */
private val ATTACHMENT_RES: List<Pattern> = ATTACHMENT_PATTERNS.map {
    pyPattern(it, Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE)
}
