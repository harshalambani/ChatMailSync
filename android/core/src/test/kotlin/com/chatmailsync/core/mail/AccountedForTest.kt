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
 * UX-21: a sync says an export is "accounted for" only when every message the app read from it was sent in this run,
 * was already filed (also under another reading), was held back by the cutoff date, or was left out at the user's answer,
 * and none of its messages was unreadable. Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class AccountedForTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val chat = "meera_iyer"
    private val fileName = "WhatsApp Chat with Meera Iyer.txt"

    /** Delivers every email, and can fail at a given attempt. */
    private class Recording(private val failAt: Int? = null) : MailTransport {
        var attempts = 0
        override fun labelsList(): List<ImapTransport.Label> = emptyList()
        override fun labelsCreate(name: String): String = "Label_WA"
        override fun messagesInsert(rawMessageBytes: ByteArray, folder: String, threadId: String?): ImapTransport.InsertResult {
            attempts++
            if (failAt != null && attempts == failAt) throw RuntimeException("simulated failure")
            return ImapTransport.InsertResult("m$attempts", threadId?.takeIf { it.isNotEmpty() } ?: "t$attempts")
        }
    }

    private fun text(vararg days: Int, who: String = "Meera Iyer") = days.joinToString("\n") { "%02d/03/25, 09:00 - %s: message %d".format(it, who, it) } + "\n"

    private fun ts(day: Int) = "2025-03-%02dT09:00:00".format(day)

    private inner class Env {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val processed = File(root, "processed")
        val unreadable = File(root, "unreadable")
        val repo = newRepo(root)
        val t = Recording()

        fun write(vararg days: Int, name: String = fileName, who: String = "Meera Iyer") = File(inbox, name).writeText(text(*days, who = who))

        fun sync(
            detect: Boolean,
            transport: MailTransport = t,
            cutoff: String? = null,
            filter: String? = null,
            stop: () -> Boolean = { false },
        ) = SyncManager(
            repo,
            transport,
            inbox,
            processed,
            cutoffDate = cutoff,
            shouldStop = stop,
            sleeper = { },
            unreadableDir = unreadable,
            detectGaps = detect,
        ).run(filter)

        fun answer(add: Boolean) = answerGaps(repo, inbox, null, chat, add, includeMaybe = true)
    }

    private fun assertAccounted(s: SyncStats, messages: Int, exports: Int, handled: Int) {
        assertEquals("messages accounted", messages, s.messagesAccounted)
        assertEquals("exports accounted", exports, s.exportsAccounted)
        assertEquals("exports handled", handled, s.exportsHandled)
    }

    // ---- 1 to 3: what is accounted for -----------------------------------------------------------------------------

    @Test
    fun aFirstSyncAndTheSameExportAgainAreFullyAccountedFor() {
        for (detect in listOf(false, true)) {
            val e = Env()
            e.write(20, 21, 22, 23, 24, 25)
            assertAccounted(e.sync(detect), 6, 1, 1)
            e.write(20, 21, 22, 23, 24, 25)
            val again = e.sync(detect)
            assertEquals(0, again.messagesSynced)
            assertAccounted(again, 6, 1, 1)
        }
    }

    @Test
    fun aNewerExportWithFourOldAndTwoNewMessagesIsFullyAccountedFor() {
        for (detect in listOf(false, true)) {
            val e = Env()
            e.write(20, 21, 22, 23)
            e.sync(detect)
            e.write(20, 21, 22, 23, 24, 25)
            val s = e.sync(detect)
            assertEquals(2, s.messagesSynced)
            assertAccounted(s, 6, 1, 1)
        }
    }

    @Test
    fun aCutoffDateThatHoldsBackThreeOfSixStillAccountsForAllSix() {
        for (detect in listOf(false, true)) {
            val e = Env()
            e.write(20, 21, 22, 23, 24, 25)
            val s = e.sync(detect, cutoff = "2025-03-23")
            assertEquals(3, s.messagesCutoff)
            assertAccounted(s, 6, 1, 1)
        }
    }

    // ---- 4: an open question ---------------------------------------------------------------------------------------

    private fun envWithOpenGaps(): Env {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(true)
        e.write(10, 12, 20, 21, 22, 23, 24, 25)
        return e
    }

    @Test
    fun anOpenQuestionIsNotAccountedForAndAnswerAddAccountsForAll() {
        val e = envWithOpenGaps()
        val open = e.sync(true)
        assertEquals(2, open.gapsOpen)
        assertAccounted(open, 0, 0, 1)
        e.answer(true)
        val after = e.sync(true)
        assertEquals(2, after.messagesSynced)
        assertAccounted(after, 8, 1, 1)
    }

    @Test
    fun anOpenQuestionAnsweredNoSkipAccountsForAll() {
        val e = envWithOpenGaps()
        assertAccounted(e.sync(true), 0, 0, 1)
        e.answer(false)
        val after = e.sync(true)
        assertEquals(0, after.messagesSynced)
        assertAccounted(after, 8, 1, 1)
    }

    // ---- 5 and 6: unreadable, other exports ------------------------------------------------------------------------

    @Test
    fun anExportWithOneImpossibleDateIsNotAccountedFor() {
        val e = Env()
        File(e.inbox, fileName).writeText(text(20, 21, 22, 23) + "30/02/25, 09:05 - Rohan Mehta: broken\n")
        val s = e.sync(false)
        assertTrue("an unreadable message was found", s.messagesUnreadable > 0)
        assertAccounted(s, 0, 0, 1)
    }

    @Test
    fun oneGoodExportAndOneThatCannotBeReadAreOneOfTwo() {
        val e = Env()
        e.write(20, 21, 22)
        File(e.inbox, "WhatsApp Chat with Rohan Mehta.txt").writeText("nothing that reads as a chat\n")
        val s = e.sync(false)
        assertEquals(1, s.filesFailed)
        assertAccounted(s, 3, 1, 2)
    }

    @Test
    fun oneGoodExportAndOneHeldForTheSameChatQuestionAreOneOfTwo() {
        val e = Env()
        File(e.inbox, "WhatsApp Chat with Rohan M.txt").writeText(text(1, 2, 3, 4, 5, 6, who = "Rohan M"))
        File(e.inbox, "WhatsApp Chat with Rohan Mehta.txt").writeText(text(1, 2, 3, 4, 5, 6, 7, 8, who = "Rohan Mehta"))
        val s = e.sync(false)
        assertEquals(1, s.filesHeld)
        assertAccounted(s, 6, 1, 2)
    }

    @Test
    fun aChatFilterThatTakesOneOfTwoExportsIsOneOfOne() {
        val e = Env()
        e.write(20, 21, 22)
        File(e.inbox, "WhatsApp Chat with Rohan Mehta.txt").writeText(text(1, 2, who = "Rohan Mehta"))
        val s = e.sync(false, filter = "meera iyer")
        assertAccounted(s, 3, 1, 1)
    }

    // ---- 7: a push that does not finish ----------------------------------------------------------------------------

    @Test
    fun aPushThatFailsAfterSomeEmailsIsNotAccountedFor() {
        val e = Env()
        e.write(20, 21, 22, 23, 24, 25)
        val s = e.sync(false, transport = Recording(failAt = 3))
        assertEquals(1, s.filesFailed)
        assertAccounted(s, 0, 0, 1)
    }

    @Test
    fun aStopBetweenTwoEmailsIsNotAccountedFor() {
        val e = Env()
        e.write(20, 21, 22, 23, 24, 25)
        val rec = Recording()
        val s = e.sync(false, transport = rec, stop = { rec.attempts >= 1 })
        assertTrue("it stopped after the first email", rec.attempts in 1..5)
        assertAccounted(s, 0, 0, 1)
    }

    // ---- 8: where the gap finder cannot look -----------------------------------------------------------------------

    @Test
    fun detectionOffWithAnOlderUnfiledMessageIsNotAccountedFor() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(false)
        e.write(10, 20, 21, 22, 23)
        val s = e.sync(false)
        assertEquals(0, s.messagesSynced)
        assertAccounted(s, 0, 0, 1)
    }

    @Test
    fun detectionOffWithEverythingFiledIsAccountedFor() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(false)
        e.write(20, 21, 22, 23)
        assertAccounted(e.sync(false), 4, 1, 1)
    }

    @Test
    fun anOlderUnfiledMessageBeforeTheCutoffDateIsHeldBackAndSoAccountedFor() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(false)
        e.write(10, 20, 21, 22, 23)
        assertAccounted(e.sync(false, cutoff = "2025-03-15"), 5, 1, 1)
    }

    @Test
    fun aLastSyncedTimeWithoutArchivedRowsIsNotAccountedFor() {
        val e = Env()
        e.repo.upsertChat(chat, "Meera Iyer", fileName)
        val run = e.repo.startSyncRun(chat)
        e.repo.completeSyncRun(run, ts(22), null, 4, 4, 0, 0)
        e.write(20, 21, 22, 23)
        assertAccounted(e.sync(true), 0, 0, 1)
    }

    @Test
    fun theCombinedRecordIsNotAccountedForWhenAnOlderMessageIsPassedOver() {
        val legacyName = "unknown chat.txt"
        assertEquals(LEGACY_CHAT_ID, extractChatInfo(legacyName).chatId)
        val e = Env()
        e.write(20, 21, 22, 23, name = legacyName)
        e.sync(true)
        e.write(10, 20, 21, 22, 23, name = legacyName)
        val s = e.sync(true)
        assertEquals(0, s.messagesSynced)
        assertAccounted(s, 0, 0, 1)
    }

    // ---- 9: WhatsApp's notes (BUG-36) --------------------------------------------------------------------------------

    /** A captioned left-out photo of 21 March: older versions dropped it, so an archive of theirs does not hold it. */
    private fun captionOlderThanTheMark(detect: Boolean): SyncStats {
        val e = Env()
        e.write(20, 22, 23)
        e.sync(detect)
        val lines = text(20) + "21/03/25, 09:00 - Meera Iyer: <Media omitted>\nthe view\n" + text(22, 23)
        File(e.inbox, fileName).writeText(lines)
        val s = e.sync(detect)
        assertEquals("not sent without a question", 0, s.messagesSynced)
        return s
    }

    @Test
    fun aCaptionAnOlderVersionLeftOutIsAnOpenQuestionSoNotAccountedFor() {
        val s = captionOlderThanTheMark(detect = true)
        assertEquals(1, s.gapsOpen)
        assertAccounted(s, 0, 0, 1)
    }

    @Test
    fun aCaptionAnOlderVersionLeftOutIsNotAccountedForWithDetectionOff() {
        val s = captionOlderThanTheMark(detect = false)
        assertEquals(0, s.gapsOpen)
        assertEquals("the caption is read", 4, s.messagesParsed)
        assertAccounted(s, 0, 0, 1)
    }

    @Test
    fun whatsAppsOwnNotesDoNotStandAgainstTheCount() {
        val e = Env()
        val notes = "24/03/25, 09:00 - Meera Iyer: This message was deleted\n25/03/25, 09:00 - Meera Iyer: Missed voice call\n"
        File(e.inbox, fileName).writeText(text(20, 21, 22) + notes)
        val s = e.sync(true)
        assertEquals("the notes are not messages", 3, s.messagesParsed)
        assertAccounted(s, 3, 1, 1)
    }

    // ---- 10: the existing counts and text do not change ------------------------------------------------------------

    @Test
    fun theMapAndTheTextOfTheResultAreUnchanged() {
        val e = Env()
        e.write(20, 21, 22)
        val s = e.sync(false)
        assertAccounted(s, 3, 1, 1)
        assertEquals(
            listOf(
                "files_found", "files_synced", "files_skipped", "files_failed", "messages_parsed", "messages_synced",
                "messages_skipped", "messages_cutoff", "chats_recovered", "errors", "media_omitted",
            ),
            s.asMap().keys.toList(),
        )
        assertFalse(s.toString().contains("accounted", ignoreCase = true))
        assertEquals(
            "Files   : found=1  synced=1  skipped=0  failed=0\nMessages: parsed=3  synced=3  skipped=0",
            s.toString(),
        )
    }
}
