package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import kotlin.random.Random

/**
 * UX-19: the pure gap finder. Synthetic chats only (Meera Iyer, Rohan Mehta). The rule under test: a
 * message the finder calls missing (BEFORE or BETWEEN) must really never have been filed; any doubt is MAYBE.
 */
class GapFinderTest {

    private val chat = "meera_iyer"
    private val a = "Meera Iyer"
    private val b = "Rohan Mehta"
    private val start = LocalDateTime.of(2025, 3, 1, 9, 0)

    private fun msg(at: LocalDateTime, sender: String, body: String, occ: Int = 1, chatId: String = chat) = ParsedMessage(chatId, at, sender, body, null, occ)

    /** [n] distinct messages, [stepMin] minutes apart, senders alternating. */
    private fun chatOf(n: Int, from: LocalDateTime = start, stepMin: Long = 97, bodyPrefix: String = "text"): List<ParsedMessage> = (0 until n).map { msg(from.plusMinutes(it * stepMin), if (it % 2 == 0) a else b, "$bodyPrefix $it") }

    private fun rowOf(m: ParsedMessage, legacy: Boolean = false) = StateRepository.ArchivedRow(computeMessageHash(m.chatId, m.timestampIso, m.sender, m.body, m.occurrence), m.timestampIso, legacy)

    private fun rows(ms: List<ParsedMessage>) = ms.map { rowOf(it) }

    private fun baselineOf(ms: List<ParsedMessage>) = ms.maxOf { it.timestampIso }

    private fun find(
        export: List<ParsedMessage>,
        archive: List<StateRepository.ArchivedRow>,
        baseline: String,
        labels: Collection<String> = listOf(a, b),
        cutoff: String? = null,
        answers: Map<String, String> = emptyMap(),
    ) = findGaps(chat, export, archive, labels, baseline, cutoff, answers)

    private fun certain(r: GapReport) = r.gaps.filter { it.kind != GapKind.MAYBE }

    // -- Certain gaps ---------------------------------------------------------------------------

    @Test
    fun tenOlderMessagesAreCertainlyBefore() {
        val older = chatOf(10, start.minusDays(20), 61, "older")
        val filed = chatOf(40)
        val r = find(older + filed, rows(filed), baselineOf(filed))
        assertEquals(10, r.count(GapKind.BEFORE))
        assertEquals(0, r.count(GapKind.BETWEEN))
        assertEquals(0, r.count(GapKind.MAYBE))
        assertFalse(r.drifted)
    }

    @Test
    fun photosMissingFromAWithoutMediaFirstSyncAreCertainlyBetween() {
        val text = chatOf(30)
        // The later "Include media" export also holds the photo lines the first export left out.
        val photos = listOf(5, 12, 20).map { i ->
            msg(text[i].timestamp.plusMinutes(3), if (i % 2 == 0) a else b, "IMG-2025-$i.jpg (file attached)")
        }
        val export = (text + photos).sortedBy { it.timestampIso }
        val newer = chatOf(2, text.last().timestamp.plusDays(1), 60, "newer")
        val r = find(export + newer, rows(text), baselineOf(text))
        assertEquals(3, r.count(GapKind.BETWEEN))
        assertEquals(0, r.count(GapKind.MAYBE))
        assertEquals(setOf("IMG-2025-5.jpg (file attached)", "IMG-2025-12.jpg (file attached)", "IMG-2025-20.jpg (file attached)"), r.gaps.map { it.message.body }.toSet())
    }

    @Test
    fun nothingIsAGapWhenTheExportIsTheFiledChat() {
        val filed = chatOf(50)
        val r = find(filed, rows(filed), baselineOf(filed))
        assertTrue(r.gaps.isEmpty())
    }

    // -- Must not be certain --------------------------------------------------------------------

    @Test
    fun anEditedTextInTheSameMinuteMayAlreadyBeFiled() {
        val filed = chatOf(30)
        val edited = filed.toMutableList()
        edited[10] = msg(filed[10].timestamp, filed[10].sender, "text 10 (edited)")
        val r = find(edited + chatOf(1, filed.last().timestamp.plusDays(1), 1, "newer"), rows(filed), baselineOf(filed))
        assertEquals(1, r.gaps.size)
        assertEquals(GapKind.MAYBE, r.gaps[0].kind)
    }

