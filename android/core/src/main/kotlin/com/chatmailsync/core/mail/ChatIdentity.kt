package com.chatmailsync.core.mail

import java.io.File
import java.text.Normalizer
import java.util.Locale

/*
 * BUG-38: which chat an export belongs to. The id in [extractChatInfo] keeps only ASCII letters and
 * digits, so names that differ only in an emoji or in letters of another script give the same id and
 * used to be taken for one chat. [chatInfoFor] is what every caller uses instead of
 * [extractChatInfo]; it gives the same answer as before unless a chat is already filed under the
 * plain id AND the export does not look like that chat.
 *
 * Privacy (D30): only fingerprints, times and labels are read; nothing here logs a name or a message.
 */

/** The name with case, composition, blank runs, invisible format marks and variation selectors ignored. */
internal fun nameKey(displayName: String): String {
    val nfc = Normalizer.normalize(displayName, Normalizer.Form.NFC).lowercase(Locale.ROOT)
    val sb = StringBuilder(nfc.length)
    var lastBlank = false
    var i = 0
    while (i < nfc.length) {
        val cp = nfc.codePointAt(i)
        i += Character.charCount(cp)
        if (Character.getType(cp) == Character.FORMAT.toInt()) continue
        if (cp in 0xFE00..0xFE0F) continue
        if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
            if (!lastBlank) sb.append(' ')
            lastBlank = true
        } else {
            sb.appendCodePoint(cp)
            lastBlank = false
        }
    }
    return sb.toString().trim()
}

/** The id a chat of its own gets when the plain id is taken by another chat: plain id, "_", 16 hex of the name key. */
internal fun ownChatId(plainId: String, displayName: String): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(nameKey(displayName).toByteArray(Charsets.UTF_8))
    return plainId + "_" + digest.take(8).joinToString("") { "%02x".format(it) }
}

/**
 * The chat identity of the export [file]. The plain answer of [extractChatInfo] stays, except when
 * the plain id is already filed under a chat that the export does not look like; then the export gets
 * an id of its own (see [ownChatId]), and the existing rename question covers the unclear cases.
 * Never throws: any failure gives the plain answer.
 */
fun chatInfoFor(repo: StateRepository?, file: File): ChatInfo {
    val plain = extractChatInfo(file.name)
    if (repo == null) return plain
    return try {
        decide(repo, file, plain)
    } catch (_: Exception) {
        plain
    }
}

private fun decide(repo: StateRepository, file: File, plain: ChatInfo): ChatInfo {
    // A name with no ASCII letter or digit already has an id of its own per name (BUG-06).
    if (plain.chatId == LEGACY_CHAT_ID || asciiChatId(plain.displayName).isEmpty()) return plain

    val own = ownChatId(plain.chatId, plain.displayName)
    val ownInfo = ChatInfo(own, plain.displayName)
    if (repo.getChat(own) != null || repo.isAlias(own)) return ownInfo

    val holder = repo.getChat(repo.resolveChatId(plain.chatId)) ?: return plain
    if (nameKey(plain.displayName) == nameKey(holder.displayName)) return plain
    // After a confirmed rename the record carries the new name; an export under the old name is the same chat.
    if (asciiChatId(holder.displayName) != plain.chatId) return plain

    // The messages decide.
    val rows = repo.archivedRows(holder.chatId)
    if (rows.isEmpty()) return ownInfo
    val messages = parseFile(file, holder.chatId).toList()
    if (messages.isEmpty()) return plain
    val first = rows.minOf { it.ts }
    val last = rows.maxOf { it.ts }
    val window = messages.count { isText(it) && it.timestampIso >= first && it.timestampIso <= last }
    val matches = matchedOldHashes(repo, holder.chatId, messages, rows.map { it.hash }.toSet()).values
    val matchedText = matches.count { isText(it) }
    val same = matches.size >= MIN_LINK_MATCHES && matchedText * 2 >= window
    return if (same) plain else ownInfo
}

private fun isText(m: ParsedMessage): Boolean = m.attachmentFilename.isNullOrEmpty()
