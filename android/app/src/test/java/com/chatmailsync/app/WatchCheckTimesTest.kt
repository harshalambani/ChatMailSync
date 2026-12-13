package com.chatmailsync.app

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UX-17: the next-check and last-checked wording. Plain JUnit on pure functions, fixed clock and
 * zone, synthetic times only.
 */
class WatchCheckTimesTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun at(day: Int, hour: Int, minute: Int): Long =
        Calendar.getInstance(utc, Locale.US).apply {
            clear()
            set(2026, Calendar.DECEMBER, day, hour, minute)
        }.timeInMillis

    private val now = at(13, 10, 0)
    private fun text(t: Long) = approxTimeText(t, now, utc, is24Hour = true, locale = Locale.US)

    @Test
    fun timesReadTodayTomorrowYesterdayOrByDate() {
        assertEquals("14:30", text(at(13, 14, 30)))
        assertEquals("14:30 tomorrow", text(at(14, 14, 30)))
        assertEquals("06:05 yesterday", text(at(12, 6, 5)))
        assertEquals("20 Dec 14:30", text(at(20, 14, 30)))
    }

    @Test
    fun twelveHourClockUsesAmPmAndTwelveForMidnightAndNoon() {
        val t = { x: Long -> approxTimeText(x, now, utc, is24Hour = false, locale = Locale.US) }
        assertEquals("2:30 pm", t(at(13, 14, 30)))
        assertEquals("12:05 am", t(at(13, 0, 5)))
        assertEquals("12:00 pm", t(at(13, 12, 0)))
    }

    @Test
    fun nextCheckIsShownAsAroundNeverAnExactPromise() {
        val s = checkIntervalSubtitle("Once a day", true, true, at(13, 14, 30), now, ::text)
        assertEquals("Once a day - next check around 14:30", s)
        assertTrue(s.contains("around"))
        assertFalse(Regex("\\bat \\d").containsMatchIn(s))
    }

    @Test
    fun aPastNextTimeReadsDueNowNeverAnOldClockTime() {
        val s = checkIntervalSubtitle("Once a day", true, true, at(13, 9, 0), now, ::text)
        assertEquals("Once a day - next check due now", s)
        assertFalse(s.contains("09:00"))
    }

    @Test
    fun autoWatchOffSaysSoAndShowsNoTime() {
        val s = checkIntervalSubtitle("Once a day", true, false, at(13, 14, 30), now, ::text)
        assertEquals("Once a day - automatic checks are off", s)
        assertFalse(s.contains("14:30"))
    }

    @Test
    fun noFolderShowsOnlyTheIntervalLabel() {
        assertEquals("Once a day", checkIntervalSubtitle("Once a day", false, true, at(13, 14, 30), now, ::text))
        assertEquals("Once a day", checkIntervalSubtitle("Once a day", false, false, null, now, ::text))
    }

    @Test
    fun noScheduledTimeShowsOnlyTheIntervalLabel() {
        assertEquals("Once a day", checkIntervalSubtitle("Once a day", true, true, null, now, ::text))
    }

    @Test
    fun workThatIsNotWaitingOrWithTheMaxValueGivesNoTime() {
        assertNull(nextCheckMillisOrNull(enqueuedOrRunning = false, nextScheduleMillis = at(13, 14, 30)))
        assertNull(nextCheckMillisOrNull(enqueuedOrRunning = true, nextScheduleMillis = Long.MAX_VALUE))
        assertNull(nextCheckMillisOrNull(enqueuedOrRunning = true, nextScheduleMillis = 0L))
        assertEquals(at(13, 14, 30), nextCheckMillisOrNull(true, at(13, 14, 30)))
    }

    @Test
    fun lastCheckedIsAbsentUntilItHasEverBeenWritten() {
        assertNull(lastCheckedLine(true, 0L, ::text))
        assertNull(lastCheckedLine(true, -5L, ::text))
    }

    @Test
    fun lastCheckedReadsInTheSameStyleAndNeedsAFolder() {
        assertEquals("Last checked 06:30", lastCheckedLine(true, at(13, 6, 30), ::text))
        assertEquals("Last checked 22:10 yesterday", lastCheckedLine(true, at(12, 22, 10), ::text))
        assertNull(lastCheckedLine(false, at(13, 6, 30), ::text))
    }

    @Test
    fun aRunThatGotPastNoFolderSetRecordsTheTimeEvenWhenTheFolderWasLost() {
        // The lost-folder path (BUG-30) still has a folder URI saved, so it is a run that counts.
        assertEquals(now, lastCheckedAfterRun(folderWasSet = true, nowMillis = now, previous = 0L))
        assertEquals(now, lastCheckedAfterRun(folderWasSet = true, nowMillis = now, previous = at(12, 6, 0)))
    }

    @Test
    fun aRunWithNoFolderSetLeavesTheLastCheckedTimeAlone() {
        assertEquals(0L, lastCheckedAfterRun(folderWasSet = false, nowMillis = now, previous = 0L))
        assertEquals(at(12, 6, 0), lastCheckedAfterRun(folderWasSet = false, nowMillis = now, previous = at(12, 6, 0)))
        assertNotNull(lastCheckedLine(true, lastCheckedAfterRun(true, now, 0L), ::text))
    }
}
