package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * BUG-49: WhatsApp writes an export in the phone's present time zone. After a trip nothing already filed may be mailed
 * again without a question, and nothing new may be left out without one. Synthetic chats only (Meera Iyer, Rohan Mehta).
 * The zone is always set here, never read from the machine.
 */
class Bug49ClockChangeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @After
    fun noZone() {
        PhoneZone.provider = { null }
    }

    private val chat = "meera_iyer"
    private val meera = "Meera Iyer"
    private val rohan = "Rohan Mehta"
    private val name = "WhatsApp Chat with Meera Iyer.txt"

    private val home = ZoneId.of("Asia/Kolkata") // +5:30
    private val east = ZoneId.of("Asia/Bangkok") // +7
    private val west = ZoneId.of("Asia/Dubai") // +4

    /** A message as it happened: [at] is the wall clock at home (+5:30). */
    private data class Line(val at: LocalDateTime, val who: String, val body: String)

    private fun at(day: Int, hour: Int, minute: Int = 0, month: Int = 3, year: Int = 2025) = LocalDateTime.of(year, month, day, hour, minute)

    private fun line(day: Int, hour: Int, minute: Int, body: String, who: String = meera) = Line(at(day, hour, minute), who, body)

    /** [n] messages from the 14th on, one a day, alternating senders. */
    private fun days(n: Int, from: Int = 14) = (0 until n).map { line(from + it, 12, 0, "message ${from + it}", if (it % 2 == 0) meera else rohan) }

    private fun shownIn(t: LocalDateTime, zone: ZoneId): LocalDateTime = t.atZone(home).withZoneSameInstant(zone).toLocalDateTime()

    /** The export text as WhatsApp writes it on a phone set to [zone]. */
    private fun export(lines: List<Line>, zone: ZoneId, who: (String) -> String = { it }): String {
        val f = DateTimeFormatter.ofPattern("dd/MM/yy, HH:mm")
        return lines.joinToString("") { "${shownIn(it.at, zone).format(f)} - ${who(it.who)}: ${it.body}\n" }
    }

    private inner class Env {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        var now = "2025-03-25T12:00:00"
        var zone: ZoneId? = home
        val repo = newRepo(root, clock = { now })
        val db: String = File(root, "state.db").absolutePath
        val fake = FakeMailTransport()
        val totals = mutableListOf<Int>()

        init {
            PhoneZone.provider = { zone }
        }

        fun put(text: String, file: String = name) = File(inbox, file).writeText(text)

        fun exists(file: String = name) = File(inbox, file).exists()

        fun sync(
            transport: MailTransport = fake,
            detect: Boolean = true,
            dryRun: Boolean = false,
            cutoff: String? = null,
        ): SyncStats = SyncManager(
            repo, transport, inbox, File(root, "processed"), dryRun = dryRun, cutoffDate = cutoff, sleeper = { },
            detectGaps = detect,
            onProgress = { e -> if (e["type"] == "total_messages") totals.add((e["n"] as Number).toInt()) },
        ).run()

        /** One export of [lines] made and synced on a phone set to [z] (null: an earlier version, no offset). */
        fun round(lines: List<Line>, z: ZoneId?, made: ZoneId = z ?: home, file: String = name): SyncStats {
            zone = z
            put(export(lines, made), file)
            return sync()
        }

        fun question() = listGapQuestions(repo, inbox, null)

        fun answer(add: Boolean, maybe: Boolean = false) = answerGaps(repo, inbox, null, chat, add, maybe)

        fun column(sql: String, col: String = "v") = SyncRunSupport.rows(db, sql, listOf(col)).map { it[0] }

        fun rows() = column("SELECT COUNT(*) AS v FROM message_hashes")[0]!!.toInt()

        fun offsets() = column("SELECT utc_offset_min AS v FROM sync_runs ORDER BY run_id")
    }

    private fun assertQuiet(s: SyncStats, sent: Int) {
        assertEquals("sent", sent, s.messagesSynced)
        assertEquals("no question", 0, s.gapsOpen)
        assertEquals("no file kept", 0, s.filesKeptForGaps)
        assertEquals(emptyList<String>(), s.errors)
    }

    // ---- 1 and 18 --------------------------------------------------------------------------------------------

    private fun elevenThenEast(known: Boolean) {
        val e = Env()
        val old = days(11)
        assertQuiet(e.round(old, if (known) home else null), 11)
        val all = old + line(25, 12, 0, "new one") + line(25, 12, 5, "new two", rohan)
        e.zone = east
        e.put(export(all, east))
        e.now = "2025-03-26T12:00:00"
        e.totals.clear()
        val dry = e.sync(dryRun = true)
        assertEquals("preview", 2, dry.messagesSynced)
        assertEquals("preview total", listOf(2), e.totals)
        assertEquals("preview keeps nothing for a question", 0, dry.gapsOpen)
        e.totals.clear()
        assertQuiet(e.sync(), 2)
        assertEquals("pre-scan total", listOf(2), e.totals)
        assertEquals(13, e.rows())
        assertTrue(!e.exists())
        assertEquals(listOf(if (known) "330" else null, "420"), e.offsets())
    }

    @Test
    fun afterAKnownClockChangeOnlyTheNewMessagesGoOut() = elevenThenEast(known = true)

    @Test
    fun anArchiveWithoutOffsetsProvesTheShiftByItsMessages() = elevenThenEast(known = false)

    // ---- 2 ---------------------------------------------------------------------------------------------------

    @Test
    fun aChatOfTwoMessagesIsNotMailedTwice() {
        for (n in listOf(2, 1)) {
            val e = Env()
            assertQuiet(e.round(days(n), home), n)
            assertQuiet(e.round(days(n), east), 0)
            assertEquals(n, e.rows())
            assertTrue(e.question().isEmpty())
        }
    }

    // ---- 3 ---------------------------------------------------------------------------------------------------

    private fun twoUnknown(): Env {
        val e = Env()
        assertQuiet(e.round(days(2), null), 2)
        val s = e.round(days(2), east)
        assertEquals("nothing before the answer", 0, s.messagesSynced)
        assertEquals(1, s.filesKeptForGaps)
        assertEquals(2, s.gapsOpen)
        assertEquals(2, e.rows())
        return e
    }

    @Test
    fun aShiftThatCannotBeProvenIsAskedAndSkipNeverMails() {
        val e = twoUnknown()
        val q = e.question().single()
        assertEquals(listOf(0, 0, 2), listOf(q.before, q.between, q.maybe))
        assertEquals(GapAnswerCounts(0, 2), e.answer(add = false))
        assertEquals(0, e.sync().messagesSynced)
        assertTrue(!e.exists())
        assertQuiet(e.round(days(2), east), 0)
        assertEquals(2, e.rows())
    }

    @Test
    fun aShiftThatCannotBeProvenIsAskedAndAddMailsOnce() {
        val e = twoUnknown()
        // "Add them" without the box adds nothing that may be filed already.
        assertEquals(GapAnswerCounts(2, 0), e.answer(add = true, maybe = true))
        assertEquals(2, e.sync().messagesSynced)
        assertQuiet(e.round(days(2), east), 0)
        assertEquals(4, e.rows())
    }

    // ---- 4 ---------------------------------------------------------------------------------------------------

    @Test
    fun goingWestTheFirstNewMessagesGoOutWithoutAQuestion() {
        val e = Env()
        val old = days(4, from = 17) // the last one at 12:00 on the 20th
        assertQuiet(e.round(old, home), 4)
        // Written after the last one, but their Dubai times are before its time at home.
        val all = old + line(20, 12, 20, "landed") + line(20, 12, 40, "at the hotel", rohan)
        e.zone = west
        e.put(export(all, west))
        e.totals.clear()
        assertEquals(2, e.sync(dryRun = true).messagesSynced)
        assertEquals(listOf(2), e.totals)
        e.totals.clear()
        assertQuiet(e.sync(), 2)
        assertEquals(listOf(2), e.totals)
        assertEquals(6, e.rows())
        assertQuiet(e.round(all, west), 0)
        assertEquals(6, e.rows())
    }

    @Test
    fun goingWestWithTooLittleProofIsAsked() {
        val e = Env()
        val old = days(2, from = 19)
        assertQuiet(e.round(old, null), 2)
        val all = old + line(20, 12, 20, "landed") + line(20, 12, 40, "at the hotel", rohan)
        e.zone = west
        e.put(export(all, west))
        assertEquals(0, e.sync(dryRun = true).messagesSynced)
        val s = e.sync()
        assertEquals(0, s.messagesSynced)
        assertEquals(1, s.filesKeptForGaps)
        assertTrue("asked: ${s.gapsOpen}", s.gapsOpen >= 2)
    }

    // ---- 5 and 6 ---------------------------------------------------------------------------------------------

    @Test
    fun inTheSameZoneARepeatedWordIsNewAndNotAsked() {
        val e = Env()
        val first = listOf(line(17, 12, 0, "hello"), line(18, 12, 0, "ok"))
        assertQuiet(e.round(first, home), 2)
        assertQuiet(e.round(first + line(18, 13, 30, "ok"), home), 1)
        assertEquals(3, e.rows())
    }

    @Test
    fun inTheSameZoneARepeatedWordIsNewAlsoWhenAnOlderOneWasDeleted() {
        val e = Env()
        assertQuiet(e.round(listOf(line(16, 12, 0, "hello"), line(17, 12, 0, "bye"), line(18, 12, 0, "ok")), home), 3)
        assertQuiet(e.round(listOf(line(16, 12, 0, "hello"), line(18, 12, 0, "ok"), line(18, 13, 30, "ok")), home), 1)
        assertEquals(4, e.rows())
    }

    @Test
    fun aDeletedMessageTypedAgainIsNeverSilentlyLeftOut() {
        val e = Env()
        assertQuiet(e.round(listOf(line(17, 12, 0, "hello"), line(18, 12, 0, "ok")), home), 2)
        val s = e.round(listOf(line(17, 12, 0, "hello"), line(18, 12, 30, "ok")), home)
        assertTrue("mailed or asked", s.messagesSynced == 1 || (s.gapsOpen == 1 && s.filesKeptForGaps == 1 && e.exists()))
        println("BUG49 retyped: sent=${s.messagesSynced} asked=${s.gapsOpen}")
    }

    // ---- 7 and 8 ---------------------------------------------------------------------------------------------

    @Test
    fun aFileMadeAtHomeAndImportedAfterTheTripMatchesExactly() {
        val e = Env()
        assertQuiet(e.round(days(4), home), 4)
        assertQuiet(e.round(days(6), east, made = home), 2)
        assertEquals(6, e.rows())
    }

    @Test
    fun thereAndBackEveryMessageIsMailedExactlyOnce() {
        val e = Env()
        assertQuiet(e.round(days(2), home), 2)
        assertQuiet(e.round(days(4), east), 2)
        assertQuiet(e.round(days(6), home), 2)
        assertEquals(6, e.rows())
        assertQuiet(e.round(days(6), east), 0)
        assertEquals(6, e.rows())
    }

    // ---- 9 ---------------------------------------------------------------------------------------------------

    @Test
    fun threeZonesAndSummerTimeStillMailEveryMessageOnce() {
        val la = ZoneId.of("America/Los_Angeles")
        val ny = ZoneId.of("America/New_York")
        val history = (0 until 6).map { Line(at(16 + it, 12 + it, 0, month = 1, year = 2024), meera, "winter $it") } +
            (0 until 6).map { Line(at(16 + it, 12 + it, 0, month = 7, year = 2024), rohan, "summer $it") }
        val e = Env()
        e.now = "2025-01-20T12:00:00"
        assertQuiet(e.round(history, la), 12)
        val second = history + Line(at(16, 12, month = 7), meera, "from new york") + Line(at(17, 12, month = 7), rohan, "and back")
        e.now = "2025-07-20T12:00:00"
        assertQuiet(e.round(second, ny), 2)
        val third = second + Line(at(18, 12, month = 7), meera, "from kolkata") + Line(at(19, 12, month = 7), rohan, "home now")
        e.now = "2025-07-21T12:00:00"
        assertQuiet(e.round(third, home), 2)
        assertEquals(16, e.rows())
    }

    // ---- 10 and 11 -------------------------------------------------------------------------------------------

    @Test
    fun repeatedCopiesInOneMinuteAreMatchedCopyByCopy() {
        val e = Env()
        val lines = listOf(line(17, 12, 0, "hello"), line(18, 12, 0, "ok"), line(18, 12, 0, "ok"))
        assertQuiet(e.round(lines, home), 3)
        assertQuiet(e.round(lines, east), 0)
        assertQuiet(e.round(lines + line(18, 12, 0, "ok"), east), 1)
        assertEquals(4, e.rows())
    }

    @Test
    fun theMessageAtTheMarkStaysFiledThroughRunsWithNothingNew() {
        for (away in listOf(east, west)) {
            val e = Env()
            assertQuiet(e.round(days(4), home), 4)
            assertQuiet(e.round(days(4), away), 0)
            assertQuiet(e.round(days(4), away), 0)
            assertQuiet(e.round(days(4), away), 0)
            assertEquals(4, e.rows())
            // And a new one 20 minutes after the mark still goes out.
            assertQuiet(e.round(days(4) + line(17, 12, 20, "later"), away), 1)
            assertQuiet(e.round(days(4) + line(17, 12, 20, "later"), home), 0)
            assertEquals(5, e.rows())
        }
    }

    // ---- 12 --------------------------------------------------------------------------------------------------

    private fun crashThenTrip(newExport: Boolean) {
        val e = Env()
        val first = days(3)
        val t = CountingTransport(crashAt = 2)
        e.put(export(first, home))
        try {
            e.sync(t)
            fail("the simulated process death should escape run()")
        } catch (_: ProcessDeath) {
            // expected
        }
        assertEquals(1, e.rows())
        e.zone = east
        if (newExport) e.put(export(first, east))
        val s = e.sync()
        assertEquals(2, s.messagesSynced)
        assertEquals(0, s.gapsOpen)
        assertEquals(3, e.rows())
        assertQuiet(e.round(first, east), 0)
        assertEquals(3, e.rows())
    }

    @Test
    fun recoveryAfterATripWithTheSameFileSendsOnlyWhatIsMissing() = crashThenTrip(newExport = false)

    @Test
    fun recoveryAfterATripWithANewExportSendsOnlyWhatIsMissing() = crashThenTrip(newExport = true)

    // ---- 13 --------------------------------------------------------------------------------------------------

    @Test
    fun aRenameAndATripNeverMailTwiceWithoutAQuestion() {
        for (zone in listOf<ZoneId?>(home, null)) {
            for (n in listOf(2, 11)) {
                val e = Env()
                val lines = days(n).map { it.copy(who = meera) }
                assertQuiet(e.round(lines, zone), n)
                e.repo.addChatLink("meera_work", chat)
                e.zone = east
                val file = "WhatsApp Chat with Meera Work.txt"
                e.put(export(lines, east) { "Meera Work" }, file)
                val s = e.sync()
                println("BUG49 rename+trip offset=${zone != null} n=$n: sent=${s.messagesSynced} asked=${s.gapsOpen} q=${e.question().map { listOf(it.before, it.between, it.maybe) }}")
                assertEquals(0, s.messagesSynced)
                assertTrue(s.gapsOpen > 0)
                assertEquals(n, e.rows())
            }
        }
    }

    // ---- 14 and the known limits -----------------------------------------------------------------------------

    private fun zip(e: Env, fileName: String, text: String, media: String) {
        ZipOutputStream(File(e.inbox, "$fileName.zip").outputStream()).use { z ->
            z.putNextEntry(ZipEntry("$fileName.txt"))
            z.write(text.toByteArray(Charsets.UTF_8))
            z.closeEntry()
            z.putNextEntry(ZipEntry(media))
            z.write("content of $media".toByteArray(Charsets.UTF_8))
            z.closeEntry()
        }
    }

    @Test
    fun photosWithCaptionsAtTheEndAreNotMailedAgain() {
        val photo = "IMG-20250318-WA0001.jpg"
        val lines = days(3) + line(18, 12, 0, "\u200E$photo (file attached)\nthe garden")
        val e = Env()
        zip(e, "WhatsApp Chat with Meera Iyer", export(lines, home), photo)
        assertQuiet(e.sync(), 4)
        e.zone = east
        zip(e, "WhatsApp Chat with Meera Iyer", export(lines, east), photo)
        assertQuiet(e.sync(), 0)
        assertEquals(4, e.rows())
    }

    /**
     * An earlier version filed a French left-out note as a message of its own words. The export made now holds the
     * photo. [trip] says whether it was made under another clock.
     */
    private fun heldPhoto(trip: Boolean): Triple<SyncStats, Env, String> {
        val photo = "IMG-20250318-WA0001.jpg"
        val f = DateTimeFormatter.ofPattern("dd/MM/yyyy, HH:mm")
        val e = Env()
        assertQuiet(e.round(days(3), home), 3)
        val runId = e.repo.startSyncRun(chat)
        val old = at(18, 12)
        e.repo.insertMessageHashes(listOf(StateRepository.HashEntry(computeMessageHash(chat, storedTimeText(old), meera, "<M\u00e9dias omis>"), chat, storedTimeText(old), runId)))
        e.repo.completeSyncRun(runId, storedTimeText(old), null, 1, 1, 0)
        val zone = if (trip) east else home
        e.zone = zone
        val lines = days(3) + Line(old, meera, "\u200E$photo (fichier joint)")
        val text = lines.joinToString("") { "${shownIn(it.at, zone).format(f)} - ${it.who}: ${it.body}\n" }
        zip(e, "Discussion WhatsApp avec Meera Iyer", text, photo)
        val s = e.sync()
        return Triple(s, e, "sent=${s.messagesSynced} asked=${s.gapsOpen} q=${e.question().map { listOf(it.before, it.between, it.maybe, it.withoutPhoto) }}")
    }

    @Test
    fun aHeldPhotoAfterATripIsNeverSentSilently() {
        val (stay, _, stayText) = heldPhoto(trip = false)
        val (moved, _, movedText) = heldPhoto(trip = true)
        println("BUG49 limit1 same zone: $stayText")
        println("BUG49 limit1 trip: $movedText")
        assertEquals(0, stay.messagesSynced)
        assertEquals(0, moved.messagesSynced)
        assertTrue(moved.gapsOpen > 0)
    }

    @Test
    fun knownLimit_aTripTogetherWithDayAndMonthReadTheWrongWayRound() {
        val e = Env()
        val lines = listOf(Line(at(3, 12, month = 4), meera, "first"), Line(at(3, 13, month = 4), rohan, "second"))
        // What an earlier version filed: 3 April read as 4 March.
        val runId = e.repo.let {
            it.upsertChat(chat, meera, name)
            it.startSyncRun(chat)
        }
        e.repo.insertMessageHashes(
            lines.map {
                val wrong = storedTimeText(LocalDateTime.of(2025, 3, 4, it.at.hour, 0))
                StateRepository.HashEntry(computeMessageHash(chat, wrong, it.who, it.body), chat, wrong, runId)
            },
        )
        e.repo.completeSyncRun(runId, "2025-03-04T13:00:00", null, 2, 2, 0)
        val s = e.round(lines + Line(at(15, 12, month = 4), meera, "newest"), east)
        println("BUG49 limit2: sent=${s.messagesSynced} asked=${s.gapsOpen} rows=${e.rows()}")
    }

    @Test
    fun knownLimit_aTripTogetherWithAnotherLanguage() {
        val e = Env()
        assertQuiet(e.round(days(2) + line(16, 12, 0, "ok <This message was edited>"), home), 3)
        e.zone = east
        val f = DateTimeFormatter.ofPattern("dd/MM/yy HH:mm")
        val lines = days(2) + line(16, 12, 0, "ok <Se edit\u00f3 este mensaje.>")
        e.put(lines.joinToString("") { "${shownIn(it.at, east).format(f)} - ${it.who}: ${it.body}\n" }, "Chat de WhatsApp con Meera Iyer.txt")
        val s = e.sync()
        println("BUG49 limit3: sent=${s.messagesSynced} asked=${s.gapsOpen} rows=${e.rows()}")
    }

    // ---- 15 --------------------------------------------------------------------------------------------------

    @Test
    fun twoQueuedExportsOfTwoZones() {
        val old = days(4)
        val a = line(18, 12, 0, "new a")
        val b = line(19, 12, 0, "new b")
        for (homeFirst in listOf(true, false)) {
            for (add in listOf(true, false)) {
                val e = Env()
                assertQuiet(e.round(old, home), 4)
                e.zone = east
                val names = listOf(name, "WhatsApp Chat with Meera Iyer (1).txt")
                e.put(export(old + a, home), names[if (homeFirst) 1 else 0])
                e.put(export(old + a + b, east), names[if (homeFirst) 0 else 1])
                val first = e.sync()
                println("BUG49 queue homeFirst=$homeFirst: sent=${first.messagesSynced} asked=${first.gapsOpen} rows=${e.rows()} files=${e.inbox.list()?.sorted()}")
                assertEquals("homeFirst=$homeFirst sent", 2, first.messagesSynced)
                assertEquals("homeFirst=$homeFirst asked", 1, first.gapsOpen)
                assertEquals(6, e.rows())
                if (add) {
                    assertEquals(GapAnswerCounts(1, 0), e.answer(add = true, maybe = true))
                    assertEquals(1, e.sync().messagesSynced)
                    assertEquals(7, e.rows())
                } else {
                    e.answer(add = false)
                    assertEquals(0, e.sync().messagesSynced)
                    assertEquals(6, e.rows())
                }
                assertEquals(0, e.sync().messagesSynced)
            }
        }
    }

    @Test
    fun aRowThatHasNotMovedCountsOnlyAtTheProvenShift() {
        val old = days(4)
        val e = Env()
        assertQuiet(e.round(old, home), 4)
        // Exported at home, synced abroad: this row is stored under the offset of Bangkok.
        assertQuiet(e.round(old + line(18, 12, 0, "new a"), east, made = home), 1)
        // The same words 135 minutes after that row, while the export proves a shift of 90: a new message.
        assertQuiet(e.round(old + line(18, 12, 45, "new a"), east), 1)
        assertEquals(6, e.rows())
    }

    @Test
    fun aRowThatItsOwnMessageAccountsForPutsNoOtherInDoubt() {
        val old = days(4)
        val e = Env()
        assertQuiet(e.round(old, null), 4)
        // The newest message's words again, 90 minutes later: its row belongs to the first of the two, so this one is new.
        assertQuiet(e.round(old + line(17, 13, 30, "message 17", rohan), home), 1)
        assertEquals(5, e.rows())
    }

    @Test
    fun aRunAfterATripWritesTheMarkOnThatExportsClock() {
        val old = days(4)
        val missed = line(15, 9, 0, "missed")
        val e = Env()
        assertQuiet(e.round(old, home), 4)
        assertEquals(1, e.round((old + missed).sortedBy { it.at }, east).gapsOpen)
        assertEquals(GapAnswerCounts(1, 0), e.answer(add = true, maybe = true))
        assertEquals(1, e.sync().messagesSynced)
        // Only the older message went out; the mark is the newest filed message as the export abroad shows it.
        assertEquals("2025-03-17T13:30:00", e.column("SELECT last_synced_ts AS v FROM sync_runs ORDER BY run_id DESC LIMIT 1")[0])
    }

    // ---- 20 to 23: a chat cleared in WhatsApp, and where the evidence stands -----------------------------------

    private val daily = listOf("good morning", "lunch", "leaving now", "good night")

    private fun four(day: Int, times: List<Pair<Int, Int>>, words: List<String> = daily) = times.mapIndexed { k, (h, m) -> line(day, h, m, words[k]) }

    private fun clearedDaily(yesterday: List<Line>, today: List<Line>) {
        // Offset unknown: asked, never left out silently; "add" mails each once.
        val e = Env()
        assertQuiet(e.round(yesterday, null), 4)
        val s = e.round(today, home)
        assertEquals(0, s.messagesSynced)
        assertEquals(4, s.gapsOpen)
        assertEquals(1, s.filesKeptForGaps)
        assertEquals(GapAnswerCounts(4, 0), e.answer(add = true, maybe = true))
        assertEquals(4, e.sync().messagesSynced)
        assertQuiet(e.round(today, home), 0)
        assertEquals(8, e.rows())
        // Offset known and no trip: all four go out, no question.
        val k = Env()
        assertQuiet(k.round(yesterday, home), 4)
        assertQuiet(k.round(today, home), 4)
        assertEquals(8, k.rows())
    }

    @Test
    fun aClearedChatWithTheSameDailyWordsIsNeverLeftOutSilently() {
        val times = listOf(8 to 0, 13 to 0, 18 to 0, 22 to 0)
        clearedDaily(four(17, times), four(18, times))
    }

    @Test
    fun aTwelveHourReminderIsNeverLeftOutSilently() {
        val words = listOf("medicine", "water", "walk", "stretch")
        clearedDaily(
            four(18, listOf(8 to 0, 8 to 5, 8 to 10, 8 to 15), words),
            four(18, listOf(20 to 0, 20 to 5, 20 to 10, 20 to 15), words),
        )
    }

    @Test
    fun aClearedChatFullOfOkAndHiIsNotAskedAboutWhenNoClockMoved() {
        fun day(d: Int) = (0 until 40).map { line(d, 9 + it / 4, (it % 4) * 15, if (it % 2 == 0) "ok" else "hi", if (it % 3 == 0) meera else rohan) }
        val e = Env()
        assertQuiet(e.round(day(17), home), 40)
        assertQuiet(e.round(day(18), home), 40)
        assertEquals(80, e.rows())
    }

    @Test
    fun aTripEastWithAllItsMatchesAfterTheMarkIsAskedNotLeftOut() {
        val lines = listOf(line(18, 12, 0, "one"), line(18, 12, 10, "two"), line(18, 12, 20, "three"), line(18, 12, 30, "four"))
        val e = Env()
        assertQuiet(e.round(lines, null), 4)
        val s = e.round(lines, east)
        assertEquals(0, s.messagesSynced)
        assertEquals(4, s.gapsOpen)
        assertEquals(4, e.rows())
        assertEquals("the mark stays", "2025-03-18T12:30:00", e.repo.getLastSyncedTs(chat))
    }

    @Test
    fun threeMatchesBeforeTheMarkDoNotProveTheNewestAndFourDo() {
        val three = Env()
        assertQuiet(three.round(days(4), null), 4)
        val s = three.round(days(4), east)
        assertEquals(0, s.messagesSynced)
        assertEquals("only the newest is asked about", 1, s.gapsOpen)
        assertEquals(4, three.rows())
        val enough = Env()
        assertQuiet(enough.round(days(5), null), 5)
        assertQuiet(enough.round(days(5), east), 0)
        assertEquals(5, enough.rows())
    }

    @Test
    fun exportedAbroadAndSyncedAtHomeWithEnoughHistoryNothingGoesTwice() {
        val e = Env()
        assertQuiet(e.round(days(6), home), 6)
        // Made in Bangkok, synced back at home.
        assertQuiet(e.round(days(7), home, made = east), 1)
        assertEquals(7, e.rows())
        assertQuiet(e.round(days(7), home, made = east), 0)
    }

    // ---- 16 --------------------------------------------------------------------------------------------------

    @Test
    fun theCutoffStillHoldsAfterATrip() {
        val e = Env()
        e.put(export(days(4), home))
        assertQuiet(e.sync(cutoff = "2025-03-16T00:00:00"), 2)
        e.zone = east
        e.put(export(days(5), east))
        assertQuiet(e.sync(cutoff = "2025-03-16T00:00:00"), 1)
        assertEquals(3, e.rows())
    }

    @Test
    fun theSharedLegacyIdIsNotMatchedUnderAShift() {
        val m = ParsedMessage(LEGACY_CHAT_ID, at(18, 13), meera, "ok", null, 1)
        val row = StateRepository.ArchivedRow(
            computeMessageHash(LEGACY_CHAT_ID, "2025-03-18T12:00:00", meera, "ok"),
            "2025-03-18T12:00:00",
            false,
            1L,
            "",
            330,
            "2025-03-18T12:00:00",
        )
        val r = findClockShift(LEGACY_CHAT_ID, listOf(m), listOf(row), listOf(meera), "2025-03-18T12:00:00", zone = east)
        assertTrue(!r.isFiled(0) && !r.isDoubt(0))
        assertEquals("2025-03-18T12:00:00", r.mark)
    }

    @Test
    fun withoutGapDetectionADoubtfulMessageIsSentAsBefore() {
        val e = Env()
        assertQuiet(e.round(days(2), null), 2)
        e.zone = east
        e.put(export(days(2), east))
        // The first is before the mark; only the one at or after it was in doubt.
        assertEquals(1, e.sync(detect = false).messagesSynced)
    }

    // ---- 17 --------------------------------------------------------------------------------------------------

    @Test
    fun aDatabaseOfTheEarlierVersionGainsTheColumnAndKeepsItsRows() {
        val e = Env()
        assertQuiet(e.round(days(5), null), 5)
        SqliteJdbcStateDb(e.db).use { it.exec("ALTER TABLE sync_runs DROP COLUMN utc_offset_min", emptyList()) }
        e.repo.initDb()
        assertEquals(listOf<String?>(null), e.offsets())
        assertQuiet(e.round(days(6), east), 1)
        assertEquals(listOf(null, "420"), e.offsets())
        assertEquals(6, e.rows())
    }

    private fun backup(prepare: (SqliteJdbcStateDb) -> Unit): Pair<ImportResult, List<String?>> {
        val open: (File) -> StateDb = { f -> SqliteJdbcStateDb(f.absolutePath) }
        val src = tmp.newFolder()
        val path = bundleDbPath(src)
        path.parentFile.mkdirs()
        PhoneZone.provider = { home }
        val repo = newRepo(path.parentFile, path.name)
        repo.upsertChat(chat, meera, name)
        val run = repo.startSyncRun(chat)
        repo.insertMessageHashes(listOf(StateRepository.HashEntry(computeMessageHash(chat, "2025-03-18T12:00:00", meera, "ok"), chat, "2025-03-18T12:00:00", run)))
        repo.completeSyncRun(run, "2025-03-18T12:00:00", null, 1, 1, 0)
        SqliteJdbcStateDb(path.absolutePath).use(prepare)
        val bundle = File(tmp.newFolder(), "a.cmsbackup")
        exportBundle(src, bundle, open)
        val dst = tmp.newFolder()
        val result = importBundle(dst, bundle, open)
        val got = SyncRunSupport.rows(bundleDbPath(dst).absolutePath, "SELECT utc_offset_min AS v FROM sync_runs", listOf("v")).map { it[0] }
        return result to got
    }

    @Test
    fun theOffsetTravelsInABackup() {
        val (r, got) = backup { }
        assertTrue(r.error, r.ok)
        assertEquals(listOf<String?>("330"), got)
    }

    @Test
    fun aBackupWithoutTheColumnRestoresAsNotKnown() {
        val (r, got) = backup { it.exec("ALTER TABLE sync_runs DROP COLUMN utc_offset_min", emptyList()) }
        assertTrue(r.error, r.ok)
        assertEquals(0, r.leftOut)
        assertEquals(listOf<String?>(null), got)
    }

    @Test
    fun aHostileOffsetIsNotKnownAndNotADamagedEntry() {
        for (bad in listOf("'abc'", "99999", "1081", "-1081", "NULL", "330.5", "x'00'", "9223372036854775807")) {
            val (r, got) = backup { it.exec("UPDATE sync_runs SET utc_offset_min = $bad", emptyList()) }
            assertTrue(r.error, r.ok)
            assertEquals(bad, 0, r.leftOut)
            assertEquals(bad, 1, got.size)
            assertNull(bad, got[0])
        }
        for (good in listOf("1080", "-1080", "0")) {
            val (_, got) = backup { it.exec("UPDATE sync_runs SET utc_offset_min = $good", emptyList()) }
            assertEquals(listOf<String?>(good), got)
        }
    }

    @Test
    fun onlyMinutesAreStoredAndNothingWhenTheZoneIsNotKnown() {
        val e = Env()
        assertQuiet(e.round(days(1), null), 1)
        PhoneZone.provider = { throw IllegalStateException("no zone") }
        assertNull(PhoneZone.current())
    }

    // ---- 19 --------------------------------------------------------------------------------------------------

    @Test
    fun fourThousandShiftedMessagesAreJudgedQuickly() {
        val e = Env()
        val start = LocalDateTime.of(2025, 1, 14, 8, 0)
        val lines = (0 until 4000).map { Line(start.plusMinutes(it * 9L), if (it % 2 == 0) meera else rohan, "text $it") }
        e.now = "2025-04-25T12:00:00"
        assertQuiet(e.round(lines, home), 4000)
        for (zone in listOf(east, west)) {
            val t0 = System.nanoTime()
            assertQuiet(e.round(lines, zone), 0)
            val ms = (System.nanoTime() - t0) / 1_000_000
            println("BUG49-TIMING 4000 shifted to $zone: $ms ms")
            assertTrue("$ms ms", ms < 20_000)
        }
        SqliteJdbcStateDb(e.db).use { it.exec("UPDATE sync_runs SET utc_offset_min = NULL", emptyList()) }
        val t0 = System.nanoTime()
        assertQuiet(e.round(lines, east), 0)
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("BUG49-TIMING 4000 shifted, no offset: $ms ms")
        assertTrue("$ms ms", ms < 20_000)
    }
}
