package com.chatmailsync.app

import com.chatmailsync.app.ImportLedger.Stamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

/**
 * BUG-41: a newer export under the name of one that still waits in the queue is not recorded as imported and
 * not given to the delete/move policy of the older one. Synthetic data, placeholder names only.
 */
class WatchedNewerExportTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val name = "WhatsApp Chat with Meera Iyer.zip"
    private val uri = "content://tree/WhatsApp%20Chat%20with%20Meera%20Iyer.zip"

    /** The worker's per-file loop in miniature, built on the same step function the worker calls. */
    private inner class Run {
        val inbox = File(tmp.newFolder(), "inbox").also { it.mkdirs() }
        val incoming = incomingDirFor(inbox)
        val entries = mutableSetOf<String>()
        val pending = mutableListOf<String>()
        var opened = 0
        var waiting = 0

        fun check(docSize: Long, modified: Long, content: Int = docSize.toInt()) {
            val stamp = Stamp(docSize, modified, uri)
            if (ImportLedger.isAlreadyImported(stamp, entries)) return
            val outcome = importShared(
                "content",
                name,
                {
                    opened++
                    ByteArrayInputStream(ByteArray(content) { 5 })
                },
                inbox,
                incoming,
            ).outcome
            val step = watchedImportStep(outcome, stamp)
            if (step.waiting) waiting++
            if (step.record) entries.add(ImportLedger.entryFor(stamp))
            if (step.pending && outcome != null) pending.add(outcome.file.name)
        }

        fun queued(): File = File(inbox, name)

        /** The sync delivered the file: it leaves the queue. */
        fun deliver() {
            assertTrue(queued().delete())
        }
    }

    @Test
    fun aNewerExportUnderTheNameOfAQueuedOneIsNeitherRecordedNorPendingAndTheQueuedFileIsUntouched() {
        val r = Run()
        r.check(100, 1000)
        assertEquals(listOf(name), r.pending)
        r.check(200, 2000)
        assertEquals("the newer one is not recorded", setOf(ImportLedger.entryFor(Stamp(100, 1000, uri))), r.entries)
        assertEquals("and not pending a second time", listOf(name), r.pending)
        assertEquals(1, r.waiting)
        assertEquals("the queued file is untouched", 100L, r.queued().length())
        assertEquals(1, r.opened)
    }

    @Test
    fun afterTheQueuedFileIsGoneTheNewerExportIsImportedRecordedAndPending() {
        val r = Run()
        r.check(100, 1000)
        r.check(200, 2000)
        r.deliver()
        r.check(200, 2000)
        assertEquals(200L, r.queued().length())
        assertTrue(ImportLedger.entryFor(Stamp(200, 2000, uri)) in r.entries)
        assertEquals(listOf(name, name), r.pending)
    }

    @Test
    fun theSameFileSharedByHandAndThenSeenInTheFolderIsRecordedWithoutASecondQueueEntry() {
        val r = Run()
        // Shared by hand first: queued, never recorded.
        importShared("content", name, { ByteArrayInputStream(ByteArray(100) { 5 }) }, r.inbox, r.incoming)
        r.check(100, 1000)
        assertEquals("recorded as before", setOf(ImportLedger.entryFor(Stamp(100, 1000, uri))), r.entries)
        assertEquals("nothing pending, nothing waiting", emptyList<String>(), r.pending)
        assertEquals(0, r.waiting)
        assertEquals(1, r.inbox.listFiles()!!.size)
    }

    @Test
    fun aHalfWrittenExportThenTheFinishedOneIsImportedAfterTheHalfLeftTheQueue() {
        val r = Run()
        r.check(50, 1000)
        r.check(120, 2000)
        assertEquals(1, r.waiting)
        assertEquals(50L, r.queued().length())
        r.deliver()
        r.check(120, 2000)
        assertEquals(120L, r.queued().length())
        assertTrue(ImportLedger.entryFor(Stamp(120, 2000, uri)) in r.entries)
    }

    @Test
    fun aFileAlreadyImportedAndStillInTheFolderIsNotImportedAgainBeforeOrAfterDelivery() {
        val r = Run()
        r.check(100, 1000)
        r.check(100, 1000)
        assertEquals(1, r.opened)
        r.deliver()
        r.check(100, 1000)
        assertEquals("not imported again after delivery", 1, r.opened)
        assertFalse(r.queued().exists())
        assertEquals(listOf(name), r.pending)
    }

    @Test
    fun anExportTheUserTookOutOfTheQueueDoesNotComeBack() {
        val r = Run()
        r.check(100, 1000)
        r.deliver()
        r.check(100, 1000)
        r.check(100, 1000)
        assertEquals(0, r.inbox.listFiles()!!.size)
        assertEquals(1, r.opened)
    }

    @Test
    fun theDeleteAndMovePoliciesActOnlyOnTheImportedVersion() {
        val entries = setOf(ImportLedger.entryFor(Stamp(100, 1000, uri)))
        for (policy in listOf("delete", "move")) {
            assertTrue(policy, shouldApplySyncedPolicy(policy, Stamp(100, 1000, uri), entries))
            assertFalse("replaced: other size", shouldApplySyncedPolicy(policy, Stamp(200, 1000, uri), entries))
            assertFalse("replaced: other time", shouldApplySyncedPolicy(policy, Stamp(100, 2000, uri), entries))
            assertTrue("unknown size acts as before", shouldApplySyncedPolicy(policy, Stamp(0, 1000, uri), entries))
            assertTrue("unknown time acts as before", shouldApplySyncedPolicy(policy, Stamp(100, 0, uri), entries))
        }
        assertFalse("leave never acts", shouldApplySyncedPolicy("leave", Stamp(100, 1000, uri), entries))
        assertFalse("leave never acts, unknown size", shouldApplySyncedPolicy("leave", Stamp(0, 0, uri), entries))
    }

    @Test
    fun theWordsForNoOneAndTwoWaitingExports() {
        assertEquals("", waitingNewerNote(0))
        assertEquals("text is untouched", "No new files found", withWaitingNote("No new files found", 0))
        assertEquals(
            "1 newer export is waiting: a file with the same name is still in the queue. It is picked up after that one is synced.",
            waitingNewerNote(1),
        )
        assertEquals(
            "2 newer exports are waiting: files with the same names are still in the queue. They are picked up after those are synced.",
            waitingNewerNote(2),
        )
        for (n in 0..2) assertTrue(waitingNewerNote(n).all { it.code in 32..126 })
        assertTrue(withWaitingNote("Imported 1 new file(s)", 1).startsWith("Imported 1 new file(s)\n1 newer export"))
    }
}
