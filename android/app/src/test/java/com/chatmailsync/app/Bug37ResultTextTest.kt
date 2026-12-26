package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** BUG-37: the line about photos or files no message names, and the Help and guide texts that go with it. */
class Bug37ResultTextTest {

    private fun repoFile(relative: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("could not locate $relative")
    }

    private fun result(unmatched: Int): SyncStatsResult = SyncStatsResult.from(
        mapOf(
            "files_found" to 1, "files_synced" to 1, "files_skipped" to 0, "files_failed" to 0,
            "messages_parsed" to 5, "messages_synced" to 5, "messages_skipped" to 0, "messages_cutoff" to 0,
            "chats_recovered" to 0, "errors" to emptyList<String>(), "media_omitted" to listOf("big.mp4"), "stopped" to false,
        ),
    ).copy(filesUnmatched = unmatched)

    @Test
    fun theLineIsNullForZeroAndWordedForOneAndMany() {
        assertNull(unmatchedFilesLine(0))
        assertEquals("1 photo or file could not be linked to a message and is left out - see Help", unmatchedFilesLine(1))
        assertEquals("12 photos or files could not be linked to a message and are left out - see Help", unmatchedFilesLine(12))
    }

    @Test
    fun theResultTextHasTheLineRightBeforeTheTooLargeMedia() {
        val lines = result(12).format().lines()
        val at = lines.indexOf("12 photos or files could not be linked to a message and are left out - see Help")
        assertTrue(lines.toString(), at >= 0)
        assertTrue(lines[at + 1].startsWith("Media too large to email"))
        assertFalse(result(0).format().contains("could not be linked"))
    }

    @Test
    fun theNotificationHasItAndStaysQuiet() {
        val n = syncResultNotice(false, false, 5, 0, 0, filesUnmatched = 3)
        assertTrue(n.text, n.text.contains("3 photos or files could not be linked to a message and are left out - see Help"))
        assertFalse("this notice is quiet", n.alert)
        assertEquals("Sync complete \u2014 5 message(s) synced", syncResultNotice(false, false, 5, 0, 0).text)
    }

    @Test
    fun withAFailedExportTooBothLinesAreThereAndItAlerts() {
        val n = syncResultNotice(false, false, 5, 1, 0, filesUnmatched = 2)
        assertTrue(n.alert)
        assertTrue(n.text, n.text.contains(exportsKeptLine(1, 0)!!))
        assertTrue(n.text, n.text.contains("2 photos or files could not be linked"))
    }

    @Test
    fun theLineCarriesNoNames() {
        val t = unmatchedFilesLine(4)!!
        assertFalse(t.contains(".jpg"))
        assertFalse(t.contains("Meera"))
    }

    // ---- 9: the texts -----------------------------------------------------------------------------------------

    private val help get() = repoFile("app/src/main/java/com/chatmailsync/app/HelpScreen.kt").readText()
    private val guide get() = repoFile("docs/user-guide.md").readText()

    @Test
    fun theOldClaimsAreGone() {
        for (t in listOf(help, guide)) {
            assertFalse(t.contains("can't be topped up"))
            assertFalse(t.contains("only brings attachments"))
            assertFalse(t.contains("a plain .txt"))
            assertFalse(t.contains("(text only)"))
        }
        assertFalse(guide.contains("Choose **Attach Media**"))
    }

    @Test
    fun theChangedAnswersNameWhatTheyMust() {
        for (t in listOf(help, guide)) {
            assertTrue(t.contains("set to English") || t.contains("to English"))
            assertTrue(t.contains("not supported"))
            assertTrue(t.contains("Add missing messages?"))
            assertTrue(t.contains("Add them"))
            assertTrue(t.contains("Also add N that may already be filed with different wording"))
            assertTrue(t.contains("Reset (forget sync history)"))
            assertTrue(t.contains("reads as zero messages"))
            assertTrue(t.contains("<Media omitted>"))
        }
    }
}
