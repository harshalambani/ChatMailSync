package com.chatmailsync.app

import com.chatmailsync.core.mail.AccountedFor
import com.chatmailsync.core.mail.UnreadableDates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** UX-21: the line "All 600 messages are accounted for." in the result text, and only there. */
class AccountedLineTest {

    private fun all(n: Int) = AccountedFor(n, 1, 1)

    @Test
    fun theLineForZeroOneTwoAndSixHundred() {
        assertNull(accountedLine(all(0), stopped = false, dryRun = false))
        assertEquals("1 message is accounted for.", accountedLine(all(1), stopped = false, dryRun = false))
        assertEquals("All 2 messages are accounted for.", accountedLine(all(2), stopped = false, dryRun = false))
        assertEquals("All 600 messages are accounted for.", accountedLine(all(600), stopped = false, dryRun = false))
    }

    // NEGATIVE: each of these must give no line.
    @Test
    fun noLineForATestRunAStoppedRunNoExportOrOneOfTwoExports() {
        assertNull(accountedLine(all(600), stopped = false, dryRun = true))
        assertNull(accountedLine(all(600), stopped = true, dryRun = false))
        assertNull(accountedLine(AccountedFor.NONE, stopped = false, dryRun = false))
        assertNull(accountedLine(AccountedFor(600, 1, 2), stopped = false, dryRun = false))
    }

    private fun result(accounted: AccountedFor, unreadable: UnreadableDates = UnreadableDates.NONE, stopped: Boolean = false) =
        SyncStatsResult.from(
            mapOf(
                "files_found" to 1, "files_synced" to 1, "files_skipped" to 0, "files_failed" to 0,
                "messages_parsed" to 600, "messages_synced" to 52, "messages_skipped" to 548, "stopped" to stopped,
            ),
        ).copy(accounted = accounted, unreadableDates = unreadable)

    @Test
    fun theLineStandsDirectlyUnderTheMessagesLine() {
        val lines = result(all(600)).format().lines()
        assertEquals(
            listOf(
                "Done",
                "Files   : found=1  synced=1  skipped=0  failed=0",
                "Messages: parsed=600  synced=52  skipped=548",
                "All 600 messages are accounted for.",
            ),
            lines,
        )
    }

    @Test
    fun theLineIsNeverTogetherWithTheUnreadableDatesWarning() {
        val text = result(all(600), UnreadableDates(370, 600, 1, 0)).format()
        assertTrue(text.startsWith("370 of 600 messages could not be read."))
        assertFalse(text.contains("accounted for"))
    }

    @Test
    fun aStoppedOrPartlyAccountedResultHasNoLine() {
        assertFalse(result(all(600), stopped = true).format().contains("accounted for"))
        assertFalse(result(AccountedFor(600, 1, 2)).format().contains("accounted for"))
    }

    @Test
    fun theLineIsNotInTheNotification() {
        val n = syncResultNotice(dryRun = false, stopped = false, messagesSynced = 52, filesFailed = 0)
        assertFalse(n.text.contains("accounted"))
        assertFalse(syncNotificationText("Sync complete", 52, 0).contains("accounted"))
        assertFalse(n.alert)
    }
}
