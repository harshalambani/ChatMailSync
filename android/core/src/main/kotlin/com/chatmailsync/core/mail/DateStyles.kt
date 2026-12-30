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
internal class ExportWords(
    /** The language, as [NameWords] points to it. */
    val language: String,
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
    /** True when [fileAttached] has no brackets: it counts only after a file name with an extension. */
    val attachedNeedsExtension: Boolean = false,
    /** True when version 3.0.10 knew these words already (BUG-46: it applied them in its three styles of this file). */
    val knownTo3010: Boolean = false,
)

private val EXPORT_WORDS = listOf(
    // German
    ExportWords(
        "de",
        "(Datei angeh\u00e4ngt)",
        "<Medien ausgeschlossen>",
        "<Diese Nachricht wurde bearbeitet.>",
        "Du hast diese Nachricht gel\u00f6scht.",
        knownTo3010 = true,
    ),
    // Portuguese (Brazil)
    ExportWords("pt-BR", "(arquivo anexado)", "<M\u00eddia oculta>", "<Mensagem editada>", "Mensagem apagada", knownTo3010 = true),
    // Spanish
    ExportWords(
        "es",
        "(archivo adjunto)",
        "<Multimedia omitido>",
        "<Se edit\u00f3 este mensaje.>",
        "Eliminaste este mensaje.",
    ),
    // Indonesian
    ExportWords(
        "id",
        "(file terlampir)",
        "<Media tidak disertakan>",
        "<Pesan ini diedit>",
        "Anda menghapus pesan ini",
    ),
    // Turkish
    ExportWords(
        "tr",
        "(dosya ekli)",
        "<Medya dahil edilmedi>",
        "<Bu mesaj d\u00fczenlendi>",
        "Bu mesaj\u0131 sildiniz",
    ),
    // Arabic (Egypt)
    ExportWords(
        "ar",
        "(\u0627\u0644\u0645\u0644\u0641 \u0645\u0631\u0641\u0642)",
        "<\u062a\u0645 \u0627\u0633\u062a\u0628\u0639\u0627\u062f \u0627\u0644\u0648\u0633\u0627\u0626\u0637>",
        "<\u062a\u0645 \u062a\u0639\u062f\u064a\u0644 \u0647\u0630\u0647 \u0627\u0644\u0631\u0633\u0627\u0644\u0629>",
        "\u200f\u0644\u0642\u062f \u062d\u0630\u0641\u062a \u0623\u0646\u062a \u0647\u0630\u0647 \u0627\u0644\u0631\u0633\u0627\u0644\u0629",
    ),
    // Gujarati
    ExportWords(
        "gu",
        "(\u0aab\u0abe\u0a87\u0ab2 \u0a9c\u0acb\u0aa1\u0abe\u0aaf\u0ac7\u0ab2)",
        "<\u0aae\u0abf\u0aa1\u0abf\u0aaf\u0abe \u0a9b\u0acb\u0aa1\u0ac0 \u0aae\u0ac2\u0a95\u0abe\u0aaf\u0ac1\u0a82>",
        "<\u0a86 \u0aae\u0ac7\u0ab8\u0ac7\u0a9c\u0aae\u0abe\u0a82 \u0aab\u0ac7\u0ab0\u0aab\u0abe\u0ab0 \u0a95\u0ab0\u0acd\u0aaf\u0acb \u0ab9\u0aa4\u0acb>",
        "\u0aa4\u0aae\u0ac7 \u0a86 \u0aae\u0ac7\u0ab8\u0ac7\u0a9c \u0aa1\u0abf\u0ab2\u0ac0\u0a9f \u0a95\u0ab0\u0acd\u0aaf\u0acb",
    ),
    // Telugu
    ExportWords(
        "te",
        "(\u0c2b\u0c48\u0c32\u0c4d \u0c1c\u0c4b\u0c21\u0c3f\u0c02\u0c1a\u0c2c\u0c21\u0c3f\u0c28\u0c26\u0c3f)",
        "<\u0c2e\u0c40\u0c21\u0c3f\u0c2f\u0c3e \u0c35\u0c3f\u0c38\u0c4d\u0c2e\u0c30\u0c3f\u0c02\u0c1a\u0c2c\u0c21\u0c3f\u0c02\u0c26\u0c3f>",
        "<\u0c08 \u0c2e\u0c46\u0c38\u0c47\u0c1c\u0c4d \u0c0e\u0c21\u0c3f\u0c1f\u0c4d \u0c1a\u0c47\u0c2f\u0c2c\u0c21\u0c3f\u0c02\u0c26\u0c3f>",
        "\u0c2e\u0c40\u0c30\u0c41 \u0c08 \u0c2e\u0c46\u0c38\u0c47\u0c1c\u0c4d\u200c\u0c28\u0c41 \u0c24\u0c4a\u0c32\u0c17\u0c3f\u0c02\u0c1a\u0c3e\u0c30\u0c41",
    ),
    // Bengali
    ExportWords(
        "bn",
        "(\u09ab\u09be\u0987\u09b2 \u0985\u09cd\u09af\u09be\u099f\u09be\u099a \u0995\u09b0\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7)",
        "<\u09ae\u09bf\u09a1\u09bf\u09af\u09bc\u09be \u09ac\u09be\u09a6 \u09a6\u09c7\u0993\u09af\u09bc\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7>",
        "<\u098f\u0987 \u09ae\u09c7\u09b8\u09c7\u099c\u099f\u09bf \u098f\u09a1\u09bf\u099f \u0995\u09b0\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7>",
        "\u0986\u09aa\u09a8\u09bf \u098f\u0987 \u09ae\u09c7\u09b8\u09c7\u099c\u099f\u09bf \u09ac\u09be\u09a6 \u09a6\u09bf\u09af\u09bc\u09c7\u099b\u09c7\u09a8",
    ),
    // Chinese (simplified)
    ExportWords(
        "zh",
        "(\u6587\u4ef6\u9644\u4ef6)",
        "<\u7701\u7565\u5f71\u97f3\u5185\u5bb9>",
        "<\u8fd9\u6761\u6d88\u606f\u5df2\u7ecf\u8fc7\u7f16\u8f91>",
        "\u4f60\u5df2\u5220\u9664\u8fd9\u6761\u6d88\u606f",
    ),
    // Japanese
    ExportWords(
        "ja",
        "(\u6dfb\u4ed8\u30d5\u30a1\u30a4\u30eb)",
        "<\u30e1\u30c7\u30a3\u30a2\u306a\u3057>",
        "<\u3053\u306e\u30e1\u30c3\u30bb\u30fc\u30b8\u306f\u7de8\u96c6\u3055\u308c\u307e\u3057\u305f>",
        "\u3053\u306e\u30e1\u30c3\u30bb\u30fc\u30b8\u3092\u524a\u9664\u3057\u307e\u3057\u305f",
        noBlankBeforeAttached = true,
    ),
    // French
    ExportWords(
        "fr",
        "(fichier joint)",
        "<M\u00e9dias omis>",
        "<Ce message a \u00e9t\u00e9 modifi\u00e9>",
        "Vous avez supprim\u00e9 ce message",
    ),
    // Italian
    ExportWords(
        "it",
        "(file allegato)",
        "<Media omessi>",
        "<Questo messaggio \u00e8 stato modificato>",
        "Hai eliminato questo messaggio.",
    ),
    // Hindi
    ExportWords(
        "hi",
        "(\u092b\u093c\u093e\u0907\u0932 \u0905\u091f\u0948\u091a \u0915\u0940 \u0917\u0908)",
        "<\u092e\u0940\u0921\u093f\u092f\u093e \u0915\u0947 \u092c\u093f\u0928\u093e>",
        "<\u092f\u0939 \u092e\u0948\u0938\u0947\u091c \u090f\u0921\u093f\u091f \u0915\u093f\u092f\u093e \u0917\u092f\u093e \u0939\u0948>",
        "\u0906\u092a\u0928\u0947 \u092f\u0939 \u092e\u0948\u0938\u0947\u091c \u0921\u093f\u0932\u0940\u091f \u0915\u093f\u092f\u093e",
    ),
    // Russian
    ExportWords(
        "ru",
        "(\u0444\u0430\u0439\u043b \u0434\u043e\u0431\u0430\u0432\u043b\u0435\u043d)",
        "<\u0411\u0435\u0437 \u043c\u0435\u0434\u0438\u0430\u0444\u0430\u0439\u043b\u043e\u0432>",
        "<\u0421\u043e\u043e\u0431\u0449\u0435\u043d\u0438\u0435 \u0438\u0437\u043c\u0435\u043d\u0435\u043d\u043e>",
        "\u0412\u044b \u0443\u0434\u0430\u043b\u0438\u043b\u0438 \u0434\u0430\u043d\u043d\u043e\u0435 \u0441\u043e\u043e\u0431\u0449\u0435\u043d\u0438\u0435",
    ),
    // Dutch
    ExportWords(
        "nl",
        "(bestand bijgevoegd)",
        "<Media weggelaten>",
        "<Dit bericht is bewerkt>",
        "Je hebt dit bericht verwijderd",
    ),
    // Polish
    ExportWords(
        "pl",
        "(za\u0142\u0105czony plik)",
        "<Pomini\u0119to multimedia>",
        "<Ta wiadomo\u015b\u0107 by\u0142a edytowana>",
        "Usun\u0105\u0142e\u015b(-\u0119\u0142a\u015b) t\u0119 wiadomo\u015b\u0107",
    ),
    // Portuguese (Portugal)
    ExportWords(
        "pt-PT",
        "(ficheiro anexado)",
        "<Ficheiro n\u00e3o revelado>",
        "<Esta mensagem foi editada>",
        "Eliminou esta mensagem",
    ),
    // Marathi
    ExportWords(
        "mr",
        "(\u092b\u093e\u0907\u0932 \u0938\u0902\u0932\u0917\u094d\u0928)",
        "<\u092e\u0940\u0921\u093f\u092f\u093e \u0935\u0917\u0933\u0923\u094d\u092f\u093e\u0924 \u0906\u0932\u093e>",
        "<This message was edited>",
        "\u0924\u0941\u092e\u094d\u0939\u0940 \u0939\u093e \u092e\u0947\u0938\u0947\u091c \u0939\u091f\u0935\u0932\u093e",
    ),
    // Tamil
    ExportWords(
        "ta",
        "\u0b87\u0ba3\u0bc8\u0b95\u0bcd\u0b95\u0baa\u0bcd\u0baa\u0b9f\u0bcd\u0b9f\u0ba4\u0bc1",
        "<\u0bae\u0bc0\u0b9f\u0bbf\u0baf\u0bbe \u0b87\u0ba3\u0bc8\u0b95\u0bcd\u0b95\u0baa\u0bcd\u0baa\u0b9f\u0bb5\u0bbf\u0bb2\u0bcd\u0bb2\u0bc8>",
        "<\u0b87\u0ba8\u0bcd\u0ba4 \u0bae\u0bc6\u0b9a\u0bc7\u0b9c\u0bcd \u0ba4\u0bbf\u0bb0\u0bc1\u0ba4\u0bcd\u0ba4\u0baa\u0bcd\u0baa\u0b9f\u0bcd\u0b9f\u0ba4\u0bc1>",
        "\u0b87\u0ba8\u0bcd\u0ba4 \u0bae\u0bc6\u0b9a\u0bc7\u0b9c\u0bc8 \u0ba8\u0bc0\u0b95\u0bcd\u0b95\u0bbf\u0ba9\u0bc0\u0bb0\u0bcd\u0b95\u0bb3\u0bcd",
        attachedNeedsExtension = true,
    ),
)

