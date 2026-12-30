package com.chatmailsync.core.mail

import java.util.Locale
import java.util.regex.Pattern

/*
 * BUG-43, BUG-46: exports whose date lines have dots (German, Turkish), no comma (Portuguese, Brazil, and others),
 * hyphens with a short year (Telugu), an Arabic comma or the year first, and the words WhatsApp itself writes in such
 * an export. Only [readChat] and what asks it knows these:
 * [detectFormat], [parseFile] and [TIMESTAMP_PATTERNS] stay the twins of the Python code.
 */

internal const val DOTTED_24H = "dotted_24h"
internal const val SLASH_NOCOMMA_24H = "slash_nocomma_24h"
internal const val ISO_24H = "iso_24h"
internal const val SLASH_DOT_24H = "slash_dot_24h"
internal const val DOTTED_NOCOMMA_24H = "dotted_nocomma_24h"
internal const val HYPHEN_SHORT_24H = "hyphen_short_24h"
internal const val ARABIC_COMMA_24H = "arabic_comma_24h"
internal const val YEAR_SLASH_24H = "year_slash_24h"

internal val EXTRA_TIMESTAMP_PATTERNS: List<TimestampPattern> = listOf(
    TimestampPattern(DOTTED_24H, "(\\d{1,2}\\.\\d{1,2}\\.(?:\\d{4}|\\d{2})),\\s(\\d{1,2}:\\d{2})"),
    TimestampPattern(SLASH_NOCOMMA_24H, "(\\d{1,2}/\\d{1,2}/(?:\\d{4}|\\d{2}))\\s(\\d{1,2}:\\d{2})"),
    TimestampPattern(ISO_24H, "(\\d{4}-\\d{1,2}-\\d{1,2}),\\s(\\d{1,2}:\\d{2})"),
    TimestampPattern(SLASH_DOT_24H, "(\\d{1,2}/\\d{1,2}/(?:\\d{4}|\\d{2}))\\s(\\d{1,2}\\.\\d{2})"),
    TimestampPattern(DOTTED_NOCOMMA_24H, "(\\d{1,2}\\.\\d{1,2}\\.\\d{4})\\s(\\d{1,2}:\\d{2})"),
    TimestampPattern(HYPHEN_SHORT_24H, "(\\d{1,2}-\\d{1,2}-\\d{2})\\s(\\d{1,2}:\\d{2})"),
    TimestampPattern(ARABIC_COMMA_24H, "(\\d{1,2}/\\d{1,2}/\\d{4})\u060c\\s(\\d{1,2}:\\d{2})"),
    TimestampPattern(YEAR_SLASH_24H, "(\\d{4}/\\d{1,2}/\\d{1,2})\\s(\\d{1,2}:\\d{2})"),
)

/** The line patterns of this file, compiled once. */
private val EXTRA_LINE_REGEXES = EXTRA_TIMESTAMP_PATTERNS.map { DetectedFormat(it.key, buildLineRegex(it.pattern)) }

/** True for the styles of this file, whose exports may hold WhatsApp's words in another language. */
internal fun isExtraStyle(formatKey: String): Boolean = EXTRA_TIMESTAMP_PATTERNS.any { it.key == formatKey }

private fun fits(line: String, lineRe: Pattern): Boolean {
    val m = lineRe.matcher(cleanText(line))
    return m.lookingAt() && m.matches()
}

/**
 * The start of a line that starts like a date, in a style the app knows or not: "25/11/26", "[14/03/25",
 * "2026. 12. 25". Three numbers, as every date form has: "10-15 people" or "1,500 rupees" is not one.
 */
internal val DATE_LIKE_START: Pattern = pyPattern("^\\[?\\d{1,4}[^\\d\\s]{1,3}\\s?\\d{1,2}[^\\d\\s]{1,3}\\s?\\d{1,4}")

/**
 * The style of an export, from its first non-empty lines. The FIRST of them that starts like a date decides, and no
 * other line does (BUG-48): WhatsApp writes every message under its date, so a line pasted into a message further down
 * never says how the chat's dates are written. That line gives the style of [detectFormat], or else one of this file;
 * when it fits neither, or no line starts like a date, the answer is null and nothing of the export is read.
 */
