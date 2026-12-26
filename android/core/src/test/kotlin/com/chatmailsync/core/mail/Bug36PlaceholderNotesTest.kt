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
 * BUG-36: WhatsApp's own notes ("<Media omitted>", a deleted message, a missed call) are recognised as the whole first
 * line, so an ordinary message that only mentions one is kept, and the text below a note is kept with it. A photo that
 * was filed with its file and is left out now is not sent again; a caption filed as a note whose photo comes later is
 * offered as a certain gap. Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class Bug36PlaceholderNotesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val fileName = "WhatsApp Chat with Meera Iyer.txt"
    private val chatId = extractChatInfo(fileName).chatId
    private val meera = "Meera Iyer"
    private val rohan = "Rohan Mehta"

    private fun line(day: Int, time: String, who: String, body: String) = "%02d/03/25, %s - %s: %s".format(day, time, who, body)

    private fun parse(vararg lines: String): List<ParsedMessage> {
        val f = File(tmp.newFolder(), fileName)
        f.writeText(lines.joinToString("\n") + "\n")
        return parseFile(f, "chat").toList()
    }

    // ---- parser: 1 and 2 -----------------------------------------------------------------------------------------

    private val notes = listOf(
        "<Media omitted>", "media omitted", "<Image omitted>", "image omitted", "<video omitted>", "audio omitted",
        "<sticker omitted>", "document omitted", "<GIF omitted>", "This message was deleted", "this message was deleted.",
        "You deleted this message", "You deleted this message for everyone", "This message was deleted for everyone",
        "This message was deleted by admin", "This message was deleted by an admin Rohan Mehta", "Missed voice call",
        "Missed video call.", "Missed voice call at 10:05", "Missed video call at 10:05 pm", "MISSED VIDEO CALL AT 9:30 AM",
    )

    @Test
    fun everyNoteAloneIsDroppedInAnyFormOfWriting() {
        for (note in notes) {
            for (form in listOf(note, "\u200E$note", note.uppercase(), note.lowercase())) {
                val got = parse(line(20, "09:00", meera, "Reached the station"), line(20, "09:05", rohan, form), line(20, "09:10", meera, "ok then"))
                assertEquals("note '$form'", listOf("Reached the station", "ok then"), got.map { it.body })
            }
        }
    }

    @Test
    fun anOrdinaryMessageThatMentionsAPhraseIsKeptWordForWord() {
        val bodies = listOf(
            "Sorry, I had a missed video call from my sister",
            "image omitted is what it said",
            "he wrote and then this message was deleted",
            "Missed voice call from the office",
            "this message was deleted, sorry\nsecond line of the same message",
            "I saw a media omitted marker",
        )
        for (b in bodies) {
            val got = parse(line(20, "09:00", meera, b))
            assertEquals("kept: $b", listOf(b), got.map { it.body })
        }
    }

    private fun assertFiledAsOrdinaryMessage(body: String) {
        assertEquals(listOf(body), parse(line(20, "09:00", meera, body)).map { it.body })
        val e = Env()
        e.put(line(20, "09:00", meera, body))
        assertEquals(1, e.sync().messagesSynced)
        assertEquals(1, e.sent())
    }

    @Test
    fun aMessageThatApologisesForAMissedVoiceCallIsFiled() {
        assertFiledAsOrdinaryMessage("Sorry, I just saw your missed voice call. The keys are under the mat")
    }

    @Test
    fun aQuestionAboutADeletedMessageIsFiled() {
        assertFiledAsOrdinaryMessage("why does it say this message was deleted?")
    }

    @Test
    fun aNoteWithACaptionIsKeptWithItsTextWordForWord() {
        val got = parse(
            line(20, "09:05", meera, "<Media omitted>"),
            "The caption of that photo",
            line(20, "09:10", rohan, "Lovely"),
        )
        assertEquals(listOf("<Media omitted>\nThe caption of that photo", "Lovely"), got.map { it.body })
        assertEquals(listOf(meera, rohan), got.map { it.sender })
    }

    @Test
    fun aCaptionOfThreeLinesWithABlankLineBetweenIsKept() {
        val got = parse(line(20, "09:05", meera, "<Media omitted>"), "one", "", "two", "three")
        assertEquals(listOf("<Media omitted>\none\n\ntwo\nthree"), got.map { it.body })
    }

    @Test
    fun aNoteWithOnlyBlankLinesBelowItIsDropped() {
        val got = parse(line(20, "09:00", meera, "Hi"), line(20, "09:05", meera, "<Media omitted>"), "", "   ", line(20, "09:10", rohan, "Hello"))
        assertEquals(listOf("Hi", "Hello"), got.map { it.body })
    }

    @Test
    fun aDeletedNoteWithTextBelowItIsKeptAndTwoSuchMessagesInARowAreBothKept() {
        val got = parse(
            line(20, "09:05", meera, "This message was deleted"),
            "what I wrote before",
            line(20, "09:06", meera, "<Media omitted>"),
            "a second caption",
        )
        assertEquals(listOf("This message was deleted\nwhat I wrote before", "<Media omitted>\na second caption"), got.map { it.body })
    }

    @Test
    fun aNoteWithACaptionAtTheEndOfTheFileIsKeptAndAlsoAloneAtTheEndIsDropped() {
        assertEquals(listOf("<Media omitted>\nlast words"), parse(line(20, "09:05", meera, "<Media omitted>"), "last words").map { it.body })
        assertEquals(emptyList<String>(), parse(line(20, "09:05", meera, "<Media omitted>")).map { it.body })
    }

    @Test
    fun anExportWithoutAnyNoteKeepsItsMessagesAndCopyNumbers() {
        val got = parse(line(20, "09:00", meera, "ok"), line(20, "09:00", meera, "ok"), line(20, "09:01", rohan, "two\nlines"))
        assertEquals(listOf("ok", "ok", "two\nlines"), got.map { it.body })
        assertEquals(listOf(1, 2, 1), got.map { it.occurrence })
    }

    @Test
    fun thePreviewCountsLeftOutPhotosOnlyAndNotAMessageThatMentionsOne() {
        assertTrue(isMediaOmittedBody("<Media omitted>"))
        assertTrue(isMediaOmittedBody("image omitted"))
        assertFalse(isMediaOmittedBody("he said image omitted twice"))
        assertFalse(isMediaOmittedBody("This message was deleted"))
    }

    // ---- sync: 4 to 7 -----------------------------------------------------------------------------------------------

    private inner class Env(clock: String = SyncTestSupport.FROZEN_NOW) {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val repo = newRepo(root, clock = { clock })
        val fake = FakeMailTransport()

        fun put(vararg lines: String) = File(inbox, fileName).writeText(lines.joinToString("\n") + "\n")

        fun sync(detect: Boolean = true) = SyncManager(repo, fake, inbox, File(root, "processed"), sleeper = { }, detectGaps = detect).run()

        fun answer(add: Boolean = true) = answerGaps(repo, inbox, null, chatId, add = add, includeMaybe = false)

        fun sent() = fake.inserted.size
    }

    private val photoLine = "IMG-20250320-WA0001.jpg (file attached)"

    @Test
    fun aLeftOutPhotoIsMailedWithItsCaptionOnceAndTheNextExportWithThePhotoOffersItAsACertainGap() {
        val e = Env()
        val tail = line(22, "10:00", rohan, "Later message")
        e.put(line(20, "09:00", meera, "Reached"), line(20, "09:05", meera, "<Media omitted>"), "Nice view", tail)
        assertEquals(3, e.sync().messagesSynced)
        e.put(line(20, "09:00", meera, "Reached"), line(20, "09:05", meera, "<Media omitted>"), "Nice view", tail)
        assertEquals("the same export again sends nothing", 0, e.sync().messagesSynced)
        assertEquals("one email per day: 20 and 22 March", 2, e.sent())

        e.put(line(20, "09:00", meera, "Reached"), line(20, "09:05", meera, photoLine), "Nice view", tail)
        val s = e.sync()
        assertEquals("not sent without a question", 0, s.messagesSynced)
        assertEquals(1, s.gapsOpen)
        e.answer()
        assertEquals("a certain gap: sent although 'may already be filed' is not included", 1, e.sync().messagesSynced)
        assertEquals(3, e.sent())
        assertEquals("nothing else was sent", 0, e.sync().messagesSynced)
    }

    @Test
    fun aPhotoFiledWithItsFileAndLeftOutNowIsNeitherSentNorAskedAbout() {
        val e = Env()
        val rest = listOf(line(20, "09:00", meera, "Reached"), line(22, "10:00", rohan, "Later message"))
        e.put(rest[0], line(20, "09:05", meera, photoLine), "Nice view", rest[1])
        assertEquals(3, e.sync().messagesSynced)
        e.put(rest[0], line(20, "09:05", meera, "<Media omitted>"), "Nice view", rest[1])
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals(0, s.gapsOpen)
        assertEquals("one email per day: 20 and 22 March", 2, e.sent())
    }

    @Test
    fun theSameWhenThePhotoIsTheNewestFiledMessage() {
        val e = Env()
        e.put(line(20, "09:00", meera, "Reached"), line(22, "10:00", meera, photoLine), "Nice view")
        assertEquals(2, e.sync().messagesSynced)
        e.put(line(20, "09:00", meera, "Reached"), line(22, "10:00", meera, "<Media omitted>"), "Nice view")
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals(0, s.gapsOpen)
        assertEquals(2, e.sent())
    }

    @Test
    fun tenSuchPhotosAndOneTrulyMissingTextAskOnlyAboutTheTextAndAsCertain() {
        val e = Env()
        val filed = (1..10).flatMap { listOf(line(13 + it, "09:00", meera, "IMG-$it.jpg (file attached)"), "caption $it") }
        e.put(*filed.toTypedArray(), line(25, "12:00", rohan, "end"))
        assertEquals(11, e.sync().messagesSynced)
        val now = (1..10).flatMap { listOf(line(13 + it, "09:00", meera, "<Media omitted>"), "caption $it") }
        e.put(*now.toTypedArray(), line(20, "12:30", rohan, "the missing text"), line(25, "12:00", rohan, "end"))
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals("only the text is asked about", 1, s.gapsOpen)
        e.answer()
        assertEquals("and it is certain: one message is sent", 1, e.sync().messagesSynced)
        assertEquals(12, e.sent())
    }

    @Test
    fun aLeftOutPhotoWithACaptionThatWasNeverFiledIsAskedAbout() {
        val e = Env()
        e.put(line(20, "09:00", meera, "Reached"), line(22, "10:00", rohan, "Later message"))
        e.sync()
        e.put(line(20, "09:00", meera, "Reached"), line(21, "09:05", meera, "<Media omitted>"), "never filed", line(22, "10:00", rohan, "Later message"))
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals(1, s.gapsOpen)
    }

    @Test
    fun anUnexplainedRowAnHourAwayDoesNotMakeTheCaptionFiled() {
        val e = Env()
        e.put(line(20, "09:00", meera, "Reached"), line(21, "10:05", rohan, "only in the first export"), line(22, "10:00", rohan, "Later message"))
        e.sync()
        e.put(line(20, "09:00", meera, "Reached"), line(21, "09:05", meera, "<Media omitted>"), "never filed", line(22, "10:00", rohan, "Later message"))
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals(1, s.gapsOpen)
    }

    @Test
    fun oneUnexplainedRowDoesNotSwallowTwoCaptions() {
        val e = Env()
        e.put(line(20, "09:00", meera, "Reached"), line(21, "09:05", rohan, "only in the first export"), line(22, "10:00", rohan, "Later message"))
        e.sync()
        e.put(
            line(20, "09:00", meera, "Reached"),
            line(21, "09:05", meera, "<Media omitted>"),
            "first caption",
            line(21, "09:05", meera, "<Media omitted>"),
            "second caption",
            line(22, "10:00", rohan, "Later message"),
        )
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals("one is taken for the row, the other is asked about", 1, s.gapsOpen)
    }

    @Test
    fun aCaptionFiledAsANoteIsAccountedForByItsPhotoAndNotTakenByAnotherLeftOutPhotoInTheSameMinute() {
        val e = Env()
        val later = line(22, "10:00", rohan, "Later message")
        e.put(line(21, "09:05", meera, "<Media omitted>"), "first caption", later)
        assertEquals(2, e.sync().messagesSynced)
        // One row at 09:05. The photo of "first caption" comes (e), and another left-out photo shares the minute (d).
        e.put(line(21, "09:05", meera, photoLine), "first caption", line(21, "09:05", meera, "<Media omitted>"), "other caption", later)
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals("the photo and the other caption are both asked about", 2, s.gapsOpen)
        e.answer()
        assertEquals("both are certain gaps, because the row went to the photo's caption", 2, e.sync().messagesSynced)
    }

    @Test
    fun aRowThatBug35ExplainsIsNotTakenForALeftOutPhotoInThatMinute() {
        // The old version filed 1 to 12 March under month = day (day and month exchanged). The row of 4 March is at 3 April 09:00.
        // The old run ended after these messages were sent; with an earlier clock rule 3 would reject it.
        val e = Env("2026-06-01T10:00:00")
        val chat = chatId
        e.repo.setAppState(StateRepository.OCCURRENCE_SINCE_KEY, "2026-01-01T00:00:00")
        e.repo.upsertChat(chat, meera, fileName)
        val run = e.repo.startSyncRun(chat)
        val old = (1..12).map { d -> Triple(d, "2026-%02d-03T09:00:00".format(d), if (d % 2 == 0) meera else rohan) }
        e.repo.insertMessageHashes(
            old.map { (d, ts, who) -> StateRepository.HashEntry(computeMessageHash(chat, ts, who, "m$d"), chat, ts, run) },
        )
        e.repo.completeSyncRun(run, old.last().second, null, old.size, old.size, 0, 0)
        val text = (1..12).joinToString("\n") { d -> "3/$d/26, 09:00 - ${if (d % 2 == 0) meera else rohan}: m$d" } +
            "\n4/3/26, 09:00 - $meera: <Media omitted>\nthe caption\n"
        File(e.inbox, fileName).writeText(text)
        val s = e.sync()
        assertEquals("only the left-out photo is new: its minute holds a row that belongs to 4 March", 1, s.messagesSynced)
        assertEquals(0, s.gapsOpen)
    }

    // ---- renamed chats and misread chats --------------------------------------------------------------------------

    @Test
    fun manyCaptionedPhotosLeftOutDoNotHideThatARenamedChatIsTheSameChat() {
        val e = Env()
        val texts = (1..4).map { line(10 + it, "09:00", rohan, "text $it") }
        val newName = "WhatsApp Chat with Rohan Office.txt"
        val old = File(e.inbox, "WhatsApp Chat with Rohan Mehta.txt")
        old.writeText(texts.joinToString("\n") + "\n")
        e.sync()
        val photos = (1..6).map { line(10 + it % 4 + 1, "09:3$it", rohan, "<Media omitted>") + "\ncaption $it" }
        File(e.inbox, newName).writeText((texts.take(3) + photos + texts.last()).joinToString("\n") + "\n")
        val p = scanLinkProposals(e.repo, e.inbox).single()
        assertEquals(4, p.matched)
    }

    // ---- sync: 7 ---------------------------------------------------------------------------------------------------

    private val mention = "Sorry, I had a missed video call from my sister"
    private val deletedMention = "he wrote and then this message was deleted"

    private fun oldFiled(e: Env) {
        e.put(line(20, "09:00", meera, "Reached"), line(25, "10:00", rohan, "Later message"))
        e.sync()
    }

    private fun withDroppedMessages(e: Env) {
        e.put(
            line(20, "09:00", meera, "Reached"),
            line(21, "09:30", meera, mention),
            line(22, "09:30", rohan, deletedMention),
            line(25, "10:00", rohan, "Later message"),
        )
    }

    @Test
    fun messagesTheOldRuleDroppedComeUpOnceAsCertainAndAddThemSendsEachOnce() {
        val e = Env()
        oldFiled(e)
        withDroppedMessages(e)
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals(2, s.gapsOpen)
        e.answer()
        assertEquals(2, e.sync().messagesSynced)
        assertEquals(0, e.sync().messagesSynced)
        assertEquals(4, e.sent())
    }

    @Test
    fun answeringNoKeepsThemOutForGood() {
        val e = Env()
        oldFiled(e)
        withDroppedMessages(e)
        e.sync()
        e.answer(add = false)
        assertEquals(0, e.sync().messagesSynced)
        withDroppedMessages(e)
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals(0, s.gapsOpen)
        assertEquals(2, e.sent())
    }

    @Test
    fun theseMessagesAfterTheMarkAreSentAtOnce() {
        val e = Env()
        e.put(line(20, "09:00", meera, "Reached"))
        e.sync()
        e.put(line(20, "09:00", meera, "Reached"), line(21, "09:30", meera, mention))
        assertEquals(1, e.sync().messagesSynced)
    }
}
