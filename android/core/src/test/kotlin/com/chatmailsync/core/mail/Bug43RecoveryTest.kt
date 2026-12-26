package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * BUG-43: a run that was interrupted, whose export in the queue now reads as nothing, is never closed as finished and
 * the export is never deleted unread. Made-up chats only.
 */
class Bug43RecoveryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val name = "WhatsApp Chat with Meera Iyer.txt"
    private var region: () -> String? = { null }

    @Before
    fun setRegion() {
        region = DateOrderRegion.provider
        DateOrderRegion.provider = { "DMY" }
    }

    @After
    fun resetRegion() {
        DateOrderRegion.provider = region
    }

    private class Env(val root: File) {
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val processed = File(root, "processed")
        val unreadable = File(root, "unreadable")
        val db = File(root, "state.db").absolutePath
    }

    private fun manager(e: Env, t: MailTransport, dryRun: Boolean = false) = SyncManager(
        newRepo(e.root, "state.db"),
        t,
        e.inbox,
        e.processed,
        dryRun = dryRun,
        sleeper = { },
        unreadableDir = e.unreadable,
    )

    private fun interrupted(): Env {
        val e = Env(tmp.newFolder())
        File(e.inbox, name).writeText((20..23).joinToString("") { "$it/03/25, 09:00 - Meera Iyer: message $it\n" })
        try {
            manager(e, CountingTransport(crashAt = 2)).run()
            fail("the simulated process death should escape run()")
        } catch (_: ProcessDeath) {
            // expected
        }
        return e
    }

    private fun runs(e: Env): List<List<String?>> = SyncRunSupport.rows(
        e.db,
        "SELECT status, messages_synced, messages_skipped, error_message FROM sync_runs ORDER BY run_id",
        listOf("status", "messages_synced", "messages_skipped", "error_message"),
    )

    private fun checkKept(text: String) {
        val e = interrupted()
        File(e.inbox, name).writeText(text)
        val t = CountingTransport()
        val stats = manager(e, t).run()
        assertEquals("nothing is sent", 0, t.insertCalls)
        assertTrue("the export is kept", File(e.unreadable, name).isFile)
        assertEquals("the export is kept unchanged", text, File(e.unreadable, name).readText())
        assertFalse(File(e.inbox, name).exists())
        assertEquals("one failed file, counted once", 1, stats.filesFailed)
        assertEquals(0, stats.chatsRecovered)
        assertEquals(0, stats.messagesSkipped)
        val rows = runs(e)
        assertEquals("the interrupted run and the run of the normal sync", 2, rows.size)
        assertTrue("both closed as failed: $rows", rows.all { it[0] == "failed" })
        assertTrue("no count is negative: $rows", rows.all { (it[2]?.toInt() ?: 0) >= 0 })
    }

    @Test
    fun aRefusedExportIsNotDeletedByRecovery() {
        checkKept((1..8).joinToString("") { "25/12/0$it, 09:00 - Meera Iyer: message $it\n" })
    }

    @Test
    fun anExportWithoutAnyKnownDateLineIsNotDeletedByRecovery() {
        checkKept("20.03.2025, 09:00 - Meera Iyer: message 20\n21.03.2025, 09:00 - Meera Iyer: message 21\n")
    }

    @Test
    fun anEmptyTextIsNotDeletedByRecovery() {
        checkKept("")
    }

    @Test
    fun aTestRunWritesNothingAndKeepsTheFile() {
        val e = interrupted()
        File(e.inbox, name).writeText("")
        val before = runs(e)
        val t = CountingTransport()
        manager(e, t, dryRun = true).run()
        assertEquals(0, t.insertCalls)
        assertTrue(File(e.inbox, name).isFile)
        assertEquals("the interrupted run stays as it was", before, runs(e).take(before.size))
    }
}
