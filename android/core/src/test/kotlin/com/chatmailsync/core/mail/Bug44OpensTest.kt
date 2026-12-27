package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.msg
import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime

/**
 * BUG-44: filtering an export opens the database the same few times whatever its size, and what one
 * file stored is still passed over in the next. Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class Bug44OpensTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val chat = "meera_iyer"

    private var opens = 0

    private inner class Env {
        val root: File = tmp.newFolder()
        private val path = File(root, "state.db").absolutePath
        val repo = StateRepository(clock = { "2025-03-14T09:40:00" }) {
            opens++
            SqliteJdbcStateDb(path)
        }.also {
            it.initDb()
            it.upsertChat(chat, "Meera Iyer", "a.txt")
        }
    }

    /** [n] messages in pairs of identical copies, so both ledger questions are asked. */
    private fun messages(n: Int, chatId: String = chat) = (0 until n).map {
        msg(chatId, LocalDateTime.of(2025, 1, 1, 9, 0).plusMinutes((it / 2).toLong()).withSecond(1).toString(), "Meera Iyer", "text ${it / 2}")
            .copy(occurrence = it % 2 + 1)
    }

    /** Files [list] as sent; [sender] is the name the fingerprint was made with, when that was another one. */
    private fun file(e: Env, list: List<ParsedMessage>, sender: String? = null) {
        val run = e.repo.startSyncRun(chat)
        e.repo.insertMessageHashes(
            list.map {
                val hash = StateRepository.computeMessageHash(chat, it.timestampIso, sender ?: it.sender, it.body, it.occurrence)
                StateRepository.HashEntry(hash, chat, it.timestampIso, run)
            },
        )
    }

    @Test
    fun theDatabaseIsNotOpenedForEveryMessage() {
        fun count(n: Int): Int {
            val e = Env()
            val list = messages(n)
            file(e, list.filter { it.occurrence == 1 }.take(n / 4))
            opens = 0
            filterMessages(e.repo, list, chat, null, null)
            return opens
        }
        val small = count(50)
        val large = count(3000)
        assertEquals("openings for 50 and for 3000 messages", small, large)
        assertTrue("openings: $large", large <= 3)
    }

    @Test
    fun aChatWithLinkedNamesDoesNotOpenItForEveryMessageEither() {
        fun count(n: Int): Pair<Int, Int> {
            val e = Env()
            e.repo.addChatLink("meera_i", chat)
            e.repo.recordChatSenders(chat, mapOf("Meera I" to n))
            val list = messages(n)
            // First copies only, filed when the sender still had the old name: each covers its second copy.
            file(e, list.filter { it.occurrence == 1 }, sender = "Meera I")
            val manager = SyncManager(e.repo, FakeMailTransport(), File(e.root, "inbox"), File(e.root, "processed"), sleeper = { })
            opens = 0
            val result = manager.filterFor(chat, list, list.last().timestampIso)
            return opens to result.skipped
        }
        val (small, skippedSmall) = count(50)
        val (large, skippedLarge) = count(3000)
        assertEquals("openings for 50 and for 3000 messages", small, large)
        assertEquals(50, skippedSmall)
        assertEquals(3000, skippedLarge)
    }

    @Test
    fun whatTheFirstFileStoredIsPassedOverInTheSecond() {
        val root = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val repo = newRepo(root)
        val fake = FakeMailTransport()
        val name = "WhatsApp Chat with Meera Iyer.txt"
        fun line(minute: Int, body: String) = "14/03/25, 09:%02d - Meera Iyer: $body".format(minute)
        File(inbox, name).writeText(listOf(line(1, "one"), line(2, "two"), line(2, "two")).joinToString("\n") + "\n")
        File(inbox, "WhatsApp Chat with Meera Iyer (1).txt").writeText(
            listOf(line(1, "one"), line(2, "two"), line(2, "two"), line(3, "three")).joinToString("\n") + "\n",
        )
        val result = SyncManager(repo, fake, inbox, File(root, "processed"), sleeper = { }).run()
        assertEquals(4, result.messagesSynced)
    }
}
