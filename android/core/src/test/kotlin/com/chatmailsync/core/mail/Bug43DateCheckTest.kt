package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * BUG-43: an export whose dates make no sense (year first, another calendar) is refused and kept, and nothing is sent
 * from it. Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class Bug43DateCheckTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val chat = "meera_iyer"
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

    private val start = LocalDateTime.of(2025, 6, 1, 9, 0)

    private fun line(t: LocalDateTime, i: Int, pattern: String = "dd/MM/yy, HH:mm") = "${t.format(DateTimeFormatter.ofPattern(pattern))} - Meera Iyer: message $i"

    /** Year first with two digits, as some languages write it: 40 messages over 40 days. */
    private val yearFirst = (0 until 40).joinToString("") { line(LocalDateTime.of(2025, 11, 20, 9, 0).plusDays(it.toLong()), it, "yy/MM/dd, HH:mm") + "\n" }
    private val buddhist = "14/12/2568, 09:00 - Meera Iyer: one\n14/12/2568, 09:01 - Rohan Mehta: two\n"
    private val islamic = "14/12/68, 09:00 - Meera Iyer: one\n14/12/68, 09:01 - Rohan Mehta: two\n"

    /** [total] messages, one a day from June 2025, of which [odd] lines carry a date of 2005. */
    private fun mixed(total: Int, odd: Int): String = (0 until total).joinToString("") {
        val t = start.plusDays(it.toLong())
        line(if (it in 1..odd) t.minusYears(20) else t, it) + "\n"
    }

    private fun file(text: String, fileName: String = name): File = File(tmp.newFolder(), fileName).also { it.writeText(text) }

    private fun millis(day: LocalDate) = day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private class Env(val root: File) {
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val processed = File(root, "processed")
        val unreadable = File(root, "unreadable")
        val db = File(root, "state.db").absolutePath
        val repo = newRepo(root, "state.db")
    }

    private fun env() = Env(tmp.newFolder())

    private fun sync(e: Env, t: MailTransport, detect: Boolean = true) = SyncManager(
        e.repo,
        t,
        e.inbox,
        e.processed,
        sleeper = { },
        unreadableDir = e.unreadable,
        detectGaps = detect,
    ).run()

    private fun reasons(e: Env): List<String?> = SyncRunSupport.rows(e.db, "SELECT error_message FROM sync_runs ORDER BY run_id", listOf("error_message")).map { it[0] }

    private fun assertRefused(text: String) {
        val read = readChat(file(text), chat)
        assertTrue("refused", read.badDates)
        assertTrue(read.messages.isEmpty())
        assertEquals("every message counts as unreadable", parseFile(file(text), chat).count(), read.unreadable)
        for (detect in listOf(false, true)) {
            val e = env()
            File(e.inbox, name).writeText(text)
            val t = CountingTransport()
            val stats = sync(e, t, detect)
            assertEquals("the mailbox gets nothing", 0, t.insertCalls)
            assertEquals(text, File(e.unreadable, name).readText())
            assertEquals(1, stats.filesFailed)
            assertEquals(listOf("$name: the dates in this export do not make sense - moved to Cannot be read"), stats.errors)
            assertEquals(listOf<String?>("the dates in this export do not make sense"), reasons(e))
            assertEquals(0, e.repo.listChats().size)
        }
    }

    private fun assertReadAsBefore(text: String, nowMillis: Long = System.currentTimeMillis()) {
        val f = file(text)
        val read = readChat(f, chat, nowMillis = nowMillis)
        assertFalse(read.badDates)
        assertEquals("the same messages, so the same fingerprints", parseFile(f, chat).toList(), read.messages)
        assertTrue(read.messages.isNotEmpty())
    }

    // ---- 1, 2 and 8 ------------------------------------------------------------------------------------------------

    @Test
    fun aYearFirstExportWithTwoDigitsIsRefusedInBothRegions() {
        for (r in listOf("DMY", "MDY")) {
            DateOrderRegion.provider = { r }
            assertRefused(yearFirst)
        }
    }

    @Test
    fun datesOfAnotherCalendarAreRefusedInBothRegions() {
        for (r in listOf("DMY", "MDY")) {
            DateOrderRegion.provider = { r }
            assertRefused(buddhist)
            assertRefused(islamic)
        }
    }

    // ---- 3 ---------------------------------------------------------------------------------------------------------

    @Test
    fun oneOldLineInThirtyIsReadAsToday() = assertReadAsBefore(mixed(30, 1))

    @Test
    fun twoOldLinesOutOfFiveAreReadAsToday() = assertReadAsBefore(mixed(5, 2))

    @Test
    fun threeOldLinesOutOfFortyAreReadAsToday() = assertReadAsBefore(mixed(40, 3))

    @Test
    fun fourOldLinesOutOfFortyAreRefused() = assertRefused(mixed(40, 4))

    @Test
    fun aDateImpossibleInTheOrderIsNotCountedAsOdd() {
        val text = (1..10).joinToString("") { "%02d/06/25, 09:00 - Meera Iyer: m$it\n".format(it + 12) } +
            "31/02/05, 09:00 - Meera Iyer: a\n31/02/05, 09:01 - Meera Iyer: b\n31/02/05, 09:02 - Meera Iyer: c\n"
        val read = readChat(file(text), chat)
        assertFalse(read.badDates)
        assertEquals(10, read.messages.size)
        assertEquals(3, read.unreadable)
    }

    // ---- 4 and 5 ---------------------------------------------------------------------------------------------------

    @Test
    fun aPhoneClockThatIsBehindDoesNotRefuseAGoodChat() {
        val text = mixed(30, 0)
        val last = start.plusDays(29).toLocalDate()
        assertReadAsBefore(text, millis(last.minusDays(5)))
        assertReadAsBefore(text, millis(last.minusDays(300)))
        assertTrue("more than a year ahead in every line", readChat(file(text), chat, nowMillis = millis(start.toLocalDate().minusDays(400))).badDates)
    }

    @Test
    fun theOldestDayReadIsTheFirstOf2009() {
        assertReadAsBefore("14/03/10, 09:00 - Meera Iyer: one\n15/03/10, 09:00 - Rohan Mehta: two\n")
        assertReadAsBefore("01/01/09, 09:00 - Meera Iyer: one\n")
        assertRefused("31/12/08, 09:00 - Meera Iyer: one\n31/12/08, 09:01 - Rohan Mehta: two\n")
    }

    // ---- 6 ---------------------------------------------------------------------------------------------------------

    @Test
    fun aRefusedExportOfAFiledChatChangesNothingAndAsksNothing() {
        val e = env()
        File(e.inbox, name).writeText(mixed(6, 0))
        sync(e, CountingTransport())
        val before = e.repo.getChat(chat)
        val lastBefore = e.repo.getLastSyncedTs(chat)
        val bad = (1..8).joinToString("") { "25/12/0$it, 09:00 - Meera Iyer: message $it\n" }
        File(e.inbox, name).writeText(bad)
        assertTrue(scanLinkProposals(e.repo, e.inbox).isEmpty())
        assertTrue(listGapQuestions(e.repo, e.inbox).isEmpty())
        val t = CountingTransport()
        val stats = sync(e, t)
        assertEquals(0, t.insertCalls)
        assertEquals(0, stats.gapsOpen)
        assertEquals(0, stats.filesHeld)
        assertEquals(bad, File(e.unreadable, name).readText())
        assertEquals(before, e.repo.getChat(chat))
        assertEquals(lastBefore, e.repo.getLastSyncedTs(chat))
        assertEquals(1, e.repo.listChats().size)
        assertFalse(e.repo.hasAliases(chat))
    }

    /** A chat an older version filed under wrong dates raises no question for a new export of the same kind. */
    @Test
    fun aChatFiledByAnOlderVersionUnderWrongDatesRaisesNoQuestionAboutTheSameExport() {
        val e = env()
        val filed = parseFile(file(yearFirst), chat).toList()
        val runId = e.repo.startSyncRun(chat, "manual")
        e.repo.upsertChat(chat, "Meera Iyer", name)
        e.repo.recordChunkDelivered(chat, buildHashEntries(filed, runId), senderCounts(filed), null, null, null)
        e.repo.completeSyncRun(runId, filed.maxOf { it.timestampIso }, null, filed.size, filed.size, 0, 0)
        File(e.inbox, "WhatsApp Chat with Meera I.txt").writeText(yearFirst)
        assertTrue("no rename question", scanLinkProposals(e.repo, e.inbox).isEmpty())
        File(e.inbox, "WhatsApp Chat with Meera I.txt").delete()
        File(e.inbox, name).writeText("25/12/01, 08:00 - Meera Iyer: older\n" + yearFirst)
        assertTrue("no question about missing messages", listGapQuestions(e.repo, e.inbox).isEmpty())
    }

    // ---- 9 ---------------------------------------------------------------------------------------------------------

    @Test
    fun thePreviewSaysWhyNothingWouldBeSent() {
        val api = CoreApi(tmp.newFolder(), { SqliteJdbcStateDb(it.absolutePath) })
        val refused = api.preview(file(yearFirst).path)
        assertEquals("The dates in this export do not make sense, so nothing would be sent.", refused["error"])
        assertEquals(true, refused["ok"])
        assertEquals(0, refused["message_count"])
        val empty = api.preview(file("no chat here\n").path)
        assertEquals("No messages could be parsed from this file.", empty["error"])
    }
}
