package com.chatmailsync.app

import com.chatmailsync.core.mail.UnreadableDates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** BUG-35: what the result, the notification and the source say about messages whose date cannot be read. */
class Bug35ResultTextTest {

    private val cannotBeRead = "see \"Cannot be read\" on Home"

    @Test
    fun oneExportMovedToCannotBeRead() {
        assertEquals(
            "370 of 600 messages could not be read. The export was kept: $cannotBeRead.",
            unreadableDatesLine(UnreadableDates(370, 600, 1, 0)),
        )
    }

    @Test
    fun theWordFollowsTheTotalSoItIsAlwaysMessages() {
        assertEquals(
            "1 of 600 messages could not be read. The export was kept: $cannotBeRead.",
            unreadableDatesLine(UnreadableDates(1, 600, 1, 0)),
        )
    }

    @Test
    fun twoExportsAreSummed() {
        assertEquals(
            "400 of 800 messages could not be read. 2 exports were kept: $cannotBeRead.",
            unreadableDatesLine(UnreadableDates(400, 800, 2, 0)),
        )
    }

    @Test
    fun anExportKeptInTheQueueBecauseOfOpenQuestions() {
        assertEquals(
            "370 of 600 messages could not be read. The export was kept in the queue.",
            unreadableDatesLine(UnreadableDates(370, 600, 1, 1)),
        )
    }

    @Test
    fun aTestRunGivesOnlyTheFirstSentence() {
        assertEquals("370 of 600 messages could not be read.", unreadableDatesLine(UnreadableDates(370, 600, 1, 1), dryRun = true))
    }

    @Test
    fun nothingUnreadableMeansNoLine() {
        assertNull(unreadableDatesLine(UnreadableDates.NONE))
    }

    @Test
    fun bothPartsAreJoinedWithoutAStrayFullStop() {
        val text = syncNotificationText("Sync complete", 230, 1, 0, UnreadableDates(370, 600, 1, 0))
        assertTrue(text, !text.contains(".;"))
        val kept = text.indexOf("kept")
        assertTrue(text, text.indexOf("370 of 600 messages") > kept)
        assertTrue(text, text.endsWith("\"Cannot be read\" on Home."))
    }

    @Test
    fun theNotificationCarriesItAndAlerts() {
        val n = syncResultNotice(false, false, 230, 0, 0, UnreadableDates(370, 600, 1, 0))
        assertTrue(n.text.contains("370 of 600 messages could not be read."))
        assertTrue(n.alert)
        assertFalse(syncResultNotice(false, false, 230, 0).alert)
        assertEquals("Sync complete \u2014 230 message(s) synced", syncResultNotice(false, false, 230, 0).text)
    }

    @Test
    fun noChatNameOrFileNameIsInTheLine() {
        val line = unreadableDatesLine(UnreadableDates(3, 10, 1, 0))!!
        assertFalse(line.contains("Meera") || line.contains(".txt"))
    }

    @Test
    fun applicationSetsTheRegionProviderOnceInOnCreateAndTheCoreDoesNotReadTheLocale() {
        val app = java.io.File(appMainSourceDir(), "ChatMailApplication.kt").readText()
        assertTrue(app.substringAfter("override fun onCreate()").substringBefore("private fun removeDead").contains("DateOrderRegion.provider = { dateOrderOf(Locale.getDefault()) }"))
        assertEquals(1, Regex("""DateOrderRegion\.provider\s*=""").findAll(app).count())
        // Only the application sets it: no other file of the app does.
        val others = appMainSourceDir().walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "ChatMailApplication.kt" }.toList()
        assertTrue(others.none { it.readText().contains("DateOrderRegion.provider") })
    }
}
