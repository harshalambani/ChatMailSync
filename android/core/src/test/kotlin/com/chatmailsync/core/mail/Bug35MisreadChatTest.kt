package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.msg
import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * BUG-35 part 4: a chat that an older version filed with day and month exchanged. Its messages are already
 * in the archive under the wrong date; the new reading must not send them again, must still send the
 * messages the old version left out, and must not take an honest chat for a misread one.
 * Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class Bug35MisreadChatTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val fileName = "WhatsApp Chat with Meera Iyer.txt"
    private val chatId = extractChatInfo(fileName).chatId
    private val meera = "Meera Iyer"
    private val rohan = "Rohan Mehta"

    /** A message with its real date; the old version filed it under [oldTs] (day and month exchanged) when the day is 12 or lower. */
    private class M(val month: Int, val day: Int, val time: String, val who: String, val body: String) {
        fun ts(m: Int = month, d: Int = day) = "2026-%02d-%02dT%s:00".format(m, d, time)
        val oldTs get() = ts(day, month)
        val realTs get() = ts()
    }

    private fun days(month: Int, days: Iterable<Int>, perDay: Int = 1): List<M> {
        val times = listOf("09:00", "13:00", "17:00")
        val out = ArrayList<M>()
        for (d in days) for (k in 0 until perDay) out.add(M(month, d, times[k], if ((d + k) % 2 == 0) meera else rohan, "m$month-$d-$k"))
        return out
    }

    private fun text(ms: List<M>, dayFirst: Boolean) = ms.joinToString("\n") { m ->
        (if (dayFirst) "${m.day}/${m.month}" else "${m.month}/${m.day}") + "/26, ${m.time} - ${m.who}: ${m.body}"
    } + "\n"

    private inner class Env {
        var now = "2026-06-01T10:00:00"
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val repo = newRepo(root, clock = { now })
        val fake = FakeMailTransport()

        fun write(ms: List<M>, dayFirst: Boolean, name: String = fileName) = File(inbox, name).writeText(text(ms, dayFirst))

        fun sync(detect: Boolean = false, dryRun: Boolean = false) = SyncManager(repo, fake, inbox, File(root, "processed"), sleeper = { }, detectGaps = detect, dryRun = dryRun).run()

        fun rows() = repo.archivedRows(chatId).size

        fun exists(name: String = fileName) = File(inbox, name).exists()

        /** What the old version filed: [old] under the exchanged date, in one run (complete or left pending). */
        fun seed(old: List<M>, clock: String, complete: Boolean = true, since: String = "2026-01-01T00:00:00", chat: String = chatId, name: String = fileName) {
            now = clock
            repo.setAppState(StateRepository.OCCURRENCE_SINCE_KEY, since)
            repo.upsertChat(chat, meera, name)
            val run = repo.startSyncRun(chat)
            repo.insertMessageHashes(
                old.map { StateRepository.HashEntry(computeMessageHash(chat, it.oldTs, it.who, it.body), chat, it.oldTs, run) },
            )
            if (complete) repo.completeSyncRun(run, old.lastOrNull()?.oldTs, null, old.size, old.size, 0, 0)
        }
    }

    private val syncClock = "2026-06-02T10:00:00"

    // ---- test 8: nothing is sent twice --------------------------------------------------------

    @Test
    fun aLargeChatReadTheOtherWayByTheOldVersionSendsNothingTwice() {
        for (dayFirst in listOf(false, true)) {
            val e = Env()
            val all = days(3, 1..31, perDay = 3)
            val old = all.filter { it.day <= 12 }
            val lost = all.filter { it.day > 12 }
            e.seed(old, "2026-06-01T10:00:00")
            e.now = syncClock
            e.write(all, dayFirst)
            val s1 = e.sync()
            assertEquals("dayFirst=$dayFirst: only the messages the old version left out are sent", lost.size, s1.messagesSynced)
            assertEquals("NEGATIVE: no message filed under the exchanged date is filed again", old.size + lost.size, e.rows())
            val s2 = e.sync()
            assertEquals(0, s2.messagesSynced)
            val s3 = e.sync()
            assertEquals(0, s3.messagesSynced)
            assertEquals(old.size + lost.size, e.rows())
        }
    }

    @Test
    fun aTinyChatReadTheOtherWayByTheOldVersionSendsNothingTwice() {
        for (n in 1..3) {
            val e = Env()
            val all = days(4, listOf(2, 5, 9).take(n))
            e.seed(all, "2026-06-01T10:00:00")
            e.now = syncClock
            e.write(all, dayFirst = true)
            assertEquals("$n message(s): nothing is sent again", 0, e.sync().messagesSynced)
            assertEquals(n, e.rows())
            assertEquals(0, e.sync().messagesSynced)
            assertEquals(0, e.fake.inserted.size)
        }
    }

    @Test
    fun manySmallRunsOfTheOldVersionSendNothingTwice() {
        val e = Env()
        val early = days(3, listOf(1, 2, 4, 5, 6, 7, 8, 9, 10))
        val lost = days(3, 15..18)
        val groups = listOf(early.take(2), early.drop(2).take(2), early.drop(4).take(2), early.drop(6))
        groups.forEachIndexed { i, g -> e.seed(g, "2026-05-0${i + 1}T10:00:00") }
        e.now = syncClock
        e.write(early + lost, dayFirst = false)
        val s = e.sync()
        assertEquals(lost.size, s.messagesSynced)
        assertEquals(early.size + lost.size, e.rows())
        assertEquals(0, e.sync().messagesSynced)
    }

    @Test
    fun aPairOfIdenticalTextsFiledBeforeCopiesWereNumberedIsNotSentAgain() {
        val e = Env()
        val pair = M(4, 5, "09:00", rohan, "ok")
        val others = days(4, listOf(2, 9, 20))
        val all = listOf(others[0], pair, pair, others[1], others[2])
        // The old version filed the pair as one row, before copies were numbered (the run started before the switch).
        e.seed(listOf(others[0], pair, others[1]), "2026-06-01T10:00:00", since = "2026-07-01T00:00:00")
        e.now = syncClock
        e.write(all, dayFirst = true)
        val s = e.sync()
        assertEquals("only the day-20 message is new; neither copy of the pair is sent", 1, s.messagesSynced)
        assertEquals(0, e.sync().messagesSynced)
    }

    // ---- test 9: the lost messages come -------------------------------------------------------

    @Test
    fun aWrongMarkAheadOfTheRealDateStillLetsTheLostMessagesThrough() {
        val e = Env()
        val all = days(3, 1..31)
        val old = all.filter { it.day <= 12 }
        e.seed(old, "2026-06-01T10:00:00")
        assertEquals("the old mark is a date far ahead", "2026-12-03T09:00:00", old.last().oldTs)
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s = e.sync()
        assertEquals(19, s.messagesSynced)
        assertEquals(old.size + 19, e.rows())
        assertEquals(0, e.sync().messagesSynced)
    }

    @Test
    fun aWrongMarkBehindTheRealDateDoesNotLetFiledMessagesThrough() {
        val e = Env()
        val filed = days(8, 1..7)
        val lost = days(8, 15..20)
        e.seed(filed, "2026-09-01T10:00:00")
        assertEquals("the old mark is a date behind", "2026-07-08T09:00:00", filed.last().oldTs)
        e.now = "2026-09-02T10:00:00"
        e.write(filed + lost, dayFirst = true)
        val s = e.sync()
        assertEquals("NEGATIVE: the 7 filed messages are not sent again", lost.size, s.messagesSynced)
        assertEquals(filed.size + lost.size, e.rows())
    }

    @Test
    fun lostMessagesOlderThanTheNewestFiledOneAreAskedAndNothingElseIs() {
        val e = Env()
        val march = days(3, 1..31)
        val april4 = M(4, 4, "09:00", rohan, "right-date")
        val all = march + april4
        val old = all.filter { it.day <= 12 }
        e.seed(old, "2026-06-01T10:00:00")
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s1 = e.sync(detect = true)
        assertEquals(0, s1.messagesSynced)
        assertEquals(1, s1.filesKeptForGaps)
        assertEquals("NEGATIVE: only the 19 lost messages are asked; none of the 12 misread ones", 19, s1.gapsOpen)
        assertTrue(e.exists())
        answerGaps(e.repo, e.inbox, null, chatId, add = true, includeMaybe = true)
        val s2 = e.sync(detect = true)
        assertEquals(19, s2.messagesSynced)
        assertEquals(old.size + 19, e.rows())
        assertFalse(e.exists())
    }

    // ---- test 10: a run of the old version that was cut short ----------------------------------

    @Test
    fun aPendingRunOfTheOldVersionWithHalfItsMessagesOutSendsNothingTwice() {
        val e = Env()
        val all = days(3, 1..31)
        val half = all.filter { it.day in listOf(1, 2, 4, 5, 6) }
        e.seed(half, "2026-06-01T10:00:00", complete = false)
        assertEquals(1, e.repo.getPendingRuns().size)
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s = e.sync()
        assertEquals("the 5 filed messages are not sent again", all.size - half.size, s.messagesSynced)
        assertEquals(all.size, e.rows())
        assertTrue("the pending run is closed", e.repo.getPendingRuns().isEmpty())
        assertEquals(0, e.sync().messagesSynced)
        val next = all + M(4, 14, "09:00", rohan, "next-export")
        e.write(next, dayFirst = false)
        assertEquals("at the next export only the new message goes", 1, e.sync().messagesSynced)
        assertEquals(all.size + 1, e.rows())
    }

    @Test
    fun aTestRunLeavesThePendingRunOfTheOldVersionAsItIs() {
        val e = Env()
        val all = days(3, 1..31)
        e.seed(all.filter { it.day in listOf(1, 2, 4) }, "2026-06-01T10:00:00", complete = false)
        e.now = syncClock
        e.write(all, dayFirst = false)
        e.sync(dryRun = true)
        assertEquals("a test run writes nothing", 1, e.repo.getPendingRuns().size)
        assertEquals(3, e.rows())
        assertTrue(e.fake.inserted.isEmpty())
    }

    // ---- test 11: a declined message stays out; a renamed misread chat still brings the question ----

    @Test
    fun aDeclinedMessageStaysOutAlsoUnderTheExchangedDateAndAboveTheCorrectedMark() {
        val e = Env()
        val all = days(3, 1..31)
        val filed = all.filter { it.day <= 12 && it.day != 9 }
        e.seed(filed, "2026-06-01T10:00:00")
        val day20 = all.first { it.day == 20 }
        val day9 = all.first { it.day == 9 }
        e.repo.setGapAnswers(
            chatId,
            mapOf(
                computeMessageHash(chatId, day20.realTs, day20.who, day20.body) to StateRepository.GAP_SKIP,
                computeMessageHash(chatId, day9.oldTs, day9.who, day9.body) to StateRepository.GAP_SKIP,
            ),
        )
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s = e.sync()
        assertEquals("NEGATIVE: the two declined messages are not sent", 18, s.messagesSynced)
        assertEquals(filed.size + 18, e.rows())
        assertEquals(0, e.sync().messagesSynced)
    }

    @Test
    fun aRenamedChatThatTheOldVersionMisreadStillBringsTheQuestion() {
        val number = "+91 90000 00001"
        val oldName = "WhatsApp Chat with $number.txt"
        val oldChat = extractChatInfo(oldName).chatId
        val e = Env()
        val newName = "WhatsApp Chat with $rohan.txt"
        fun who(d: Int) = if (d % 2 == 0) meera else rohan
        val all = (1..16).map { M(3, it, "09:00", who(it), "m3-$it") }
        val oldRowsMessages = all.filter { it.day <= 12 }.map { M(it.month, it.day, it.time, if (it.who == rohan) number else it.who, it.body) }
        e.seed(oldRowsMessages, "2026-06-01T10:00:00", chat = oldChat, name = oldName)
        e.repo.recordChatSenders(oldChat, mapOf(number to 6, meera to 6))
        e.now = syncClock
        e.write(all, dayFirst = false, name = newName)
        val p = scanLinkProposals(e.repo, e.inbox).single()
        assertEquals(oldChat, p.oldChatId)
        // Six, not twelve: the other six are under the renamed person's old label, which this reading does not try.
        assertEquals("the misread rows are counted as matches", 6, p.matched)
        applyLink(e.repo, p, File(e.inbox, p.fileName))
        val s = e.sync()
        assertEquals("only the 4 messages the old version left out", 4, s.messagesSynced)
    }

    @Test
    fun anOpenQuestionAboutARenamedMisreadChatStaysAtTheNextSyncAndNothingIsSent() {
        val number = "+91 90000 00001"
        val oldName = "WhatsApp Chat with $number.txt"
        val oldChat = extractChatInfo(oldName).chatId
        val e = Env()
        val newName = "WhatsApp Chat with $rohan.txt"
        fun who(d: Int) = if (d % 2 == 0) meera else rohan
        val all = (1..16).map { M(3, it, "09:00", who(it), "m3-$it") }
        val oldRowsMessages = all.filter { it.day <= 12 }.map { M(it.month, it.day, it.time, if (it.who == rohan) number else it.who, it.body) }
        e.seed(oldRowsMessages, "2026-06-01T10:00:00", chat = oldChat, name = oldName)
        e.repo.recordChatSenders(oldChat, mapOf(number to 6, meera to 6))
        e.now = syncClock
        e.write(all, dayFirst = false, name = newName)
        // Another chat that is filed first in the queue, so the renamed one is asked about after a delivery.
        val other = "WhatsApp Chat with Asha Nair.txt"
        e.write(days(4, 13..14), dayFirst = false, name = other)

        val first = e.sync()
        val mails = e.fake.inserted.size
        val second = e.sync()

        for (s in listOf(first, second)) assertEquals("the question stays open", 1, s.filesHeld)
        assertEquals("only the other chat is sent", 2, first.messagesSynced)
        assertEquals("NEGATIVE: nothing is mailed at the second sync", 0, second.messagesSynced)
        assertEquals(mails, e.fake.inserted.size)
        assertTrue("the export stays in the queue", e.exists(newName))
        assertEquals("NEGATIVE: nothing is filed under either name", 12, e.repo.archivedRows(oldChat).size)
        assertEquals(0, e.repo.archivedRows(extractChatInfo(newName).chatId).size)

        val p = scanLinkProposals(e.repo, e.inbox).single()
        applyLink(e.repo, p, File(e.inbox, p.fileName))
        assertEquals("nothing is lost: the 4 messages the old version left out", 4, e.sync().messagesSynced)
        assertEquals(16, e.repo.archivedRows(oldChat).size)
    }

    // ---- corrections: the corrected mark counts the misread messages themselves ---------------------

    @Test
    fun theLostMessagesGoOutWithoutAQuestionAndTheExportIsDeleted() {
        val e = Env()
        val all = days(3, 1..31)
        e.seed(all.filter { it.day <= 12 }, "2026-06-01T10:00:00")
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s = e.sync(detect = true)
        assertEquals(19, s.messagesSynced)
        assertEquals(0, s.gapsOpen)
        assertFalse(e.exists())
        assertEquals(31, e.rows())
    }

    @Test
    fun aMessageTheOldVersionNeverFiledIsAskedAboutAndNothingElseIs() {
        val e = Env()
        val all = days(3, 1..31)
        e.seed(all.filter { it.day <= 12 && it.day != 9 }, "2026-06-01T10:00:00")
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s1 = e.sync(detect = true)
        assertEquals("NEGATIVE: the 9th is not sent unasked", 19, s1.messagesSynced)
        assertEquals("exactly one question", 1, s1.gapsOpen)
        assertTrue("the export stays in the queue", e.exists())
        answerGaps(e.repo, e.inbox, null, chatId, add = true, includeMaybe = true)
        val s2 = e.sync(detect = true)
        assertEquals("exactly one more message", 1, s2.messagesSynced)
        assertEquals(31, e.rows())
        assertFalse(e.exists())
    }

    // ---- corrections: answers under the exchanged fingerprint ------------------------------------------

    private fun answeredUnderExchanged(e: Env, m: M, answer: String, at: String = "2026-06-01T12:00:00") {
        val before = e.now
        e.now = at
        e.repo.setGapAnswers(chatId, mapOf(computeMessageHash(chatId, m.oldTs, m.who, m.body) to answer))
        e.now = before
    }

    private fun misreadChatWithoutDay9(e: Env): List<M> {
        val all = days(3, 1..31)
        e.seed(all.filter { it.day <= 12 && it.day != 9 }, "2026-06-01T10:00:00")
        return all
    }

    @Test
    fun anOldSkipUnderTheExchangedFingerprintInAMisreadChatIsNotAskedAndNotSent() {
        val e = Env()
        val all = misreadChatWithoutDay9(e)
        answeredUnderExchanged(e, all.first { it.day == 9 }, StateRepository.GAP_SKIP)
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s = e.sync(detect = true)
        assertEquals("no question", 0, s.gapsOpen)
        assertEquals("only the lost ones, not the 9th", 19, s.messagesSynced)
        assertFalse(e.exists())
        assertEquals(30, e.rows())
    }

    @Test
    fun anAddUnderTheOwnFingerprintBeatsAnOldSkipUnderTheExchangedOne() {
        val e = Env()
        val all = misreadChatWithoutDay9(e)
        val d9 = all.first { it.day == 9 }
        answeredUnderExchanged(e, d9, StateRepository.GAP_SKIP)
        e.repo.setGapAnswers(chatId, mapOf(computeMessageHash(chatId, d9.realTs, d9.who, d9.body) to StateRepository.GAP_ADD))
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s = e.sync(detect = true)
        assertEquals("the 9th is sent, once, with the 19", 20, s.messagesSynced)
        assertEquals(31, e.rows())
        assertEquals(0, e.sync(detect = true).messagesSynced)
    }

    @Test
    fun anOldAddUnderTheExchangedFingerprintSendsTheMessageOnceWithoutAQuestion() {
        val e = Env()
        val all = misreadChatWithoutDay9(e)
        answeredUnderExchanged(e, all.first { it.day == 9 }, StateRepository.GAP_ADD)
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s = e.sync(detect = true)
        assertEquals(0, s.gapsOpen)
        assertEquals(20, s.messagesSynced)
        assertEquals(31, e.rows())
        assertEquals(0, e.sync(detect = true).messagesSynced)
    }

    @Test
    fun anOldAddUnderTheExchangedFingerprintIsSentOnceAlsoWithAnInterruptedRunOfTheOldVersion() {
        val e = Env()
        val all = days(3, 1..31)
        e.seed(all.filter { it.day in listOf(1, 2, 3, 4, 5) }, "2026-06-01T10:00:00")
        e.seed(all.filter { it.day in listOf(6, 7, 8, 10, 11, 12) }, "2026-06-01T10:30:00", complete = false)
        answeredUnderExchanged(e, all.first { it.day == 9 }, StateRepository.GAP_ADD)
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s = e.sync(detect = true)
        assertTrue("the interrupted run is closed", e.repo.getPendingRuns().isEmpty())
        assertEquals(20, s.messagesSynced)
        assertEquals(31, e.rows())
    }

    @Test
    fun anAnswerGivenLongBeforeTheMessageWasSentDoesNotCount() {
        val e = Env()
        val all = misreadChatWithoutDay9(e)
        answeredUnderExchanged(e, all.first { it.day == 9 }, StateRepository.GAP_SKIP, at = "2026-01-01T00:00:00")
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s = e.sync(detect = true)
        assertEquals("the 9th is asked about like any other", 1, s.gapsOpen)
        assertEquals(19, s.messagesSynced)
    }

    @Test
    fun aSkipForOneMessageDoesNotDropANewOneOfAnotherDayInAnHonestChat() {
        val e = Env()
        val early = days(3, 1..4)
        val skipped = M(3, 5, "07:30", rohan, "good morning")
        val later = M(5, 3, "07:30", rohan, "good morning")
        e.now = "2026-03-10T10:00:00"
        e.repo.setAppState(StateRepository.OCCURRENCE_SINCE_KEY, "2026-01-01T00:00:00")
        e.repo.upsertChat(chatId, meera, fileName)
        val run = e.repo.startSyncRun(chatId)
        e.repo.insertMessageHashes(early.map { StateRepository.HashEntry(computeMessageHash(chatId, it.realTs, it.who, it.body), chatId, it.realTs, run) })
        e.repo.completeSyncRun(run, early.last().realTs, null, 4, 4, 0, 0)
        e.repo.setGapAnswers(chatId, mapOf(computeMessageHash(chatId, skipped.realTs, skipped.who, skipped.body) to StateRepository.GAP_SKIP))
        e.now = "2026-05-04T10:00:00"
        e.write(early + skipped + later, dayFirst = false)
        val s = e.sync()
        assertEquals("NEGATIVE: the new message of 3 May is sent", 1, s.messagesSynced)
        assertEquals(5, e.rows())
    }

    @Test
    fun looseValuesInTheStateDatabaseDoNotStopTheChat() {
        val e = Env()
        val all = days(3, 1..31)
        e.seed(all.filter { it.day <= 12 }, "2026-06-01T10:00:00")
        SqliteJdbcStateDb(File(e.root, "state.db").absolutePath).use { db ->
            db.exec("INSERT INTO message_hashes (hash, chat_id, message_ts, run_id) VALUES (NULL, ?, '2026-03-01T09:00:00', 1)", listOf(chatId))
            db.exec("INSERT INTO message_hashes (hash, chat_id, message_ts, run_id) VALUES ('0123abcd', ?, '2026-03-02T09:00:00', 'abc')", listOf(chatId))
            db.exec("UPDATE sync_runs SET completed_at = 12345")
        }
        e.now = syncClock
        e.write(all, dayFirst = false)
        val s = e.sync()
        assertEquals("nothing is sent twice, the lost messages go out", 19, s.messagesSynced)
        assertEquals(0, s.filesFailed)
    }

    @Test
    fun aLaterExportWithNoMisreadMessageLeftAsksAboutOlderNewMessagesInsteadOfDroppingThem() {
        val e = Env()
        val old = days(3, 1..12)
        e.seed(old, "2026-06-01T10:00:00")
        assertEquals("the old mark is still a date far ahead", "2026-12-03T09:00:00", old.last().oldTs)
        val june = days(6, 20..28)
        e.now = syncClock
        e.write(june, dayFirst = false)
        val s1 = e.sync(detect = true)
        assertEquals("NEGATIVE: nothing is sent on its own", 0, s1.messagesSynced)
        assertEquals("every new message is an open question", june.size, s1.gapsOpen)
        assertTrue("the export stays in the queue", e.exists())
        assertEquals(old.size, e.rows())
        answerGaps(e.repo, e.inbox, null, chatId, add = true, includeMaybe = true)
        val s2 = e.sync(detect = true)
        assertEquals("after add they are sent, once", june.size, s2.messagesSynced)
        assertEquals(old.size + june.size, e.rows())
        assertFalse(e.exists())
    }

    // ---- corrections: a wrong mark whose message is no longer in the export -----------------------

    @Test
    fun aWrongMarkIsRecognisedEvenWhenItsMessageIsGoneFromTheExport() {
        val e = Env()
        val all = days(3, 1..31)
        e.seed(all.filter { it.day <= 12 }, "2026-06-01T10:00:00")
        e.now = syncClock
        e.write(all.filter { it.day != 12 }, dayFirst = false)
        val s = e.sync()
        assertEquals("the lost messages still go out", 19, s.messagesSynced)
        assertEquals(31, e.rows())
        assertEquals(0, e.sync().messagesSynced)
    }

    @Test
    fun onlyTheRowsOfARunWithAnAcceptedMisreadMessageAreWrongDates() {
        val ms = listOf(1, 2, 4, 5, 6).map { msg(chatId, "2026-03-%02dT09:00:00".format(it), rohan, "m$it") }
        val misreadRows = listOf(1, 2, 4, 5, 6, 7).map { row("2026-%02d-03T09:00:00".format(it), "m$it", 2, "2026-06-01T10:00:00") }
        val honestRow = row("2026-02-04T09:00:00", "other", 1, "2026-02-05T10:00:00")
        val r = findMisreadMessages(chatId, ms, misreadRows + honestRow)
        assertEquals(5, r.count)
        assertTrue("the row of the 7th, whose message is gone", "2026-07-03T09:00:00" in r.wrongTimes)
        assertFalse("CONTROL: a run without a misread message adds nothing", "2026-02-04T09:00:00" in r.wrongTimes)
        val none = findMisreadMessages(chatId, ms.take(1), listOf(honestRow))
        assertTrue(none.wrongTimes.isEmpty())
    }

    // ---- test 12: an honest chat is not taken for a misread one -----------------------------------

    private val goodMorning = listOf("07:30" to "good morning")
    private val fourTexts = listOf("07:30" to "good morning", "12:30" to "lunch?", "18:00" to "home?", "22:00" to "good night")

    private fun row(ts: String, body: String, run: Long, end: String) = StateRepository.ArchivedRow(computeMessageHash(chatId, ts, rohan, body), ts, false, run, end)

    /** Rows: the daily texts of 1 to 12 May, filed by one run. Messages: the same texts on the 5th of June to December. */
    private fun honest(texts: List<Pair<String, String>>, end: String, extraRows: List<StateRepository.ArchivedRow> = emptyList(), extraMessages: List<ParsedMessage> = emptyList()): Pair<List<ParsedMessage>, List<StateRepository.ArchivedRow>> {
        val rows = ArrayList<StateRepository.ArchivedRow>()
        for (d in 1..12) for ((t, b) in texts) rows.add(row("2026-05-%02dT%s:00".format(d, t), b, 1, end))
        rows.addAll(extraRows)
        val ms = ArrayList<ParsedMessage>()
        for (m in 6..12) for ((t, b) in texts) ms.add(msg(chatId, "2026-%02d-05T%s:00".format(m, t), rohan, b))
        ms.addAll(extraMessages)
        return ms to rows
    }

    private fun count(data: Pair<List<ParsedMessage>, List<StateRepository.ArchivedRow>>) = findMisreadMessages(chatId, data.first, data.second).count

    @Test
    fun aDailyTextWhoseOldMessagesHaveGoneIsNotMisreadWhenTheRunEndedBefore() {
        val data = honest(goodMorning, "2026-05-13T08:00:00")
        assertEquals("NEGATIVE (rule 3 on)", 0, count(data))
        assertEquals("control: the run ended after the messages were sent", 7, count(honest(goodMorning, "2027-01-01T08:00:00")))
    }

    @Test
    fun fourDifferentTextsADayAreNotMisreadWhenTheRunEndedBefore() {
        val data = honest(fourTexts, "2026-05-13T08:00:00")
        assertEquals(0, count(data))
        assertEquals(28, count(honest(fourTexts, "2027-01-01T08:00:00")))
    }

    @Test
    fun aRunWithADayAboveTwelveIsNotMisread() {
        val late = row("2026-05-20T07:30:00", "good morning", 1, "2027-01-01T08:00:00")
        val data = honest(goodMorning, "2027-01-01T08:00:00", extraRows = listOf(late))
        assertEquals("NEGATIVE (rule 4 on)", 0, count(data))
        assertEquals("control: without the row of the 20th", 7, count(honest(goodMorning, "2027-01-01T08:00:00")))
    }

    @Test
    fun aRunMostlyExplainedAsTheyAreIsNotMisread() {
        // Ten messages of August match rows of the same run exactly; they explain the run better than the exchange does.
        val own = listOf(1, 2, 3, 4, 6, 7, 9, 10, 11, 12)
        val ownRows = own.map { row("2026-08-%02dT07:30:00".format(it), "good morning", 1, "2027-01-01T08:00:00") }
        val ownMessages = own.map { msg(chatId, "2026-08-%02dT07:30:00".format(it), rohan, "good morning") }
        val data = honest(goodMorning, "2027-01-01T08:00:00", extraRows = ownRows, extraMessages = ownMessages)
        assertEquals("NEGATIVE (rule 5 on)", 0, count(data))
        assertEquals("control: without the matching rows", 7, count(honest(goodMorning, "2027-01-01T08:00:00")))
    }

    @Test
    fun anUnusableRunEndWithTooLittleEvidenceIsNotMisread() {
        val few = honest(goodMorning, "")
        assertEquals("NEGATIVE: seven twins but one text", 0, count(few))
        assertEquals("control: four different texts are enough evidence", 28, count(honest(fourTexts, "")))
    }
}
