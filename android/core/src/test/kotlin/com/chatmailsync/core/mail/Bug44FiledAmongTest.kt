package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.msg
import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * BUG-44: asking the ledger once for a whole list gives the same answer as asking for each message.
 * Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class Bug44FiledAmongTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val chat = "meera_iyer"
    private val other = "rohan_mehta"
    private val before = "2025-01-01T10:00:00"
    private val switch = "2025-02-01T00:00:00"
    private val after = "2025-03-01T10:00:00"

    private inner class Env {
        var now = before
        val root: File = tmp.newFolder()
        val repo = newRepo(root, clock = { now })
        val oldRun: Long
        val newRun: Long

        init {
            repo.upsertChat(chat, "Meera Iyer", "a.txt")
            repo.upsertChat(other, "Rohan Mehta", "b.txt")
            oldRun = repo.startSyncRun(chat)
            now = after
            newRun = repo.startSyncRun(chat)
        }

        fun switchOn() = repo.setAppState(StateRepository.OCCURRENCE_SINCE_KEY, switch)

        fun exec(sql: String) = SqliteJdbcStateDb(File(root, "state.db").absolutePath).use { it.exec(sql, emptyList()) }

        fun file(m: ParsedMessage, run: Long, under: String = chat) = repo.insertMessageHashes(
            listOf(StateRepository.HashEntry(hashOf(m), under, m.timestampIso, run)),
        )
    }

    private fun hashOf(m: ParsedMessage) = StateRepository.computeMessageHash(m.chatId, m.timestampIso, m.sender, m.body, m.occurrence)

    private fun one(body: String, occurrence: Int = 1) = msg(chat, "2025-01-05T09:00:00", "Meera Iyer", body).copy(occurrence = occurrence)

    private fun copies(body: String, n: Int) = (1..n).map { one(body, it) }

    /** Every kind of message the ledger question can meet, with the rows that make it so. */
    private fun mixed(e: Env): List<ParsedMessage> {
        val list = ArrayList<ParsedMessage>()
        fun add(ms: List<ParsedMessage>) = list.addAll(ms)
        fun row(body: String, run: Long, under: String = chat) = e.file(one(body), run, under)
        add(listOf(one("filed"), one("new")))
        row("filed", e.newRun)
        for (n in listOf(2, 3)) {
            for (filed in 0..2) {
                val ms = copies("copies $n filed $filed", n)
                add(ms)
                ms.take(filed).forEach { e.file(it, e.newRun) }
            }
        }
        add(copies("first filed before the switch", 3))
        row("first filed before the switch", e.oldRun)
        add(copies("first filed after the switch", 3))
        row("first filed after the switch", e.newRun)
        add(copies("run is gone", 2))
        row("run is gone", 9001)
        add(copies("run without a start", 2))
        add(copies("run with a damaged start", 2))
        add(copies("under another chat", 2))
        row("under another chat", e.oldRun, other)
        add(listOf(one("second copy only", 2)))
        e.file(one("second copy only", 2), e.newRun)

        // Runs with no usable start time, made as a restored backup can hold them.
        e.exec("INSERT INTO sync_runs (run_id, chat_id, status, trigger, started_at) VALUES (9002, '$chat', 'complete', 'manual', '')")
        e.exec("INSERT INTO sync_runs (run_id, chat_id, status, trigger, started_at) VALUES (9003, '$chat', 'complete', 'manual', 'zzzz')")
        row("run without a start", 9002)
        row("run with a damaged start", 9003)

        // Damaged fields, read as warily when asked together: a start time that is bytes, a bare number or
        // far ahead, and a run id that is no number.
        listOf("X'0102'", "5", "'2999-01-01T00:00:00'").forEachIndexed { i, start ->
            val run = 9004L + i
            e.exec("INSERT INTO sync_runs (run_id, chat_id, status, trigger, started_at) VALUES ($run, '$chat', 'complete', 'manual', $start)")
            add(copies("damaged start $i", 2))
            row("damaged start $i", run)
        }
        listOf("'abc'", "X'01'").forEachIndexed { i, runId ->
            add(copies("damaged run id $i", 2))
            row("damaged run id $i", e.newRun)
            e.exec("UPDATE message_hashes SET run_id = $runId WHERE hash = '${hashOf(one("damaged run id $i"))}'")
        }
        return list
    }

    private fun assertSameAnswer(e: Env, list: List<ParsedMessage>) {
        val together = e.repo.filedAmong(list)
        for (m in list) assertEquals("${m.body} #${m.occurrence}", e.repo.isMessageFiled(m), m in together)
        assertEquals(list.count { e.repo.isMessageFiled(it) }, list.count { it in together })
    }

    @Test
    fun theSameAnswerAsOneByOneForEveryKindOfRow() {
        val e = Env()
        e.switchOn()
        val list = mixed(e)
        assertSameAnswer(e, list)
        val together = e.repo.filedAmong(list)
        fun filedCopies(body: String) = list.filter { it.body == body && it in together }.map { it.occurrence }
        assertEquals(listOf(1), filedCopies("filed"))
        assertEquals(emptyList<Int>(), filedCopies("new"))
        assertEquals(emptyList<Int>(), filedCopies("copies 3 filed 0"))
        assertEquals(listOf(1), filedCopies("copies 3 filed 1"))
        assertEquals(listOf(1, 2), filedCopies("copies 3 filed 2"))
        assertEquals(listOf(1, 2, 3), filedCopies("first filed before the switch"))
        assertEquals(listOf(1), filedCopies("first filed after the switch"))
        assertEquals(listOf(1, 2), filedCopies("run is gone"))
        assertEquals(listOf(1, 2), filedCopies("run without a start"))
        assertEquals(listOf(1, 2), filedCopies("run with a damaged start"))
        assertEquals(listOf(1, 2), filedCopies("under another chat"))
        assertEquals(listOf(2), filedCopies("second copy only"))
        for (i in 0..2) {
            assertEquals("damaged start $i", listOf(1, 2), filedCopies("damaged start $i"))
            if (i < 2) assertEquals("damaged run id $i", listOf(1, 2), filedCopies("damaged run id $i"))
        }
    }

    @Test
    fun withNoSwitchRecordedEveryFirstRowCoversItsCopies() {
        val e = Env()
        val list = mixed(e)
        assertSameAnswer(e, list)
        assertTrue(e.repo.filedAmong(list).containsAll(list.filter { it.body == "first filed after the switch" }))
    }

    @Test
    fun theLegacyQuestionForManyRowsIsTheOneForEachRow() {
        for (switched in listOf(true, false)) {
            val e = Env()
            if (switched) e.switchOn()
            val hashes = mixed(e).map { hashOf(it) }.distinct()
            assertEquals(hashes.filter { e.repo.isLegacyRow(it) }.toSet(), e.repo.legacyRowsAmong(hashes))
        }
    }

    @Test
    fun anEmptyListAndAnEmptyLedger() {
        val e = Env()
        assertTrue(e.repo.filedAmong(emptyList()).isEmpty())
        assertTrue(e.repo.legacyRowsAmong(emptyList()).isEmpty())
        assertTrue(e.repo.filedAmong(copies("new", 3)).isEmpty())
    }

    @Test
    fun equalMessagesThatAreTwoObjectsAreEachAnswered() {
        val e = Env()
        val a = one("filed")
        val b = one("filed")
        e.file(a, e.newRun)
        val together = e.repo.filedAmong(listOf(a, b, a))
        assertTrue(a in together && b in together)
        assertEquals(2, together.size)
    }

    @Test
    fun nothingIsLostAtTheEdgesOfABatch() {
        val e = Env()
        e.switchOn()
        val max = StateRepository.MAX_BOUND_VALUES
        val n = max * 2 + 1
        val list = (0 until n).map { one("n$it") }
        val edges = setOf(0, max - 1, max, 2 * max - 1, 2 * max, n - 1)
        edges.forEach { e.file(list[it], e.newRun) }
        val together = e.repo.filedAmong(list)
        assertEquals(edges, list.indices.filter { list[it] in together }.toSet())

        // The same for the second question, which only 2nd copies ask.
        val seconds = (0 until n).map { one("c$it", 2) }
        edges.forEach { e.file(one("c$it"), e.oldRun) }
        val covered = e.repo.filedAmong(seconds)
        assertEquals(edges, seconds.indices.filter { seconds[it] in covered }.toSet())
    }
}
