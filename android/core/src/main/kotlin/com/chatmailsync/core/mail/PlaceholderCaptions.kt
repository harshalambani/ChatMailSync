package com.chatmailsync.core.mail

import java.util.IdentityHashMap
import java.util.Locale

/*
 * BUG-36: WhatsApp's own notes ("<Media omitted>", "This message was deleted", a missed call) and the text that
 * can sit below them. In an export WITH media, a photo or file WhatsApp could not add becomes
 *     <Media omitted>
 *     The caption of that photo
 * The caption is part of the message. Versions up to 3.0.9 dropped the whole message, and everything below it.
 *
 * This file also says which messages are already filed under ANOTHER reading of the same photo (the file was
 * attached when the chat was filed, and is left out now, or the other way round), so they are not sent again and
 * not asked about as "may already be filed".
 *
 * Pure: the caller hands in what it read. Fingerprints and times only; nothing here keeps or logs a text.
 */

private const val MEDIA_WORDS = "media|image|video|audio|sticker|document|gif"

private val LEFT_OUT_MEDIA_NOTE = Regex("^(?:<(?:$MEDIA_WORDS) omitted>|(?:$MEDIA_WORDS) omitted)$")

private val DELETED_NOTE = Regex(
    "^(?:this message was deleted(?: for everyone)?|you deleted this message(?: for everyone)?|" +
        "this message was deleted by (?:an )?admin.{0,60})$",
)

private val MISSED_CALL_NOTE = Regex("^missed (?:voice|video) call(?: at \\d{1,2}:\\d{2}(?:[ \\u00a0\\u202f]?(?:am|pm))?)?$")

/** The first line of a message as the notes are compared: cleaned, stripped, lower case, without one final full stop. */
internal fun noteForm(line: String): String = pythonStrip(cleanText(line)).lowercase(Locale.ROOT).removeSuffix(".")

/** BUG-36: [line] is a note for a photo, video, audio, sticker, document or gif that WhatsApp left out. */
internal fun isLeftOutMediaNote(line: String): Boolean = LEFT_OUT_MEDIA_NOTE.matches(noteForm(line))

/** UX-22: [line] is the note for a missed call. */
internal fun isMissedCallNote(line: String): Boolean = MISSED_CALL_NOTE.matches(noteForm(line))

/**
 * BUG-36: [line], the FIRST line of a message body, is one of WhatsApp's own notes: left-out media, a deleted
 * message, or a missed call. The whole line must be the note. This differs from the Python twin (which drops a
 * message that only CONTAINS one of [SYSTEM_BODY_PHRASES]) on purpose: that rule dropped ordinary messages such as
 * "Sorry, I had a missed video call from my sister" without a word, and the lines below a note. It drops only
 * things that are dropped today. [SYSTEM_BODY_PHRASES] itself stays as it is, the twin of config.py.
 */
internal fun isWhatsAppNote(line: String): Boolean {
    val f = noteForm(line)
    return LEFT_OUT_MEDIA_NOTE.matches(f) || DELETED_NOTE.matches(f) || MISSED_CALL_NOTE.matches(f)
}

private const val PLACEHOLDER_FIRST_LINE = "<Media omitted>"

private fun firstLineOf(body: String): String = body.substringBefore('\n')

private fun textBelow(body: String): String? {
    val i = body.indexOf('\n')
    return if (i < 0) null else body.substring(i)
}

private fun hasCaption(body: String): Boolean = textBelow(body)?.let { pythonStrip(cleanText(it)).isNotEmpty() } == true

/** A photo or file filed as a note (left-out media on the first line) with a caption below it. */
private fun isLeftOutPhotoWithCaption(m: ParsedMessage): Boolean = isLeftOutMediaNote(firstLineOf(m.body)) && hasCaption(m.body)

/** A photo or file whose first line is "<name> (file attached)", with a caption below it. */
private fun isAttachedWithCaption(m: ParsedMessage): Boolean = m.attachmentFilename != null && hasCaption(m.body)

/** The body of [m] with its first line replaced by "<Media omitted>", for a message that is attached with a caption. */
private fun leftOutFormOf(m: ParsedMessage): String = PLACEHOLDER_FIRST_LINE + textBelow(m.body)

/** True when a message of [messages] can matter here at all; a chat without any is not looked at (nothing is read or hashed). */
internal fun anyPlaceholderCandidate(messages: List<ParsedMessage>): Boolean = messages.any { isLeftOutPhotoWithCaption(it) || isAttachedWithCaption(it) }

