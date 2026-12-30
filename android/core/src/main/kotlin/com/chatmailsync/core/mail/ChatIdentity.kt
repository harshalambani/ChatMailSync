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
    val whole = extractChatInfo(file.name)
    // BUG-43: an export name in another language is read without WhatsApp's words around the chat's name.
    val rest = withoutOtherWords(file.nameWithoutExtension)
    val plain = if (rest == null) whole else extractChatInfo("WhatsApp Chat with $rest.txt")
    if (repo == null) return plain
    return try {
        // A chat already filed under the whole file name (a version before this one read it so) keeps id and name.
        // BUG-46: not when both names give one id (an Arabic name keeps only the chat's ASCII letters): that record is the
        // chat under its plain name, and it must not take the whole file name.
        val filed = if (rest == null || whole.chatId == plain.chatId) {
            null
        } else {
            decide(repo, file, whole).takeIf { isRecordOfThisChat(repo, file, it.chatId, whole.displayName) }
        }
        filed ?: decide(repo, file, plain)
    } catch (_: Exception) {
        plain
    }
}

/**
 * BUG-46: a record found by the whole file name, whose id may come from WhatsApp's words alone (every Russian chat
 * with a Cyrillic name gives "whatsapp"). It is this chat when the user linked the id, when the name is the same, or
 * when the messages match; another name whose messages cannot be compared gets a chat of its own.
 */
private fun isRecordOfThisChat(repo: StateRepository, file: File, chatId: String, wholeName: String): Boolean {
    val record = repo.getChat(repo.resolveChatId(chatId)) ?: return false
    return repo.isAlias(chatId) ||
        nameKey(record.displayName) == nameKey(wholeName) ||
        compareWithArchive(repo, file, record.chatId) == Verdict.SAME
}

private fun decide(repo: StateRepository, file: File, plain: ChatInfo): ChatInfo {
    // A name with no ASCII letter or digit already has an id of its own per name (BUG-06).
    if (plain.chatId == LEGACY_CHAT_ID || asciiChatId(plain.displayName).isEmpty()) return plain

    val own = ownChatId(plain.chatId, plain.displayName)
    val ownInfo = ChatInfo(own, plain.displayName)
    if (repo.getChat(own) != null || repo.isAlias(own)) return ownInfo

    val holder = repo.getChat(repo.resolveChatId(plain.chatId))
        ?: return olderRecord(repo, file, plain, own) ?: plain
    if (nameKey(plain.displayName) == nameKey(holder.displayName)) return plain
    // After a confirmed rename the record carries the new name; an export under the old name is the same chat.
    // A record that only took over a name with a year ("Goa Trip (2024)" under "goa_trip") is no rename: the messages decide.
    if (asciiChatId(holder.displayName) != plain.chatId && !tookOverName(holder, plain)) return plain

    return when (compareWithArchive(repo, file, holder.chatId)) {
        Verdict.SAME, Verdict.UNREADABLE -> plain
        Verdict.NO_ARCHIVE, Verdict.DIFFERENT -> olderRecord(repo, file, plain, own) ?: ownInfo
    }
}

/**
 * BUG-42: true when the two names give the same plain id, with or without a number in brackets at the end. Such
 * names are close enough that a few shared messages are worth a question (BUG-38).
 */
internal fun nearlySameName(a: String, b: String): Boolean {
    val id = asciiChatId(nameWithoutAnyCounter(a) ?: a)
    return id.isNotEmpty() && id == asciiChatId(nameWithoutAnyCounter(b) ?: b)
}

/** True when [holder] is filed under [plain]'s id only because it was given a longer name that ends in a year. */
private fun tookOverName(holder: Chat, plain: ChatInfo): Boolean {
    val short = nameWithoutAnyCounter(holder.displayName) ?: return false
    return asciiChatId(short) == plain.chatId
}

/**
 * Versions up to 3.0.9 read a number in brackets at the end of any length as a file copy, so the chat
 * "Goa Trip (2024)" was filed as "Goa Trip" (id `goa_trip`). The record such a version made for [plain],
 * when it is certain to be the same chat, with the full name so that the record takes it; else null.
 */