/** The rows that version 3.0.10 applied to an export in one of its styles of this file. */
private val WORDS_OF_3010 = EXPORT_WORDS.filter { it.knownTo3010 }

private val FILE_EXTENSION_AT_END = Regex("\\.[A-Za-z0-9]{1,10}$")

/**
 * BUG-46: the words 3.0.10 applied to a line of an export in style [formatKey] dated [date]; null when it could not
 * read such a line at all, so it filed nothing for it. In the styles of [detectFormat] it applied none.
 */
internal fun wordsOf3010(formatKey: String, date: String): List<ExportWords>? = when {
    !isExtraStyle(formatKey) -> emptyList()
    formatKey == DOTTED_24H || formatKey == ISO_24H -> WORDS_OF_3010
    formatKey == SLASH_NOCOMMA_24H && date.substringAfterLast('/').length == 4 -> WORDS_OF_3010
    else -> null
}

/**
 * The one decision which words apply to an export. A style of this file: all of them. A style of [detectFormat]: only
 * those of the ONE language the export's name says, the outer file name first, else the name of the text file inside
 * the zip ([innerStem], asked only when needed). A name with the English prefix, or no language found: none.
 */
internal fun wordsFor(formatKey: String, outerStem: String, innerStem: () -> String?): List<ExportWords> {
    if (isExtraStyle(formatKey)) return EXPORT_WORDS
    if (hasEnglishPrefix(outerStem)) return emptyList()
    val language = languageOf(outerStem) ?: innerStem()?.let { languageOf(it) } ?: return emptyList()
    return EXPORT_WORDS.filter { it.language == language }
}

