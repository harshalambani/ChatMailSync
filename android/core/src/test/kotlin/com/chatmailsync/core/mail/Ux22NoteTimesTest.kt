package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * UX-22: a left-out photo or a deleted message leaves only WhatsApp's note in a later export. The note's time accounts
 * for the row that was filed there, so messages near it are no longer in doubt. Made-up chats only (Meera Iyer).
 */
class Ux22NoteTimesTest {

    @get:Rule
    val tmp = TemporaryFolder()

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

    private val fileName = "WhatsApp Chat with Meera Iyer.txt"
    private val chatId = extractChatInfo(fileName).chatId
    private val leftOut = "<Media omitted>"
    private val deleted = "This message was deleted"

    private class Msg(val time: LocalDateTime, val body: String)

    /** Eighteen texts on 1 to 6 March: older than anything a later first export holds. */
    private val older = (0 until 18).map { Msg(LocalDateTime.of(2025, 3, 1 + it / 3, 9 + it % 3, it), "early $it") }

    /** Thirty messages on 7 to 19 March; every third one (ten) is a photo without a caption. */
    private val later = (0 until 30).map { k ->
        Msg(LocalDateTime.of(2025, 3, 7 + k * 13 / 30, 9 + k % 3, k), if (k % 3 == 0) "IMG-20250307-WA%04d.jpg (file attached)".format(k) else "later $k")
    }
    private val chat = older + later

    /** Two texts the first export lacks. */
    private val m1 = later[4]
    private val m2 = later[17]
    private val firstExport = chat - setOf(m1, m2)

    /** [messages] with the body of each entry of [changes] replaced. */
    private fun with(messages: List<Msg>, changes: Map<Msg, String>) = messages.map { m -> changes[m]?.let { Msg(m.time, it) } ?: m }

    private fun cleared(vararg k: Int) = k.associate { later[it] to leftOut }

    private fun text(messages: List<Msg>, pattern: String = "dd/MM/yy, HH:mm") = messages.sortedBy { it.time }.joinToString("") { "${it.time.format(DateTimeFormatter.ofPattern(pattern))} - Meera Iyer: ${it.body}\n" }

    private inner class Env {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val repo = newRepo(root)
        val fake = FakeMailTransport()

        fun put(content: String, name: String = fileName) = File(inbox, name).also { it.writeText(content) }

        fun sync() = SyncManager(repo, fake, inbox, File(root, "processed"), sleeper = { }, detectGaps = true).run()

        fun question() = listGapQuestions(repo, inbox).single()

        fun report(f: File, withNotes: Boolean = true): GapReport {
            val read = readChat(f, chatId)
            return gapReportFor(repo, chatId, read.messages, null, noteTimes = if (withNotes) read.noteTimes else emptyList())
        }
    }

    /** Files [first], then queues [second]. */
    private fun filedThenQueued(first: List<Msg>, second: List<Msg>): Pair<Env, File> {
        val e = Env()
        e.put(text(first))
        assertEquals(first.size, e.sync().messagesSynced)
        return e to e.put(text(second))
    }

    private fun assertCounts(e: Env, before: Int, between: Int, maybe: Int) {
        val q = e.question()
        assertEquals("before, between, maybe", listOf(before, between, maybe), listOf(q.before, q.between, q.maybe))
    }

    // ---- 1 and 2: the note accounts for its row ------------------------------------------------------------

    @Test
    fun threeClearedPhotosLeaveTheTwoMissingMessagesCertainAndTheyAreSent() {
        val (e, _) = filedThenQueued(firstExport, with(chat, cleared(3, 18, 27)))
        assertCounts(e, 0, 2, 0)
        val stats = e.sync()
        assertEquals(0, stats.messagesSynced)
        assertEquals(2, stats.gapsOpen)
        assertEquals("open questions: not accounted for", 0, stats.exportsAccounted)
        assertEquals(2, answerGaps(e.repo, e.inbox, null, chatId, add = true, includeMaybe = false).added)
        assertEquals(2, e.sync().messagesSynced)
    }

    @Test
    fun tenClearedPhotosLeaveEighteenOlderMessagesCertain() {
        val (e, _) = filedThenQueued(later, with(chat, cleared(0, 3, 6, 9, 12, 15, 18, 21, 24, 27)))
        assertCounts(e, 18, 0, 0)
    }

    @Test
    fun textsDeletedForEveryoneAccountForTheirRowsToo() {
        val (e, _) = filedThenQueued(firstExport, with(chat, mapOf(later[5] to deleted, later[16] to deleted)))
        assertCounts(e, 0, 2, 0)
    }

    private fun deletedInAnotherLanguage(pattern: String, note: String, mediaNote: String, name: String) {
        val e = Env()
        e.put(text(firstExport, pattern), name)
        assertEquals(firstExport.size, e.sync().messagesSynced)
        val f = e.put(text(with(chat, mapOf(later[3] to mediaNote, later[16] to note)), pattern), name)
        assertEquals(2, readChat(f, chatId).noteTimes.size)
        assertCounts(e, 0, 2, 0)
    }

    @Test
    fun germanNotesAccountForTheirRows() = deletedInAnotherLanguage(
        "dd.MM.yy, HH:mm",
        "Du hast diese Nachricht gel\u00f6scht.",
        "<Medien ausgeschlossen>",
        "WhatsApp-Chat mit Meera Iyer.txt",
    )

