package com.chatmailsync.app

/**
 * The watched-folder "already imported" check, as plain functions so it can be tested without a
 * device.
 *
 * WhatsApp names every export of a chat the same way, so a later export lands at the same
 * document URI as an earlier one. The old ledger recorded the URI alone, and a later export was
 * skipped for ever ("No new files found"). A file now counts as imported only when its URI, size
 * and last-modified time all match an entry recorded at import time.
 *
 * An entry is "size:modified:uri". It holds nothing beyond what the URI already holds.
 */
internal object ImportLedger {
    /** Size and time as read from the file; 0 means the provider did not say. */
    data class Stamp(val size: Long, val modified: Long, val uri: String) {
        /** True when the size or the time is unknown. */
        val unknown: Boolean get() = size <= 0L || modified <= 0L
    }

    fun entryFor(stamp: Stamp): String = "${stamp.size}:${stamp.modified}:${stamp.uri}"

    fun parse(entry: String): Stamp? {
        val a = entry.indexOf(':')
        if (a <= 0) return null
        val b = entry.indexOf(':', a + 1)
        if (b <= a + 1) return null
        val size = entry.substring(0, a).toLongOrNull() ?: return null
        val modified = entry.substring(a + 1, b).toLongOrNull() ?: return null
        val uri = entry.substring(b + 1)
        if (uri.isEmpty()) return null
        return Stamp(size, modified, uri)
    }

    /**
     * Same URI with a different size or time is a new export, so it is NOT imported already.
     * When either side does not know its size or time, the file falls back to the URI alone, as
     * before: a guess in the other direction would re-import a file that was already delivered.
     */
    fun isAlreadyImported(current: Stamp, entries: Set<String>): Boolean {
        for (e in entries) {
            val rec = parse(e) ?: continue
            if (rec.uri != current.uri) continue
            if (rec.unknown || current.unknown) return true
            if (rec.size == current.size && rec.modified == current.modified) return true
        }
        return false
    }

    /**
     * BUG-41: whether a watched file may be recorded as imported right after [ImportManager.importUri]. True when
     * the file was copied just now. A name that was already queued ([alreadyQueued]) holds an OLDER export, or a
     * half-written one, when the file in the folder is another length: recording the newer file would hide it for
     * good, so only a queued file as long as the document ([stamp]) counts as the same file. A document size the
     * provider does not give (0 or less) stays as before: true. Two versions of exactly one size are the same file.
     */
    fun mayRecord(stamp: Stamp, alreadyQueued: Boolean, queuedLength: Long): Boolean =
        !alreadyQueued || stamp.size <= 0L || queuedLength == stamp.size

    /** Result of the one-time conversion of the old URI-only ledger. */
    data class Migration(val entries: Set<String>, val dropped: Int)

    /**
     * Converts the old URI-only entries. An entry whose file is present in the folder is recorded
     * with that file's current size and time, so it counts as imported on this run; an entry whose
     * file is gone is dropped. [present] maps each URI listed in the folder to its stamp. Entries
     * already in the new format are kept untouched.
     */
    fun migrate(legacyUris: Set<String>, present: Map<String, Stamp>, existing: Set<String>): Migration {
        val out = HashSet(existing)
        var dropped = 0
        for (uri in legacyUris) {
            val stamp = present[uri]
            if (stamp == null) dropped++ else out.add(entryFor(stamp))
        }
        return Migration(out, dropped)
    }
}
