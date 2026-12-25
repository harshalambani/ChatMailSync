package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * BUG-34: "Delete from list" is refused while a sync runs, like Reset (UX-18). Synthetic chats only
 * (Meera Iyer, Rohan Mehta). The tables are read from the database itself, so a table added later is covered.
 */
class DeleteDuringSyncTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun api(root: File) = CoreApi(root, { SqliteJdbcStateDb(it.absolutePath) })

    private fun text(name: String, vararg days: Int) = days.joinToString("\n") { "%02d/03/25, 09:00 - %s: message %d".format(it, name, it) } + "\n"

    private fun export(a: CoreApi, who: String, vararg days: Int) {
        a.paths.inboxDir.mkdirs()
        File(a.paths.inboxDir, "WhatsApp Chat with $who.txt").writeText(text(who, *days))
    }

    private fun dbRows(a: CoreApi, sql: String, vararg cols: String) = SyncRunSupport.rows(a.paths.stateDbPath.absolutePath, sql, cols.toList())

    private fun tables(a: CoreApi): List<String> = dbRows(a, "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name", "name").map { it[0]!! }

    /** Every table, every row, as text: equal before and after means nothing changed. */
    private fun dump(a: CoreApi): Map<String, List<List<String?>>> = SqliteJdbcStateDb(a.paths.stateDbPath.absolutePath).use { db ->
        val out = LinkedHashMap<String, List<List<String?>>>()
        for (t in tables(a)) {
            val cols = db.query("PRAGMA table_info($t)").map { it["name"] as String }
            out[t] = db.query("SELECT * FROM \"$t\"").map { row -> cols.map { row[it]?.toString() } }.sortedBy { it.toString() }
        }
        out
    }

    /** Rows of [chatId] in every table that has a chat_id column. */
    private fun rowsOfChat(a: CoreApi, chatId: String): Map<String, Int> = SqliteJdbcStateDb(a.paths.stateDbPath.absolutePath).use { db ->
        val out = LinkedHashMap<String, Int>()
        for (t in tables(a)) {
            val cols = db.query("PRAGMA table_info($t)").map { it["name"] as String }
            if ("chat_id" !in cols) continue
            out[t] = (db.query("SELECT COUNT(*) AS n FROM \"$t\" WHERE chat_id = ?", listOf(chatId)).first()["n"] as Number).toInt()
        }
        out
    }

    /** Passes everything to [inner] but waits before the second email goes out. */
    private class BlockAtSecond(private val inner: MailTransport) : MailTransport by inner {
        val reached = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        private var calls = 0

        override fun messagesInsert(rawMessageBytes: ByteArray, folder: String, threadId: String?): ImapTransport.InsertResult {
            calls++
            if (calls == 2) {
                reached.countDown()
                check(proceed.await(60, TimeUnit.SECONDS)) { "the test never let the sync go on" }
            }
            return inner.messagesInsert(rawMessageBytes, folder, threadId)
        }
    }

    @Test(timeout = 120_000)
    fun aDeleteDuringARealSyncIsRefusedAndNothingChanges() {
        val a = api(tmp.newFolder())
        export(a, "Meera Iyer", 20, 21, 22)
        val transport = BlockAtSecond(CountingTransport())
        var syncResult: Map<String, Any?>? = null
        val worker = Thread { syncResult = a.sync(transport = transport) }
        worker.start()
        try {
            assertTrue("the sync reached email 2", transport.reached.await(60, TimeUnit.SECONDS))
            val before = dump(a)
            val r = a.deleteChat("Meera Iyer")
            assertEquals(false, r["ok"])
            assertEquals(true, r["sync_running"])
            assertNotNull(r["error"])
            assertEquals("nothing was changed", before, dump(a))
        } finally {
            transport.proceed.countDown()
            worker.join(60_000)
        }
        assertNotNull(syncResult)
        val id = dbRows(a, "SELECT chat_id FROM chats", "chat_id").single()[0]!!
        assertEquals("all three messages are filed", 3, rowsOfChat(a, id)["message_hashes"])
        assertTrue("the senders are kept", rowsOfChat(a, id)["chat_senders"]!! > 0)
        assertEquals("complete", dbRows(a, "SELECT status FROM sync_runs WHERE chat_id = '$id'", "status").single()[0])

        val done = a.deleteChat("Meera Iyer")
        assertEquals(true, done["ok"])
        val left = rowsOfChat(a, id).filterValues { it > 0 }
        assertEquals("no table keeps a row of the deleted chat", emptyMap<String, Int>(), left)
    }

    @Test(timeout = 60_000)
    fun aDeleteWhileTheLockIsHeldReturnsAtOnceAndChangesNothing() {
        val a = api(tmp.newFolder())
        export(a, "Meera Iyer", 20, 21)
        a.sync(transport = CountingTransport())
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread {
            a.syncLock.lock()
            try {
                held.countDown()
                release.await()
            } finally {
                a.syncLock.unlock()
            }
        }
        holder.start()
        held.await()
        try {
            val before = dump(a)
            // The lock is released only after this block: a delete that waited would never return.
            val r = a.deleteChat("Meera Iyer")
            assertEquals(false, r["ok"])
            assertEquals(true, r["sync_running"])
            assertEquals(before, dump(a))
            val unknown = a.deleteChat("nobody")
            assertEquals("an unknown name is refused the same way while a sync runs", true, unknown["sync_running"])
        } finally {
            release.countDown()
            holder.join()
        }
    }

    @Test
    fun withNoSyncTheTwoAnswersAreUnchanged() {
        val a = api(tmp.newFolder())
        export(a, "Rohan Mehta", 20, 21)
        a.sync(transport = CountingTransport())
        val ok = a.deleteChat("Rohan Mehta")
        assertEquals(linkedMapOf<String, Any?>("ok" to true, "chat_id" to "rohan_mehta", "display_name" to "Rohan Mehta", "error" to null), ok)
        val none = a.deleteChat("nobody")
        assertEquals(listOf("ok", "chat_id", "display_name", "error"), none.keys.toList())
        assertEquals(false, none["ok"])
        assertFalse(none.containsKey("sync_running"))
        assertEquals("No chat found matching 'nobody'", none["error"])
        assertTrue("the lock is free again", a.syncLock.tryLock().also { if (it) a.syncLock.unlock() })
    }

    @Test
    fun aResetOfAChatWithLeftoverRowsLetsEveryMessageGoOutAgain() {
        val a = api(tmp.newFolder())
        export(a, "Meera Iyer", 20, 21, 22)
        val t = CountingTransport()
        a.sync(transport = t)
        assertEquals(3, t.insertCalls)
        // What an older version left behind: the chat and run rows are gone, the message and sender rows stay.
        SqliteJdbcStateDb(a.paths.stateDbPath.absolutePath).use {
            it.exec("DELETE FROM chats", emptyList())
            it.exec("DELETE FROM sync_runs", emptyList())
        }
        val id = "meera_iyer"
        assertEquals(3, rowsOfChat(a, id)["message_hashes"])
        // Shared again: the leftovers count as filed, so nothing goes out.
        export(a, "Meera Iyer", 20, 21, 22)
        a.sync(transport = t)
        assertEquals("the leftovers hide the messages", 3, t.insertCalls)
        // A Reset of the chat (it exists again) clears them, and the next share sends everything.
        assertEquals(true, a.reset(id, true)["ok"])
        assertEquals(0, rowsOfChat(a, id)["message_hashes"])
        export(a, "Meera Iyer", 20, 21, 22)
        a.sync(transport = t)
        assertEquals(6, t.insertCalls)
    }
}