private const val ENGLISH_ATTACHED = "(file attached)"
private const val ENGLISH_LEFT_OUT = "<Media omitted>"
private const val ENGLISH_EDITED = "<This message was edited>"

/** The first line of a message with "file attached" and "left out" said in English; any other line as it is. */
internal fun englishFirstLine(line: String, words: List<ExportWords>): String {
    val text = pythonStrip(line)
    for (w in words) {
        if (text.equals(w.leftOut, ignoreCase = true)) return line.replace(text, ENGLISH_LEFT_OUT)
        val at = line.lastIndexOf(w.fileAttached, ignoreCase = true)
        if (at <= 0) continue
        val blank = line[at - 1].isWhitespace()
        if ((blank || w.noBlankBeforeAttached) && line.substring(0, at).isNotBlank() &&
            pythonStrip(line.substring(at + w.fileAttached.length)).isEmpty() &&
            (!w.attachedNeedsExtension || FILE_EXTENSION_AT_END.containsMatchIn(line.substring(0, at).trimEnd()))
        ) {
            // The English form has a blank before the bracket, so the fingerprint is that of the English export.
            val gap = if (blank) "" else " "
            return line.substring(0, at) + gap + ENGLISH_ATTACHED + line.substring(at + w.fileAttached.length)
        }
    }
    return line
}

