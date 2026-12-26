package com.chatmailsync.core.mail

import java.util.Locale

/*
 * BUG-43: exports whose date lines have dots (German), no comma (Portuguese, Brazil) or the year first (English,
 * Canada), and the words WhatsApp itself writes in such an export. Only [readChat] and what asks it knows these:
 * [detectFormat], [parseFile] and [TIMESTAMP_PATTERNS] stay the twins of the Python code.
 */

internal const val DOTTED_24H = "dotted_24h"
internal const val SLASH_NOCOMMA_24H = "slash_nocomma_24h"
internal const val ISO_24H = "iso_24h"

private val EXTRA_TIMESTAMP_PATTERNS: List<TimestampPattern> = listOf(
    TimestampPattern(DOTTED_24H, "(\\d{1,2}\\.\\d{1,2}\\.(?:\\d{4}|\\d{2})),\\s(\\d{1,2}:\\d{2})"),
    TimestampPattern(SLASH_NOCOMMA_24H, "(\\d{1,2}/\\d{1,2}/\\d{4})\\s(\\d{1,2}:\\d{2})"),
    TimestampPattern(ISO_24H, "(\\d{4}-\\d{1,2}-\\d{1,2}),\\s(\\d{1,2}:\\d{2})"),
)

/** True for the styles of this file, whose exports may hold WhatsApp's words in another language. */
internal fun isExtraStyle(formatKey: String): Boolean = EXTRA_TIMESTAMP_PATTERNS.any { it.key == formatKey }

private fun fits(line: String, pattern: TimestampPattern): Boolean {
    val m = buildLineRegex(pattern.pattern).matcher(cleanText(line))
    return m.lookingAt() && m.matches()
}

/**
 * The style of an export, from its first non-empty lines: the answer of [detectFormat], except that a style of this
 * file is taken when none of those fits, and when the FIRST line fits none of those but fits one of these (so a
 * pasted line in an older style near the top does not decide for the whole chat). When none of the older ones fits,
 * the EARLIEST line that fits a style of this file decides, not the order of the list: a chat with a pasted line in
 * another of these styles is still read in its own.
 */
internal fun detectAnyFormat(lines: List<String>): DetectedFormat? {
    val old = detectFormat(lines)
    val first = lines.firstOrNull() ?: return old
    val chosen = if (old == null) {
        lines.firstNotNullOfOrNull { l -> EXTRA_TIMESTAMP_PATTERNS.firstOrNull { fits(l, it) } }
    } else if (TIMESTAMP_PATTERNS.any { fits(first, it) }) {
        null
    } else {
        EXTRA_TIMESTAMP_PATTERNS.firstOrNull { fits(first, it) }
    }
    return if (chosen == null) old else DetectedFormat(chosen.key, buildLineRegex(chosen.pattern))
}

/** WhatsApp's own words in one language. A new language is one row in [EXPORT_WORDS]. */
private class ExportWords(
    /** After the file name, on the first line of a message with an attached file. */
    val fileAttached: String,
    /** The whole first line for a photo or file that was left out. */
    val leftOut: String,
    /** At the end of the text of an edited message. */
    val edited: String,
    /** The whole note for a message the sender deleted for everyone. */
    val deleted: String,
)

private val EXPORT_WORDS = listOf(
    // German
    ExportWords(
        "(Datei angeh\u00e4ngt)",
        "<Medien ausgeschlossen>",
        "<Diese Nachricht wurde bearbeitet.>",
        "Du hast diese Nachricht gel\u00f6scht.",
    ),
    // Portuguese (Brazil)
    ExportWords("(arquivo anexado)", "<M\u00eddia oculta>", "<Mensagem editada>", "Mensagem apagada"),
)

private const val ENGLISH_ATTACHED = "(file attached)"
private const val ENGLISH_LEFT_OUT = "<Media omitted>"
private const val ENGLISH_EDITED = "<This message was edited>"

/** The first line of a message with "file attached" and "left out" said in English; any other line as it is. */
internal fun englishFirstLine(line: String): String {
    val text = pythonStrip(line)
    for (w in EXPORT_WORDS) {
        if (text.equals(w.leftOut, ignoreCase = true)) return line.replace(text, ENGLISH_LEFT_OUT)
        val at = line.lastIndexOf(w.fileAttached, ignoreCase = true)
        if (at > 0 && line[at - 1].isWhitespace() && line.substring(0, at).isNotBlank() &&
            pythonStrip(line.substring(at + w.fileAttached.length)).isEmpty()
        ) {
            return line.substring(0, at) + ENGLISH_ATTACHED + line.substring(at + w.fileAttached.length)
        }
    }
    return line
}

/** [body] with the "edited" mark at its end said in English; any other text as it is. */
internal fun englishEditedMark(body: String): String {
    val end = body.indexOfLast { !it.isWhitespace() } + 1
    for (w in EXPORT_WORDS) {
        val at = end - w.edited.length
        if (at > 0 && body[at - 1] == ' ' && body.regionMatches(at, w.edited, 0, w.edited.length, ignoreCase = true)) {
            return body.substring(0, at) + ENGLISH_EDITED + body.substring(end)
        }
    }
    return body
}

/** True when [line], the first line of a message, is the note for a deleted message in one of these languages. */
internal fun isDeletedNoteInAnotherLanguage(line: String): Boolean {
    val form = noteForm(line)
    return EXPORT_WORDS.any { noteForm(it.deleted) == form }
}

/** What WhatsApp writes before the chat's name in the name of an export, lower case. */
private const val ENGLISH_NAME_PREFIX = "whatsapp chat with "
private val OTHER_NAME_PREFIXES = listOf("whatsapp-chat mit ", "conversa do whatsapp com ")

/** [stem] without a German or Portuguese prefix before the chat's name; null when it has none or nothing follows. */
internal fun afterOtherPrefix(stem: String): String? {
    val prefix = OTHER_NAME_PREFIXES.firstOrNull { stem.startsWith(it, ignoreCase = true) } ?: return null
    return stem.substring(prefix.length).takeIf { it.isNotBlank() }
}

/** The chat's name as the lists show it: the file name without its extension and without WhatsApp's prefix. */
fun nameWithoutExportPrefix(stem: String): String = if (stem.lowercase(Locale.ROOT).startsWith(ENGLISH_NAME_PREFIX)) {
    stem.substring(ENGLISH_NAME_PREFIX.length)
} else {
    afterOtherPrefix(stem) ?: stem
}