    @Test
    fun aContactRenamedBeforeItsNewLabelWasRecordedIsNotMissing() {
        val filed = chatOf(30)
        val renamed = filed.map { if (it.sender == b) msg(it.timestamp, "Rohan M.", it.body) else it }
        // The repo only knows the old label; the export carries the new one.
        val r = find(renamed, rows(filed), baselineOf(filed), labels = listOf(a, b))
        assertTrue(certain(r).isEmpty())
        assertTrue(r.renamedMatches > 0)
    }

    @Test
    fun aContactRenamedAndTheNewLabelAlreadyRecordedIsNotMissing() {
        val filed = chatOf(30)
        val renamed = filed.map { if (it.sender == b) msg(it.timestamp, "Rohan M.", it.body) else it }
        val r = find(renamed, rows(filed), baselineOf(filed), labels = listOf(a, b, "Rohan M."))
        assertTrue(certain(r).isEmpty())
        assertTrue(r.renamedMatches > 0)
    }

    @Test
    fun aWholeExportShiftedByFiveThirtyIsNotMissing() {
        val filed = chatOf(40)
        val shifted = filed.map { msg(it.timestamp.plusMinutes(330), it.sender, it.body) }
        val r = find(shifted, rows(filed), baselineOf(filed))
        assertTrue(certain(r).isEmpty())
        assertEquals(listOf(-330), r.shiftsMinutes)
        assertEquals("every shifted message is recognised as filed", 0, r.gaps.size)
    }

    @Test
    fun aWholeExportShiftedBackwardIsNotMissing() {
        val filed = chatOf(40)
        val shifted = filed.map { msg(it.timestamp.minusMinutes(210), it.sender, it.body) }
        val r = find(shifted, rows(filed), baselineOf(filed))
        assertTrue(certain(r).isEmpty())
        assertEquals(listOf(210), r.shiftsMinutes)
    }

    @Test
    fun anExportCrossingADaylightSavingChangeHasTwoShiftsAndNoneIsMissing() {
        val filed = chatOf(60)
        val shifted = filed.mapIndexed { i, m -> if (i < 30) m else msg(m.timestamp.plusMinutes(60), m.sender, m.body) }
        val r = find(shifted, rows(filed), baselineOf(filed))
        assertTrue(certain(r).isEmpty())
        assertEquals(listOf(-60), r.shiftsMinutes)
    }

    @Test
    fun aShiftOfOnlyAFewMessagesIsNeverCertain() {
        val filed = chatOf(60)
        // Three messages in the middle carry another clock: too few to prove a shift. The rows they leave behind keep the chat "drifted".
        val export = filed.mapIndexed { i, m -> if (i in 25..27) msg(m.timestamp.plusMinutes(60), m.sender, m.body) else m }
        val r = find(export, rows(filed), baselineOf(filed))
        assertTrue(r.drifted)
        assertTrue(certain(r).isEmpty())
        assertEquals(3, r.gaps.size)
    }

    @Test
    fun aTwoMessageChatShiftedByFiveThirtyIsNeverCertain() {
        // Too few messages to prove a shift: the single unexplained row inside the export's span puts both in doubt.
        val filed = listOf(msg(start, a, "first"), msg(start.plusHours(10), b, "second"))
        val shifted = filed.map { msg(it.timestamp.plusMinutes(330), it.sender, it.body) }
        val r = find(shifted, rows(filed), baselineOf(filed))
        assertTrue(r.shiftsMinutes.isEmpty())
        assertTrue(certain(r).isEmpty())
        assertEquals(2, r.gaps.size)
        assertTrue(r.gaps.all { it.kind == GapKind.MAYBE })
    }

    @Test
    fun aRealGapFarFromAnyUnexplainedRowIsStillCertain() {
        val filed = chatOf(60)
        // One archived message was deleted in WhatsApp (row 50), and the oldest two are gone too (outside the export's span).
        val kept = filed.filterIndexed { i, _ -> i != 50 && i > 1 }
        val far = msg(filed[30].timestamp.plusMinutes(3), a, "a real missing message")
        val near = msg(filed[50].timestamp.plusHours(2), a, "a message near the deleted one")
        val r = find((kept + far + near).sortedBy { it.timestampIso }, rows(filed), baselineOf(filed))
        val byBody = r.gaps.associate { it.message.body to it.kind }
        assertEquals(GapKind.BETWEEN, byBody["a real missing message"])
        assertEquals("within 26 hours of an unexplained row", GapKind.MAYBE, byBody["a message near the deleted one"])
        assertEquals(2, r.gaps.size)
    }

