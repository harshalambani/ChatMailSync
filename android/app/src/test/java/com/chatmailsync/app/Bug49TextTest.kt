package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** BUG-49: the question and its texts also fit a message filed at another time, and the app says what it stores. */
class Bug49TextTest {

    private fun repoFile(path: String): File = generateSequence(File("").absoluteFile) { it.parentFile }
        .flatMap { sequenceOf(File(it, path), File(it, "android/$path")) }
        .first { it.isFile }

    private val help get() = repoFile("app/src/main/java/com/chatmailsync/app/HelpScreen.kt").readText().replace("\\\"", "\"")
    private val guide get() = repoFile("docs/user-guide.md").readText()

    @Test
    fun theFourTexts() {
        assertEquals("Also add 2 that may already be filed", maybeBoxLabel(2))
        assertEquals("Open Chat Mail Sync to choose whether to add messages it has not filed.", GAP_NOTICE_TEXT)
        assertEquals("Skipped messages: 2", skippedGapsLabel(2))
        assertTrue(appMainSources().contains("has messages in its export that the app has not added to your mailbox."))
    }

    @Test
    fun noneOfTheOldWordsIsLeft() {
        assertFalse(maybeBoxLabel(2).contains("with different wording"))
        for (t in listOf(appMainSources().replace("\\\"", "\""), help, guide)) {
            assertFalse(t.contains("may already be filed with different wording"))
            assertFalse(t.contains("may already be filed under different wording"))
            assertFalse(t.contains("Skipped older messages"))
            assertFalse(t.contains("older messages it never filed"))
            assertFalse(t.contains("has older messages in its export"))
        }
    }

    @Test
    fun helpAndGuideQuoteTheNewBoxAndButton() {
        for (t in listOf(help, guide)) {
            assertTrue(t.contains("Also add N that may already be filed\""))
            assertTrue(t.contains("Skipped messages: N"))
            assertTrue(t.contains("time zone change"))
            assertTrue(t.contains("New messages in an export go out as usual, unless one may already be filed (see below)."))
        }
    }

    @Test
    fun theAppSaysThatEachSyncsOffsetIsKept() {
        // The screen builds its sentences from string parts and the page wraps them, so both are joined first.
        val screen = repoFile("app/src/main/java/com/chatmailsync/app/PrivacyScreen.kt").readText()
            .replace(Regex("\"\\s*\\+\\s*\""), "")
        val page = repoFile("docs/privacy.html").readText().replace(Regex("\\s+"), " ")
        for (t in listOf(screen, page)) {
            assertTrue(t.contains("the history of sync runs (times, counts, the phone's GMT offset at each sync and any error text)"))
            assertTrue(t.contains("a one-way hash of each message you chose to add or to skip"))
            assertTrue(t.contains("Last updated: December 30, 2026"))
            assertTrue(t.contains("now names the phone's GMT offset at each sync"))
            assertFalse(t.contains("(times, counts and any error text)"))
            assertFalse(t.contains("each older message you chose"))
        }
    }
}
