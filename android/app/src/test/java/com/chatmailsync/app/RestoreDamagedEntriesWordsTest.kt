package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SEC-33: the words for damaged backup entries that were left out. Named only when there are any. */
class RestoreDamagedEntriesWordsTest {

    private fun summaryWith(leftOut: Int) = restoreSummary(
        chats = 2,
        hashes = 10,
        cutoffs = 0,
        appliedSettings = emptyMap(),
        passwordSaved = true,
        providerLabels = emptyMap(),
        leftOut = leftOut,
    )

    @Test
    fun `no damaged entry is not named in the message or in the lines`() {
        assertEquals("", damagedEntriesSentence(0))
        assertFalse(summaryWith(0).notRestored.any { it.contains("damaged") })
        assertFalse(summaryWith(0).restored.any { it.contains("damaged") })
    }

    @Test
    fun `one damaged entry is named in the singular`() {
        assertEquals(" 1 damaged entry in the backup was left out.", damagedEntriesSentence(1))
        assertTrue(summaryWith(1).notRestored.contains("1 damaged entry (left out)"))
    }

    @Test
    fun `several damaged entries are named in the plural`() {
        assertEquals(" 3 damaged entries in the backup were left out.", damagedEntriesSentence(3))
        assertTrue(summaryWith(3).notRestored.contains("3 damaged entries (left out)"))
        assertFalse(summaryWith(3).notRestored.any { it.contains("1 damaged") })
    }

    @Test
    fun `the damaged line comes under what did not come back and the restored lines stay as they were`() {
        assertEquals(summaryWith(0).restored, summaryWith(3).restored)
        assertEquals(summaryWith(0).notRestored.size + 1, summaryWith(3).notRestored.size)
    }
}
