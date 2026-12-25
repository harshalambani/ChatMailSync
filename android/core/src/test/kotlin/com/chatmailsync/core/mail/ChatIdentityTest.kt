package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * BUG-38: chats whose names differ only in an emoji or in letters of another script must not be
 * mixed. Every name and text here is made up; escapes keep the source ASCII.
 */
class ChatIdentityTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // Two made-up Devanagari contact names that both give the plain id "office".
    private val rahul = "\u0930\u093e\u0939\u0941\u0932 (Office)"
    private val priya = "\u092a\u094d\u0930\u093f\u092f\u093e (Office)"
    private val flowerA = "Family \uD83C\uDF38"
    private val flowerB = "Family \uD83C\uDF3C"

    private inner class Env {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val scratch = File(root, "scratch").also { it.mkdirs() }
        val repo = newRepo(root)
        val transport = FakeMailTransport()

        /** One export file: [days] maps a day of March 2025 to the text sent that day. */
        fun export(fileName: String, days: Map<Int, String>, other: String = "Rohan Mehta", dir: File = inbox): File {
            val text = days.entries.joinToString("\n") { (d, body) ->
                "%02d/03/25, 09:00 - %s: %s".format(d, if (d % 2 == 0) "Meera Iyer" else other, body)
            } + "\n"
            return File(dir, fileName).also { it.writeText(text) }
        }

        fun chat(name: String, words: String, range: IntRange, other: String = "Rohan Mehta", dir: File = inbox): File = export("WhatsApp Chat with $name.txt", range.associateWith { "$words $it" }, other, dir)

        fun manager() = SyncManager(repo, transport, inbox, File(root, "processed"), sleeper = { })

        fun sync(): SyncStats = manager().run()

        fun proposals() = scanLinkProposals(repo, inbox)

        fun perFolder(): Map<String, Int> = transport.inserted.groupBy { it.folder }.mapValues { it.value.size }

        /** What a mixed record from an older version holds: [files] fingerprinted under the plain id. */
        fun mixedRecord(plainId: String, shownName: String, vararg files: File) {
            repo.upsertChat(
                plainId,
                shownName,
                "mixed.txt",
                gmailThreadId = "T-mixed",
                gmailLabelId = fullLabelName(shownName),
                anchorMessageId = "<a@x>",
            )
            transport.folders.add(fullLabelName(shownName))
            val run = repo.startSyncRun(plainId)
            val hashes = files.flatMap { f ->
                parseFile(f, plainId).map {
                    StateRepository.HashEntry(
                        StateRepository.computeMessageHash(plainId, it.timestampIso, it.sender, it.body, it.occurrence),
                        plainId,
                        it.timestampIso,
                        run,
                    )
                }.toList()
            }
            repo.insertMessageHashes(hashes)
            repo.completeSyncRun(run, "2025-03-06T09:00:00", null, hashes.size, hashes.size, 0)
        }
    }

    private fun assertTwoSeparateChats(e: Env, expectedEach: Int) {
        val chats = e.repo.listChats()
        assertEquals("two chats, not one", 2, chats.size)
        assertEquals("two different folders", 2, chats.map { it.gmailLabelId }.toSet().size)
        assertEquals("two different threads", 2, chats.map { it.gmailThreadId }.toSet().size)
        assertTrue(chats.all { !it.gmailThreadId.isNullOrEmpty() })
        for (c in chats) assertEquals("every message of ${c.chatId} filed once", expectedEach, e.repo.countArchivedMessages(c.chatId))
        assertEquals("each folder holds exactly its own chat", listOf(expectedEach, expectedEach), e.perFolder().values.toList())
        assertEquals(expectedEach * 2, e.transport.inserted.size)
    }

    // ---- a ----------------------------------------------------------------

    @Test
    fun twoNewExportsInOneRunStayTwoChats() {
        val e = Env()
        e.chat(rahul, "alpha", 1..6)
        e.chat(priya, "beta", 1..6)
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertEquals(0, s.filesKeptForGaps)
        assertEquals(0, s.gapsOpen)
        assertTwoSeparateChats(e, 6)
        assertTrue("one chat keeps the plain id", e.repo.getChat("office") != null)
    }

    @Test
    fun twoNewExportsInTwoRunsStayTwoChats() {
        val e = Env()
        e.chat(rahul, "alpha", 1..6)
        e.sync()
        e.chat(priya, "beta", 1..6)
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertEquals(0, s.gapsOpen)
        assertTwoSeparateChats(e, 6)
        // The next export of either chat finds its own chat and sends only what is new.
        e.chat(rahul, "alpha", 1..8)
        e.chat(priya, "beta", 1..7)
        e.sync()
        assertEquals(2, e.repo.listChats().size)
        assertEquals(8 + 7, e.transport.inserted.size)
    }

    @Test
    fun twoEmojiNamesStayTwoChats() {
        val e = Env()
        e.chat(flowerA, "alpha", 1..6)
        e.sync()
        e.chat(flowerB, "beta", 1..6)
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertTwoSeparateChats(e, 6)
    }

    @Test
    fun twoFileNamesInTheMarathiPatternStayTwoChats() {
        val e = Env()
        val prefix = "\u0935\u094d\u0939\u0949\u091f\u094d\u0938\u0905\u0945\u092a \u091a\u0945\u091f "
        e.export("$prefix$rahul.txt", (1..6).associateWith { "alpha $it" })
        e.export("$prefix$priya.txt", (1..6).associateWith { "beta $it" })
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertTwoSeparateChats(e, 6)
    }

    // ---- b ----------------------------------------------------------------

    @Test
    fun aContactRenamedByAnEmojiIsTheSameChat() {
        val e = Env()
        e.chat("Rohan Mehta", "msg", 1..6)
        e.sync()
        assertEquals(6, e.transport.inserted.size)
        val named = "Rohan Mehta \uD83D\uDE0A"
        e.chat(named, "msg", 4..9, other = named)
        val s = e.sync()
        assertEquals("no question", 0, s.filesHeld)
        assertEquals(0, e.proposals().size)
        assertEquals("same record", 1, e.repo.listChats().size)
        assertEquals("only the three newer messages go out", 6 + 3, e.transport.inserted.size)
        assertEquals("the folder is renamed as for any renamed contact", 1, e.transport.renameCalls.size)
        assertEquals(9, e.repo.countArchivedMessages("rohan_mehta"))
    }

    // ---- c ----------------------------------------------------------------

    private fun unclearEnv(): Pair<Env, File> {
        val e = Env()
        e.chat(rahul, "alpha", 1..10)
        e.sync()
        val days = (1..10).associateWith { if (it <= 2) "alpha $it" else "beta $it" }
        val f = e.export("WhatsApp Chat with $priya.txt", days)
        return e to f
    }

    @Test
    fun anUnclearExportIsHeldWithOneQuestion() {
        val (e, _) = unclearEnv()
        val before = e.transport.inserted.size
        val s = e.sync()
        assertEquals(1, s.filesHeld)
        assertEquals("nothing is sent while the question is open", before, e.transport.inserted.size)
        val ps = e.proposals()
        assertEquals(1, ps.size)
        assertEquals("office", ps.single().oldChatId)
        assertNotEquals("the question is about a chat of its own, not the plain id", "office", ps.single().newChatId)
        assertEquals(2, ps.single().matched)
    }

    @Test
    fun answeringYesToAnUnclearExportJoinsTheChatAndSendsNothingTwice() {
        val (e, f) = unclearEnv()
        val p = e.proposals().single()
        applyLink(e.repo, p, f)
        val before = e.transport.inserted.size
        e.sync()
        assertTrue(e.repo.isAlias(p.newChatId))
        assertEquals(1, e.repo.listChats().size)
        // Only the message at the newest archived time is new (its text differs); the older ones are not mailed.
        assertEquals("the messages already filed are not sent again", before + 1, e.transport.inserted.size)
        assertEquals(0, e.proposals().size)
    }

    @Test
    fun answeringNoToAnUnclearExportKeepsItSeparateWithItsWholeHistoryAndNeverAsksAgain() {
        val (e, _) = unclearEnv()
        val p = e.proposals().single()
        declineLink(e.repo, p)
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertEquals(2, e.repo.listChats().size)
        assertEquals(10, e.repo.countArchivedMessages(p.newChatId))
        assertEquals(20, e.transport.inserted.size)
        assertEquals(0, e.proposals().size)
        e.export("WhatsApp Chat with $priya.txt", (1..10).associateWith { if (it <= 2) "alpha $it" else "beta $it" })
        assertEquals("a declined pair is never offered again", 0, e.sync().filesHeld)
    }

    // ---- d ----------------------------------------------------------------

    @Test
    fun oneCoincidentalMessageMakesAChatOfItsOwnWithoutAQuestion() {
        val e = Env()
        e.chat(rahul, "alpha", 1..6)
        e.sync()
        val days = (1..6).associateWith { if (it == 3) "alpha 3" else "beta $it" }
        e.export("WhatsApp Chat with $priya.txt", days)
        assertEquals(0, e.proposals().size)
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertEquals(2, e.repo.listChats().size)
        assertEquals(12, e.transport.inserted.size)
    }

    // ---- e, f -------------------------------------------------------------

    private fun mixedEnv(): Env {
        val e = Env()
        val a = e.chat(rahul, "alpha", 1..6, dir = e.scratch)
        val b = e.export("b.txt", (1..6).associateWith { "beta $it" }, dir = e.scratch)
        e.mixedRecord("office", priya, a, b)
        return e
    }

    @Test
    fun aRecordMixedByAnOlderVersionIsLeftAloneAndNothingIsSentAgain() {
        val e = mixedEnv()
        e.chat(rahul, "alpha", 1..8)
        e.chat(priya, "beta", 1..8)
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertEquals("no split: still one record", 1, e.repo.listChats().size)
        assertEquals("only the two new messages of each chat go out", 4, e.transport.inserted.size)
        assertEquals(12 + 4, e.repo.countArchivedMessages("office"))
    }

    @Test
    fun resettingAMixedRecordThenSharingBothExportsGivesTwoCompleteChats() {
        val e = mixedEnv()
        e.repo.resetChat("office", confirmedMailboxCleared = true)
        e.chat(rahul, "alpha", 1..6)
        e.chat(priya, "beta", 1..6)
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertTwoSeparateChats(e, 6)
    }

    // ---- g ----------------------------------------------------------------

    @Test
    fun capitalsCompositionCountersAndInvisibleMarksAreTheSameChatWithoutParsing() {
        val e = Env()
        e.chat("Office \u0439", "alpha", 1..6)
        e.sync()
        val variants = listOf("OFFICE \u0419", "Office \u0438\u0306", "Office \u0439 (1)", "Office\u200b \u0439", "Office \u0439\uFE0F")
        for ((i, v) in variants.withIndex()) {
            // The messages share nothing with the archive: only a parse would call this a different chat.
            val f = e.chat(v, "gamma$i", 7..9)
            assertEquals("variant $i", "office", chatInfoFor(e.repo, f).chatId)
        }
        e.sync()
        assertEquals(1, e.repo.listChats().size)
    }

    // ---- h ----------------------------------------------------------------

    @Test
    fun afterAConfirmedRenameAnExportUnderTheOldNameStaysInTheChat() {
        val e = Env()
        val number = "+91 90000 00001"
        e.chat(number, "msg", 1..6, other = number)
        e.sync()
        e.chat("Rohan Mehta", "msg", 1..6)
        val p = e.proposals().single()
        applyLink(e.repo, p, File(e.inbox, p.fileName))
        e.sync()
        assertEquals(6, e.transport.inserted.size)
        // The old name again, with messages that do not overlap the archive in time.
        val old = e.chat(number, "later", 10..12, other = number)
        assertEquals(extractChatInfo(old.name).chatId, chatInfoFor(e.repo, old).chatId)
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertEquals(1, e.repo.listChats().size)
        assertEquals(6 + 3, e.transport.inserted.size)
        assertEquals("Rohan Mehta", e.repo.listChats().single().displayName)
    }

    // ---- i ----------------------------------------------------------------

    @Test
    fun previewLinkScanAndGapScanAgreeWithTheSync() {
        val root = tmp.newFolder("api")
        val api = CoreApi(root, { SqliteJdbcStateDb(it.absolutePath) }, { null })
        api.paths.inboxDir.mkdirs()
        val e = Env()
        e.chat(rahul, "alpha", 1..6, dir = api.paths.inboxDir)
        api.sync(transport = e.transport)
        val dbPath = api.paths.stateDbPath.absolutePath
        val repo = StateRepository(clock = { SyncTestSupport.FROZEN_NOW }) { SqliteJdbcStateDb(dbPath) }
        repo.setChatCutoff("office", "2025-02-01")

        val days = (1..6).associateWith { if (it <= 2) "alpha $it" else "beta $it" }
        val other = e.export("WhatsApp Chat with $priya.txt", days, dir = api.paths.inboxDir)
        val same = e.chat(rahul, "alpha", 1..8, dir = e.scratch)

        assertEquals("a different chat does not inherit the other chat's start date", null, api.preview(other.absolutePath)["cutoff_date"])
        assertEquals("2025-02-01", api.preview(same.absolutePath)["cutoff_date"])

        val own = scanLinkProposals(repo, api.paths.inboxDir).single().newChatId
        assertNotEquals("office", own)
        assertEquals("no gap question is raised against the other chat's archive", 0, listGapQuestions(repo, api.paths.inboxDir).size)
        val before = e.transport.inserted.size
        api.sync(transport = e.transport)
        assertEquals("the sync holds the same export", 1, api.lastSyncFilesHeld)
        assertEquals(before, e.transport.inserted.size)
    }

    // ---- j ----------------------------------------------------------------

    @Test
    fun aPlanMadeUnderAnotherIdIsPlannedAgain() {
        val e = Env()
        e.chat(priya, "alpha", 1..6)
        e.chat(rahul, "beta", 1..6)
        val m = e.manager()
        m.run()
        // First file: one plan. Second file: planned under "office" before the first was filed, again under its own id.
        assertEquals(3, m.plansMade)
        assertTwoSeparateChats(e, 6)
    }

    @Test
    fun aHeldDecisionMadeUnderAnotherIdIsDecidedAgain() {
        val e = Env()
        e.chat(priya, "alpha", 1..8)
        e.export("WhatsApp Chat with $rahul.txt", (1..8).associateWith { if (it <= 2) "alpha $it" else "beta $it" })
        val s = e.sync()
        assertEquals("the second export is held", 1, s.filesHeld)
        assertEquals("only the first export was sent", 8, e.transport.inserted.size)
        assertEquals(1, e.repo.listChats().size)
    }

    // ---- k, l -------------------------------------------------------------

    @Test
    fun onlyTheParserAndTheIdentityCheckCallExtractChatInfo() {
        val roots = listOf(File("src/main"), File("../app/src/main"), File("core/src/main"), File("android/core/src/main"))
            .filter { it.isDirectory }
        assertTrue("main sources found", roots.isNotEmpty())
        val allowed = setOf("Parser.kt", "ChatIdentity.kt")
        val offenders = roots.flatMap { r ->
            r.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name !in allowed }
                .filter { f -> f.readLines().any { "extractChatInfo(" in it } }
                .map { it.path }.toList()
        }
        assertEquals("these files must call chatInfoFor instead", emptyList<String>(), offenders)
    }

    @Test
    fun everyIdAFirstOrOnlyChatGotBeforeIsUnchanged() {
        val e = Env()
        val names = listOf(
            "Rohan Mehta", "ROHAN MEHTA", "+91 90000 00001", "Family Group (1)", "Asha-Rao", "Caf\u00e9 Crew",
            "Meera Iyer \u2764", "  Spaced   Out  ", "Group \u092e\u093f\u0924\u094d\u0930 Two", "\u092e\u093f\u0924\u094d\u0930 \u092e\u0902\u0921\u0932",
            "\u0414\u0440\u0443\u0437\u044c\u044f", "\uD83C\uDF38\uD83C\uDF3C",
        )
        for (n in names) {
            val f = File(e.inbox, "WhatsApp Chat with $n.txt")
            assertEquals(extractChatInfo(f.name), chatInfoFor(e.repo, f))
        }
        // After the chat exists, the same name and its own later exports keep the plain id.
        e.chat(rahul, "alpha", 1..6)
        e.sync()
        val again = e.chat(rahul, "alpha", 1..8)
        assertEquals("office", chatInfoFor(e.repo, again).chatId)
        assertNotNull(e.repo.getChat("office"))
        assertFalse(e.repo.listChats().any { it.chatId.startsWith("office_") })
    }

    // ---- BUG-38, second commit: a year in brackets is part of the name ------

    private val goa = "Goa Trip"
    private val goa24 = "Goa Trip (2024)"
    private val goa25 = "Goa Trip (2025)"

    /** The record version 3.0.9 filed "Goa Trip (2024)" under: the plain name, `goa_trip`, holding [files]. */
    private fun Env.olderRecord(vararg files: File) = mixedRecord("goa_trip", goa, *files)

    @Test
    fun aYearInBracketsStaysInTheNameAndAShortNumberIsAFileCopy() {
        val table = listOf(
            "WhatsApp Chat with Goa Trip (2024).txt" to ("goa_trip_2024" to "Goa Trip (2024)"),
            "WhatsApp Chat with Goa Trip (2024) (1).txt" to ("goa_trip_2024" to "Goa Trip (2024)"),
            "WhatsApp Chat with Goa Trip (1).txt" to ("goa_trip" to "Goa Trip"),
            "WhatsApp Chat with Goa Trip (12).txt" to ("goa_trip" to "Goa Trip"),
            "WhatsApp Chat with Goa Trip (123).txt" to ("goa_trip" to "Goa Trip"),
            "WhatsApp Chat with Flat (1203).txt" to ("flat_1203" to "Flat (1203)"),
        )
        for ((file, want) in table) {
            val got = extractChatInfo(file)
            assertEquals(file, want, got.chatId to got.displayName)
        }
    }

    @Test
    fun twoYearsInOneRunStayTwoChats() {
        val e = Env()
        e.chat(goa24, "alpha", 1..6)
        e.chat(goa25, "beta", 1..6)
        assertEquals(0, e.sync().filesHeld)
        assertTwoSeparateChats(e, 6)
        assertEquals(setOf("goa_trip_2024", "goa_trip_2025"), e.repo.listChats().map { it.chatId }.toSet())
    }

    @Test
    fun twoYearsInTwoRunsStayTwoChats() {
        val e = Env()
        e.chat(goa24, "alpha", 1..6)
        e.sync()
        e.chat(goa25, "beta", 1..6)
        assertEquals(0, e.sync().filesHeld)
        assertTwoSeparateChats(e, 6)
    }

    @Test
    fun aRecordFiledByAnOlderVersionContinuesUnderTheLongerName() {
        val e = Env()
        e.olderRecord(e.chat(goa, "alpha", 1..6, dir = e.scratch))
        val f = e.chat(goa24, "alpha", 1..8)
        assertEquals("goa_trip", chatInfoFor(e.repo, f).chatId)
        assertEquals(0, e.proposals().size)
        val s = e.sync()
        assertEquals("no question", 0, s.filesHeld)
        assertEquals("one record", 1, e.repo.listChats().size)
        assertEquals("only the new messages go out", 2, e.transport.inserted.size)
        assertEquals(goa24, e.repo.getChat("goa_trip")!!.displayName)
        assertEquals("the folder takes the name with the year", 1, e.transport.renameCalls.size)
        // The next export is found by its name.
        e.chat(goa24, "alpha", 1..9)
        assertEquals("goa_trip", chatInfoFor(e.repo, File(e.inbox, "WhatsApp Chat with $goa24.txt")).chatId)
        assertEquals(0, e.sync().filesHeld)
        assertEquals(1, e.repo.listChats().size)
        assertEquals(3, e.transport.inserted.size)
    }

    @Test
    fun anotherYearWithNothingInCommonIsAChatOfItsOwnAndTheFirstYearGoesOnInTheOldRecord() {
        val e = Env()
        e.olderRecord(e.chat(goa, "alpha", 1..6, dir = e.scratch))
        e.chat(goa25, "beta", 1..6)
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertEquals(2, e.repo.listChats().size)
        assertEquals(6, e.repo.countArchivedMessages("goa_trip_2025"))
        assertEquals(6, e.transport.inserted.size)
        val f = e.chat(goa24, "alpha", 1..8)
        assertEquals("goa_trip", chatInfoFor(e.repo, f).chatId)
        assertEquals(0, e.sync().filesHeld)
        assertEquals(2, e.repo.listChats().size)
        assertEquals(6 + 2, e.transport.inserted.size)
    }

    @Test
    fun aRecordMixedFromBothYearsGoesOnForBothWithoutAQuestion() {
        val e = Env()
        val a = e.chat(goa, "alpha", 1..6, dir = e.scratch)
        val b = e.export("b.txt", (1..6).associateWith { "beta $it" }, dir = e.scratch)
        e.olderRecord(a, b)
        e.chat(goa24, "alpha", 1..8)
        e.chat(goa25, "beta", 1..8)
        val s = e.sync()
        assertEquals(0, s.filesHeld)
        assertEquals("still one record", 1, e.repo.listChats().size)
        assertEquals("only the two new messages of each export go out", 4, e.transport.inserted.size)
        assertEquals(12 + 4, e.repo.countArchivedMessages("goa_trip"))
    }

    @Test
    fun aResetRecordThenBothYearsGivesTwoCompleteChats() {
        val e = Env()
        val a = e.chat(goa, "alpha", 1..6, dir = e.scratch)
        val b = e.export("b.txt", (1..6).associateWith { "beta $it" }, dir = e.scratch)
        e.olderRecord(a, b)
        e.repo.resetChat("goa_trip", confirmedMailboxCleared = true)
        e.chat(goa24, "alpha", 1..6)
        e.chat(goa25, "beta", 1..6)
        assertEquals(0, e.sync().filesHeld)
        assertTwoSeparateChats(e, 6)
    }

    private fun almostSameYear(e: Env): File {
        e.olderRecord(e.chat(goa, "alpha", 1..10, dir = e.scratch))
        return e.export("WhatsApp Chat with $goa25.txt", (1..10).associateWith { if (it <= 2) "alpha $it" else "beta $it" })
    }

    @Test
    fun twoOfTenMessagesTheSameIsHeldWithOneQuestion() {
        val e = Env()
        almostSameYear(e)
        val s = e.sync()
        assertEquals(1, s.filesHeld)
        assertEquals(0, e.transport.inserted.size)
        val p = e.proposals().single()
        assertEquals("goa_trip", p.oldChatId)
        assertEquals(2, p.matched)
    }

    @Test
    fun yesJoinsTheOlderRecordWithoutSendingTwice() {
        val e = Env()
        val f = almostSameYear(e)
        val p = e.proposals().single()
        applyLink(e.repo, p, f)
        e.sync()
        assertTrue(e.repo.isAlias(p.newChatId))
        assertEquals(1, e.repo.listChats().size)
        assertEquals(1, e.transport.inserted.size)
        assertEquals(0, e.proposals().size)
    }

    @Test
    fun noGivesAChatOfItsOwnIsNotAskedAgainAndNeverOverruled() {
        val e = Env()
        almostSameYear(e)
        val p = e.proposals().single()
        declineLink(e.repo, p)
        assertEquals(0, e.sync().filesHeld)
        assertEquals(2, e.repo.listChats().size)
        assertEquals(10, e.repo.countArchivedMessages(p.newChatId))
        // A later export that matches more of the older chat is still not joined.
        e.export("WhatsApp Chat with $goa25.txt", (1..12).associateWith { if (it <= 6) "alpha $it" else "beta $it" })
        assertEquals(0, e.sync().filesHeld)
        assertEquals(2, e.repo.listChats().size)
        assertEquals(0, e.proposals().size)
    }

    @Test
    fun aChatCalledJustGoaTripIsNotMixedIntoTheChatThatTookOverTheName() {
        val e = Env()
        e.olderRecord(e.chat(goa, "alpha", 1..6, dir = e.scratch))
        e.chat(goa24, "alpha", 1..8)
        e.sync()
        assertEquals(goa24, e.repo.getChat("goa_trip")!!.displayName)
        val f = e.chat(goa, "gamma", 1..6)
        assertNotEquals("goa_trip", chatInfoFor(e.repo, f).chatId)
        assertEquals(0, e.sync().filesHeld)
        assertEquals(2, e.repo.listChats().size)
        assertEquals(2 + 6, e.transport.inserted.size)
    }

    @Test
    fun aNameInAnotherScriptWithAYearGoesOnInTheRecordFiledUnderItsNameDerivedId() {
        val e = Env()
        val name = "\u0930\u093e\u0939\u0941\u0932"
        val oldId = nameDerivedChatId(name)
        e.mixedRecord(oldId, name, e.chat(name, "alpha", 1..6, dir = e.scratch))
        val f = e.chat("$name (2024)", "alpha", 1..8)
        assertEquals(oldId, chatInfoFor(e.repo, f).chatId)
        assertEquals(0, e.sync().filesHeld)
        assertEquals(1, e.repo.listChats().size)
        assertEquals(2, e.transport.inserted.size)
    }

    @Test
    fun twoNamesInAnotherScriptWithTheSameYearStayTwoChats() {
        val e = Env()
        e.chat("$rahul (2024)".replace(" (Office)", ""), "alpha", 1..6)
        e.chat("$priya (2024)".replace(" (Office)", ""), "beta", 1..6)
        assertEquals(0, e.sync().filesHeld)
        assertTwoSeparateChats(e, 6)
    }

    @Test
    fun previewLinkScanAndGapScanAgreeWithTheSyncForTheYearCases() {
        val root = tmp.newFolder("api2")
        val api = CoreApi(root, { SqliteJdbcStateDb(it.absolutePath) }, { null })
        api.paths.inboxDir.mkdirs()
        val e = Env()
        e.chat(goa, "alpha", 1..6, dir = api.paths.inboxDir)
        api.sync(transport = e.transport)
        val dbPath = api.paths.stateDbPath.absolutePath
        val repo = StateRepository(clock = { SyncTestSupport.FROZEN_NOW }) { SqliteJdbcStateDb(dbPath) }
        repo.setChatCutoff("goa_trip", "2025-02-01")
        val same = e.chat(goa24, "alpha", 1..8, dir = e.scratch)
        val other = e.chat(goa25, "beta", 1..6, dir = e.scratch)
        assertEquals("the same chat keeps its start date", "2025-02-01", api.preview(same.absolutePath)["cutoff_date"])
        assertEquals("another chat does not inherit it", null, api.preview(other.absolutePath)["cutoff_date"])
        File(e.scratch, same.name).copyTo(File(api.paths.inboxDir, same.name))
        File(e.scratch, other.name).copyTo(File(api.paths.inboxDir, other.name))
        assertEquals(0, scanLinkProposals(repo, api.paths.inboxDir).size)
        assertEquals(0, listGapQuestions(repo, api.paths.inboxDir).size)
        val before = e.transport.inserted.size
        api.sync(transport = e.transport)
        assertEquals(0, api.lastSyncFilesHeld)
        assertEquals(before + 2 + 6, e.transport.inserted.size)
    }
}
