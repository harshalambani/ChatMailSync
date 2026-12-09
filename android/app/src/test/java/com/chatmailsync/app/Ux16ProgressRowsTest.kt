package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** UX-16: which row carries the percent on the Sync progress screen. */
class Ux16ProgressRowsTest {
    @Test
    fun `the percent goes on the overall row when there is one`() {
        val r = chooseProgressRows("Overall: 849 / 3434 messages, chat 1 of 4")
        assertEquals("overall", r.percentRow)
        assertTrue(r.showOverall)
    }

    @Test
    fun `the percent stays on the text row when there is no overall line`() {
        val r = chooseProgressRows("")
        assertEquals("text", r.percentRow)
        assertFalse(r.showOverall)
    }

    @Test
    fun `the worker publishes the overall line under its own key and leaves the text key alone`() {
        assertEquals("progress_overall", SyncWorker.KEY_PROGRESS_OVERALL)
        assertEquals("progress_text", SyncWorker.KEY_PROGRESS_TEXT)
    }
}
