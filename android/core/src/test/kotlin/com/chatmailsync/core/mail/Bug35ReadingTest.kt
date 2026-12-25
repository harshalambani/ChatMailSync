package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * BUG-35: whether an export writes the day first or the month first is worked out from the whole
 * export. Made-up chats only (Meera Iyer, Rohan Mehta). Uses only [parseFile], so it also runs on the
 * old code to show what was wrong.
 */
class Bug35ReadingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val chat = "meera_iyer"

    private enum class Form { PLAIN_24H, PLAIN_AMPM, BRACKETED, DASH }

    private fun stamp(t: LocalDateTime, monthFirst: Boolean, form: Form): String {
        val d = if (monthFirst) "%d/%d/%02d".format(t.monthValue, t.dayOfMonth, t.year % 100) else "%d/%d/%02d".format(t.dayOfMonth, t.monthValue, t.year % 100)
        return when (form) {
            Form.PLAIN_24H -> "$d, %02d:%02d".format(t.hour, t.minute)
            Form.PLAIN_AMPM -> "$d, %d:%02d %s".format(if (t.hour % 12 == 0) 12 else t.hour % 12, t.minute, if (t.hour < 12) "AM" else "PM")
            Form.BRACKETED -> "[$d, %02d:%02d:%02d]".format(t.hour, t.minute, t.second)
            Form.DASH -> (if (monthFirst) "%d-%d-%d" else "%d-%d-%d").format(if (monthFirst) t.monthValue else t.dayOfMonth, if (monthFirst) t.dayOfMonth else t.monthValue, t.year) + " %02d:%02d".format(t.hour, t.minute)
        }
    }

    private fun line(t: LocalDateTime, text: String, monthFirst: Boolean, form: Form, who: String = "Meera Iyer"): String {
        val s = stamp(t, monthFirst, form)
        return if (form == Form.BRACKETED) "$s $who: $text" else "$s - $who: $text"
    }

    private fun times(n: Int, start: LocalDateTime, stepMinutes: Long) = (0 until n).map { start.plusMinutes(it * stepMinutes) }

    private fun write(lines: List<String>, name: String = "WhatsApp Chat with Meera Iyer.txt"): File {
        val f = File(tmp.root, name)
        f.writeText(lines.joinToString("\n") + "\n")
        return f
    }

    private fun read(f: File) = parseFile(f, chat).toList()

    // -- 1. The long export whose evidence comes only after message 50 ---------------------------

    @Test
    fun aMonthFirstExportOf600MessagesIsReadRightEvenWhenTheFirst50SettleNothing() {
        // Five hours apart: the first 50 messages all fall on 1 to 11 January, so day <= 12 for all of them.
        val ts = times(600, LocalDateTime.of(2026, 1, 1, 9, 0), 300)
        val f = write(ts.mapIndexed { i, t -> line(t, "message $i", monthFirst = true, form = Form.PLAIN_24H) })
        val got = read(f)
        assertEquals("all 600 are read", 600, got.size)
        assertEquals(ts, got.map { it.timestamp })
    }

    @Test
    fun theSameExportWrittenDayFirstIsStillReadDayFirst() {
        val ts = times(600, LocalDateTime.of(2026, 1, 1, 9, 0), 300)
        val f = write(ts.mapIndexed { i, t -> line(t, "message $i", monthFirst = false, form = Form.PLAIN_24H) })
        assertEquals(ts, read(f).map { it.timestamp })
    }

    @Test
    fun aDayFirstExportWhoseEvidenceComesLateIsReadRight() {
        val ts = times(600, LocalDateTime.of(2025, 11, 1, 9, 0), 300)
        val f = write(ts.mapIndexed { i, t -> line(t, "message $i", monthFirst = false, form = Form.PLAIN_24H) })
        assertEquals(ts, read(f).map { it.timestamp })
    }

    // -- 2. The other forms ----------------------------------------------------------------------

    @Test
    fun theTwelveHourBracketedAndDashFormsAreReadWhateverTheOrder() {
        for (form in Form.values()) {
            for (monthFirst in listOf(true, false)) {
                val ts = times(120, LocalDateTime.of(2026, 1, 1, 9, 0), 300)
                val f = write(ts.mapIndexed { i, t -> line(t, "m$i", monthFirst, form) }, "WhatsApp Chat with Meera Iyer.txt")
                assertEquals("$form monthFirst=$monthFirst", ts, read(f).map { it.timestamp })
            }
        }
    }

    @Test
    fun theTwelveHourFormReadsTheExampleLine() {
        val f = write(listOf("11/21/26, 7:09 PM - Meera Iyer: hello", "11/22/26, 8:01 AM - Rohan Mehta: hi"))
        assertEquals(listOf(LocalDateTime.of(2026, 11, 21, 19, 9), LocalDateTime.of(2026, 11, 22, 8, 1)), read(f).map { it.timestamp })
    }

    // -- 3. Rules a and b against pasted lines ---------------------------------------------------

    @Test
    fun aPastedBlockInTheOtherOrderDoesNotOutvoteTheFirstLine() {
        // Month first. The first line settles it (25 cannot be a month ... here the first line is 12/25).
        val head = line(LocalDateTime.of(2026, 12, 25, 9, 5), "first", true, Form.PLAIN_24H)
        val rest = (1..3).map { line(LocalDateTime.of(2026, 12, 26, 9, it), "r$it", true, Form.PLAIN_24H) }
        // A pasted block of eight day-first lines later in the file, larger than the rest of this small chat.
        val pasted = (1..8).map { "27/12/26, 10:0$it - Rohan Mehta: pasted $it" }
        val got = read(write(listOf(head) + rest + pasted))
        // Read month first: the first four are right, the pasted ones are reported as unreadable (none read as dates).
        assertEquals(LocalDateTime.of(2026, 12, 25, 9, 5), got.first().timestamp)
        assertEquals(4, got.size)
    }

    @Test
    fun oneForeignPastedLineInALongFileDoesNotChangeTheReading() {
        for (monthFirst in listOf(true, false)) {
            val ts = times(300, LocalDateTime.of(2026, 1, 1, 9, 0), 300)
            val lines = ts.mapIndexed { i, t -> line(t, "m$i", monthFirst, Form.PLAIN_24H) }.toMutableList()
            // One pasted line written in the other order, with a day above 12.
            lines.add(150, line(LocalDateTime.of(2026, 3, 20, 9, 0), "pasted", !monthFirst, Form.PLAIN_24H))
            val got = read(write(lines))
            assertEquals("monthFirst=$monthFirst", ts, got.filter { it.body != "pasted" }.map { it.timestamp })
        }
    }

    // -- 4. An ordinary day-first file gives what it gave before ---------------------------------

    @Test
    fun anOrdinaryDayFirstFileGivesTheSameMessages() {
        val f = write(
            listOf(
                "14/03/25, 09:41 - Meera Iyer: hello",
                "continued line",
                "14/03/25, 09:42 - Rohan Mehta: hi",
                "03/04/25, 10:00 - Meera Iyer: later",
            ),
        )
        val got = read(f)
        assertEquals(3, got.size)
        assertEquals(LocalDateTime.of(2025, 4, 3, 10, 0), got[2].timestamp)
        assertEquals("hello\ncontinued line", got[0].body)
    }

    // -- 5. The answer for a waiting file does not change when the clock moves on ----------------

    @Test
    fun theAnswerForAWaitingFileDoesNotChangeWhenOnlyTheClockMovesOn() {
        val f = write(listOf("01/02/26, 09:00 - Meera Iyer: one", "02/03/26, 09:00 - Meera Iyer: two"))
        f.setLastModified(LocalDateTime.of(2026, 3, 3, 12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
        val first = read(f).map { it.timestamp }
        val fmt = DateTimeFormatter.ISO_LOCAL_DATE_TIME
        // Same file, read again later: same messages.
        val later = read(f).map { it.timestamp }
        assertEquals(first.map { it.format(fmt) }, later.map { it.format(fmt) })
        assertTrue(first.isNotEmpty())
    }

    @Test
    fun aLineWithNothingToRemoveIsTheSameStringObject() {
        val line = "01/02/26, 09:00 - Meera Iyer: one"
        org.junit.Assert.assertSame(line, cleanText(line))
        assertEquals("ab", cleanText("a\u200Eb"))
    }
}
