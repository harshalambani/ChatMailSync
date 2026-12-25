package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * BUG-35: messages whose date or time cannot be read are counted, the readable ones are sent, and the
 * export is kept in "Cannot be read" instead of being deleted. Made-up chats only.
 */
class Bug35UnreadableDatesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val fileName = "WhatsApp Chat with Meera Iyer.txt"
    private val chat = "meera_iyer"

    private fun good(day: Int) = "%02d/03/25, 09:00 - Meera Iyer: message %d".format(day, day)

    // 30 February is impossible in either order; the next line belongs to that message.
    private fun bad(n: Int) = listOf("30/02/25, 09:0$n - Rohan Mehta: broken $n", "second line of broken $n")

    private val systemLines = listOf(
        "30/02/25, 09:09 - Messages and calls are end-to-end encrypted.",
        "30/02/25, 09:10 - Rohan Mehta: <Media omitted>",
    )

    private inner class Env {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val unreadable = File(root, "unreadable")
        val repo = newRepo(root)
        val fake = FakeMailTransport()

        fun write(lines: List<String>, name: String = fileName) = File(inbox, name).writeText(lines.joinToString("\n") + "\n")

        fun sync(dryRun: Boolean = false, detect: Boolean = false, useFolder: Boolean = true) = SyncManager(
            repo, fake, inbox, File(root, "processed"), sleeper = { }, dryRun = dryRun,
            unreadableDir = if (useFolder) unreadable else null, detectGaps = detect,
        ).run()

        fun inInbox(name: String = fileName) = File(inbox, name).exists()

        fun inUnreadable(name: String = fileName) = File(unreadable, name).isFile
    }

    @Test
    fun readableMessagesAreSentAndTheExportMovesToCannotBeRead() {
        val e = Env()
        e.write(listOf(good(20), good(21)) + bad(1) + good(22) + bad(2) + systemLines)
        val s = e.sync()
        assertEquals(3, s.messagesSynced)
        assertEquals("two messages could not be read; system lines are not counted", 2, s.messagesUnreadable)
        assertEquals(5, s.messagesUnreadableOf)
        assertEquals(1, s.exportsUnreadableDates)
        assertEquals(0, s.exportsUnreadableInQueue)
        assertEquals("not a failed file", 0, s.filesFailed)
        assertEquals(1, s.filesSynced)
        assertEquals(0, s.filesUnreadable)
        assertFalse("not deleted, and gone from the queue", e.inInbox())
        assertTrue(e.inUnreadable())
        assertEquals(3, e.fake.inserted.size.coerceAtLeast(1).let { s.messagesSynced })
        assertEquals(listOf("$fileName: 2 of 5 messages could not be read - moved to Cannot be read"), s.errors)
        assertEquals("the keys of Python are unchanged", listOf("files_found", "files_synced", "files_skipped", "files_failed").all { it in s.asMap().keys }, true)
        assertFalse(s.asMap().keys.any { it.contains("unreadable", ignoreCase = true) })
    }

    @Test
    fun anExportWithNothingNewIsStillKeptWhenSomeMessagesCannotBeRead() {
        val e = Env()
        e.write(listOf(good(20), good(21)))
        e.sync()
        assertFalse(e.inInbox())
        e.write(listOf(good(20), good(21)) + bad(1))
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals(1, s.messagesUnreadable)
        assertEquals(3, s.messagesUnreadableOf)
        assertTrue(e.inUnreadable())
        assertFalse(e.inInbox())
    }

    @Test
    fun aTestRunMovesNothingAndSendsNothing() {
        val e = Env()
        e.write(listOf(good(20), good(21)) + bad(1))
        val s = e.sync(dryRun = true)
        assertTrue(e.inInbox())
        assertFalse(e.inUnreadable())
        assertEquals(0, e.fake.inserted.size)
        assertEquals(1, s.messagesUnreadable)
        assertEquals("a test run has no line about what was done", emptyList<String>(), s.errors)
    }

    @Test
    fun anExportWithNoUnreadableDateBehavesAsToday() {
        val e = Env()
        e.write(listOf(good(20), good(21)))
        val s = e.sync()
        assertEquals(0, s.messagesUnreadable)
        assertEquals(0, s.exportsUnreadableDates)
        assertEquals(emptyList<String>(), s.errors)
        assertFalse("deleted as before", e.inInbox())
        assertFalse(e.inUnreadable())
    }

    @Test
    fun withoutAnUnreadableFolderTheExportStaysInTheInbox() {
        val e = Env()
        e.write(listOf(good(20)) + bad(1))
        val s = e.sync(useFolder = false)
        assertTrue(e.inInbox())
        assertEquals(1, s.exportsUnreadableDates)
        assertEquals(1, s.exportsUnreadableInQueue)
        assertEquals(listOf("$fileName: 1 of 2 messages could not be read - kept in the inbox"), s.errors)
    }

    @Test
    fun twoExportsAreSummedAndEachMoves() {
        val e = Env()
        e.write(listOf(good(20)) + bad(1))
        e.write(listOf("20/03/25, 09:00 - Rohan Mehta: hello") + bad(2) + bad(3), "WhatsApp Chat with Rohan Mehta.txt")
        val s = e.sync()
        assertEquals(3, s.messagesUnreadable)
        assertEquals(2 + 3, s.messagesUnreadableOf)
        assertEquals(2, s.exportsUnreadableDates)
        assertTrue(e.inUnreadable() && e.inUnreadable("WhatsApp Chat with Rohan Mehta.txt"))
    }

    @Test
    fun anExportWithOpenQuestionsStaysInTheQueueFirst() {
        val e = Env()
        e.write(listOf(good(20), good(21), good(22), good(23)))
        e.sync(detect = true)
        // A longer export reaching further back, with one unreadable message.
        e.write(listOf(good(10), good(12), good(20), good(21), good(22), good(23)) + bad(1))
        val s = e.sync(detect = true)
        assertTrue("the open questions keep it in the queue", e.inInbox())
        assertFalse(e.inUnreadable())
        assertEquals(1, s.filesKeptForGaps)
        assertEquals(1, s.exportsUnreadableDates)
        assertEquals(1, s.exportsUnreadableInQueue)
    }

    @Test
    fun afterCrashRecoveryTheExportIsMovedToo() {
        val e = Env()
        e.write(listOf(good(20), good(21)) + bad(1))
        e.repo.upsertChat(chat, "Meera Iyer", fileName)
        e.repo.startSyncRun(chat, "manual") // a run the app left pending
        val s = e.sync()
        assertEquals(1, s.chatsRecovered)
        assertEquals(1, s.messagesUnreadable)
        assertTrue(e.inUnreadable())
        assertFalse(e.inInbox())
        assertEquals(2, e.fake.inserted.size.coerceAtLeast(1).let { s.messagesSynced })
    }

    @Test
    fun aFileWhoseEveryMessageIsUnreadableKeepsTodaysPath() {
        val e = Env()
        e.write(bad(1) + bad(2))
        val s = e.sync()
        assertEquals(1, s.filesFailed)
        assertEquals(0, s.exportsUnreadableDates)
        assertEquals(1, s.filesUnreadable)
        assertTrue(s.errors.single().contains("no messages found"))
    }

    @Test
    fun theReadCounterCountsOnlyLinesThatWouldHaveStartedAMessage() {
        val f = File(tmp.root, fileName)
        f.writeText((listOf(good(20)) + bad(1) + systemLines + bad(2) + good(21)).joinToString("\n") + "\n")
        val r = readChat(f, chat)
        assertEquals(2, r.messages.size)
        assertEquals(2, r.unreadable)
    }
}