    @Test
    fun rowsMoreThan26HoursOutsideTheExportSpanDoNotPutAnythingInDoubt() {
        val filed = chatOf(60)
        // The export starts at message 20: the archive's first twenty rows lie before it and are not "unexplained".
        val kept = filed.drop(20)
        val far = msg(filed[40].timestamp.plusMinutes(3), a, "a real missing message")
        val r = find((kept + far).sortedBy { it.timestampIso }, rows(filed), baselineOf(filed))
        assertEquals(listOf(GapKind.BETWEEN), r.gaps.map { it.kind })
    }

    @Test
    fun aTwoMessageChatShiftedBackByFiveThirtyIsNeverCertain() {
        // Both archived rows lie outside the export's span; they are still within 26 hours of both candidates.
        val filed = listOf(msg(start.withHour(10).withMinute(0), a, "first"), msg(start.withHour(10).withMinute(10), b, "second"))
        val shifted = filed.map { msg(it.timestamp.minusMinutes(330), it.sender, it.body) }
        val r = find(shifted, rows(filed), baselineOf(filed))
        assertEquals(2, r.gaps.size)
        assertTrue(certain(r).isEmpty())
    }

    @Test
    fun aOneMessageChatShiftedBackIsNeverCertain() {
        val filed = listOf(msg(start.withHour(10).withMinute(0), a, "only"))
        val shifted = listOf(msg(filed[0].timestamp.minusMinutes(330), a, "only"))
        val r = find(shifted, rows(filed), baselineOf(filed))
        assertEquals(1, r.gaps.size)
        assertTrue(certain(r).isEmpty())
    }

    @Test
    fun threeIdenticalOkMessagesCloseTogetherShiftedBackAreNeverCertain() {
        val filed = (0 until 3).map { msg(start.plusMinutes(it * 2L), a, "ok") }
        val shifted = filed.map { msg(it.timestamp.minusMinutes(330), it.sender, it.body) }
        val r = find(shifted, rows(filed), baselineOf(filed))
        assertTrue(certain(r).isEmpty())
    }

    @Test
    fun tinyChatsShiftedEitherWayByUpTo26HoursAreNeverCertain() {
        val rnd = Random(4242L)
        repeat(500) { round ->
            val n = 1 + rnd.nextInt(5)
            val filed = (0 until n).map { i ->
                msg(start.plusDays(3).plusMinutes(i * (1L + rnd.nextInt(9))), if (rnd.nextBoolean()) a else b, listOf("ok", "yes", "text $round-$i").random(rnd))
            }.sortedBy { it.timestampIso }
            val seen = HashMap<String, Int>()
            val numbered = filed.map { m ->
                val k = m.timestampIso.take(16) + m.sender + m.body
                val occ = (seen[k] ?: 0) + 1
                seen[k] = occ
                msg(m.timestamp, m.sender, m.body, occ)
            }
            val d = (rnd.nextInt(209) - 104) * 15L
            val export = numbered.map { msg(it.timestamp.plusMinutes(d), it.sender, it.body, it.occurrence) }
            val r = find(export, rows(numbered), baselineOf(numbered))
            assertTrue("round $round shift $d: ${certain(r).size} filed message(s) offered as missing", certain(r).isEmpty())
        }
    }

    @Test
    fun twentyScatteredDeletionsInATenThousandRowChatLeaveARealGapCertain() {
        val filed = chatOf(10_000, stepMin = 97)
        val deleted = (1..20).map { it * 500 }.toSet()
        val kept = filed.filterIndexed { i, _ -> i !in deleted }
        val far = msg(filed[5250].timestamp.plusMinutes(3), a, "a real missing message")
        val r = find((kept + far).sortedBy { it.timestampIso }, rows(filed), baselineOf(filed))
        assertFalse("20 deletions in 10,000 rows is not drift", r.drifted)
        assertEquals(listOf(GapKind.BETWEEN), r.gaps.map { it.kind })
    }

    private fun swapDayAndMonth(m: ParsedMessage): ParsedMessage {
        val t = m.timestamp
        return if (t.dayOfMonth <= 12) msg(t.withDayOfMonth(1).withMonth(t.dayOfMonth).withDayOfMonth(t.monthValue), m.sender, m.body, m.occurrence) else m
    }

