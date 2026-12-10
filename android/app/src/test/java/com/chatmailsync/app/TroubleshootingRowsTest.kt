package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UX-14: the four testing rows moved off Advanced onto a Troubleshooting
 * screen of their own. Plain JUnit: the lists are constants.
 */
class TroubleshootingRowsTest {

    private val moved = listOf("test_run", "test_connection", "sync_log", "run_setup_again")

    @Test
    fun `troubleshooting holds exactly the four moved rows in order`() {
        assertEquals(moved, TROUBLESHOOTING_ROWS.map { it.id })
        assertEquals(
            listOf("Test run", "Test connection", "Sync log", "Run setup again"),
            TROUBLESHOOTING_ROWS.map { it.title },
        )
    }

    @Test
    fun `advanced holds exactly its seven rows`() {
        assertEquals(
            listOf(
                "watched_folder",
                "auto_import",
                "watch_interval",
                "after_import",
                "check_now",
                "cutoff_date",
                "chunk_size",
            ),
            ADVANCED_SETTINGS_ROWS.map { it.id },
        )
    }

    @Test
    fun `advanced contains none of the four moved ids`() {
        val advanced = ADVANCED_SETTINGS_ROWS.map { it.id }
        for (id in moved) assertFalse("$id is still on Advanced", advanced.contains(id))
    }

    @Test
    fun `testing_tools is not a section of Advanced`() {
        assertFalse(
            "the testing_tools section is back on Advanced",
            ADVANCED_SECTIONS.any { it.id == "testing_tools" },
        )
        assertNotEquals("Testing & tools", ADVANCED_SECTIONS.lastOrNull()?.header)
    }

    @Test
    fun `no row is on two screens and none is missing`() {
        val all = BASIC_SETTINGS_ROWS.map { it.id } +
            ADVANCED_SETTINGS_ROWS.map { it.id } +
            TROUBLESHOOTING_ROWS.map { it.id }
        assertEquals("a row id is on two screens", all.size, all.toSet().size)
        // Nothing dropped: the old Advanced screen held these eleven.
        val oldAdvanced = listOf(
            "watched_folder", "auto_import", "watch_interval", "after_import", "check_now",
            "cutoff_date", "chunk_size", "test_run", "test_connection", "sync_log", "run_setup_again",
        )
        for (id in oldAdvanced) assertTrue("$id was dropped", all.contains(id))
    }

    @Test
    fun `settings main list order ends me, troubleshooting, help`() {
        val ids = BASIC_SETTINGS_ROWS.map { it.id }
        assertEquals(
            listOf("mail_account", "advanced", "theme", "backup_restore", "me", "troubleshooting", "help_about"),
            ids,
        )
        assertEquals("troubleshooting must be directly above help_about", ids.size - 2, ids.indexOf("troubleshooting"))
    }

    @Test
    fun `troubleshooting has a route, a back label and lights the Settings tab`() {
        assertEquals("Troubleshooting", backLabelForRoute("troubleshooting"))
        assertEquals("settings", tabForRoute("troubleshooting"))
        assertTrue(SETTINGS_REACHABLE_ROUTES.contains("troubleshooting"))
    }

    @Test
    fun `every reachable route resolves to a back label other than Back`() {
        for (route in SETTINGS_REACHABLE_ROUTES) {
            assertNotEquals("$route falls through to a bare Back", "Back", backLabelForRoute(route))
        }
    }

    @Test
    fun `sync log opened from troubleshooting says Troubleshooting on its back`() {
        // The syncLog route reads its back label off the previous entry, so a
        // log opened from Troubleshooting names it.
        assertEquals("Troubleshooting", backLabelForRoute("troubleshooting"))
        assertEquals("Sync log", backLabelForRoute("syncLog"))
    }

    @Test
    fun `finishing Run setup again from troubleshooting returns there, not Home`() {
        assertEquals("troubleshooting", firstRunFinishTarget("troubleshooting"))
        assertNotEquals("home", firstRunFinishTarget("troubleshooting"))
        assertEquals("home", firstRunFinishTarget(null))
    }
}
