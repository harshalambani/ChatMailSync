package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * BUG-40: two exports of one chat that wait in the queue together. A run plans every file before it sends
 * anything, so the second export's plan is out of date once the first one is filed; a rename question
 * answered "not held" before anything was filed is out of date too. Every name and number is made up.
 */
class TwoExportsOfOneChatTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val self = "Meera Iyer"
    private val other = "Rohan Mehta"

    /** Records every send attempt by the day in its text, and can fail at a given attempt. */
    private class Recording(private val failAt: Int? = null, private val crashAt: Int? = null) : MailTransport {
        val days = ArrayList<Int>()
        override fun labelsList(): List<ImapTransport.Label> = emptyList()
        override fun labelsCreate(name: String): String = "Label_WA"
        override fun messagesInsert(rawMessageBytes: ByteArray, folder: String, threadId: String?): ImapTransport.InsertResult {
            val text = String(rawMessageBytes, Charsets.ISO_8859_1)
            val day = Regex("Date: \\w+, (\\d+) Mar 2025").find(text)?.groupValues?.get(1)?.toInt()
                ?: fail("send without a day in its Date header").let { 0 }
            days.add(day)
            if (crashAt != null && days.size == crashAt) throw ProcessDeath()
            if (failAt != null && days.size == failAt) throw RuntimeException("simulated failure")
            return ImapTransport.InsertResult("m${days.size}", threadId?.takeIf { it.isNotEmpty() } ?: "t${days.size}")
        }
    }

    private inner class Env {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val repo = newRepo(root)
        val events = ArrayList<Map<String, Any?>>()

        /**
         * One message per day; even days are mine, odd days carry [label] as the sender. Two chats with the
         * same days hold identical messages, so they look like one renamed chat.
         */
        fun write(name: String, label: String, vararg days: Int) {
            File(inbox, name).writeText(
                days.joinToString("\n") {
                    val who = if (it % 2 == 0) self else label
                    "%02d/03/25, 09:00 - %s: message %d".format(it, who, it)
                } + "\n",
            )
        }

        /** One message per day, "<words> <day>"; even days are mine. */
        fun writeWords(name: String, words: String, days: IntRange) {
            File(inbox, name).writeText(
                days.joinToString("\n") { "%02d/03/25, 09:00 - %s: %s %d".format(it, if (it % 2 == 0) self else other, words, it) } + "\n",
            )
        }

        /**
         * The chat with [who], one message per day: on a day in [shared] a greeting of mine that every such chat
         * holds in the same minute, on the others a message only this chat holds.
         */
        fun writeGreeted(who: String, shared: Set<Int>, days: IntRange) {
            File(inbox, chat(who)).writeText(
                days.joinToString("\n") {
                    val line = if (it in shared) "$self: greetings to all $it" else "$who: from $who on $it"
                    "%02d/03/25, 09:00 - %s".format(it, line)
                } + "\n",
            )
        }

        fun archived(who: String): Int = repo.countArchivedMessages(extractChatInfo(chat(who)).chatId)

        fun manager(t: MailTransport, detectGaps: Boolean = false, dryRun: Boolean = false) = SyncManager(
            repo,
            t,
            inbox,
            File(root, "processed"),
            dryRun = dryRun,
            sleeper = { },
            detectGaps = detectGaps,
            onProgress = { events.add(it) },
        )

        fun files(): List<String> = inbox.listFiles()!!.map { it.name }.sorted()
    }

    private fun chat(who: String) = "WhatsApp Chat with $who.txt"
    private fun copy(who: String) = "WhatsApp Chat with $who (1).txt"

    @Test
    fun twoCopiesOfTheSameExportSendEveryMessageOnce() {
        for (gaps in listOf(false, true)) {
            val e = Env()
            e.write(chat("Rohan Mehta"), other, 1, 2, 3, 4)
            e.write(copy("Rohan Mehta"), other, 1, 2, 3, 4)
            val t = Recording()
            e.manager(t, gaps).run()
            assertEquals("gap detection $gaps", listOf(1, 2, 3, 4), t.days.sorted())
            assertEquals("both files leave the queue", emptyList<String>(), e.files())
        }
    }

    @Test
    fun anOlderAndANewerExportSendEveryMessageOnceInBothNameOrders() {
        for (gaps in listOf(false, true)) {
            for (newerFirst in listOf(false, true)) {
                val e = Env()
                // "X (1)" sorts before "X", so it is the file that runs first.
                val (firstName, secondName) = copy("Rohan Mehta") to chat("Rohan Mehta")
                val older = intArrayOf(1, 2, 3, 4)
                val newer = intArrayOf(1, 2, 3, 4, 5, 6)
                e.write(firstName, other, *(if (newerFirst) newer else older))
                e.write(secondName, other, *(if (newerFirst) older else newer))
                val t = Recording()
                e.manager(t, gaps).run()
                assertEquals("gaps $gaps newerFirst $newerFirst", listOf(1, 2, 3, 4, 5, 6), t.days.sorted())
                assertEquals(emptyList<String>(), e.files())
            }
        }
    }

    @Test
    fun aChatKnownUpToDayThreeWithExportsUpToDayFiveAndSevenSendsDaysFourToSevenOnce() {
        for (gaps in listOf(false, true)) {
            val e = Env()
            e.write(chat("Rohan Mehta"), other, 1, 2, 3)
            e.manager(Recording(), gaps).run()
            e.write(copy("Rohan Mehta"), other, 1, 2, 3, 4, 5)
            e.write(chat("Rohan Mehta"), other, 1, 2, 3, 4, 5, 6, 7)
            val t = Recording()
            e.manager(t, gaps).run()
            assertEquals("gap detection $gaps", listOf(4, 5, 6, 7), t.days.sorted())
        }
    }

    @Test
    fun anOldAndANewNameBothNewToTheAppSendTheFirstAndHoldTheSecond() {
        val e = Env()
        e.write(chat("Rohan M"), "Rohan M", 1, 2, 3, 4, 5, 6)
        e.write(chat("Rohan Mehta"), "Rohan Mehta", 1, 2, 3, 4, 5, 6, 7, 8)
        val t = Recording()
        val stats = e.manager(t).run()
        assertEquals(1, stats.filesHeld)
        assertEquals("only the first export went out", listOf(1, 2, 3, 4, 5, 6), t.days)
        assertTrue("the held export stays in the queue", File(e.inbox, chat("Rohan Mehta")).exists())
        val p = scanLinkProposals(e.repo, e.inbox).single()

        // "Same chat": only what the first export did not hold goes out.
        applyLink(e.repo, p, File(e.inbox, p.fileName))
        val after = Recording()
        e.manager(after).run()
        assertEquals(listOf(7, 8), after.days)
    }

    @Test
    fun anOldAndANewNameAnsweredNotTheSameChatSendTheSecondAsAChatOfItsOwn() {
        val e = Env()
        e.write(chat("Rohan M"), "Rohan M", 1, 2, 3, 4, 5, 6)
        e.write(chat("Rohan Mehta"), "Rohan Mehta", 1, 2, 3, 4, 5, 6)
        e.manager(Recording()).run()
        val p = scanLinkProposals(e.repo, e.inbox).single()
        declineLink(e.repo, p)
        val after = Recording()
        e.manager(after).run()
        assertEquals("as the user said, a chat of its own", listOf(1, 2, 3, 4, 5, 6), after.days)
    }

    @Test
    fun twoNamesTheUserAlreadyLinkedSendEveryMessageOnce() {
        val e = Env()
        e.write(chat("Rohan M"), "Rohan M", 1, 2, 3, 4, 5, 6)
        e.write(chat("Rohan Mehta"), "Rohan Mehta", 1, 2, 3, 4, 5, 6)
        e.repo.addChatLink(extractChatInfo(chat("Rohan Mehta")).chatId, extractChatInfo(chat("Rohan M")).chatId)
        val t = Recording()
        e.manager(t).run()
        assertEquals(listOf(1, 2, 3, 4, 5, 6), t.days.sorted())
    }

    @Test
    fun aFirstPushThatFailsAtItsThirdEmailIsNotRepeatedByTheSecondFile() {
        for (gaps in listOf(false, true)) {
            val e = Env()
            e.write(copy("Rohan Mehta"), other, 1, 2, 3, 4, 5, 6)
            e.write(chat("Rohan Mehta"), other, 1, 2, 3, 4, 5, 6)
            val t = Recording(failAt = 3)
            e.manager(t, gaps).run()
            val delivered = t.days.filterIndexed { i, _ -> i + 1 != 3 }
            assertEquals("a delivered day went out twice (gaps $gaps)", delivered.distinct(), delivered)
            assertEquals(listOf(1, 2, 3, 4, 5, 6), delivered.sorted())
        }
    }

    @Test
    fun theProgressBarOfALaterChatStartsAfterBothExportsOfTheEarlierOne() {
        val e = Env()
        e.write(copy("Rohan Mehta"), other, 1, 2, 3, 4)
        e.write(chat("Rohan Mehta"), other, 1, 2, 3, 4)
        e.write(chat("Zed"), "Zed", 11, 12, 13)
        e.manager(Recording()).run()
        assertBarFor(e, "Zed", before = 8, total = 11)
    }

    @Test
    fun theProgressBarCountsTheShareOfASecondFileThatIsHeld() {
        val e = Env()
        e.write(chat("Rohan M"), "Rohan M", 1, 2, 3, 4, 5, 6)
        e.write(chat("Rohan Mehta"), "Rohan Mehta", 1, 2, 3, 4, 5, 6)
        e.write(chat("Zed"), "Zed", 11, 12, 13)
        val stats = e.manager(Recording()).run()
        assertEquals(1, stats.filesHeld)
        assertBarFor(e, "Zed", before = 12, total = 15)
    }

    private fun assertBarFor(e: Env, name: String, before: Int, total: Int) {
        val chunks = e.events.filter { it["type"] == "chunk" && it["name"] == name }
        assertTrue("no progress event for $name", chunks.isNotEmpty())
        for (c in chunks) {
            assertEquals(before, (c["global_done"] as Int) - (c["msgs_done"] as Int))
            assertEquals(total, c["global_total"])
        }
        assertEquals("the bar ends at its total", total, chunks.last()["global_done"])
    }

    @Test
    fun aSecondExportWithAnOlderMessageIsAskedAboutWithDetectionOnAndSentWithItOff() {
        // "X (1)" runs first with days 3 to 6; "X" holds days 1 to 6, the two older ones only there.
        val on = Env()
        on.write(copy("Rohan Mehta"), other, 3, 4, 5, 6)
        on.write(chat("Rohan Mehta"), other, 1, 2, 3, 4, 5, 6)
        val tOn = Recording()
        val statsOn = on.manager(tOn, detectGaps = true).run()
        assertEquals("not sent without a question", listOf(3, 4, 5, 6), tOn.days)
        assertEquals(1, statsOn.filesKeptForGaps)
        assertEquals(2, statsOn.gapsOpen)
        assertTrue("kept in the queue, not dropped", File(on.inbox, chat("Rohan Mehta")).exists())

        val off = Env()
        off.write(copy("Rohan Mehta"), other, 3, 4, 5, 6)
        off.write(chat("Rohan Mehta"), other, 1, 2, 3, 4, 5, 6)
        val tOff = Recording()
        off.manager(tOff).run()
        assertEquals("nobody can be asked, so nothing may be lost", listOf(1, 2, 3, 4, 5, 6), tOff.days.sorted())
        assertEquals(emptyList<String>(), off.files())
    }

    @Test
    fun aChatSyncedBeforeSendsADifferingMessageOfTheSecondExportOnceWithDetectionOff() {
        val e = Env()
        e.write(chat("Rohan Mehta"), other, 1, 2, 3)
        e.manager(Recording()).run()
        e.write(copy("Rohan Mehta"), other, 1, 2, 3, 4, 5)
        // The same days, but day 4 reads differently here; it is behind the mark the first export leaves.
        e.write(chat("Rohan Mehta"), other, 1, 2, 3, 4, 5, 6)
        val file = File(e.inbox, chat("Rohan Mehta"))
        file.writeText(file.readText().replace("message 4", "another 4"))
        val t = Recording()
        e.manager(t).run()
        assertEquals("day 4 in both wordings, days 5 and 6 once", listOf(4, 4, 5, 6), t.days.sorted())
        assertEquals("each filed once", 7, e.repo.countArchivedMessages(extractChatInfo(chat("Rohan Mehta")).chatId))
    }

    /** One record that holds two chats, "alpha" and "beta", days 1 to 6, as an older version could leave it. */
    private fun mixedRecord(e: Env) {
        val run = e.repo.let {
            it.upsertChat("trip", "Trip", "mixed.txt")
            it.startSyncRun("trip")
        }
        val hashes = listOf("alpha", "beta").flatMap { words ->
            e.writeWords("mixed.txt", words, 1..6)
            parseFile(File(e.inbox, "mixed.txt"), "trip").map {
                StateRepository.HashEntry(
                    StateRepository.computeMessageHash("trip", it.timestampIso, it.sender, it.body, it.occurrence),
                    "trip",
                    it.timestampIso,
                    run,
                )
            }.toList()
        }
        File(e.inbox, "mixed.txt").delete()
        e.repo.insertMessageHashes(hashes)
        e.repo.completeSyncRun(run, "2025-03-06T09:00:00", null, hashes.size, hashes.size, 0)
    }

    @Test
    fun aMixedRecordLosesNothingWithDetectionOnWhenBothOfItsExportsWait() {
        val e = Env()
        mixedRecord(e)
        e.writeWords(chat("Trip (2024)"), "alpha", 1..8)
        e.writeWords(chat("Trip (2025)"), "beta", 1..8)
        val t = Recording()
        val first = e.manager(t, detectGaps = true).run()
        assertEquals("days 7 and 8 of the first, day 8 of the second", listOf(7, 8, 8), t.days.sorted())
        assertEquals("day 7 of the second is asked about, not dropped", 1, first.gapsOpen)
        assertTrue(File(e.inbox, chat("Trip (2025)")).exists())

        answerGaps(e.repo, e.inbox, null, "trip", add = true, includeMaybe = true)
        val after = Recording()
        e.manager(after, detectGaps = true).run()
        assertEquals(listOf(7), after.days)
        assertEquals("every message filed exactly once", 16, e.repo.countArchivedMessages("trip"))
        assertEquals(emptyList<String>(), e.files())
    }

    @Test
    fun twoDifferentChatsArePlannedOnceEachAndBothGoOut() {
        val e = Env()
        e.write(chat("Rohan Mehta"), other, 1, 2, 3)
        e.write(chat("Zed"), "Zed", 11, 12, 13)
        val t = Recording()
        val m = e.manager(t)
        m.run()
        assertEquals(2, m.plansMade)
        assertEquals(6, t.days.size)
    }

    @Test
    fun oneFileIsPlannedOnce() {
        val e = Env()
        e.write(chat("Rohan Mehta"), other, 1, 2, 3)
        val m = e.manager(Recording())
        m.run()
        assertEquals(1, m.plansMade)
    }

    @Test
    fun aChatThatSharesFewerThanTheLeastNumberOfMessagesIsNotHeld() {
        val e = Env()
        e.write(chat("Rohan M"), "Rohan M", 1, 2, 3, 4, 5, 6)
        e.write(chat("Rohan Mehta"), "Rohan Mehta", 6, 7, 8, 9)
        val t = Recording()
        val stats = e.manager(t).run()
        assertEquals(0, stats.filesHeld)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 6, 7, 8, 9), t.days.sorted())
    }

    @Test
    fun aDryRunSendsNothingAndStillPlansEachFileOnItsOwn() {
        val e = Env()
        e.write(copy("Rohan Mehta"), other, 1, 2, 3, 4)
        e.write(chat("Rohan Mehta"), other, 1, 2, 3, 4)
        val t = Recording()
        val m = e.manager(t, dryRun = true)
        val stats = m.run()
        assertTrue(t.days.isEmpty())
        assertEquals(2, m.plansMade)
        assertEquals(2, stats.filesFound)
        assertFalse(e.files().isEmpty())
    }

    private val contacts = listOf("Anil Rao", "Bina Das", "Chetan Pai", "Divya Sen")

    @Test
    fun severalNewChatsThatShareTwoGreetingsAreAllSentAndNoneIsHeld() {
        val e = Env()
        for (who in contacts) e.writeGreeted(who, setOf(1, 2), 1..14)
        val t = Recording()
        val stats = e.manager(t).run()
        assertEquals(0, stats.filesHeld)
        assertEquals("every message of every chat once", (1..14).flatMap { d -> List(contacts.size) { d } }, t.days.sorted())
        for (who in contacts) assertEquals(who, 14, e.archived(who))
        assertEquals(emptyList<String>(), e.files())
    }

    @Test
    fun newChatsThatShareHalfOfTheirMessagesAreNotHeld() {
        val e = Env()
        for (who in contacts) e.writeGreeted(who, setOf(1, 3, 5, 7, 9), 1..10)
        val t = Recording()
        val stats = e.manager(t).run()
        assertEquals(0, stats.filesHeld)
        assertEquals(40, t.days.size)
        for (who in contacts) assertEquals(who, 10, e.archived(who))
    }

    @Test
    fun aChatFinishedByARecoveryDoesNotHoldAChatThatSharesOnlyTwoGreetings() {
        val e = Env()
        e.writeGreeted("Anil Rao", setOf(1, 2), 1..6)
        try {
            e.manager(Recording(crashAt = 2)).run()
            fail("expected the simulated process death")
        } catch (_: ProcessDeath) {
            // expected
        }
        e.writeGreeted("Bina Das", setOf(1, 2), 1..6)
        val stats = e.manager(Recording()).run()
        assertEquals(1, stats.chatsRecovered)
        assertEquals(0, stats.filesHeld)
        assertEquals(6, e.archived("Anil Rao"))
        assertEquals(6, e.archived("Bina Das"))
    }

    /** "Rohan M" with days 1 to 12, then the same chat as "Rohan Mehta" with days 1 to 14 and the texts of [edited] changed. */
    private fun renamedInOneQueue(edited: Set<Int>, deleted: Set<Int>): Pair<Env, Int> {
        val e = Env()
        e.write(chat("Rohan M"), "Rohan M", *IntArray(12) { it + 1 })
        e.write(chat("Rohan Mehta"), "Rohan Mehta", *(1..14).filter { it !in deleted }.toIntArray())
        val file = File(e.inbox, chat("Rohan Mehta"))
        file.writeText(
            file.readLines().joinToString("\n") { line ->
                if (line.take(2).toInt() in edited) line.replace("message", "changed") else line
            } + "\n",
        )
        return e to e.manager(Recording()).run().filesHeld
    }

    @Test
    fun anExportUnderANewNameWithOneEditedAndOneDeletedMessageIsStillHeld() {
        val (e, held) = renamedInOneQueue(edited = setOf(5), deleted = setOf(8))
        assertEquals(1, held)
        assertTrue(File(e.inbox, chat("Rohan Mehta")).exists())
    }

    @Test
    fun aQuestionAskedAgainNeedsThreeQuartersOfTheArchivedRange() {
        assertEquals("9 of 12 match", 1, renamedInOneQueue(edited = setOf(3, 6, 9), deleted = emptySet()).second)
        assertEquals("8 of 12 match", 0, renamedInOneQueue(edited = setOf(3, 6, 9, 11), deleted = emptySet()).second)
    }

    @Test
    fun aChatFiledByAnEarlierSyncNoLongerHoldsAnExportThatSharesTwoOfTenMessages() {
        val e = Env()
        e.writeGreeted("Anil Rao", setOf(1, 2), 1..10)
        e.manager(Recording()).run()
        e.writeGreeted("Bina Das", setOf(1, 2), 1..10)
        val t = Recording()
        val stats = e.manager(t).run()
        assertEquals("BUG-42: two shared greetings are no reason to ask", 0, stats.filesHeld)
        assertEquals("all ten messages of the second chat, each once", (1..10).toList(), t.days.sorted())
        assertEquals(10, e.archived("Anil Rao"))
        assertEquals(10, e.archived("Bina Das"))
    }

    /** A first push of "Rohan M" that dies at its second send: one message is delivered and the run stays pending. */
    private fun firstExportCutOffAfterOneDelivered(e: Env) {
        e.write(chat("Rohan M"), "Rohan M", 1, 2, 3, 4, 5, 6)
        try {
            e.manager(Recording(crashAt = 2)).run()
            fail("expected the simulated process death")
        } catch (_: ProcessDeath) {
            // expected: day 1 is delivered, the run stays pending
        }
    }

    @Test
    fun aRecoveryThatFilesTheRestOfAChatHoldsAnExportOfItUnderANewNameThatWaitedInTheQueue() {
        val e = Env()
        firstExportCutOffAfterOneDelivered(e)
        e.write(chat("Rohan Mehta"), "Rohan Mehta", 1, 2, 3, 4, 5, 6, 7, 8)
        // Before the recovery the archive holds one message of the chat, fewer than the least number that proves a rename.
        val t = Recording()
        val stats = e.manager(t).run()
        assertEquals(1, stats.chatsRecovered)
        assertEquals("the rest of the first chat goes out once", listOf(2, 3, 4, 5, 6), t.days)
        assertEquals("the second export is held for the rename question", 1, stats.filesHeld)
        assertTrue(File(e.inbox, chat("Rohan Mehta")).exists())
        assertFalse("nothing of the second export went out", t.days.any { it >= 7 })
    }

    @Test
    fun aRecoveryDoesNotHoldAnExportOfAChatThatSharesNothingWithIt() {
        val e = Env()
        firstExportCutOffAfterOneDelivered(e)
        e.write(chat("Rohan Mehta"), "Rohan Mehta", 11, 12, 13, 14)
        val t = Recording()
        val stats = e.manager(t).run()
        assertEquals(1, stats.chatsRecovered)
        assertEquals(0, stats.filesHeld)
        assertEquals(listOf(2, 3, 4, 5, 6, 11, 12, 13, 14), t.days.sorted())
        assertEquals("each message went out once", t.days.distinct(), t.days)
    }
}