internal fun detectAnyFormat(lines: List<String>): DetectedFormat? {
    val first = lines.firstOrNull { DATE_LIKE_START.matcher(cleanText(it)).lookingAt() } ?: return null
    return detectFormat(listOf(first)) ?: EXTRA_LINE_REGEXES.firstOrNull { fits(first, it.lineRegex) }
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
    /** True when [fileAttached] follows the file name at once. */
    val noBlankBeforeAttached: Boolean = false,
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
    // Spanish (Mexico)
    ExportWords(
        "(archivo adjunto)",
        "<Multimedia omitido>",
        "<Se edit\u00f3 este mensaje.>",
        "Eliminaste este mensaje.",
    ),
    // Indonesian
    ExportWords(
        "(file terlampir)",
        "<Media tidak disertakan>",
        "<Pesan ini diedit>",
        "Anda menghapus pesan ini",
    ),
    // Turkish
    ExportWords(
        "(dosya ekli)",
        "<Medya dahil edilmedi>",
        "<Bu mesaj d\u00fczenlendi>",
        "Bu mesaj\u0131 sildiniz",
    ),
    // Arabic (Egypt)
    ExportWords(
        "(\u0627\u0644\u0645\u0644\u0641 \u0645\u0631\u0641\u0642)",
        "<\u062a\u0645 \u0627\u0633\u062a\u0628\u0639\u0627\u062f \u0627\u0644\u0648\u0633\u0627\u0626\u0637>",
        "<\u062a\u0645 \u062a\u0639\u062f\u064a\u0644 \u0647\u0630\u0647 \u0627\u0644\u0631\u0633\u0627\u0644\u0629>",
        "\u200f\u0644\u0642\u062f \u062d\u0630\u0641\u062a \u0623\u0646\u062a \u0647\u0630\u0647 \u0627\u0644\u0631\u0633\u0627\u0644\u0629",
    ),
    // Gujarati
    ExportWords(
        "(\u0aab\u0abe\u0a87\u0ab2 \u0a9c\u0acb\u0aa1\u0abe\u0aaf\u0ac7\u0ab2)",
        "<\u0aae\u0abf\u0aa1\u0abf\u0aaf\u0abe \u0a9b\u0acb\u0aa1\u0ac0 \u0aae\u0ac2\u0a95\u0abe\u0aaf\u0ac1\u0a82>",
        "<\u0a86 \u0aae\u0ac7\u0ab8\u0ac7\u0a9c\u0aae\u0abe\u0a82 \u0aab\u0ac7\u0ab0\u0aab\u0abe\u0ab0 \u0a95\u0ab0\u0acd\u0aaf\u0acb \u0ab9\u0aa4\u0acb>",
        "\u0aa4\u0aae\u0ac7 \u0a86 \u0aae\u0ac7\u0ab8\u0ac7\u0a9c \u0aa1\u0abf\u0ab2\u0ac0\u0a9f \u0a95\u0ab0\u0acd\u0aaf\u0acb",
    ),
    // Telugu
    ExportWords(
        "(\u0c2b\u0c48\u0c32\u0c4d \u0c1c\u0c4b\u0c21\u0c3f\u0c02\u0c1a\u0c2c\u0c21\u0c3f\u0c28\u0c26\u0c3f)",
        "<\u0c2e\u0c40\u0c21\u0c3f\u0c2f\u0c3e \u0c35\u0c3f\u0c38\u0c4d\u0c2e\u0c30\u0c3f\u0c02\u0c1a\u0c2c\u0c21\u0c3f\u0c02\u0c26\u0c3f>",
        "<\u0c08 \u0c2e\u0c46\u0c38\u0c47\u0c1c\u0c4d \u0c0e\u0c21\u0c3f\u0c1f\u0c4d \u0c1a\u0c47\u0c2f\u0c2c\u0c21\u0c3f\u0c02\u0c26\u0c3f>",
        "\u0c2e\u0c40\u0c30\u0c41 \u0c08 \u0c2e\u0c46\u0c38\u0c47\u0c1c\u0c4d\u200c\u0c28\u0c41 \u0c24\u0c4a\u0c32\u0c17\u0c3f\u0c02\u0c1a\u0c3e\u0c30\u0c41",
    ),
    // Bengali
    ExportWords(
        "(\u09ab\u09be\u0987\u09b2 \u0985\u09cd\u09af\u09be\u099f\u09be\u099a \u0995\u09b0\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7)",
        "<\u09ae\u09bf\u09a1\u09bf\u09af\u09bc\u09be \u09ac\u09be\u09a6 \u09a6\u09c7\u0993\u09af\u09bc\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7>",
        "<\u098f\u0987 \u09ae\u09c7\u09b8\u09c7\u099c\u099f\u09bf \u098f\u09a1\u09bf\u099f \u0995\u09b0\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7>",
        "\u0986\u09aa\u09a8\u09bf \u098f\u0987 \u09ae\u09c7\u09b8\u09c7\u099c\u099f\u09bf \u09ac\u09be\u09a6 \u09a6\u09bf\u09af\u09bc\u09c7\u099b\u09c7\u09a8",
    ),
    // Chinese (simplified)
    ExportWords(
        "(\u6587\u4ef6\u9644\u4ef6)",
        "<\u7701\u7565\u5f71\u97f3\u5185\u5bb9>",
        "<\u8fd9\u6761\u6d88\u606f\u5df2\u7ecf\u8fc7\u7f16\u8f91>",
        "\u4f60\u5df2\u5220\u9664\u8fd9\u6761\u6d88\u606f",
    ),
    // Japanese
    ExportWords(
        "(\u6dfb\u4ed8\u30d5\u30a1\u30a4\u30eb)",
        "<\u30e1\u30c7\u30a3\u30a2\u306a\u3057>",
        "<\u3053\u306e\u30e1\u30c3\u30bb\u30fc\u30b8\u306f\u7de8\u96c6\u3055\u308c\u307e\u3057\u305f>",
        "\u3053\u306e\u30e1\u30c3\u30bb\u30fc\u30b8\u3092\u524a\u9664\u3057\u307e\u3057\u305f",
        noBlankBeforeAttached = true,
    ),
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
        if (at <= 0) continue
        val blank = line[at - 1].isWhitespace()
        if ((blank || w.noBlankBeforeAttached) && line.substring(0, at).isNotBlank() &&
            pythonStrip(line.substring(at + w.fileAttached.length)).isEmpty()
        ) {
            // The English form has a blank before the bracket, so the fingerprint is that of the English export.
            val gap = if (blank) "" else " "
            return line.substring(0, at) + gap + ENGLISH_ATTACHED + line.substring(at + w.fileAttached.length)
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

/** What WhatsApp writes before the chat's name in the name of an English export, lower case. */
private const val ENGLISH_NAME_PREFIX = "whatsapp chat with "

/** What WhatsApp writes around the chat's name in the name of an export in another language. */
private class NameWords(val before: String, val after: String)

private val NAME_WORDS = listOf(
    NameWords("whatsapp-chat mit ", ""), // German
    NameWords("whatsapp chat mit ", ""), // German, with a space instead of the hyphen
    NameWords("conversa do whatsapp com ", ""), // Portuguese (Brazil)
    NameWords("Chat de WhatsApp con ", ""), // Spanish (Mexico)
    NameWords("Chat WhatsApp dengan ", ""), // Indonesian
    NameWords("", " ile WhatsApp Sohbeti"), // Turkish
    NameWords("\u062f\u0631\u062f\u0634\u0629 \u0641\u064a \u0648\u0627\u062a\u0633\u0627\u0628 \u0645\u0639 ", ""), // Arabic (Egypt)
    NameWords("", " \u0ab8\u0abe\u0aa5\u0ac7\u0aa8\u0ac0 WhatsApp \u0a9a\u0ac7\u0a9f"), // Gujarati
    NameWords("", "\u0c24\u0c4b WhatsApp \u0c1a\u0c3e\u0c1f\u0c4d"), // Telugu
    NameWords("", " \u098f\u09b0 \u09b8\u09be\u09a5\u09c7 WhatsApp \u099a\u09cd\u09af\u09be\u099f"), // Bengali
    NameWords("\u4e0e", "\u7684 WhatsApp \u804a\u5929"), // Chinese (simplified)
    NameWords("", "\u3068\u306eWhatsApp\u30c1\u30e3\u30c3\u30c8"), // Japanese
)

/** The number a second copy of a file gets, at its end. */
private val COPY_NUMBER = pyPattern("\\s*\\([0-9]{1,3}\\)$")

/** [name] without the words of [w]; null when they are not there or nothing is left. */
private fun inside(name: String, w: NameWords): String? {
    val end = name.length - w.after.length
    if (end < w.before.length || !name.startsWith(w.before, ignoreCase = true) || !name.endsWith(w.after, ignoreCase = true)) return null
    return name.substring(w.before.length, end).takeIf { it.isNotBlank() }
}

/**
 * [stem] without the words another language writes before or after the chat's name, a number of a second copy kept at
 * its end; null when it has no such words or nothing is left. Invisible marks at the very start are not looked at, and
 * a name with the English prefix is never looked into: the user may have called a chat by another language's words.
 */
internal fun withoutOtherWords(stem: String): String? {
    val name = stem.trimStart('\u200E', '\u200F', '\uFEFF')
    if (name.startsWith(ENGLISH_NAME_PREFIX, ignoreCase = true)) return null
    val number = COPY_NUMBER.matcher(name).let { if (it.find()) it.group() else "" }
    val withoutNumber = name.dropLast(number.length)
    for (w in NAME_WORDS) {
        inside(name, w)?.let { return it }
        if (number.isNotEmpty()) inside(withoutNumber, w)?.let { return it + number }
    }
    return null
}

/** The chat's name as the lists show it: the file name without its extension and without WhatsApp's words. */
fun nameWithoutExportPrefix(stem: String): String = if (stem.lowercase(Locale.ROOT).startsWith(ENGLISH_NAME_PREFIX)) {
    stem.substring(ENGLISH_NAME_PREFIX.length)
} else {
    withoutOtherWords(stem) ?: stem
}
