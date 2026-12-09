package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D8 split Settings into a Basic screen (everyday decisions) and an
 * Advanced screen (everything else, moved one tap deeper — nothing
 * dropped). These lists are what each screen renders, so a regression
 * here is a row silently vanishing or drifting to the wrong screen.
 *
 * Plain JUnit: the lists are constants, no Compose or Robolectric needed.
 */
class SettingsRowsTest {

    @Test
    fun `basic settings holds exactly the seven rows in order`() {
        assertEquals(
            listOf("mail_account", "advanced", "theme", "backup_restore", "me", "troubleshooting", "help_about"),
            BASIC_SETTINGS_ROWS.map { it.id },
        )
    }

    @Test
    fun `advanced row sits above Help and About, not last`() {
        // Batch 5b item 1: Advanced used to be the last row, one more tap
        // past Help & About than it needed to be for something used far
        // more often than the FAQ. The regression this guards is Advanced
        // drifting back to the end of the list.
        val ids = BASIC_SETTINGS_ROWS.map { it.id }
        val advancedIndex = ids.indexOf("advanced")
        val helpIndex = ids.indexOf("help_about")
        assertTrue("advanced row is missing from BASIC_SETTINGS_ROWS", advancedIndex >= 0)
        assertTrue("advanced row must come before Help & About", advancedIndex < helpIndex)
        assertFalse(
            "advanced row must not be last",
            advancedIndex == BASIC_SETTINGS_ROWS.lastIndex,
        )
    }

    // UX-13 (9 Dec): the order is by how often a row is used. Each guard below
    // asserts the wrong order does NOT come back, with a message that says what
    // drifted.

    @Test
    fun `basic settings is not the old order`() {
        assertNotEquals(
            "Settings went back to the pre-UX-13 order (me second, advanced fifth)",
            listOf("mail_account", "me", "theme", "backup_restore", "advanced", "help_about"),
            BASIC_SETTINGS_ROWS.map { it.id },
        )
    }

    @Test
    fun `troubleshooting is directly above help`() {
        val ids = BASIC_SETTINGS_ROWS.map { it.id }
        assertEquals(
            "troubleshooting must sit directly above help_about",
            ids.indexOf("help_about") - 1,
            ids.indexOf("troubleshooting"),
        )
    }

    @Test
    fun `advanced is directly under mail account`() {
        val ids = BASIC_SETTINGS_ROWS.map { it.id }
        assertEquals("mail_account must stay first", 0, ids.indexOf("mail_account"))
        assertEquals("advanced must be at index 1, directly under Mail account", 1, ids.indexOf("advanced"))
    }

    @Test
    fun `theme comes after advanced`() {
        val ids = BASIC_SETTINGS_ROWS.map { it.id }
        assertTrue("theme must come after advanced", ids.indexOf("theme") > ids.indexOf("advanced"))
    }

    @Test
    fun `me is not in the top three and sits directly above troubleshooting`() {
        val ids = BASIC_SETTINGS_ROWS.map { it.id }
        val me = ids.indexOf("me")
        assertTrue("me row is missing", me >= 0)
        assertFalse("me must not be in the top three rows", me < 3)
        assertEquals("me must sit directly above troubleshooting", ids.indexOf("troubleshooting") - 1, me)
    }

    @Test
    fun `help is still last`() {
        assertEquals(
            "help_about must be the last row",
            "help_about",
            BASIC_SETTINGS_ROWS.last().id,
        )
    }

    @Test
    fun `basic settings does not hold any advanced-only row`() {
        val advancedIds = ADVANCED_SETTINGS_ROWS.map { it.id }.toSet()
        val basicIds = BASIC_SETTINGS_ROWS.map { it.id }.toSet()
        assertTrue(basicIds.intersect(advancedIds).isEmpty())
        // Specifically the items the task moved off Home/Settings' first
        // screen — the regression this guards is one of them quietly
        // staying behind on Basic instead of moving.
        assertFalse(basicIds.contains("watched_folder"))
        assertFalse(basicIds.contains("cutoff_date"))
        assertFalse(basicIds.contains("chunk_size"))
        assertFalse(basicIds.contains("sync_log"))
    }

    @Test
    fun `advanced settings holds its seven rows, the four testing rows are on Troubleshooting`() {
        assertEquals(
            listOf(
                "watched_folder",
                "auto_import",
                "watch_interval",
                // UX-01 regrouped these under three headers and made the two
                // loose buttons real rows (check_now, run_setup_again). Every
                // earlier id is still here -- see SettingsRowsUx01Test.
                "after_import",
                "check_now",
                "cutoff_date",
                "chunk_size",
                // UX-14 moved test_run, test_connection, sync_log and
                // run_setup_again to Troubleshooting (TROUBLESHOOTING_ROWS).
            ),
            ADVANCED_SETTINGS_ROWS.map { it.id },
        )
    }

    @Test
    fun `no row id appears on both screens`() {
        val basicIds = BASIC_SETTINGS_ROWS.map { it.id }
        val advancedIds = ADVANCED_SETTINGS_ROWS.map { it.id }
        assertTrue((basicIds + advancedIds).toSet().size == basicIds.size + advancedIds.size)
    }
}