/** [body] with the "edited" mark at its end said in English; any other text as it is. */
internal fun englishEditedMark(body: String, words: List<ExportWords>): String {
    val end = body.indexOfLast { !it.isWhitespace() } + 1
    for (w in words) {
        val at = end - w.edited.length
        if (at > 0 && body[at - 1] == ' ' && body.regionMatches(at, w.edited, 0, w.edited.length, ignoreCase = true)) {
            return body.substring(0, at) + ENGLISH_EDITED + body.substring(end)
        }
    }
    return body
}

/** True when [line], the first line of a message, is the note for a deleted message in one of [words]. */
internal fun isDeletedNoteInAnotherLanguage(line: String, words: List<ExportWords>): Boolean {
    if (words.isEmpty()) return false
    val form = noteForm(line)
    return words.any { noteForm(it.deleted) == form }
}

/** What WhatsApp writes before the chat's name in the name of an English export, lower case. */
private const val ENGLISH_NAME_PREFIX = "whatsapp chat with "

/** What WhatsApp writes around the chat's name in the name of an export in another language. */
private class NameWords(val language: String, val before: String, val after: String)

private val NAME_WORDS = listOf(
    NameWords("de", "whatsapp-chat mit ", ""), // German
    NameWords("de", "whatsapp chat mit ", ""), // German, with a space instead of the hyphen
    NameWords("pt-BR", "conversa do whatsapp com ", ""), // Portuguese (Brazil)
    NameWords("es", "Chat de WhatsApp con ", ""), // Spanish
    NameWords("id", "Chat WhatsApp dengan ", ""), // Indonesian
    NameWords("tr", "", " ile WhatsApp Sohbeti"), // Turkish
    NameWords("ar", "\u062f\u0631\u062f\u0634\u0629 \u0641\u064a \u0648\u0627\u062a\u0633\u0627\u0628 \u0645\u0639 ", ""), // Arabic (Egypt)
    NameWords("gu", "", " \u0ab8\u0abe\u0aa5\u0ac7\u0aa8\u0ac0 WhatsApp \u0a9a\u0ac7\u0a9f"), // Gujarati
    NameWords("te", "", "\u0c24\u0c4b WhatsApp \u0c1a\u0c3e\u0c1f\u0c4d"), // Telugu
    NameWords("bn", "", " \u098f\u09b0 \u09b8\u09be\u09a5\u09c7 WhatsApp \u099a\u09cd\u09af\u09be\u099f"), // Bengali
    NameWords("zh", "\u4e0e", "\u7684 WhatsApp \u804a\u5929"), // Chinese (simplified)
    NameWords("ja", "", "\u3068\u306eWhatsApp\u30c1\u30e3\u30c3\u30c8"), // Japanese
    NameWords("fr", "Discussion WhatsApp avec ", ""), // French
    NameWords("it", "Chat WhatsApp con ", ""), // Italian
    NameWords("hi", "", " \u0915\u0947 \u0938\u093e\u0925 WhatsApp \u091a\u0948\u091f"), // Hindi
    NameWords("ru", "\u0427\u0430\u0442 WhatsApp \u0441\u00a0\u043a\u043e\u043d\u0442\u0430\u043a\u0442\u043e\u043c ", ""), // Russian
    NameWords("ru", "\u0427\u0430\u0442 WhatsApp \u0441 \u043a\u043e\u043d\u0442\u0430\u043a\u0442\u043e\u043c ", ""), // Russian, with an ordinary blank
    NameWords("nl", "WhatsApp-chat met ", ""), // Dutch
    NameWords("pl", "Czat WhatsApp z ", ""), // Polish
    NameWords("pl", "Czat WhatsApp z: ", ""), // Polish, the name of the zip
    NameWords("pl", "Czat WhatsApp z_ ", ""), // Polish, the colon turned into "_" by a download
    NameWords("pt-PT", "Conversa no WhatsApp com ", ""), // Portuguese (Portugal)
    NameWords("mr", "", " \u092f\u093e\u0902\u091a\u094d\u092f\u093e\u0938\u094b\u092c\u0924\u091a\u0947 WhatsApp \u091a\u0945\u091f"), // Marathi
    NameWords("ta", "", " \u0b89\u0b9f\u0ba9\u0bcd WhatsApp \u0b89\u0bb0\u0bc8\u0baf\u0bbe\u0b9f\u0bb2\u0bcd"), // Tamil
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
internal fun withoutOtherWords(stem: String): String? = readName(stem)?.second

/** The language the export's name is written in; null when it has none of these words. */
private fun languageOf(stem: String): String? = readName(stem)?.first

private fun hasEnglishPrefix(stem: String): Boolean = stem.trimStart('\u200E', '\u200F', '\uFEFF').startsWith(ENGLISH_NAME_PREFIX, ignoreCase = true)

private fun readName(stem: String): Pair<String, String>? {
    if (hasEnglishPrefix(stem)) return null
    val name = stem.trimStart('\u200E', '\u200F', '\uFEFF')
    val number = COPY_NUMBER.matcher(name).let { if (it.find()) it.group() else "" }
    val withoutNumber = name.dropLast(number.length)
    for (w in NAME_WORDS) {
        inside(name, w)?.let { return w.language to it }
        if (number.isNotEmpty()) inside(withoutNumber, w)?.let { return w.language to it + number }
    }
    return null
}

/** The chat's name as the lists show it: the file name without its extension and without WhatsApp's words. */
fun nameWithoutExportPrefix(stem: String): String = if (stem.lowercase(Locale.ROOT).startsWith(ENGLISH_NAME_PREFIX)) {
    stem.substring(ENGLISH_NAME_PREFIX.length)
} else {
    withoutOtherWords(stem) ?: stem
}
