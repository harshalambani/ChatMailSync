package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * BUG-37: a sync counts, once for each export it finishes, the photos or files that no message names, and sends,
 * deletes and reports everything else as before. Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class Bug37SyncCountTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val zipName = "WhatsApp Chat with Meera Iyer.zip"
    private val txtName = "WhatsApp Chat with Meera Iyer.txt"

    private fun germanLines(vararg days: Int) = days.map { "%02d/03/25, 09:00 - Meera Iyer: IMG-%d.jpg (Datei angeh\u00e4ngt)".format(it, it) }

    private fun englishLines(vararg days: Int) = days.map { "%02d/03/25, 09:00 - Meera Iyer: IMG-%d.jpg (file attached)".format(it, it) }

    private fun writeZip(target: File, lines: List<String>, photoDays: List<Int>) {
        ZipOutputStream(target.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("_chat.txt"))
            z.write((lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
            z.closeEntry()
            for (d in photoDays) {
                z.putNextEntry(ZipEntry("IMG-$d.jpg"))
                z.write("photo $d".toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
    }

    private inner class Env(val unreadableFolder: Boolean = false) {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val unreadable = File(root, "unreadable")
        val repo = newRepo(root)
        val fake = FakeMailTransport()

        fun putGerman(vararg days: Int) = writeZip(File(inbox, zipName), germanLines(*days), days.toList())

        fun putEnglish(vararg days: Int) = writeZip(File(inbox, zipName), englishLines(*days), days.toList())

        fun manager(transport: MailTransport = fake, dryRun: Boolean = false, stop: () -> Boolean = { false }) = SyncManager(
            repo = repo,
            transport = transport,
            inboxDir = inbox,
            processedDir = File(root, "processed"),
            dryRun = dryRun,
            sleeper = { },
            shouldStop = stop,
            unreadableDir = if (unreadableFolder) unreadable else null,
        )

        fun sync(transport: MailTransport = fake, dryRun: Boolean = false) = manager(transport, dryRun).run()

        fun exists() = File(inbox, zipName).exists()
    }

    @Test
    fun theGermanZipGoesOutAsBeforeAndTheCountIsRight() {
        val e = Env()
        e.putGerman(20, 21, 22)
        val s = e.sync()
        assertEquals(3, s.messagesSynced)
        assertEquals(0, s.filesFailed)
        assertTrue(s.errors.toString(), s.errors.isEmpty())
        assertFalse("the export is deleted as before", e.exists())
        assertEquals("the three photos are not linked to a message", 3, s.filesUnmatched)

        // The same chat as plain text goes out in the same number of emails.
        val plain = Env()
        File(plain.inbox, txtName).writeText(germanLines(20, 21, 22).joinToString("\n") + "\n")
        plain.sync()
        assertEquals(plain.fake.inserted.size, e.fake.inserted.size)
        assertTrue(e.fake.inserted.isNotEmpty())
    }

    @Test
    fun anEnglishZipCountsNothing() {
        val e = Env()
        e.putEnglish(20, 21)
        val s = e.sync()
        assertEquals(2, s.messagesSynced)
        assertEquals(0, s.filesUnmatched)
    }

    @Test
    fun asMapKeepsExactlyItsOldKeys() {
        val e = Env()
        e.putGerman(20)
        val withFiles = e.sync().asMap()
        val plain = Env()
        File(plain.inbox, txtName).writeText("20/03/25, 09:00 - Meera Iyer: hello\n")
        val without = plain.sync().asMap()
        assertEquals(without.keys.toList(), withFiles.keys.toList())
        assertFalse(withFiles.keys.any { it.contains("unmatched", ignoreCase = true) })
        assertFalse(e.sync().toString().contains("unmatched", ignoreCase = true))
    }

    @Test
    fun anExportWithNothingNewIsCountedToo() {
        val e = Env()
        e.putGerman(20, 21)
        assertEquals(2, e.sync().filesUnmatched)
        e.putGerman(20, 21)
        val s = e.sync()
        assertEquals("nothing new to send", 0, s.messagesSynced)
        assertEquals(1, s.filesSkipped)
        assertEquals("the export is finished and deleted, so it is counted", 2, s.filesUnmatched)
        assertFalse(e.exists())
    }

    @Test
    fun aRunWithoutSuchAnExportCountsZeroAgain() {
        val e = Env()
        e.putGerman(20)
        assertEquals(1, e.sync().filesUnmatched)
        File(e.inbox, txtName).writeText("21/03/25, 09:00 - Meera Iyer: hello\n")
        assertEquals(0, e.sync().filesUnmatched)
    }

    @Test
    fun aTestRunCountsBeforeItReturnsAndSendsNothing() {
        val e = Env()
        e.putGerman(20, 21)
        val s = e.sync(dryRun = true)
        assertEquals(2, s.filesUnmatched)
        assertTrue("nothing was sent", e.fake.inserted.isEmpty())
        assertTrue("and nothing was deleted", e.exists())
    }

    @Test
    fun aFailedPushIsNotCounted() {
        val e = Env()
        e.putGerman(20, 21, 22)
        val s = e.sync(transport = CountingTransport(failAt = 1))
        assertEquals(1, s.filesFailed)
        assertEquals("a failed push is not finished", 0, s.filesUnmatched)
        assertTrue("it stays for the next run", e.exists())
    }

    /** Stops the user's sync once [after] emails of this transport have gone. */
    private class StopAfter(private val after: Int) : MailTransport {
        var inserts = 0
        val stop: () -> Boolean get() = { inserts >= after }
        override fun labelsList(): List<ImapTransport.Label> = emptyList()
        override fun labelsCreate(name: String): String = "Label_WA"
        override fun messagesInsert(rawMessageBytes: ByteArray, folder: String, threadId: String?): ImapTransport.InsertResult {
            inserts++
            return ImapTransport.InsertResult(id = "m$inserts", threadId = threadId?.takeIf { it.isNotEmpty() } ?: "t1")
        }
    }

    @Test
    fun aStoppedPushIsNotCountedAndTheFinishingRunCountsOnce() {
        val e = Env()
        e.putGerman(20, 21, 22, 23, 24)
        val t = StopAfter(1)
        val stopped = e.manager(t, stop = t.stop).run()
        assertEquals("stopped: not finished", 0, stopped.filesUnmatched)
        assertTrue("the export stays", e.exists())

        val finished = e.manager().run()
        assertEquals("counted once, when it is finished", 5, finished.filesUnmatched)
        assertFalse(e.exists())
        assertEquals("and not again", 0, e.manager().run().filesUnmatched)
    }

    @Test
    fun aRecoveredRunCountsOnce() {
        val e = Env()
        e.putGerman(20, 21, 22, 23, 24)
        try {
            e.manager(CountingTransport(crashAt = 2)).run()
            fail("the simulated process death should escape run()")
        } catch (_: ProcessDeath) {
        }
        assertTrue(e.exists())
        val s = e.manager().run()
        assertEquals("counted once for the export the recovery finished", 5, s.filesUnmatched)
        assertFalse(e.exists())
    }

    @Test
    fun anExportKeptBecauseADateCannotBeReadIsFinishedAndCounted() {
        val e = Env(unreadableFolder = true)
        val lines = germanLines(20, 21) + listOf("30/02/25, 09:00 - Rohan Mehta: broken")
        writeZip(File(e.inbox, zipName), lines, listOf(20, 21))
        val s = e.sync()
        assertEquals(1, s.exportsUnreadableDates)
        assertFalse("moved out of the queue", e.exists())
        assertEquals(2, s.filesUnmatched)
    }

    // ---- 7: an iPhone export -----------------------------------------------------------------------------------

    @Test
    fun anIphoneExportReadsAsNothingMovesToCannotBeReadAndSendsNothing() {
        val e = Env(unreadableFolder = true)
        val text = "[25/12/26, 10:00:01] Meera Iyer: hello\n[25/12/26, 10:01:05] Rohan Mehta: hi there\n"
        ZipOutputStream(File(e.inbox, zipName).outputStream()).use { z ->
            z.putNextEntry(ZipEntry("_chat.txt"))
            z.write(text.toByteArray(Charsets.UTF_8))
            z.closeEntry()
        }
        val s = e.sync()
        assertEquals(0, s.messagesParsed)
        assertEquals(1, s.filesFailed)
        assertEquals(1, s.filesUnreadable)
        assertEquals(0, s.filesUnmatched)
        assertTrue("nothing was sent", e.fake.inserted.isEmpty())
        assertFalse(e.exists())
        assertTrue("it is set aside under Cannot be read", File(e.unreadable, zipName).isFile)
    }
}