    @Test
    fun anExportWithDayAndMonthSwappedOffersNoFiledMessageAsCertain() {
        val filed = chatOf(700, from = LocalDateTime.of(2025, 1, 1, 8, 0), stepMin = 7 * 60)
        val r = find(filed.map { swapDayAndMonth(it) }, rows(filed), baselineOf(filed))
        assertTrue("${certain(r).size} filed message(s) offered as missing", certain(r).isEmpty())
    }

    @Test
    fun anExportWithDayAndMonthSwappedInALaterPartOfTheYearOffersNoFiledMessageAsCertain() {
        val filed = chatOf(700, from = LocalDateTime.of(2025, 6, 1, 8, 0), stepMin = 7 * 60)
        val r = find(filed.map { swapDayAndMonth(it) }, rows(filed), baselineOf(filed))
        assertTrue("${certain(r).size} filed message(s) offered as missing", certain(r).isEmpty())
    }

    private fun filedLongAndMisreadFew(count: Int): GapReport {
        // Filed correctly from a long export (1 March to 20 April, two lines a day). A later short export, all dates 1 to 12,
        // was read day-first, so a few of its lines carry day and month exchanged.
        val filed = (0 until 100).map { i -> msg(LocalDateTime.of(2025, 3, 1, 9, 0).plusHours(i * 12L), if (i % 2 == 0) a else b, "long $i") }
        val misread = listOf(0, 1, 3).take(count).map { k ->
            // Written month first: March 1, 2 and 4, read as the 3rd of January, February and April.
            val orig = filed[k * 2]
            msg(orig.timestamp.withMonth(orig.timestamp.dayOfMonth).withDayOfMonth(3), orig.sender, orig.body)
        }
        return find(misread, rows(filed), baselineOf(filed))
    }

    @Test
    fun aDayMonthSwapTogetherWithATimeShiftIsNeverCertain() {
        // Filed correctly. The export is a short file (every day 12 or lower) read in the other date order AND 5:30 off.
        val filed = (0 until 40).map { i -> msg(LocalDateTime.of(2025, 3, 1, 9, 0).plusHours(i * 5L), if (i % 2 == 0) a else b, "swap-shift $i") }
        val export = filed.map { m -> swapDayAndMonth(m).let { msg(it.timestamp.plusMinutes(330), it.sender, it.body) } }
        assertTrue(export.all { it.timestamp.dayOfMonth <= 12 })
        val r = find(export, rows(filed), baselineOf(filed))
        assertTrue(certain(r).isEmpty())
    }

    @Test
    fun aDayMonthSwapTogetherWithATimeShiftTheOtherWayIsNeverCertain() {
        val filed = (0 until 40).map { i -> msg(LocalDateTime.of(2025, 3, 1, 9, 0).plusHours(i * 5L), if (i % 2 == 0) a else b, "swap-shift-back $i") }
        val export = filed.map { m -> swapDayAndMonth(m).let { msg(it.timestamp.minusMinutes(210), it.sender, it.body) } }
        val r = find(export, rows(filed), baselineOf(filed))
        assertTrue(certain(r).isEmpty())
    }

    @Test
    fun anExportWithADayAboveTwelveAndNoSwapStillGetsItsRealGapsAsCertain() {
        val filed = (0 until 40).map { i -> msg(LocalDateTime.of(2025, 3, 10, 9, 0).plusHours(i * 5L), if (i % 2 == 0) a else b, "late $i") }
        val older = chatOf(10, LocalDateTime.of(2025, 2, 1, 9, 0), 61, "older")
        val missingBetween = listOf(msg(filed[10].timestamp.plusMinutes(100), a, "between"))
        val r = find(older + (filed + missingBetween).sortedBy { it.timestampIso }, rows(filed), baselineOf(filed))
        assertEquals(10, r.count(GapKind.BEFORE))
        assertEquals(1, r.count(GapKind.BETWEEN))
        assertEquals(0, r.count(GapKind.MAYBE))
    }

    @Test
    fun oneMisreadMessageIsNeverCertain() {
        val r = filedLongAndMisreadFew(1)
        assertEquals(1, r.gaps.size)
        assertTrue(certain(r).isEmpty())
    }

    @Test
    fun twoMisreadMessagesAreNeverCertain() {
        val r = filedLongAndMisreadFew(2)
        assertEquals(2, r.gaps.size)
        assertTrue(certain(r).isEmpty())
    }

