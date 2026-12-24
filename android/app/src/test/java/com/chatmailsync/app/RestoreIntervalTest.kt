package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * SEC-30 (part 1): only a check interval the settings screen offers comes in from a backup (N-08 included:
 * a restore that changes the interval sets the schedule again). Made-up values only.
 */
@RunWith(RobolectricTestRunner::class)
class RestoreIntervalTest {

    private fun interval(v: Any?): Any? = validateRestoredSettings(mapOf("watch_interval_minutes" to v))["watch_interval_minutes"]

    @Test
    fun `each of the seven offered values is taken over`() {
        assertEquals(listOf(15L, 30L, 60L, 180L, 360L, 720L, 1440L), WATCH_INTERVAL_LABELS.map { it.first })
        for ((minutes, _) in WATCH_INTERVAL_LABELS) {
            assertEquals(minutes, interval(minutes))
            assertEquals(minutes, interval(minutes.toInt()))
        }
    }

    @Test
    fun `a value below the minimum becomes the minimum`() {
        for (v in listOf(0, 1, -5, 14, Long.MIN_VALUE)) assertEquals(v.toString(), AppPrefs.MIN_WATCH_INTERVAL_MINUTES, interval(v))
    }

    @Test
    fun `a value the app does not offer is left out so the phone keeps its own`() {
        for (v in listOf(16, 45, 90, 1441, 100_000, Long.MAX_VALUE, 60.5, 1.0e30)) assertNull(v.toString(), interval(v))
    }

    @Test
    fun `a text or a missing value is left out`() {
        for (v in listOf("60", "abc", "", true, null, listOf(60))) assertNull(v.toString(), interval(v))
        assertFalse(validateRestoredSettings(emptyMap()).containsKey("watch_interval_minutes"))
    }

    @Test
    fun `the schedule is set again only when the interval changed and auto-import is on`() {
        assertTrue(WatchFolderWorker.shouldRescheduleAfterRestore(60L, 30L, true))
        assertFalse("auto-import off", WatchFolderWorker.shouldRescheduleAfterRestore(60L, 30L, false))
        assertFalse("same interval", WatchFolderWorker.shouldRescheduleAfterRestore(60L, 60L, true))
        assertFalse("a failed, cancelled or already-imported restore leaves the interval as it was", WatchFolderWorker.shouldRescheduleAfterRestore(180L, 180L, true))
    }

    @Test
    fun `the reload after a restore asks that decision before it overwrites the interval`() {
        val src = appMainSources()
        val start = src.indexOf("fun reloadRestoredSettingsState()")
        assertTrue(start > 0)
        val body = src.substring(start, src.indexOf("LaunchedEffect(backup.restoreGeneration)", start))
        val decide = body.indexOf("WatchFolderWorker.shouldRescheduleAfterRestore(")
        val assign = body.indexOf("watch.watchIntervalMinutes = restored.watchIntervalMinutes")
        val enqueue = body.indexOf("WatchFolderWorker.enqueue(")
        assertTrue("the reload calls the decision", decide >= 0)
        assertTrue("the decision reads the old interval, so it comes before the assignment", decide < assign)
        assertTrue("the schedule is set after the assignment", enqueue > assign)
        assertTrue(body.contains("if (rescheduleWatch) WatchFolderWorker.enqueue("))
    }
}
