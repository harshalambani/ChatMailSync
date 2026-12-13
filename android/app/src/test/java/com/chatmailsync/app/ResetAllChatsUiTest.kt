package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResetAllChatsUiTest {
    @Test
    fun exactWordEnablesTheButton() {
        assertTrue(isResetConfirmed("RESET"))
        assertTrue(isResetConfirmed("  RESET "))
    }

    @Test
    fun anythingElseKeepsTheButtonOff() {
        assertFalse(isResetConfirmed(""))
        assertFalse(isResetConfirmed("   "))
        assertFalse(isResetConfirmed("RESE"))
        assertFalse(isResetConfirmed("RESET now"))
        assertFalse(isResetConfirmed("RESETS"))
        // Case rule: case-sensitive.
        assertFalse(isResetConfirmed("reset"))
        assertFalse(isResetConfirmed("Reset"))
    }

    @Test
    fun menuStateFollowsSyncAndChatCount() {
        assertNull(resetAllDisabledReason(3, false))
        assertEquals("A sync is running", resetAllDisabledReason(3, true))
        assertEquals("A sync is running", resetAllDisabledReason(0, true))
        assertEquals("No chats to reset", resetAllDisabledReason(0, false))
        assertFalse(resetAllMenuVisible(0))
        assertTrue(resetAllMenuVisible(1))
    }

    @Test
    fun titleAndWarningUseRealCounts() {
        assertEquals("Reset all 2 chats?", resetAllTitle(2))
        assertEquals("Reset all 1 chat?", resetAllTitle(1))
        val w = resetAllMailWarning(5, 2)
        assertTrue(w.startsWith("5 messages across 2 chats are already in your mailbox."))
        assertTrue(resetAllMailWarning(1, 1).startsWith("1 message across 1 chat is already"))
        assertFalse(w.contains("(s)"))
        assertTrue(resetAllHasMail(1))
        assertFalse(resetAllHasMail(0))
    }

    @Test
    fun noMailWordingClaimsNoMail() {
        val text = resetAllNoMailBody().joinToString(" ")
        assertTrue(text.contains("Nothing has been archived yet"))
        assertFalse(text.contains("already in your mailbox"))
    }

    @Test
    fun resultLines() {
        assertEquals(
            "All chats reset. Export each chat again from WhatsApp and share it to this app to rebuild it.",
            resetAllResultMessage(true, false, null),
        )
        assertTrue(resetAllResultMessage(false, true, "x").startsWith("A sync is running"))
        assertFalse(resetAllResultMessage(false, true, "x").contains("All chats reset"))
        assertEquals("Reset failed: boom", resetAllResultMessage(false, false, "boom"))
        assertTrue(resetChatResultMessage(false, true, "x").startsWith("A sync is running"))
        assertFalse(resetChatResultMessage(false, true, "x").contains("Reset complete"))
        assertTrue(resetChatResultMessage(true, false, null).startsWith("Reset complete"))
    }

    @Test
    fun noWordingNamesAChat() {
        val all = resetAllNoMailBody() + resetAllMailWarning(3, 2) + RESET_ALL_CONFIRM_BODY +
            resetAllResultMessage(true, false, null)
        for (t in all) {
            assertFalse(t.contains("Meera") || t.contains("Rohan"))
        }
    }
}