    @Test
    fun threeMisreadMessagesAreNeverCertain() {
        val r = filedLongAndMisreadFew(3)
        assertEquals(3, r.gaps.size)
        assertTrue(certain(r).isEmpty())
    }

    @Test
    fun anArchiveWithMediaAndAnOlderExportWithoutItStillOffersTenOlderMessagesAsCertain() {
        val text = chatOf(40, stepMin = 120)
        val photos = (0 until 20).map { i -> msg(text[i * 2].timestamp.plusMinutes(4), a, "IMG-$i.jpg (file attached)") }
        val archive = (text + photos).sortedBy { it.timestampIso }
        // The export without media: only the text messages, plus ten genuinely older ones, days before the archive began.
        val older = chatOf(10, start.minusDays(9), 61, "older")
        val r = find(older + text, rows(archive), baselineOf(archive))
        assertEquals(10, r.count(GapKind.BEFORE))
        assertEquals(10, certain(r).size)
    }

    @Test
    fun aRepeatedShortTextAtQuarterHoursCreatesNoShift() {
        val filed = (0 until 40).map { msg(start.plusMinutes(it * 15L), if (it % 2 == 0) a else b, "ok") }
        // The same chat, one export later, shifted by 45 minutes: the single text "ok" fits many shifts, so none is proven.
        val shifted = filed.map { msg(it.timestamp.plusMinutes(45), it.sender, it.body) }
        val r = find(shifted, rows(filed), baselineOf(filed))
        assertTrue(r.shiftsMinutes.isEmpty())
        assertTrue(certain(r).isEmpty())
    }

    @Test
    fun identicalCopiesAreNeverCertain() {
        val filed = chatOf(30)
        // The archive holds one "ok" at 09:00 and none for the second copy: copies cannot be told apart by time.
        val base = filed.toMutableList()
        val ok1 = msg(start.minusDays(3), a, "ok", 1)
        val ok2 = msg(start.minusDays(3), a, "ok", 2)
        val archive = rows(filed) + rowOf(ok1)
        val r = find(base + ok1 + ok2, archive, baselineOf(filed))
        assertEquals(1, r.gaps.size)
        assertEquals(GapKind.MAYBE, r.gaps[0].kind)
        assertEquals(2, r.gaps[0].message.occurrence)
    }

    @Test
    fun aLegacyPairRowCoversBothCopies() {
        val filed = chatOf(30)
        val ok1 = msg(start.minusDays(3), a, "ok", 1)
        val ok2 = msg(start.minusDays(3), a, "ok", 2)
        val archive = rows(filed) + rowOf(ok1, legacy = true)
        val r = find(filed + ok1 + ok2, archive, baselineOf(filed))
        assertTrue("a legacy row stood for every copy, so neither is a gap", r.gaps.isEmpty())
    }

    @Test
    fun aMessageExactlyAtTheMarkIsNotAGap() {
        val filed = chatOf(30)
        val atMark = msg(filed.last().timestamp, a, "a different text at the very mark")
        val r = find(filed + atMark, rows(filed), baselineOf(filed))
        assertTrue(r.gaps.isEmpty())
    }

    @Test
    fun whenManyArchivedMessagesWereDeletedInWhatsAppNothingFiledIsOfferedAsCertain() {
        val filed = chatOf(100)
        // WhatsApp lost 45 of them, and the survivors keep a changed clock for a stretch of 10.
        val kept = filed.filterIndexed { i, _ -> i % 20 >= 9 }
        val export = kept.mapIndexed { i, m -> if (i in 20..29) msg(m.timestamp.plusMinutes(75), m.sender, m.body) else m }
        val r = find(export, rows(filed), baselineOf(filed))
        assertTrue(certain(r).isEmpty())
    }

    @Test
    fun deletedMessagesAloneNeverCreateAGap() {
        val filed = chatOf(100)
        val kept = filed.filterIndexed { i, _ -> i % 3 != 0 }
        val r = find(kept, rows(filed), baselineOf(filed))
        assertTrue(r.gaps.isEmpty())
    }

    // -- Scope ----------------------------------------------------------------------------------

    @Test
    fun theCutoffHidesOlderMessagesAndNothingElse() {
        val older = chatOf(10, start.minusDays(20), 61, "older")
        val filed = chatOf(40)
        val cutoff = older[4].timestampIso
        val r = find(older + filed, rows(filed), baselineOf(filed), cutoff = cutoff)
        assertEquals("the message at the cutoff stays, earlier ones go", 6, r.count(GapKind.BEFORE))
        assertTrue(r.gaps.none { it.message.timestampIso < cutoff })
    }

