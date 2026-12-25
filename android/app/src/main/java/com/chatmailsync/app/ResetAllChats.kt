package com.chatmailsync.app

// UX-18: the pure parts of the "Reset all chats" flow (wording, the typed
// confirmation rule, the menu state), kept out of the composables so they can
// be unit tested without a device. None of the text names a chat.

const val RESET_ALL_CONFIRM_WORD = "RESET"

const val SYNC_RUNNING_LABEL = "A sync is running"

/**
 * The typed confirmation. Case rule: CASE-SENSITIVE, after trimming
 * surrounding whitespace. "RESET" enables the button; "reset", "Reset",
 * "RESE" and "RESET now" do not. Typing the word in capitals is the
 * deliberate act; a phone keyboard that auto-capitalises still gets there.
 */
fun isResetConfirmed(typed: String): Boolean = typed.trim() == RESET_ALL_CONFIRM_WORD

/** Menu item state: null when enabled, otherwise the reason it is off. */
fun resetAllDisabledReason(chatCount: Int, syncRunning: Boolean): String? = when {
    syncRunning -> SYNC_RUNNING_LABEL
    chatCount == 0 -> "No chats to reset"
    else -> null
}

/** Whether the menu item is shown at all: hidden when there are no chats. */
fun resetAllMenuVisible(chatCount: Int): Boolean = chatCount > 0

fun resetAllTitle(chatCount: Int): String = "Reset all ${plural(chatCount, "chat")}?"

/** True when the first dialog is the "mail already archived" version. */
fun resetAllHasMail(archivedCount: Int): Boolean = archivedCount > 0

fun resetAllNoMailBody(): List<String> = listOf(
    "This clears what the app remembers about every chat. Nothing has been " +
        "archived yet, so no duplicate mail can result.",
    "A new mail thread is created the next time each chat is synced.",
)

fun resetAllMailWarning(archivedCount: Int, chatCount: Int): String = "${plural(archivedCount, "message")} across ${plural(chatCount, "chat")} " +
    "${if (archivedCount == 1) "is" else "are"} already in your mailbox. " +
    "Resetting makes the app forget it sent " +
    "${if (archivedCount == 1) "it" else "them"}, so the next sync files " +
    "a second copy of every one. This app can never delete mail - only you can."

const val RESET_ALL_CONFIRM_BODY =
    "Confirm reset of all chats. No mail is sent now. " +
        "You will need to export each chat again from WhatsApp."

const val RESET_ALL_TYPE_LABEL = "Type RESET to confirm"

fun resetAllResultMessage(ok: Boolean, syncRunning: Boolean, error: String?): String = when {
    ok -> "All chats reset. Export each chat again from WhatsApp and share it to this app to rebuild it."
    syncRunning -> "$SYNC_RUNNING_LABEL. Wait for it to finish, or stop it, then try again."
    else -> "Reset failed: $error"
}

/** The per-chat Reset result, now aware of the sync guard. */
fun resetChatResultMessage(ok: Boolean, syncRunning: Boolean, error: String?): String = if (syncRunning) "$SYNC_RUNNING_LABEL. Wait for it to finish, or stop it, then try again." else resetResultMessage(ok, error)

/** BUG-34: what a refused or failed "Delete from list" says; a running sync reads the same as for Reset. */
fun deleteChatFailureMessage(syncRunning: Boolean, error: String?): String = if (syncRunning) "$SYNC_RUNNING_LABEL. Wait for it to finish, or stop it, then try again." else "Delete failed: $error"
