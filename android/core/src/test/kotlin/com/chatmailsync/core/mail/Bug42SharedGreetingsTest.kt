package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * BUG-42: a greeting sent to several people is in all their chats, so two shared messages no longer make a new
 * contact look like a renamed chat. Every name and number is made up.
 */
class Bug42SharedGreetingsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val self = "Meera Iyer"
    private val first = "Anil Rao"
    private val others = listOf("Bina Das", "Chetan Pai", "Divya Sen")

    private inner class Env {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val repo = newRepo(root)
        val transport = FakeMailTransport()

        /** One message per day: on a day in [shared] a greeting of mine that every chat holds, else one only [who] holds. */
        fun write(who: String, shared: Set<Int>, days: IntRange, edited: Set<Int> = emptySet()) {
            File(inbox, "WhatsApp Chat with $who.txt").writeText(
                days.joinToString("\n") {
                    val line = when {
                        it in shared -> "$self: greetings to all $it"
                        it in edited -> "$who: changed on $it"
                        else -> "$who: from $who on $it"
                    }
                    "%02d/03/25, 09:00 - %s".format(it, line)
                } + "\n",
            )
        }

        /** The same chat under [newName]: days [days] of what [who] wrote, the texts of [edited] changed. */
        fun writeRenamed(who: String, newName: String, days: IntRange, edited: Set<Int>) {
            File(inbox, "WhatsApp Chat with $newName.txt").writeText(
                days.joinToString("\n") {
                    val words = if (it in edited) "changed" else "message"
                    "%02d/03/25, 09:00 - %s: %s %d".format(it, if (it % 2 == 0) self else who, words, it)
                } + "\n",
            )
        }

        fun sync(): SyncStats = SyncManager(repo, transport, inbox, File(root, "processed"), sleeper = { }).run()

        fun proposals(): List<LinkProposal> = scanLinkProposals(repo, inbox)

        fun archived(who: String): Int = repo.countArchivedMessages(extractChatInfo("WhatsApp Chat with $who.txt").chatId)
    }

    @Test
    fun newContactsWithTwoGreetingsOfAnEarlierChatAreNeitherAskedAboutNorHeld() {
        val e = Env()
        e.write(first, setOf(1, 2), 1..10)
        e.sync()
        for (who in others) e.write(who, setOf(1, 2), 1..10)
        assertEquals("no question", emptyList<LinkProposal>(), e.proposals())
        val stats = e.sync()
        assertEquals(0, stats.filesHeld)
        assertEquals("every message once", 40, e.transport.inserted.size)
        for (who in others) assertEquals(who, 10, e.archived(who))
    }

    @Test
    fun newContactsThatShareHalfOfTheirMessagesWithAnEarlierChatAreNotHeld() {
        val e = Env()
        val shared = setOf(1, 3, 5, 7, 9)
        e.write(first, shared, 1..10)
        e.sync()
        for (who in others) e.write(who, shared, 1..10)
        assertTrue(e.proposals().isEmpty())
        assertEquals(0, e.sync().filesHeld)
        assertEquals(40, e.transport.inserted.size)
    }

    @Test
    fun threeQuartersAsksAndOneMessageFewerFilesAChatOfItsOwn() {
        val asked = Env()
        asked.writeRenamed(first, first, 1..12, emptySet())
        asked.sync()
        asked.writeRenamed("Anil R", "Anil R", 1..12, setOf(3, 7, 11))
        assertEquals("9 of 12", 1, asked.proposals().size)
        assertEquals(1, asked.sync().filesHeld)

        val own = Env()
        own.writeRenamed(first, first, 1..12, emptySet())
        own.sync()
        own.writeRenamed("Anil R", "Anil R", 1..12, setOf(1, 3, 7, 11))
        assertTrue("8 of 12", own.proposals().isEmpty())
        assertEquals(0, own.sync().filesHeld)
        assertEquals(2, own.repo.listChats().size)
        assertEquals(12, own.archived("Anil R"))
    }

    private fun damage(e: Env, where: String) {
        SqliteJdbcStateDb(File(e.root, "state.db").absolutePath).use { it.exec("UPDATE message_hashes SET message_ts = '' $where", emptyList()) }
    }

    @Test
    fun anArchiveWithoutAnyUsableTimeStillAsksFromTwoSharedMessages() {
        val e = Env()
        e.write(first, setOf(1, 2), 1..10)
        e.sync()
        damage(e, "")
        e.write("Bina Das", setOf(1, 2), 1..10)
        assertEquals(1, e.proposals().size)
        assertEquals(1, e.sync().filesHeld)
    }

    @Test
    fun oneDamagedRowDoesNotStretchTheRangeToTheBeginning() {
        val e = Env()
        // The earlier chat holds days 10 to 17, one of them without a usable time.
        e.write(first, setOf(10, 11, 12), 10..17)
        e.sync()
        damage(e, "WHERE rowid = 8")
        // The new name shares three of its four messages from day 10 on; the eight before are outside the range.
        e.write("Bina Das", setOf(10, 11, 12), 2..13)
        assertEquals(1, e.proposals().size)
    }
}
