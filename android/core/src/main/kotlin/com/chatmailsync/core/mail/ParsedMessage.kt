package com.chatmailsync.core.mail

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Kotlin mirror of `src/parser.ParsedMessage` (Python). Only the fields the
 * mail-transport/MIME/index code actually reads are ported here — parsing
 * itself (src/parser.py) is a separate, later phase.
 *
 * [timestamp] is naive local time, exactly like the Python dataclass — no
 * zone is attached, matching `datetime` there.
 */
data class ParsedMessage(
    val chatId: String,
    val timestamp: LocalDateTime,
    val sender: String,
    val body: String,
    val attachmentFilename: String? = null,
    /**
     * BUG-24: which identical copy this is. Within one chat, minute, sender and text the first copy
     * in the file is 1, the next 2, and so on; set by [parseFile] from the whole file. Copy 1 keeps
     * today's fingerprint exactly, so nothing already filed is sent again.
     */
    val occurrence: Int = 1,
    /** BUG-46: what version 3.0.10 made of this message, when another language's words changed it since. */
    val old: OldForm = OldForm.NONE,
) {
    /** Mirrors `timestamp.isoformat(timespec="seconds")` in Python. */
    val timestampIso: String = timestamp.format(TIMESTAMP_ISO_FORMAT)

    companion object {
        private val TIMESTAMP_ISO_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    }
}

/**
 * BUG-46: the wording version 3.0.10 filed a message under. [body] and [occurrence] are what it fingerprinted.
 * [leftOut] and [leftOutOccurrence] are, for an attached photo or file with a caption, the left-out line plus that
 * caption: what it filed when the export had media and the file was missing. [bare] and [bareOccurrence] are, for
 * a photo or file that is attached or has a caption, the left-out line alone: what it filed when the export was made
 * without media, which holds no captions. [NONE] (one shared object) when there is no old wording.
 *
 * It says nothing about what the message IS: every instance equals every other, so two readings of one message
 * stay equal, and it prints as nothing.
 */
class OldForm(
    val body: String?,
    val occurrence: Int,
    val leftOut: String?,
    val leftOutOccurrence: Int,
    val bare: String?,
    val bareOccurrence: Int,
) {
    override fun equals(other: Any?): Boolean = other is OldForm

    override fun hashCode(): Int = 0

    override fun toString(): String = ""

    companion object {
        val NONE = OldForm(null, 1, null, 1, null, 1)
    }
}
