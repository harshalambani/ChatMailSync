package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** UX-16: the overall line on the Sync progress screen. */
class Ux16OverallProgressTest {

    private val name = "Meera Iyer"

    private fun files(n: Int) = mapOf("type" to "files_total", "n" to n)
    private fun syncing() = mapOf("type" to "syncing", "name" to name)
    private fun chunk(done: Int, all: Int, mine: Int = 10, mineAll: Int = 918) = mapOf(
        "type" to "chunk",
        "name" to name,
        "msgs_done" to mine,
        "total_msgs" to mineAll,
        "global_done" to done,
        "global_total" to all,
    )
    private fun fileDone(done: Int, total: Int) = mapOf("type" to "file_done", "done" to done, "total" to total)
    private fun upload(before: Int, all: Int) = mapOf(
        "type" to "upload",
        "name" to name,
        "email" to 1,
        "total_emails" to 2,
        "email_msgs" to 5,
        "sent" to 100L,
        "total" to 1000L,
        "global_before" to before,
        "global_total" to all,
    )

    private fun tracker(vararg events: Map<String, Any?>) = ProgressTracker().also { t -> events.forEach { t.feed(it) } }
    private fun overall(t: ProgressTracker) = t.state.overall

    @Test
    fun `overall comes from the chunk event with chat N of M`() {
        val t = tracker(files(4), syncing(), chunk(849, 3434))
        assertEquals("Overall: 849 / 3434 messages, chat 1 of 4", overall(t))
        assertEquals(overall(t), t.state.asDict()["overall"])
    }

    @Test
    fun `N counts finished files plus one and never exceeds M`() {
        val t = tracker(files(4), syncing(), chunk(10, 100), fileDone(2, 4))
        assertEquals("Overall: 10 / 100 messages, chat 3 of 4", overall(t))
        t.feed(fileDone(4, 4))
        t.feed(syncing())
        t.feed(chunk(100, 100))
        assertTrue(overall(t).endsWith("chat 4 of 4"))
        t.feed(fileDone(9, 4))
        assertTrue(overall(t).endsWith("chat 4 of 4"))
    }

    @Test
    fun `overall never moves backwards on an out-of-order event`() {
        val t = tracker(files(2), syncing(), chunk(500, 1000))
        t.feed(chunk(200, 1000))
        assertEquals("Overall: 500 / 1000 messages, chat 1 of 2", overall(t))
        t.feed(upload(100, 1000))
        assertEquals("Overall: 500 / 1000 messages, chat 1 of 2", overall(t))
    }

    @Test
    fun `an upload event moves it forward through global_before`() {
        val t = tracker(files(2), syncing(), chunk(100, 1000), upload(300, 1000))
        assertEquals("Overall: 300 / 1000 messages, chat 1 of 2", overall(t))
    }

    @Test
    fun `done is never shown above the total`() {
        val t = tracker(files(1), syncing(), chunk(1200, 1000))
        assertEquals("Overall: 1000 / 1000 messages, chat 1 of 1", overall(t))
    }

    @Test
    fun `empty when the total is zero or unknown`() {
        assertEquals("", overall(tracker(files(2), syncing(), chunk(0, 0))))
        assertEquals("", overall(tracker(files(2), syncing())))
        assertEquals("", overall(tracker()))
        assertEquals("", overall(tracker(files(2), syncing(), upload(5, 0))))
    }

    @Test
    fun `empty after done or error`() {
        val done = tracker(files(2), syncing(), chunk(5, 10), mapOf("type" to "done"))
        assertEquals("", done.state.overall)
        val failed = tracker(files(2), syncing(), chunk(5, 10), mapOf("type" to "error"))
        assertEquals("", failed.state.overall)
    }

    @Test
    fun `without a file count the line has no chat part`() {
        assertEquals("Overall: 5 / 10 messages", overall(tracker(syncing(), chunk(5, 10))))
    }

    @Test
    fun `the overall line carries no chat name`() {
        val t = tracker(files(2), syncing(), chunk(5, 10))
        assertEquals(name, t.state.chat)
        assertFalse(overall(t).contains(name))
        assertFalse(overall(t).contains("Meera"))
        assertFalse(overall(t).contains("@"))
    }

    @Test
    fun `the text line is byte-identical to before for the same event stream`() {
        val t = ProgressTracker()
        t.feed(files(4))
        t.feed(syncing())
        t.feed(chunk(849, 3434, mine = 849, mineAll = 918))
        assertEquals("Syncing: Meera Iyer \u2014 849 / 918 messages", t.state.line)
        t.feed(upload(849, 3434))
        assertEquals("Syncing: Meera Iyer \u2014 849 / 918 messages\nSending email 1 of 2: 0 / 1 MB", t.state.line)
        assertEquals(25, t.state.percent)
    }
}