    @Test
    fun theLegacyChatAnEmptyArchiveAndNoBaselineOfferNothing() {
        val export = chatOf(10)
        val filed = chatOf(20, start.plusDays(2))
        assertTrue(findGaps(LEGACY_CHAT_ID, export, rows(filed), listOf(a), baselineOf(filed), null).gaps.isEmpty())
        assertTrue(find(export, emptyList(), baselineOf(filed)).gaps.isEmpty())
        assertTrue(findGaps(chat, export, rows(filed), listOf(a), null, null).gaps.isEmpty())
        assertTrue(findGaps(chat, export, rows(filed), listOf(a), "", null).gaps.isEmpty())
    }

    @Test
    fun aStoredAnswerIsReadBackAndTheRestStaysOpen() {
        val older = chatOf(4, start.minusDays(5), 61, "older")
        val filed = chatOf(30)
        val first = find(older + filed, rows(filed), baselineOf(filed))
        val answers = mapOf(first.gaps[0].hash to "skip", first.gaps[1].hash to "add")
        val second = find(older + filed, rows(filed), baselineOf(filed), answers = answers)
        assertEquals(listOf("skip", "add", null, null), second.gaps.map { it.answer })
        assertEquals(2, second.open.size)
        assertEquals(1, second.approved.size)
        assertNull(second.open[0].answer)
    }

    @Test
    fun theFingerprintOfAGapIsTheNormalMessageHash() {
        val older = listOf(msg(start.minusDays(2), a, "ok", 1), msg(start.minusDays(2), a, "ok", 2))
        val filed = chatOf(30)
        val r = find(older + filed, rows(filed), baselineOf(filed))
        val expected = older.map { computeMessageHash(chat, it.timestampIso, it.sender, it.body, it.occurrence) }
        assertEquals(expected, r.gaps.map { it.hash })
    }

    // -- A fixed-seed drift test: a filed message is never offered as missing -------------------

    private enum class Drift { NONE, SHIFT_ALL, RENAME, EDIT, DELETE, DROP_MEDIA, SHIFT_STRETCH, MIXED, SWAP }

    @Test
    fun noAlreadyFiledMessageIsEverBeforeOrBetweenUnderRandomDrift() {
        val rnd = Random(20251217L)
        var checked = 0
        var certainOffered = 0
        repeat(400) { round ->
            val n = 40 + rnd.nextInt(60)
            val drift = Drift.values()[round % Drift.values().size]
            // A whole-file day/month swap only happens when no date has a day above 12, so those chats span under 12 days.
            val gapMin = if (drift == Drift.SWAP) 5L + rnd.nextInt(20) else 5L + rnd.nextInt(300)
            val archive = (0 until n).map { i ->
                val body = if (rnd.nextInt(5) == 0) listOf("ok", "yes", "thanks", "call me").random(rnd) else "text $round-$i"
                msg(start.plusMinutes(i * gapMin + rnd.nextInt(3)), if (rnd.nextBoolean()) a else b, body)
            }.sortedBy { it.timestampIso }
            // Copies of one (minute, sender, text) are numbered, as the parser does.
            val seen = HashMap<String, Int>()
            val filed = archive.map { m ->
                val k = m.timestampIso.take(16) + m.sender + m.body
                val occ = (seen[k] ?: 0) + 1
                seen[k] = occ
                msg(m.timestamp, m.sender, m.body, occ)
            }
            var export: List<ParsedMessage> = filed
            when (drift) {
                Drift.NONE -> Unit

                Drift.SWAP -> export = filed.map { swapDayAndMonth(it) }

                Drift.SHIFT_ALL -> {
                    val d = (rnd.nextInt(104) + 1) * 15L * (if (rnd.nextBoolean()) 1 else -1)
                    export = filed.map { msg(it.timestamp.plusMinutes(d), it.sender, it.body, it.occurrence) }
                }

                Drift.RENAME -> export = filed.map { if (it.sender == b) msg(it.timestamp, "Rohan M.", it.body, it.occurrence) else it }

                Drift.EDIT -> export = filed.map { if (rnd.nextInt(4) == 0) msg(it.timestamp, it.sender, it.body + " (edited)", it.occurrence) else it }

                Drift.DELETE -> export = filed.filter { rnd.nextInt(10) >= 4 }

                Drift.DROP_MEDIA -> export = filed.filter { !it.body.startsWith("ok") }

                Drift.SHIFT_STRETCH -> {
                    val len = 3 + rnd.nextInt(8)
                    val from = rnd.nextInt(n - len)
                    val d = (rnd.nextInt(8) + 1) * 15L
                    export = filed.mapIndexed { i, m -> if (i in from until from + len) msg(m.timestamp.plusMinutes(d), m.sender, m.body, m.occurrence) else m }
                }

                Drift.MIXED -> {
                    val d = (rnd.nextInt(24) + 1) * 15L
                    export = filed.map {
                        var s = it.sender
                        var t = it.body
                        if (s == b) s = "Rohan M."
                        if (rnd.nextInt(6) == 0) t += " (edited)"
                        msg(it.timestamp.plusMinutes(d), s, t, it.occurrence)
                    }
                }
            }
            val base = baselineOf(filed)
            val rep = find(export, rows(filed), base, labels = listOf(a, b))
            // Every export message here derives from a filed one (or from a deleted one): none is new, so none may be offered as certain.
            checked += export.size
            val offered = certain(rep)
            certainOffered += offered.size
            assertTrue("round $round ($drift): ${offered.size} filed message(s) offered as missing", offered.isEmpty())
        }
        assertTrue(checked > 10_000)
        assertEquals(0, certainOffered)
    }

