package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * BUG-47: an export that cannot be read leaves a failed run for a chat that never got a row. A restore of such a
 * backup must not call that a damaged entry. Made-up chats only (Meera Iyer, Rohan Mehta, Anita Rao).
 */
class Bug47FailedRunTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val openDb: OpenDb = { f -> SqliteJdbcStateDb(f.absolutePath) }
    private val meera = "WhatsApp Chat with Meera Iyer.txt"
    private val rohan = "WhatsApp Chat with Rohan Mehta.txt"
    private val empty = "WhatsApp Chat with Anita Rao.txt"
    private val emptyId = extractChatInfo(empty).chatId

    private fun text(who: String) = (20..23).joinToString("\n") { "$it/03/25, 09:00 - $who: $who message $it" } + "\n"

    private inner class Env(val root: File = tmp.newFolder()) {
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val repo = newRepo(File(root, "data"), BUNDLE_DB_NAME)
        val db = bundleDbPath(root).absolutePath
        val fake = FakeMailTransport()

        fun writeGood() {
            File(inbox, meera).writeText(text("Meera Iyer"))
            File(inbox, rohan).writeText(text("Rohan Mehta"))
        }

        fun sync() = SyncManager(
            repo,
            fake,
            inbox,
            File(root, "processed"),
            sleeper = { },
            unreadableDir = File(root, "unreadable"),
        ).run()

        fun column(sql: String) = SyncRunSupport.rows(db, sql, listOf("v")).map { it[0] }.toSet()

        fun chats() = column("SELECT chat_id AS v FROM chats")

        fun hashes() = column("SELECT hash AS v FROM message_hashes")
    }

    /** Two good exports and one that holds no message, one sync; then the app's own backup of it. */
    private fun origin(): Pair<Env, File> {
        val e = Env()
        e.writeGood()
        File(e.inbox, empty).writeText("")
        assertEquals(8, e.sync().messagesSynced)
        assertEquals(
            "the failed run names a chat that has no row",
            setOf(emptyId),
            e.column("SELECT chat_id AS v FROM sync_runs WHERE status = 'failed' AND chat_id NOT IN (SELECT chat_id FROM chats)"),
        )
        val bundle = File(tmp.newFolder(), "a.cmsbackup")
        exportBundle(e.root, bundle, openDb)
        return e to bundle
    }

    @Test
    fun aRestoreOnANewPhoneCountsNothingAsDamaged() {
        val (e, bundle) = origin()
        val target = Env()
        val result = importBundle(target.root, bundle, openDb)
        assertTrue(result.error, result.ok)
        assertEquals(e.chats(), target.chats())
        assertEquals(e.hashes(), target.hashes())
        assertEquals("damaged entries left out", 0, result.leftOut)
        assertTrue("no chat for the unreadable export", emptyId !in target.chats())
        target.writeGood()
        assertEquals(0, target.sync().messagesSynced)
        assertEquals(0, target.fake.inserted.size)
    }

    @Test
    fun aRestoreOnTheSamePhoneCountsNothingAsDamaged() {
        val (e, bundle) = origin()
        val all = e.hashes()
        val deleted = extractChatInfo(meera).chatId
        e.repo.deleteChat(deleted)
        assertEquals(4, e.hashes().size)
        val result = importBundle(e.root, bundle, openDb)
        assertTrue(result.error, result.ok)
        assertEquals("damaged entries left out", 0, result.leftOut)
        assertEquals(all, e.hashes())
        assertTrue(emptyId !in e.chats())
    }
}
