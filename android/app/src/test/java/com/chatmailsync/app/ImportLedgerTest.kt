package com.chatmailsync.app

import com.chatmailsync.app.ImportLedger.Stamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** BUG-29: a later export saved under the same name must not be skipped for ever. */
class ImportLedgerTest {
    private val uri = "content://tree/WhatsApp%20Chat.zip"
    private fun ledger(vararg s: Stamp) = s.map { ImportLedger.entryFor(it) }.toSet()

    @Test
    fun `same uri with a new size is imported`() {
        val entries = ledger(Stamp(1000, 5000, uri))
        assertFalse(ImportLedger.isAlreadyImported(Stamp(2000, 5000, uri), entries))
    }

    @Test
    fun `same uri with a new time is imported`() {
        val entries = ledger(Stamp(1000, 5000, uri))
        assertFalse(ImportLedger.isAlreadyImported(Stamp(1000, 9000, uri), entries))
    }

    @Test
    fun `same uri size and time is skipped`() {
        val entries = ledger(Stamp(1000, 5000, uri))
        assertTrue(ImportLedger.isAlreadyImported(Stamp(1000, 5000, uri), entries))
    }

    @Test
    fun `an unrelated file is unaffected`() {
        val entries = ledger(Stamp(1000, 5000, uri))
        val other = Stamp(1000, 5000, "content://tree/Other.zip")
        assertFalse(ImportLedger.isAlreadyImported(other, entries))
        assertFalse(ImportLedger.isAlreadyImported(other, emptySet()))
    }

    @Test
    fun `unknown size or time falls back to the uri alone`() {
        val entries = ledger(Stamp(1000, 5000, uri))
        assertTrue(ImportLedger.isAlreadyImported(Stamp(0, 5000, uri), entries))
        assertTrue(ImportLedger.isAlreadyImported(Stamp(1000, 0, uri), entries))
        // an entry recorded without metadata also matches by uri alone
        assertTrue(ImportLedger.isAlreadyImported(Stamp(1000, 5000, uri), ledger(Stamp(0, 0, uri))))
        // and still never matches a different uri
        assertFalse(ImportLedger.isAlreadyImported(Stamp(0, 0, "content://x"), entries))
    }

    @Test
    fun `entries round trip and uris with colons survive`() {
        val s = Stamp(12, 34, "content://a:b/c:d")
        assertEquals(s, ImportLedger.parse(ImportLedger.entryFor(s)))
        assertNull(ImportLedger.parse("content://tree/legacy-uri-only"))
        assertNull(ImportLedger.parse(""))
        assertNotNull(ImportLedger.parse("1:2:u"))
    }

    @Test
    fun `a legacy uri-only entry matches nothing`() {
        assertFalse(ImportLedger.isAlreadyImported(Stamp(1000, 5000, uri), setOf(uri)))
    }

    // --- one-time conversion ------------------------------------------------

    @Test
    fun `migration records a present file and it is skipped on that run`() {
        val now = Stamp(1000, 5000, uri)
        val m = ImportLedger.migrate(setOf(uri), mapOf(uri to now), emptySet())
        assertEquals(0, m.dropped)
        assertTrue(ImportLedger.isAlreadyImported(now, m.entries))
    }

    @Test
    fun `migration drops a legacy entry whose file is gone`() {
        val m = ImportLedger.migrate(setOf(uri), emptyMap(), emptySet())
        assertEquals(1, m.dropped)
        assertTrue(m.entries.isEmpty())
    }

    @Test
    fun `after migration a same-name export with new size or time is imported`() {
        val now = Stamp(1000, 5000, uri)
        val m = ImportLedger.migrate(setOf(uri), mapOf(uri to now), emptySet())
        assertFalse(ImportLedger.isAlreadyImported(Stamp(3000, 5000, uri), m.entries))
        assertFalse(ImportLedger.isAlreadyImported(Stamp(1000, 8000, uri), m.entries))
    }

    @Test
    fun `migration never makes a present file look new, even with unknown metadata`() {
        val unknown = Stamp(0, 0, uri)
        val m = ImportLedger.migrate(setOf(uri), mapOf(uri to unknown), emptySet())
        assertTrue(ImportLedger.isAlreadyImported(unknown, m.entries))
        assertTrue(ImportLedger.isAlreadyImported(Stamp(1000, 5000, uri), m.entries))
    }

    @Test
    fun `migration keeps existing new-format entries and a second pass changes nothing`() {
        val keep = Stamp(7, 8, "content://tree/Keep.zip")
        val existing = ledger(keep)
        val now = Stamp(1000, 5000, uri)
        val first = ImportLedger.migrate(setOf(uri), mapOf(uri to now), existing)
        assertTrue(first.entries.containsAll(existing))
        // the legacy set is emptied after the first run, so a second pass has nothing to convert
        val second = ImportLedger.migrate(emptySet(), mapOf(uri to now), first.entries)
        assertEquals(first.entries, second.entries)
        assertEquals(0, second.dropped)
    }

    @Test
    fun `mayRecord is true for a file copied just now`() {
        assertTrue(ImportLedger.mayRecord(Stamp(1000, 5000, uri), alreadyQueued = false, queuedLength = 0))
    }

    @Test
    fun `mayRecord for a queued name needs a queued file as long as the document`() {
        assertTrue(ImportLedger.mayRecord(Stamp(1000, 5000, uri), alreadyQueued = true, queuedLength = 1000))
        assertFalse(ImportLedger.mayRecord(Stamp(1000, 5000, uri), alreadyQueued = true, queuedLength = 400))
        assertFalse(ImportLedger.mayRecord(Stamp(1000, 5000, uri), alreadyQueued = true, queuedLength = 2000))
    }

    @Test
    fun `mayRecord with an unknown document size stays true`() {
        assertTrue(ImportLedger.mayRecord(Stamp(0, 5000, uri), alreadyQueued = true, queuedLength = 400))
        assertTrue(ImportLedger.mayRecord(Stamp(-1, 5000, uri), alreadyQueued = true, queuedLength = 400))
    }

    @Test
    fun `the worker uses the ledger and runs the migration once, guarded by a flag`() {
        val src = java.io.File("src/main/java/com/chatmailsync/app/WatchFolderWorker.kt").readText()
        assertTrue(src.contains("ImportLedger.isAlreadyImported"))
        assertTrue(src.contains("isImportedLedgerMigrated"))
        assertFalse("old uri-only check is gone", src.contains("docId in alreadyImported"))
    }
}
