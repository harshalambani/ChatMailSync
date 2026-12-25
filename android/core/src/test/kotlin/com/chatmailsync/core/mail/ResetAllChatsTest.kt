package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch

/**
 * UX-18: reset every chat in one step, and the sync guard on both resets. Synthetic chats only
 * (Meera Iyer, Rohan Mehta). Nothing here opens a mail connection: the resets take no transport.
 */
class ResetAllChatsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun api(root: File) = CoreApi(root, { SqliteJdbcStateDb(it.absolutePath) })

    private fun text(name: String, vararg days: Int, word: String = "message") = days.joinToString("\n") { "%02d/03/25, 09:00 - %s: %s %d".format(it, name, word, it) } + "\n"

    private fun twoChatApi(): Pair<CoreApi, CountingTransport> {
        val a = api(tmp.newFolder())
        a.paths.inboxDir.mkdirs()
        File(a.paths.inboxDir, "WhatsApp Chat with Meera Iyer.txt").writeText(text("Meera Iyer", 20, 21))
        File(a.paths.inboxDir, "WhatsApp Chat with Rohan Mehta.txt").writeText(text("Rohan Mehta", 20, 21, 22, word = "meeting")) // BUG-40: other texts, not a rename
        val t = CountingTransport()
        a.sync(transport = t)
        // The fake transport leaves the thread fields empty; seed them so clearing them is visible.
        SqliteJdbcStateDb(a.paths.stateDbPath.absolutePath).use {
            it.exec(
                "UPDATE chats SET gmail_thread_id = 'thread1', gmail_label_id = 'label1', anchor_message_id = 'anchor1'",
                emptyList(),
            )
        }
        return a to t
    }

    private fun rows(a: CoreApi, sql: String, vararg cols: String) = SyncRunSupport.rows(a.paths.stateDbPath.absolutePath, sql, cols.toList())

    private fun count(a: CoreApi, table: String) = rows(a, "SELECT COUNT(*) AS n FROM $table", "n").first()[0]!!.toInt()

    private fun threadFields(a: CoreApi) = rows(
        a,
        "SELECT chat_id, gmail_thread_id, gmail_label_id, anchor_message_id FROM chats ORDER BY chat_id",
        "chat_id",
        "gmail_thread_id",
        "gmail_label_id",
        "anchor_message_id",
    )

    private inline fun <T> whileASyncHoldsTheLock(a: CoreApi, block: () -> T): T {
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
            return block()
        } finally {
            release.countDown()
            holder.join()
        }
    }

    @Test
    fun resetAllClearsEveryChatAndKeepsTheRest() {
        val (a, transport) = twoChatApi()
        a.setCutoff("Meera Iyer", "2025-01-01")
        SqliteJdbcStateDb(a.paths.stateDbPath.absolutePath).use {
            it.exec(
                "INSERT INTO pending_messages (chat_id, message_id, message_hash, recorded_at) VALUES ('meera_iyer','m1','h1','2026-01-01T00:00:00Z')",
                emptyList(),
            )
        }
        val sendersBefore = count(a, "chat_senders")
        val cutoffsBefore = count(a, "chat_cutoffs")
        assertEquals(2, count(a, "chats"))
        assertTrue(count(a, "message_hashes") > 0)
        val insertsBefore = transport.insertCalls

        assertTrue(threadFields(a).none { row -> row.drop(1).any { it == null } })

        val r = a.resetAll(true)

        assertEquals(true, r["ok"])
        assertEquals(2, r["chat_count"])
        assertEquals(5, r["archived_count"])
        assertEquals(0, count(a, "message_hashes"))
        assertEquals(0, count(a, "sync_runs"))
        assertTrue(threadFields(a).all { row -> row.drop(1).all { it == null } })
        // Kept: the chats themselves, cutoffs, senders, pending records.
        assertEquals(2, count(a, "chats"))
        assertEquals(cutoffsBefore, count(a, "chat_cutoffs"))
        assertEquals(sendersBefore, count(a, "chat_senders"))
        assertEquals(1, count(a, "pending_messages"))
        // No mail connection: the transport was never called again.
        assertEquals(insertsBefore, transport.insertCalls)
    }

    @Test
    fun resetAllClearsExactlyWhatPerChatResetClears() {
        val (all, _) = twoChatApi()
        val (one, _) = twoChatApi()
        all.resetAll(true)
        one.reset("Meera Iyer", true)
        one.reset("Rohan Mehta", true)
        for (table in listOf("message_hashes", "sync_runs", "chats", "chat_cutoffs", "chat_senders", "pending_messages")) {
            assertEquals(table, count(one, table), count(all, table))
        }
        assertEquals(threadFields(one), threadFields(all))
    }

    @Test
    fun withArchivedMailAndNoConfirmationNothingChanges() {
        val (a, _) = twoChatApi()
        val hashesBefore = count(a, "message_hashes")
        val fieldsBefore = threadFields(a)
        val r = a.resetAll()
        assertEquals(false, r["ok"])
        assertEquals(true, r["needs_confirmation"])
        assertEquals(hashesBefore, count(a, "message_hashes"))
        assertEquals(fieldsBefore, threadFields(a))
        assertTrue(count(a, "sync_runs") > 0)
    }

    @Test
    fun zeroChatsIsANoOp() {
        val a = api(tmp.newFolder())
        val r = a.resetAll()
        assertEquals(true, r["ok"])
        assertEquals(0, r["chat_count"])
        assertEquals(0, count(a, "chats"))
    }

    @Test
    fun previewReportsTheRealCountsAndChangesNothing() {
        val (a, _) = twoChatApi()
        val p = a.resetAllPreview()
        assertEquals(2, p["chat_count"])
        assertEquals(5, p["archived_count"])
        assertEquals(true, p["requires_confirmation"])
        assertEquals(5, count(a, "message_hashes"))
    }

    @Test
    fun resetAllRefusesWhileASyncHoldsTheLockAndChangesNothing() {
        val (a, _) = twoChatApi()
        val hashesBefore = count(a, "message_hashes")
        val fieldsBefore = threadFields(a)
        whileASyncHoldsTheLock(a) {
            val r = a.resetAll(true)
            assertEquals(false, r["ok"])
            assertEquals(true, r["sync_running"])
        }
        assertEquals(hashesBefore, count(a, "message_hashes"))
        assertEquals(fieldsBefore, threadFields(a))
        // After the sync lets go it works.
        assertEquals(true, a.resetAll(true)["ok"])
    }

    @Test
    fun perChatResetRefusesWhileASyncHoldsTheLockAndChangesNothing() {
        val (a, _) = twoChatApi()
        val hashesBefore = count(a, "message_hashes")
        val fieldsBefore = threadFields(a)
        whileASyncHoldsTheLock(a) {
            val r = a.reset("Meera Iyer", true)
            assertEquals(false, r["ok"])
            assertEquals(true, r["sync_running"])
            assertNull(r["chat_id"])
        }
        assertEquals(hashesBefore, count(a, "message_hashes"))
        assertEquals(fieldsBefore, threadFields(a))
        assertEquals(true, a.reset("Meera Iyer", true)["ok"])
    }

    @Test
    fun theRefusalNeverWaits() {
        val (a, _) = twoChatApi()
        whileASyncHoldsTheLock(a) {
            val start = System.nanoTime()
            a.resetAll(true)
            a.reset("Meera Iyer", true)
            assertTrue("a refusal must be immediate", (System.nanoTime() - start) / 1_000_000 < 2_000)
        }
    }

    @Test
    fun aFailurePartWayRollsBackSoNoChatIsHalfReset() {
        val (a, _) = twoChatApi()
        val hashesBefore = count(a, "message_hashes")
        val runsBefore = count(a, "sync_runs")
        SqliteJdbcStateDb(a.paths.stateDbPath.absolutePath).use {
            it.exec(
                "CREATE TRIGGER boom BEFORE UPDATE ON chats BEGIN SELECT RAISE(ABORT, 'boom'); END",
                emptyList(),
            )
        }
        try {
            a.resetAll(true)
            fail("the failure must surface")
        } catch (_: CoreApiException) {
            // expected
        }
        assertEquals(hashesBefore, count(a, "message_hashes"))
        assertEquals(runsBefore, count(a, "sync_runs"))
        assertFalse(threadFields(a).all { row -> row.drop(1).all { it == null } })
    }
}
