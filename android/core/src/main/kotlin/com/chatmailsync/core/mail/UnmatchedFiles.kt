package com.chatmailsync.core.mail

import java.io.File
import java.util.Locale

/**
 * BUG-37: how many files in the ZIP at [file] no message of the export names.
 *
 * WhatsApp writes the words behind a file name in its own language, so with WhatsApp in another
 * language the chat text is often read but no file is linked to its message. This counts those
 * files, so the preview and the sync result can say so.
 *
 * The lookup is the one [MediaExtractor] uses: the lower-case basename of a ZIP entry against the
 * lower-case basename of each message's attachment, over all of [messages]. Never counted:
 * folders, the chat text itself, names that start with ".", and anything under "__MACOSX/". A
 * plain text file, a broken ZIP or any error gives 0; this never throws. Only the names in the
 * ZIP's directory are read, nothing is unpacked.
 */
fun countUnmatchedFiles(file: File, messages: List<ParsedMessage>): Int {
    return try {
        val zip = tryOpenZip(file) ?: return 0
        zip.use { zf ->
            val entries = zf.entries().toList()
            val chatText = chatTextEntryName(entries.map { it.name })
            val named = HashSet<String>()
            for (m in messages) {
                val name = m.attachmentFilename
                if (!name.isNullOrEmpty()) named.add(pathBasename(name).lowercase(Locale.ROOT))
            }
            entries.count { e ->
                !e.isDirectory &&
                    e.name != chatText &&
                    !e.name.startsWith("__MACOSX/") &&
                    !pathBasename(e.name).startsWith(".") &&
                    pathBasename(e.name).lowercase(Locale.ROOT) !in named
            }
        }
    } catch (_: Exception) {
        0
    }
}