/**
 * Which messages of one export are already filed under another reading of the same photo, and which rows of the
 * archive the photos of this export account for.
 */
internal class PlaceholderResult(
    private val flags: BooleanArray,
    private val rowHashes: Array<String?>,
    /** For an attached photo with a caption: the row of its left-out form (a caption filed as "<Media omitted>" plus caption). */
    private val captionRows: Array<String?>,
    /** The newest real time among the photos whose row was found at the exchanged day and month (d, misread chat). */
    val newestExchangedTs: String? = null,
) {
    val count: Int = flags.count { it }

    /** A left-out photo with a caption whose row (the one at its time) no message accounts for. */
    fun isFiled(i: Int): Boolean = i < flags.size && flags[i]

    /** The row message [i] is filed under, when [isFiled]. */
    fun rowOf(i: Int): String? = if (i < rowHashes.size) rowHashes[i] else null

    /** The row of the left-out form of message [i], when it is an attached photo whose caption was filed as a note. */
    fun captionRowOf(i: Int): String? = if (i < captionRows.size) captionRows[i] else null

    val hasCaptionRows: Boolean get() = captionRows.any { it != null }

    fun asPredicate(messages: List<ParsedMessage>): (ParsedMessage) -> Boolean {
        if (count == 0) return { false }
        val set = IdentityHashMap<ParsedMessage, Boolean>()
        for (i in messages.indices) if (isFiled(i)) set[messages[i]] = true
        return { m -> set.containsKey(m) }
    }

    companion object {
        val EMPTY = PlaceholderResult(BooleanArray(0), arrayOfNulls(0), arrayOfNulls(0))
    }
}

/**
 * BUG-35 and BUG-36: the mark one export is judged by. A mark that is the time of a misread row is replaced by the
 * newest right time of what is filed, the photos found at their exchanged time included.
 */
internal fun correctedMarkOf(mark: String?, misread: MisreadResult, placeholders: PlaceholderResult): String? {
    val corrected = misread.correctedMark(mark)
    val photo = placeholders.newestExchangedTs ?: return corrected
    if (mark == null || mark !in misread.wrongTimes) return corrected
    return if (corrected == null || photo > corrected) photo else corrected
}

/**
 * BUG-36, d and e. [misread] is BUG-35's answer for the same export; a row it explains is never taken again.
 *
 * One row serves one message, and exact fingerprints go first: (1) a message's own fingerprint, (2) BUG-35's
 * exchanged-date twin, (3) e below, (4) d below at the real time, (5) d at the exchanged time. d goes by time alone.
 *
 *  e. A photo attached with a caption (first line "<name> (file attached)") whose caption was filed earlier as
 *     "<Media omitted>" plus the same text: the row of that left-out form (same time, sender, text below; the copy
 *     number counted here over the messages that read as that form, in file order) is its caption's record. It is
 *     reported by [PlaceholderResult.captionRowOf] so the gap finder accounts for the row, and the photo stays a
 *     gap, a certain one.
 *  d. A left-out photo with a caption ("<Media omitted>" plus text), not filed under its own fingerprint, counts
 *     as filed when the chat has a row at exactly its time that no message of this export accounts for. Each row
 *     serves one message, in file order.
 *     In a chat with an accepted misread run, a photo (day 12 or lower) with no such row is then filed when such
 *     a row is at its time with day and month exchanged, in an accepted run ([MisreadResult.couldHaveFiled]): its
 *     photo was filed with the file, under the exchanged date. Price: a new caption is taken as filed when an
 *     unexplained row of an accepted run sits at exactly that minute.
 */
