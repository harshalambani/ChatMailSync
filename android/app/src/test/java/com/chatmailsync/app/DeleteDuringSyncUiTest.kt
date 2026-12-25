package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** BUG-34: "Delete from list" follows the sync guard that Reset has had since UX-18. */
class DeleteDuringSyncUiTest {

    @Test
    fun aRunningSyncReadsLikeResetAndNotLikeAFailure() {
        val msg = deleteChatFailureMessage(true, "A sync is running. Wait for it to finish, or stop it, then try again.")
        assertEquals(resetChatResultMessage(false, true, null), msg)
        assertFalse(msg.contains("Delete failed"))
    }

    @Test
    fun anotherErrorStillReadsDeleteFailed() {
        assertEquals("Delete failed: disk is full", deleteChatFailureMessage(false, "disk is full"))
    }

    /** What is wrong with a ChatDetailScreen.kt text; empty when it follows the guard. */
    private fun problems(source: String): List<String> {
        val out = ArrayList<String>()
        fun buttonWindow(label: String): String? {
            val at = source.indexOf(label)
            if (at < 0) return null
            return source.substring(source.lastIndexOf("Button(", at), at)
        }
        for (label in listOf("Text(\"Delete from list\")", "Text(\"Reset (forget sync history)\")")) {
            val w = buttonWindow(label)
            if (w == null) {
                out.add("$label not found")
            } else if ("enabled = !syncInProgress" !in w) {
                out.add("$label is not off while a sync runs")
            }
        }
        if ("deleteChatFailureMessage(" !in source) out.add("the delete result does not go through deleteChatFailureMessage")
        if (source.contains("\"Delete failed: \${result")) out.add("the delete result is worded in the screen")
        return out
    }

    private fun screen(): String = File(appMainSourceDir(), "ChatDetailScreen.kt").readText()

    @Test
    fun theScreenGuardsBothButtonsAndRoutesTheResultThroughTheFunction() {
        assertEquals(emptyList<String>(), problems(screen()))
    }

    @Test
    fun theGuardFailsOnTheOldText() {
        val old = screen().replace("\r\n", "\n")
            .replaceFirst("                        enabled = !syncInProgress,\n                    ) {\n                        Text(\"Delete from list\")", "                    ) {\n                        Text(\"Delete from list\")")
            .replace("deleteChatFailureMessage(result.flag(\"sync_running\"), result.str(\"error\"))", "\"Delete failed: \${result.str(\"error\")}\"")
        val found = problems(old)
        assertTrue(found.toString(), found.size >= 2)
    }
}