    @Test
    fun portugueseNotesAccountForTheirRows() = deletedInAnotherLanguage(
        "dd/MM/yyyy HH:mm",
        "Mensagem apagada",
        "<M\u00eddia oculta>",
        "Conversa do WhatsApp com Meera Iyer.txt",
    )

    // ---- 3 to 7: what a note must not do ---------------------------------------------------------------------

    @Test
    fun aRowWithNoMessageAndNoNoteStillPutsMessagesNearItInDoubt() {
        val (e, _) = filedThenQueued(firstExport, chat - later[3])
        assertCounts(e, 0, 1, 1)
    }

    @Test
    fun oneNoteTakesOnlyOneOfTwoRowsAtItsTime() {
        val twin = Msg(later[3].time, "same minute as the photo")
        val (e, _) = filedThenQueued(firstExport + twin, with(chat, cleared(3)))
        assertCounts(e, 0, 1, 1)
    }

    @Test
    fun aShiftedClockIsStillFoundAndNothingFiledIsOfferedAsCertain() {
        // A text filed exactly where the photo's note lands once every time moves by an hour: the shift must get it first.
        val neighbour = Msg(later[3].time.plusHours(1), "an hour after the photo")
        val shifted = with(chat + neighbour, cleared(3, 18, 27)).map { Msg(it.time.plusHours(1), it.body) }
        val (e, f) = filedThenQueued(firstExport + neighbour, shifted)
        val report = e.report(f)
        val without = e.report(f, withNotes = false)
        assertEquals(listOf(-60), report.shiftsMinutes)
        assertEquals(without.shiftsMinutes, report.shiftsMinutes)
        assertEquals(without.gaps.map { it.hash }, report.gaps.map { it.hash })
        val wanted = setOf(m1.body, m2.body)
        assertEquals(wanted, report.gaps.map { it.message.body }.toSet())
        assertTrue(report.gaps.filter { it.kind != GapKind.MAYBE }.all { it.message.body in wanted })
    }

    @Test
    fun aNoteNeverFilesAMissingMessageOfItsTime() {
        val missing = Msg(later[3].time, "written in the minute of the photo")
        val (e, f) = filedThenQueued(firstExport, with(chat + missing, cleared(3)))
        // The minute holds an open message, so the note takes nothing: that message and the one near it stay in doubt.
        assertEquals(
            mapOf(missing.body to GapKind.MAYBE, m1.body to GapKind.MAYBE, m2.body to GapKind.BETWEEN),
            e.report(f).gaps.associate { it.message.body to it.kind },
        )
        assertCounts(e, 0, 1, 2)
    }

    @Test
    fun aNoteBesideATextEditedSinceDoesNotMakeItCertain() {
        val minute = LocalDateTime.of(2025, 3, 10, 18, 0)
        val note = Msg(minute, deleted)
        val e = Env()
        e.put(text(chat + Msg(minute, "see you at five") + note))
        assertEquals(chat.size + 1, e.sync().messagesSynced)
        e.put(text(chat + Msg(minute, "see you at six") + note))
        assertCounts(e, 0, 0, 1)
    }

    @Test
    fun aMissedCallTakesNoRow() {
        val (e, f) = filedThenQueued(firstExport, with(chat, mapOf(later[3] to "Missed voice call")))
        assertEquals(emptyList<String>(), readChat(f, chatId).noteTimes)
        assertCounts(e, 0, 1, 1)
    }

    // ---- 8: nothing else changes ----------------------------------------------------------------------------

    @Test
    fun onlyNotesAloneGiveATimeAndTheMessagesStayAsTheyWere() {
        val t = { minute: Int -> "03/03/25, 09:%02d - Meera Iyer: ".format(minute) }
        val f = File(tmp.newFolder(), fileName)
        f.writeText(
            listOf(
                t(1) + "ok", t(2) + leftOut, t(3) + "Missed video call", t(4) + leftOut, "a caption",
                t(5) + deleted, t(5) + deleted, "32/13/25, 09:06 - Meera Iyer: $leftOut", t(7) + "ok",
            ).joinToString("") { "$it\n" },
        )
        val read = readChat(f, chatId)
        assertEquals(listOf("2025-03-03T09:02:00", "2025-03-03T09:05:00", "2025-03-03T09:05:00"), read.noteTimes)
        assertEquals(parseFile(f, chatId).toList(), read.messages)
        assertEquals(0, read.unreadable)
    }

    @Test
    fun aChatWithoutNotesGivesTheSameReportAsBefore() {
        val (e, f) = filedThenQueued(firstExport, chat - later[3])
        assertEquals(emptyList<String>(), readChat(f, chatId).noteTimes)
        val report = e.report(f)
        val before = e.report(f, withNotes = false)
        assertEquals(before.gaps.map { it.hash to it.kind }, report.gaps.map { it.hash to it.kind })
        assertEquals(before.archiveFirstTs, report.archiveFirstTs)
        assertEquals(before.leftoverRows, report.leftoverRows)
        assertEquals(before.drifted, report.drifted)
    }

    @Test
    fun anExportWithNotesAndNothingMissingIsStillAccountedFor() {
        val (e, _) = filedThenQueued(chat, with(chat, cleared(3, 18, 27)))
        val stats = e.sync()
        assertEquals(0, stats.gapsOpen)
        assertEquals(1, stats.exportsAccounted)
        assertEquals(chat.size - 3, stats.messagesAccounted)
    }
}
