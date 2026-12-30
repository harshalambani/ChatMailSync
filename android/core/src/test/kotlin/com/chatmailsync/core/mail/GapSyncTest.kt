package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch

/**
 * UX-19 (1 of 2): answers are stored, the switch changes nothing while off, and with it on the export waits for
 * the answers and the approved messages go out once. Synthetic chats only (Meera Iyer, Rohan Mehta).
 */
class GapSyncTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val chat = "meera_iyer"
    private val fileName = "WhatsApp Chat with Meera Iyer.txt"

    private fun text(vararg days: Int, who: String = "Meera Iyer") = days.joinToString("\n") { "%02d/03/25, 09:00 - %s: message %d".format(it, who, it) } + "\n"

    private fun ts(day: Int) = "2025-03-%02dT09:00:00".format(day)

    private inner class Env {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val processed = File(root, "processed")
        val repo = newRepo(root)
        val db: String = File(root, "state.db").absolutePath
        val fake = FakeMailTransport()

        fun write(vararg days: Int, name: String = fileName, who: String = "Meera Iyer") = File(inbox, name).writeText(text(*days, who = who))

        fun exists(name: String = fileName) = File(inbox, name).exists()

        fun sync(detect: Boolean, transport: MailTransport = fake, dryRun: Boolean = false, repoIn: StateRepository = repo) = SyncManager(repoIn, transport, inbox, processed, dryRun = dryRun, sleeper = { }, detectGaps = detect).run()

        fun q(sql: String, vararg cols: String) = SyncRunSupport.rows(db, sql, cols.toList())

        /** Times of the archived messages, in the order they were filed. */
        fun filedOrder(): List<String> = q("SELECT message_ts FROM message_hashes ORDER BY rowid", "message_ts").map { it[0]!! }

        fun runCount() = q("SELECT COUNT(*) AS n FROM sync_runs", "n")[0][0]!!.toInt()

        fun answers() = repo.gapAnswers(chat)

        fun answer(add: Boolean, includeMaybe: Boolean = false) = answerGaps(repo, inbox, null, chat, add, includeMaybe)
    }

    // -- Switch off: nothing changes ------------------------------------------------------------

    @Test
    fun switchOff_anOrdinaryWeeklyReExportBehavesAsBefore() {
        val e = Env()
        e.write(20, 21, 22, 23)
        assertEquals(4, e.sync(false).messagesSynced)
        e.write(20, 21, 22, 23, 24, 25)
        val s = e.sync(false)
        assertEquals(2, s.messagesSynced)
        assertEquals(4, s.messagesSkipped)
        assertEquals(0, s.filesKeptForGaps)
        assertEquals(0, s.gapsOpen)
        assertFalse(e.exists())
        assertEquals(6, e.fake.inserted.size)
    }

    @Test
    fun switchOff_aFurtherBackExportStillSkipsTheOlderDaysAndDeletesTheFile() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(false)
        e.write(10, 12, 20, 21, 22, 23)
        val s = e.sync(false)
        assertEquals(0, s.messagesSynced)
        assertEquals(6, s.messagesSkipped)
        assertEquals(0, s.filesKeptForGaps)
        assertFalse("the file is deleted as today", e.exists())
        assertEquals(4, e.fake.inserted.size)
        assertTrue(e.answers().isEmpty())
    }

    @Test
    fun switchOff_aStoredAddAnswerChangesNothing() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(false)
        val old = listOf(10, 12).map { computeMessageHash(chat, ts(it), "Meera Iyer", "message $it") }
        e.repo.setGapAnswers(chat, old.associateWith { StateRepository.GAP_ADD })
        e.write(10, 12, 20, 21, 22, 23)
        val s = e.sync(false)
        assertEquals("with the switch off an answer never sends anything", 0, s.messagesSynced)
        assertEquals(4, e.fake.inserted.size)
        assertFalse(e.exists())
    }

    // -- Switch on ------------------------------------------------------------------------------

    private fun envWithOpenGaps(): Env {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(true)
        e.write(10, 12, 20, 21, 22, 23, 24, 25)
        return e
    }

    @Test
    fun switchOn_newMessagesGoOutTheRunCompletesAndTheExportIsKept() {
        val e = envWithOpenGaps()
        val before = e.runCount()
        val s = e.sync(true)
        assertEquals(2, s.messagesSynced)
        assertEquals(1, s.filesKeptForGaps)
        assertEquals(2, s.gapsOpen)
        assertEquals("not counted as a file held for a rename", 0, s.filesHeld)
        assertTrue("the export stays", e.exists())
        assertEquals(before + 1, e.runCount())
        assertEquals(ts(25), e.repo.getLastSyncedTs(chat))
        assertEquals("the older days were not sent", 6, e.fake.inserted.size)
        assertEquals(listOf("complete"), e.q("SELECT status FROM sync_runs ORDER BY run_id DESC LIMIT 1", "status").map { it[0] })
    }

    @Test
    fun switchOn_aKeptExportWithNothingNewWritesNoRunRowAndSendsNothing() {
        val e = envWithOpenGaps()
        e.sync(true)
        val runs = e.runCount()
        val sent = e.fake.inserted.size
        val s = e.sync(true)
        assertEquals(runs, e.runCount())
        assertEquals(sent, e.fake.inserted.size)
        assertEquals(0, s.messagesSynced)
        assertEquals(1, s.filesKeptForGaps)
        assertEquals(2, s.gapsOpen)
        assertTrue(e.exists())
    }

    @Test
    fun switchOn_approvedGapsGoOutOnceInAscendingOrderIntoTheSameFolderAndThread() {
        val e = envWithOpenGaps()
        e.sync(true)
        val counts = e.answer(add = true)
        assertEquals(GapAnswerCounts(2, 0), counts)
        val s = e.sync(true)
        assertEquals(2, s.messagesSynced)
        assertEquals(0, s.filesKeptForGaps)
        assertFalse("done: the export is deleted as today", e.exists())
        assertEquals(listOf(ts(10), ts(12)), e.filedOrder().takeLast(2))
        assertEquals("the mark never steps back", ts(25), e.repo.getLastSyncedTs(chat))
        assertEquals("one folder", 1, e.fake.inserted.map { it.folder }.toSet().size)
        assertEquals("one thread", 1, e.fake.inserted.map { it.threadId.orEmpty() }.filter { it.isNotEmpty() }.toSet().size)
        // Run again with the same file back: nothing is sent twice.
        e.write(10, 12, 20, 21, 22, 23, 24, 25)
        val again = e.sync(true)
        assertEquals(0, again.messagesSynced)
        assertEquals(8, e.fake.inserted.size)
        assertFalse(e.exists())
    }

    @Test
    fun switchOn_skipIsRememberedAndOnlyNewGapsAreAskedAbout() {
        val e = envWithOpenGaps()
        e.sync(true)
        e.answer(add = false)
        assertEquals(2, countSkippedGaps(e.repo, chat))
        val s = e.sync(true)
        assertEquals(0, s.messagesSynced)
        assertFalse("all answered, nothing to add: deleted", e.exists())
        assertEquals(8 - 2, e.fake.inserted.size)
        // A later export holds the two skipped days and a third gap.
        e.write(10, 11, 12, 20, 21, 22, 23, 24, 25)
        val q = listGapQuestions(e.repo, e.inbox)
        assertEquals(1, q.size)
        assertEquals(1, q[0].before)
        assertEquals(0, q[0].between + q[0].maybe)
        val kept = e.sync(true)
        assertEquals(1, kept.filesKeptForGaps)
        assertEquals(1, kept.gapsOpen)
        assertTrue(e.exists())
        // Forgetting the skips asks about all three again.
        assertEquals(2, clearSkippedGaps(e.repo, chat))
        assertEquals(3, listGapQuestions(e.repo, e.inbox)[0].before)
        assertEquals(0, countSkippedGaps(e.repo, chat))
    }

    @Test
    fun switchOn_gapsBetweenFiledMessagesAreCertainToo() {
        val e = Env()
        e.write(20, 22, 24)
        e.sync(true)
        e.write(20, 21, 22, 23, 24)
        val q = listGapQuestions(e.repo, e.inbox)
        assertEquals(1, q.size)
        assertEquals(2, q[0].between)
        assertEquals(0, q[0].before)
        val s = e.sync(true)
        assertEquals(1, s.filesKeptForGaps)
        assertEquals(0, s.messagesSynced)
        e.answer(add = true)
        assertEquals(2, e.sync(true).messagesSynced)
        assertEquals(listOf(ts(21), ts(23)), e.filedOrder().takeLast(2))
    }

    @Test
    fun switchOn_aDryRunWritesNothingAndDeletesNothing() {
        val e = envWithOpenGaps()
        e.sync(true)
        e.answer(add = true)
        val runs = e.runCount()
        val hashes = e.filedOrder().size
        val sent = e.fake.inserted.size
        e.sync(true, dryRun = true)
        assertEquals(runs, e.runCount())
        assertEquals(hashes, e.filedOrder().size)
        assertEquals(sent, e.fake.inserted.size)
        assertTrue("a dry run deletes nothing", e.exists())
        assertEquals(2, e.answers().size)
    }

    @Test
    fun switchOn_aFirstSyncOfANewChatSendsEverythingAndAsksNothing() {
        val e = Env()
        e.write(10, 12, 20, 21)
        val s = e.sync(true)
        assertEquals(4, s.messagesSynced)
        assertEquals(0, s.filesKeptForGaps)
        assertFalse(e.exists())
    }

    @Test
    fun switchOn_anOrdinaryWeeklyReExportIsDeletedAsToday() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(true)
        e.write(20, 21, 22, 23, 24, 25)
        val s = e.sync(true)
        assertEquals(2, s.messagesSynced)
        assertEquals(0, s.filesKeptForGaps)
        assertEquals(0, s.gapsOpen)
        assertFalse(e.exists())
    }

    @Test
    fun switchOn_aFillThatStopsHalfwaySendsEveryApprovedMessageExactlyOnce() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(true)
        e.write(5, 6, 7, 20, 21, 22, 23)
        e.sync(true)
        e.answer(add = true)
        // The second send fails: day 5 is out, 6 and 7 are not.
        val s1 = e.sync(true, CountingTransport(failAt = 2))
        assertEquals(1, s1.filesFailed)
        assertTrue(e.exists())
        assertEquals(ts(5), e.filedOrder().last())
        val t2 = CountingTransport()
        val s2 = e.sync(true, t2)
        assertEquals(2, s2.messagesSynced)
        assertEquals("only days 6 and 7 go now", 2, t2.insertCalls)
        assertEquals((listOf(20, 21, 22, 23, 5, 6, 7)).map { ts(it) }, e.filedOrder())
        assertEquals(ts(23), e.repo.getLastSyncedTs(chat))
        assertFalse(e.exists())
    }

    @Test
    fun switchOn_aFillThatCrashesHalfwayIsResumedByRecoveryWithExactlyTheApprovedMessages() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(true)
        e.write(5, 6, 7, 20, 21, 22, 23)
        e.sync(true)
        e.answer(add = true)
        try {
            e.sync(true, CountingTransport(crashAt = 2))
            fail("the simulated process death should escape run()")
        } catch (_: ProcessDeath) {
            // expected
        }
        val t2 = CountingTransport()
        val s2 = e.sync(true, t2)
        assertEquals(1, s2.chatsRecovered)
        assertEquals(2, t2.insertCalls)
        assertEquals(listOf(20, 21, 22, 23, 5, 6, 7).map { ts(it) }, e.filedOrder())
        assertFalse(e.exists())
        assertTrue("an unasked older day is never added by recovery", e.q("SELECT 1 AS x FROM message_hashes WHERE message_ts = '${ts(4)}'", "x").isEmpty())
    }

    @Test
    fun switchOn_recoveryNeverSendsAnOlderMessageNobodyApproved() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(true)
        e.write(5, 20, 21, 22, 23, 24, 25, 26, 27)
        try {
            e.sync(true, CountingTransport(crashAt = 2))
            fail("expected process death")
        } catch (_: ProcessDeath) {
            // expected
        }
        val t2 = CountingTransport()
        val s2 = e.sync(true, t2)
        assertEquals(1, s2.chatsRecovered)
        assertEquals("days 25, 26 and 27 go; day 24 went before the crash; day 5 is a gap nobody approved: " + e.filedOrder(), 3, t2.insertCalls)
        assertTrue(e.q("SELECT 1 AS x FROM message_hashes WHERE message_ts = '${ts(5)}'", "x").isEmpty())
        assertEquals(1, s2.filesKeptForGaps)
        assertTrue("the export waits for the answer", e.exists())
    }

    // -- Recovery follows the normal rule (switch off) ------------------------------------------

    @Test
    fun recovery_aCrashedFirstSyncStillSendsEverythingThatIsLeft() {
        val e = Env()
        e.write(20, 21, 22, 23)
        try {
            e.sync(false, CountingTransport(crashAt = 2))
            fail("expected process death")
        } catch (_: ProcessDeath) {
            // expected
        }
        val t2 = CountingTransport()
        val s2 = e.sync(false, t2)
        assertEquals(1, s2.chatsRecovered)
        assertEquals(3, t2.insertCalls)
        assertEquals(listOf(20, 21, 22, 23).map { ts(it) }, e.filedOrder())
    }

    @Test
    fun recovery_aCrashedLaterSyncSendsEveryRemainingNewMessageOnceAndNoOlderOne() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(false)
        e.write(10, 20, 21, 22, 23, 24, 25, 26)
        try {
            e.sync(false, CountingTransport(crashAt = 2))
            fail("expected process death")
        } catch (_: ProcessDeath) {
            // expected
        }
        val t2 = CountingTransport()
        e.sync(false, t2)
        assertEquals("days 25 and 26 only", 2, t2.insertCalls)
        assertEquals(listOf(20, 21, 22, 23, 24, 25, 26).map { ts(it) }, e.filedOrder())
        assertTrue(e.q("SELECT 1 AS x FROM message_hashes WHERE message_ts = '${ts(10)}'", "x").isEmpty())
        assertEquals(ts(26), e.repo.getLastSyncedTs(chat))
    }

    @Test
    fun recovery_aMessageAtTheMarkIsDecidedByTheFingerprintLikeANormalSync() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(false)
        // Day 23 is filed and sits exactly at the mark; day 24 is new.
        e.write(20, 21, 22, 23, 24, 25)
        try {
            e.sync(false, CountingTransport(crashAt = 2))
            fail("expected process death")
        } catch (_: ProcessDeath) {
            // expected
        }
        val t2 = CountingTransport()
        e.sync(false, t2)
        assertEquals(1, t2.insertCalls)
        assertEquals(listOf(20, 21, 22, 23, 24, 25).map { ts(it) }, e.filedOrder())
    }

    // -- The store ------------------------------------------------------------------------------

    private fun gapRows(e: Env, chatId: String? = null) = e.q(
        "SELECT chat_id, hash, answer FROM gap_answers" + (if (chatId != null) " WHERE chat_id = '$chatId'" else ""),
        "chat_id",
        "hash",
        "answer",
    )

    private fun storeEnv(): Env {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(true)
        // A second chat that really exists, so "only its own rows" can be checked.
        File(e.inbox, "WhatsApp Chat with Rohan Mehta.txt").writeText(text(5, 6, 7, who = "Rohan Mehta"))
        val s2 = e.sync(true)
        assertEquals(3, s2.messagesSynced)
        e.repo.setGapAnswers(chat, mapOf("h-add" to "add", "h-skip" to "skip"))
        return e
    }

    @Test
    fun theStoreKeepsAnswersAsFingerprintsOnlyAndRefusesAnythingButAddOrSkip() {
        val e = storeEnv()
        assertEquals(mapOf("h-add" to "add", "h-skip" to "skip"), e.repo.gapAnswers(chat))
        assertEquals(1, e.repo.countGapAnswers(chat, "add"))
        assertEquals(listOf("answer", "answered_at", "chat_id", "hash"), e.q("SELECT name FROM pragma_table_info('gap_answers') ORDER BY name", "name").map { it[0] })
        try {
            e.repo.setGapAnswers(chat, mapOf("h-x" to "maybe"))
            fail("an answer other than add or skip must be refused")
        } catch (_: Exception) {
            // expected
        }
        assertFalse(e.repo.gapAnswers(chat).containsKey("h-x"))
        // Changing an answer replaces it, never duplicates.
        e.repo.setGapAnswers(chat, mapOf("h-add" to "skip"))
        assertEquals(2, e.repo.gapAnswers(chat).size)
        assertEquals("skip", e.repo.gapAnswers(chat)["h-add"])
    }

    @Test
    fun resetChatClearsItsAnswersAndOnlyItsOwn() {
        val e = storeEnv()
        e.repo.setGapAnswers("rohan_mehta", mapOf("h-other" to "add"))
        e.repo.resetChat(chat, confirmedMailboxCleared = true)
        assertTrue(gapRows(e, chat).isEmpty())
        assertEquals("another chat's answer is untouched", 1, gapRows(e, "rohan_mehta").size)
    }

    @Test
    fun resetAllChatsClearsEveryAnswer() {
        val e = storeEnv()
        e.repo.setGapAnswers("rohan_mehta", mapOf("h-other" to "add"))
        e.repo.resetAllChats(confirmedMailboxCleared = true)
        assertTrue(gapRows(e).isEmpty())
    }

    @Test
    fun deleteChatClearsItsAnswers() {
        val e = storeEnv()
        e.repo.setGapAnswers("rohan_mehta", mapOf("h-other" to "add"))
        e.repo.deleteChat(chat)
        assertTrue(gapRows(e, chat).isEmpty())
        assertEquals(1, gapRows(e, "rohan_mehta").size)
    }

    @Test
    fun adoptingFromTheLegacyChatLeavesNoAnswerBehindForEitherId() {
        val e = Env()
        e.repo.setGapAnswers(LEGACY_CHAT_ID, mapOf("h-old" to "add"))
        e.repo.setGapAnswers("rohan_mehta", mapOf("h-new" to "skip"))
        val entry = StateRepository.AdoptEntry("old-hash", "new-hash", ts(10))
        e.repo.adoptFromLegacy(LEGACY_CHAT_ID, "rohan_mehta", "Rohan Mehta", "x.txt", listOf(entry))
        assertTrue(gapRows(e, LEGACY_CHAT_ID).isEmpty())
        assertTrue(gapRows(e, "rohan_mehta").isEmpty())
    }

    @Test
    fun anExistingDatabaseGainsTheTableWithNoDataChange() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(true)
        SqliteJdbcStateDb(e.db).use { it.exec("DROP TABLE gap_answers", emptyList()) }
        val before = e.q("SELECT hash, chat_id, message_ts, run_id FROM message_hashes ORDER BY hash", "hash", "chat_id", "message_ts", "run_id")
        val chatsBefore = e.q("SELECT * FROM chats ORDER BY chat_id", "chat_id", "display_name", "gmail_label_id", "updated_at")
        val reopened = newRepo(e.root)
        assertTrue(reopened.gapAnswers(chat).isEmpty())
        assertEquals(before, e.q("SELECT hash, chat_id, message_ts, run_id FROM message_hashes ORDER BY hash", "hash", "chat_id", "message_ts", "run_id"))
        assertEquals(chatsBefore, e.q("SELECT * FROM chats ORDER BY chat_id", "chat_id", "display_name", "gmail_label_id", "updated_at"))
        assertTrue(gapRows(e).isEmpty())
    }

    // -- Backup and restore ---------------------------------------------------------------------

    private val openDb: OpenDb = { f -> SqliteJdbcStateDb(f.absolutePath) }

    private fun twoDbs(): Pair<File, File> {
        val dir = tmp.newFolder()
        val incoming = File(dir, "incoming.db").also { StateRepository { openDb(it) }.initDb() }
        val target = File(dir, "target.db").also { StateRepository { openDb(it) }.initDb() }
        return target to incoming
    }

    private fun exec(db: File, sql: String, args: List<Any?> = emptyList()) = openDb(db).use { it.exec(sql, args) }

    private fun answersOf(db: File) = SyncRunSupport.rows(db.absolutePath, "SELECT chat_id, hash, answer FROM gap_answers ORDER BY hash", listOf("chat_id", "hash", "answer"))

    @Test
    fun aBackupCarriesTheAnswersAndAnExistingAnswerOfTheTargetWins() {
        val (target, incoming) = twoDbs()
        val now = "2025-03-14T09:40:00"
        exec(incoming, "INSERT INTO gap_answers (chat_id, hash, answer, answered_at) VALUES ('c1', 'h1', 'add', ?), ('c1', 'h2', 'skip', ?)", listOf(now, now))
        exec(target, "INSERT INTO gap_answers (chat_id, hash, answer, answered_at) VALUES ('c1', 'h2', 'add', ?)", listOf(now))
        mergeDb(target, incoming, openDb)
        assertEquals(listOf(listOf("c1", "h1", "add"), listOf("c1", "h2", "add")), answersOf(target))
    }

    @Test
    fun anOlderBackupWithoutTheTableRestoresCleanly() {
        val (target, incoming) = twoDbs()
        exec(incoming, "DROP TABLE gap_answers")
        exec(target, "INSERT INTO gap_answers (chat_id, hash, answer, answered_at) VALUES ('c1', 'h9', 'skip', '2025-03-14T09:40:00')")
        mergeDb(target, incoming, openDb)
        assertEquals(listOf(listOf("c1", "h9", "skip")), answersOf(target))
    }

    @Test
    fun aBackupRowWithAnUnknownAnswerIsNotCarried() {
        val (target, incoming) = twoDbs()
        // A backup from a differently built table (no CHECK) holding a bad value.
        exec(incoming, "DROP TABLE gap_answers")
        exec(incoming, "CREATE TABLE gap_answers (chat_id TEXT, hash TEXT, answer TEXT, answered_at TEXT)")
        exec(incoming, "INSERT INTO gap_answers VALUES ('c1', 'h1', 'maybe', '2025-03-14T09:40:00'), ('c1', 'h2', 'add', '2025-03-14T09:40:00')")
        mergeDb(target, incoming, openDb)
        assertEquals(listOf(listOf("c1", "h2", "add")), answersOf(target))
    }

    // -- Renamed chats --------------------------------------------------------------------------

    @Test
    fun aConfirmedRenameKeepsTheAnswersWorking() {
        val e = Env()
        val number = "+91 90000 00001"
        val saved = "Rohan Mehta"
        fun write(name: String, vararg days: Int) {
            // Even days are Meera Iyer's, odd days carry the other party's label.
            val other = if (name == number) number else saved
            File(e.inbox, "WhatsApp Chat with $name.txt").writeText(
                days.joinToString("\n") { "%02d/03/25, 09:00 - %s: message %d".format(it, if (it % 2 == 0) "Meera Iyer" else other, it) } + "\n",
            )
        }
        write(number, 21, 22, 23, 24, 25, 26)
        e.sync(true)
        val oldId = extractChatInfo("$number.txt").chatId
        // Two older even days are approved before the rename.
        write(number, 10, 12, 21, 22, 23, 24, 25, 26)
        e.sync(true)
        val first = answerGaps(e.repo, e.inbox, null, oldId, add = true, includeMaybe = false)
        assertEquals(GapAnswerCounts(2, 0), first)
        // The contact is saved: a new export name and a new label for the other party; the user confirms the link.
        File(e.inbox, "WhatsApp Chat with $number.txt").delete()
        write(saved, 10, 12, 21, 22, 23, 24, 25, 26, 28)
        val p = scanLinkProposals(e.repo, e.inbox).single()
        applyLink(e.repo, p, File(e.inbox, p.fileName))
        val sentBefore = e.fake.inserted.size
        val s = e.sync(true)
        assertEquals("the new day and the two approved days go out, nothing already archived goes again", 3, s.messagesSynced)
        assertEquals(3, e.fake.inserted.size - sentBefore)
        assertEquals(0, s.filesKeptForGaps)
        val dupes = e.q("SELECT message_ts, COUNT(*) AS n FROM message_hashes GROUP BY message_ts HAVING n > 1", "message_ts", "n")
        assertTrue("no message is filed twice", dupes.isEmpty())
        assertEquals(setOf(10, 12, 21, 22, 23, 24, 25, 26, 28).map { ts(it) }.toSet(), e.filedOrder().toSet())
    }

    // -- The core functions for PR 2 ------------------------------------------------------------

    @Test
    fun twoExportsOfOneChatAreOneQuestionMergedByFingerprint() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(true)
        e.write(10, 12, 20, 21, 22, 23)
        e.write(10, 11, 20, 21, 22, 23, name = "WhatsApp Chat with Meera Iyer (1).txt")
        val q = listGapQuestions(e.repo, e.inbox)
        assertEquals(1, q.size)
        assertEquals("days 10, 11 and 12 once each", 3, q[0].before)
        assertEquals("Meera Iyer", q[0].displayName)
        assertEquals(ts(20), q[0].archiveStartTs)
        assertEquals(ts(10), q[0].exportStartTs)
        // Answering once answers both files' messages; nothing is written by listing.
        assertTrue(e.answers().isEmpty())
        assertEquals(GapAnswerCounts(3, 0), e.answer(add = true))
        assertEquals(3, e.answers().size)
    }

    @Test
    fun theMaybeGroupIsAddedOnlyWhenChosenAndOtherwiseStoredAsSkip() {
        val e = Env()
        e.write(20, 21, 22, 23)
        e.sync(true)
        // Day 21 comes back with an edited text in the same minute (may already be filed), day 10 is certain.
        File(e.inbox, fileName).writeText(
            "10/03/25, 09:00 - Meera Iyer: message 10\n20/03/25, 09:00 - Meera Iyer: message 20\n" +
                "21/03/25, 09:00 - Meera Iyer: message 21 (edited)\n22/03/25, 09:00 - Meera Iyer: message 22\n23/03/25, 09:00 - Meera Iyer: message 23\n",
        )
        val q = listGapQuestions(e.repo, e.inbox).single()
        assertEquals(1, q.before)
        assertEquals(1, q.maybe)
        val withoutMaybe = e.answer(add = true, includeMaybe = false)
        assertEquals(GapAnswerCounts(1, 1), withoutMaybe)
        assertEquals(1, e.repo.countGapAnswers(chat, "skip"))
        // Answered gaps are no longer open; clearing the skips opens the doubtful one again.
        assertTrue(listGapQuestions(e.repo, e.inbox).isEmpty())
        assertEquals(1, clearSkippedGaps(e.repo, chat))
        assertEquals(1, listGapQuestions(e.repo, e.inbox).single().maybe)
        assertEquals(GapAnswerCounts(1, 0), e.answer(add = true, includeMaybe = true))
        assertEquals(GapAnswerCounts(0, 0), e.answer(add = true))
    }

    @Test
    fun skippingEverythingStoresSkipForAllAndSendsNothing() {
        val e = envWithOpenGaps()
        e.sync(true)
        assertEquals(GapAnswerCounts(0, 2), e.answer(add = false, includeMaybe = true))
        assertEquals(setOf("skip"), e.answers().values.toSet())
    }

    // -- A whole file read with day and month exchanged ------------------------------------------

    private fun d(y: Int, m: Int, day: Int) = java.time.LocalDate.of(y, m, day)

    private fun usLines(from: java.time.LocalDate, to: java.time.LocalDate): String {
        val lines = ArrayList<String>()
        var day = from
        while (!day.isAfter(to)) {
            for (h in listOf(9, 10)) {
                lines.add("%02d/%02d/25, %02d:00 - Meera Iyer: message %d-%d".format(day.monthValue, day.dayOfMonth, h, day.monthValue * 100 + day.dayOfMonth, h))
            }
            day = day.plusDays(1)
        }
        return lines.joinToString("\n") + "\n"
    }

    private fun certainGaps(e: Env): List<Gap> = gapReportFor(e.repo, chat, parseFile(File(e.inbox, fileName), chat).toList(), null).gaps.filter { it.kind != GapKind.MAYBE }

    @Test
    fun aShortUsFormatChatFiledMisreadAndThenTheFullExportOffersOnlyTheRealGaps() {
        val e = Env()
        // 1 to 12 March, written month first: every number is 12 or lower, so it is read day first (a misread).
        File(e.inbox, fileName).writeText(usLines(d(2025, 3, 1), d(2025, 3, 12)))
        e.sync(true)
        assertEquals("filed under the misread dates (day 3 of each month)", "2025-12-03T10:00:00", e.repo.getLastSyncedTs(chat))
        // The later full export reaches 13 March and beyond, so it is read correctly.
        File(e.inbox, fileName).writeText(usLines(d(2025, 3, 1), d(2025, 4, 20)))
        val certain = certainGaps(e)
        assertTrue("no message of 1 to 12 March is offered as missing", certain.none { it.message.timestampIso < "2025-03-13T00:00:00" })
        // BUG-35: the messages now decide the date order, so the rest are ordinary new messages and need no question.
        assertEquals("nothing is a question any more", 0, certain.size)
        assertEquals(0, listGapQuestions(e.repo, e.inbox).sumOf { it.maybe })
        val before = e.filedOrder()
        assertEquals(2 * 12, before.size)
        assertEquals(2 * (19 + 20), e.sync(true).messagesSynced)
        val sent = e.filedOrder().drop(before.size)
        assertEquals(2 * (19 + 20), sent.size)
        assertEquals("each once", sent.size, sent.toSet().size)
        assertTrue("all from 13 March to 20 April", sent.all { it >= "2025-03-13T00:00:00" && it < "2025-04-21T00:00:00" })
        File(e.inbox, fileName).writeText(usLines(d(2025, 3, 1), d(2025, 4, 20)))
        assertEquals("the same export again sends nothing", 0, e.sync(true).messagesSynced)
        assertEquals(before.size + sent.size, e.filedOrder().size)
    }

    @Test
    fun aLongExportFiledAndThenAShortMisreadOneOffersNothingFiledAsCertain() {
        val e = Env()
        File(e.inbox, fileName).writeText(usLines(d(2025, 3, 1), d(2025, 4, 20)))
        e.sync(true)
        File(e.inbox, fileName).writeText(usLines(d(2025, 3, 1), d(2025, 3, 12)))
        assertTrue(certainGaps(e).isEmpty())
        assertTrue(listGapQuestions(e.repo, e.inbox).isEmpty())
    }

    // -- CoreApi --------------------------------------------------------------------------------

    private fun api(root: File) = CoreApi(root, { SqliteJdbcStateDb(it.absolutePath) })

    private fun apiWithGaps(): CoreApi {
        val a = api(tmp.newFolder())
        a.paths.inboxDir.mkdirs()
        File(a.paths.inboxDir, fileName).writeText(text(20, 21, 22, 23))
        a.sync(transport = FakeMailTransport())
        File(a.paths.inboxDir, fileName).writeText(text(10, 12, 20, 21, 22, 23))
        return a
    }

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
    fun coreApiLeavesTheSwitchOffSoAFurtherBackExportIsDeletedAsToday() {
        val a = apiWithGaps()
        a.sync(transport = FakeMailTransport())
        assertFalse(File(a.paths.inboxDir, fileName).exists())
    }

    @Test
    fun coreApiAnswersAndCountsAndClears() {
        val a = apiWithGaps()
        val q = a.gapQuestions()
        assertEquals(1, q.size)
        assertEquals(2, q[0]["before"])
        val r = a.answerGaps("Meera Iyer", add = false)
        assertEquals(true, r["ok"])
        assertEquals(2, r["skipped"])
        assertEquals(2, a.skippedGapCount("Meera Iyer")["skipped"])
        assertEquals(2, a.clearSkippedGaps("Meera Iyer")["cleared"])
        assertEquals(0, a.skippedGapCount("Meera Iyer")["skipped"])
    }

    @Test
    fun clearingTheSkipBringsTheQuestionBackForTheQueuedExport() {
        val a = apiWithGaps()
        a.answerGaps("Meera Iyer", add = false)
        assertEquals(0, a.gapQuestions().size)
        a.clearSkippedGaps("Meera Iyer")
        val again = a.gapQuestions()
        assertEquals(1, again.size)
        assertEquals(2, again[0]["before"])
    }

    @Test
    fun answeringAndClearingAreRefusedWhileASyncRunsAndChangeNothing() {
        val a = apiWithGaps()
        a.answerGaps("Meera Iyer", add = false)
        val answered = a.skippedGapCount("Meera Iyer")["skipped"]
        whileASyncHoldsTheLock(a) {
            val ans = a.answerGaps("Meera Iyer", add = true)
            assertEquals(false, ans["ok"])
            assertEquals(true, ans["sync_running"])
            val clr = a.clearSkippedGaps("Meera Iyer")
            assertEquals(false, clr["ok"])
            assertEquals(true, clr["sync_running"])
        }
        assertEquals("nothing changed while refused", answered, a.skippedGapCount("Meera Iyer")["skipped"])
        assertNotEquals(0, answered)
    }
}