private fun olderRecord(repo: StateRepository, file: File, plain: ChatInfo, own: String): ChatInfo? {
    val short = nameWithoutAnyCounter(plain.displayName) ?: return null
    val shortId = asciiChatId(short).ifEmpty { nameDerivedChatId(short) }
    if (shortId == LEGACY_CHAT_ID || shortId == plain.chatId) return null
    val record = repo.getChat(repo.resolveChatId(shortId)) ?: return null
    val found = ChatInfo(record.chatId, plain.displayName)
    if (nameKey(record.displayName) == nameKey(plain.displayName)) return found
    if (repo.isLinkDeclined(plain.chatId, record.chatId) || repo.isLinkDeclined(own, record.chatId)) return null
    return when (compareWithArchive(repo, file, record.chatId)) {
        Verdict.NO_ARCHIVE -> if (nameKey(record.displayName) == nameKey(short)) found else null
        Verdict.SAME -> found
        Verdict.DIFFERENT, Verdict.UNREADABLE -> null
    }
}

private enum class Verdict { NO_ARCHIVE, UNREADABLE, SAME, DIFFERENT }

/** The messages decide: the export is the chat [chatId] when at least two match and at least half of the text inside its archived time range. */
private fun compareWithArchive(repo: StateRepository, file: File, chatId: String): Verdict {
    val rows = repo.archivedRows(chatId)
    if (rows.isEmpty()) return Verdict.NO_ARCHIVE
    val messages = readChat(file, chatId).messages
    if (messages.isEmpty()) return Verdict.UNREADABLE
    val found = archiveMatch(repo, chatId, messages, rows)
    if (found.matched >= MIN_LINK_MATCHES && found.matchedText * 2 >= found.window) return Verdict.SAME
    // BUG-35: an older version may have filed this chat with day and month exchanged. Compare once more with the
    // export as that version read it: only days up to 12, day and month exchanged.
    val asBefore = matchedExchanged(chatId, messages, rows).values
    if (asBefore.size < MIN_LINK_MATCHES) return Verdict.DIFFERENT
    val range = archivedRange(rows)
    val windowBefore = if (range == null) {
        0
    } else {
        messages.count { m ->
            val t = exchangedTimeText(m)
            isText(m) && t != null && t >= range.first && t <= range.second
        }
    }
    return if (asBefore.count { isText(it) } * 2 >= windowBefore) Verdict.SAME else Verdict.DIFFERENT
}

/**
 * The first and last message time of [rows]. A row without a usable time (empty, see [StateRepository.archivedRows])
 * does not count; null when no row has one.
 */
private fun archivedRange(rows: List<StateRepository.ArchivedRow>): Pair<String, String>? {
    val times = rows.map { it.ts }.filter { it.isNotEmpty() }
    return if (times.isEmpty()) null else times.min() to times.max()
}

/** How much of an export one chat's archive holds; [window] is the export's text messages inside the archived time range. */
internal class ArchiveMatch(val matched: Int, val matchedText: Int, val window: Int) {
    /** At least [MIN_LINK_MATCHES] messages and three quarters of the text inside the archived range (BUG-40, BUG-42). */
    fun isMostly(): Boolean = matched >= MIN_LINK_MATCHES && matchedText * 4 >= window * 3
}

/** The one way to count it. The range is [archivedRange]; with no usable time at all the window is empty. */
internal fun archiveMatch(
    repo: StateRepository,
    chatId: String,
    messages: List<ParsedMessage>,
    rows: List<StateRepository.ArchivedRow>,
): ArchiveMatch {
    val range = archivedRange(rows)
    val window = if (range == null) 0 else messages.count { isText(it) && it.timestampIso >= range.first && it.timestampIso <= range.second }
    val matches = matchedOldHashes(repo, chatId, messages, rows.map { it.hash }.toSet()).values.map { it.message }
    return ArchiveMatch(matches.size, matches.count { isText(it) }, window)
}

/**
 * BUG-40: true when one of [oldChatIds] holds at least three quarters of the export's text messages inside its
 * archived time range. A few shared messages are not enough here: a greeting sent to several people in the same
 * minute is in all their chats. An export of the same chat under another name matches nearly everything, and
 * the last quarter leaves room for edited and deleted messages.
 */
internal fun mostlyArchived(repo: StateRepository, file: File, newChatId: String, oldChatIds: List<String>): Boolean {
    val messages = readChat(file, newChatId).messages
    return oldChatIds.any { chatId ->
        val rows = repo.archivedRows(chatId)
        rows.isNotEmpty() && archiveMatch(repo, chatId, messages, rows).isMostly()
    }
}

/**
 * A message that counts when two chats are compared. An attachment does not, and neither does a message that begins
 * with the note for left-out media (BUG-36): versions up to 3.0.9 dropped those, so an archive cannot hold them.
 */
private fun isText(m: ParsedMessage): Boolean = m.attachmentFilename.isNullOrEmpty() && !isLeftOutMediaNote(m.body.substringBefore('\n'))
