package com.chatmailsync.app

import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** BUG-39: the queue screen's preview card shows "Reading the export" and keeps its close button while the file is read. */
@RunWith(AndroidJUnit4::class)
class QueuePreviewCardTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun theCardShowsReadingWithItsCloseButtonThenTheText() {
        val gate = CountDownLatch(1)
        rule.setContent {
            QueueScreen(
                files = listOf("WhatsApp Chat with Meera Iyer.txt" to 1024L),
                readPreview = {
                    gate.await(10, TimeUnit.SECONDS)
                    "Chat with Meera Iyer"
                },
                onRemove = {},
                onImportPick = {},
                onBack = {},
            )
        }
        rule.onNodeWithText("Preview").performClick()
        rule.onNodeWithText(PreviewReader.READING).assertIsDisplayed()
        rule.onNodeWithContentDescription("Close the preview").assertIsDisplayed()
        gate.countDown()
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText("Chat with Meera Iyer").fetchSemanticsNodes().size == 1
        }
        rule.onNodeWithContentDescription("Close the preview").performClick()
        rule.onNodeWithContentDescription("Close the preview").assertDoesNotExist()
    }
}