    @Test
    fun theSeededRunStillFindsTrulyNewOlderMessages() {
        // The counterpart: with no drift, really missing older messages are found, so the drift test above is not trivially empty.
        val rnd = Random(77L)
        repeat(50) {
            val filed = chatOf(40 + rnd.nextInt(30))
            val older = chatOf(1 + rnd.nextInt(8), start.minusDays(30), 59, "older $it")
            val r = find(older + filed, rows(filed), baselineOf(filed))
            assertEquals(older.size, r.count(GapKind.BEFORE))
        }
    }

    // -- Cost -----------------------------------------------------------------------------------

    private fun timed(label: String, block: () -> GapReport): GapReport {
        val t0 = System.nanoTime()
        val r = block()
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("UX19-TIMING $label: $ms ms, gaps=${r.gaps.size}, shifts=${r.shiftsMinutes}, budgetExhausted=${r.budgetExhausted}")
        return r
    }

    @Test
    fun theFinderIsCheapOnFortyThousandMessages() {
        val n = 40_000
        // Spread over about 8 months (a real busy chat): one message every 8 minutes on average.
        val filed = (0 until n).map { msg(start.plusMinutes(it * 8L), if (it % 3 == 0) a else b, "text $it") }
        val base = baselineOf(filed)
        val archive = rows(filed)

        val same = timed("40000 all filed") { find(filed, archive, base) }
        assertEquals(0, same.gaps.size)

        val older = (0 until 400).map { msg(start.minusDays(1).minusMinutes(it * 3L), a, "older $it") }
        val withGaps = timed("40000 filed + 400 older") { find(older + filed, archive, base) }
        assertEquals(400, withGaps.count(GapKind.BEFORE))

        val shifted = filed.map { msg(it.timestamp.plusMinutes(330), it.sender, it.body) }
        val shiftRun = timed("40000 shifted +5:30") { find(shifted, archive, base) }
        assertTrue(certain(shiftRun).isEmpty())

        // Worst case: a message in every minute, so every quarter-hour step lands on a row.
        val dense = (0 until n).map { msg(start.plusMinutes(it.toLong()), if (it % 3 == 0) a else b, "text $it") }
        val denseRows = rows(dense)
        val denseShifted = dense.map { msg(it.timestamp.plusMinutes(330), it.sender, it.body) }
        val worst = timed("40000 dense (1/min) shifted +5:30") { find(denseShifted, denseRows, baselineOf(dense)) }
        assertTrue("running out of budget must never produce a certain gap", certain(worst).isEmpty())

        val denseEdited = dense.mapIndexed { i, m -> if (i % 50 == 0) msg(m.timestamp, m.sender, m.body + " (edited)") else m }
        val denseRun = timed("40000 dense with edits") { find(denseEdited, denseRows, baselineOf(dense)) }
        assertTrue(certain(denseRun).isEmpty())
    }
}