internal fun findPlaceholderMessages(
    chatId: String,
    messages: List<ParsedMessage>,
    rows: List<StateRepository.ArchivedRow>,
    misread: MisreadResult,
    oldWording: OldWordingResult = OldWordingResult.EMPTY,
): PlaceholderResult {
    if (chatId == LEGACY_CHAT_ID || rows.isEmpty() || messages.isEmpty() || !anyPlaceholderCandidate(messages)) {
        return PlaceholderResult.EMPTY
    }
    val n = messages.size
    val hasher = FastHasher()
    val byHash = HashMap<String, StateRepository.ArchivedRow>(rows.size * 2)
    for (r in rows) byHash[r.hash] = r

    fun ownFiled(m: ParsedMessage): String? {
        val h = hasher.hash(m.chatId, m.timestampIso, m.sender, m.body, m.occurrence)
        if (byHash.containsKey(h)) return h
        if (m.occurrence >= 2) {
            val h1 = hasher.hash(m.chatId, m.timestampIso, m.sender, m.body, 1)
            if (byHash[h1]?.legacy == true) return h1
        }
        return null
    }

    // Rows already accounted for, by exact fingerprints: BUG-35's twins first.
    val taken = HashSet<String>()
    for (i in 0 until n) if (misread.isMisread(i)) misread.rowOf(i)?.let { taken.add(it) }
    // BUG-46: then the rows of the old wordings, and the messages they belong to are no candidates.
    taken.addAll(oldWording.rows)
    fun hasOldRow(i: Int) = oldWording.isFiled(i) || oldWording.isHeld(i)

    // e: the copy number of a left-out form is counted over the messages that read as that form, in file order.
    val captionRows = arrayOfNulls<String>(n)
    val formCount = HashMap<String, Int>()
    for (i in 0 until n) {
        val m = messages[i]
        val attached = isAttachedWithCaption(m)
        val form: String = when {
            attached -> leftOutFormOf(m)
            isLeftOutPhotoWithCaption(m) && firstLineOf(m.body) == PLACEHOLDER_FIRST_LINE -> m.body
            else -> continue
        }
        val key = m.chatId + "\u0000" + m.timestampIso + "\u0000" + m.sender + "\u0000" + form
        val occurrence = (formCount[key] ?: 0) + 1
        formCount[key] = occurrence
        if (!attached || misread.isMisread(i) || hasOldRow(i) || ownFiled(m) != null) continue
        var h = hasher.hash(m.chatId, m.timestampIso, m.sender, form, occurrence)
        if (!byHash.containsKey(h) && occurrence >= 2) {
            val h1 = hasher.hash(m.chatId, m.timestampIso, m.sender, form, 1)
            if (byHash[h1]?.legacy == true) h = h1
        }
        if (byHash.containsKey(h) && h !in taken) {
            captionRows[i] = h
            taken.add(h)
        }
    }

    // d: candidates, and the rows at exactly their times that nothing accounts for.
    val candidates = ArrayList<Int>()
    for (i in 0 until n) {
        val m = messages[i]
        if (!isLeftOutPhotoWithCaption(m) || misread.isMisread(i) || hasOldRow(i) || ownFiled(m) != null) continue
        candidates.add(i)
    }
    val flags = BooleanArray(n)
    val rowHashes = arrayOfNulls<String>(n)
    var newestExchanged: String? = null
    if (candidates.isNotEmpty()) {
        val exchanged = HashMap<Int, String>()
        if (misread.count > 0) for (i in candidates) exchangedTimeText(messages[i])?.let { exchanged[i] = it }
        val times = HashSet<String>(exchanged.values)
        for (i in candidates) times.add(messages[i].timestampIso)
        val rowsAt = HashMap<String, MutableList<StateRepository.ArchivedRow>>()
        for (r in rows) if (r.ts in times) rowsAt.getOrPut(r.ts) { ArrayList() }.add(r)
        if (rowsAt.isNotEmpty()) {
            // A row that a message of this export owns by its own fingerprint is accounted for.
            for (j in 0 until n) {
                val m = messages[j]
                if (m.timestampIso !in rowsAt) continue
                ownFiled(m)?.let { taken.add(it) }
            }
            for (i in candidates) {
                val free = rowsAt[messages[i].timestampIso]?.firstOrNull { it.hash !in taken } ?: continue
                taken.add(free.hash)
                flags[i] = true
                rowHashes[i] = free.hash
            }
            // After every match at a real time: the exchanged one, for what is left.
            for (i in candidates) {
                val at = exchanged[i] ?: continue
                if (flags[i]) continue
                val m = messages[i]
                val free = rowsAt[at]?.firstOrNull { it.hash !in taken && misread.couldHaveFiled(it, m.timestamp) } ?: continue
                taken.add(free.hash)
                flags[i] = true
                rowHashes[i] = free.hash
                val newest = newestExchanged
                if (newest == null || m.timestampIso > newest) newestExchanged = m.timestampIso
            }
        }
    }
    val result = PlaceholderResult(flags, rowHashes, captionRows, newestExchanged)
    return if (result.count == 0 && !result.hasCaptionRows) PlaceholderResult.EMPTY else result
}
