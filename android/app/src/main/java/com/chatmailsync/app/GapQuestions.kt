package com.chatmailsync.app

import java.io.File

/**
 * UX-19 (part 2): the "Add missing messages?" question. Pure (no Compose, no I/O) so JVM tests reach it. It works on
 * the already loaded `CoreApi.gapQuestions()` result: counts and chat ids only, never message text. A chat name is
 * shown on screen but never logged or stored here.
 */

internal const val GAP_DIALOG_TITLE = "Add missing messages?"
internal const val GAP_BEFORE_LABEL = "Before the archive starts"
internal const val GAP_BETWEEN_LABEL = "Missing in between"
internal const val GAP_BUTTON_SKIP = "No, skip"
internal const val GAP_BUTTON_LATER = "Ask me later"
internal const val GAP_BUTTON_ADD = "Add them"

/** Shown on the Chat page when older messages were left out. */
internal fun skippedGapsLabel(n: Int): String = "Skipped older messages: $n"
internal const val GAP_UNDO_TEXT = "Ask again"

/** "Ask again" also ends this chat's "Ask me later", and no other chat's. */
internal fun unsnoozeGap(snoozed: Set<String>, chatId: String): Set<String> = snoozed - gapQuestionKey(mapOf("chat_id" to chatId))

/**
 * The click on "Ask again": [clear] forgets the "No, skip" (`CoreApi.clearSkippedGaps`), [recount] reads the new
 * number, and [ask] runs only when something was forgotten (the core refuses during a sync).
 */
internal fun askGapsAgain(clear: () -> Map<String, Any?>, recount: () -> Unit, ask: () -> Unit) {
    val result = clear()
    recount()
    if (result["ok"] == true && gapCount(result, "cleared") > 0) ask()
}

/** Shown when the answer could not be saved (same wording as the same-chat question). */
internal const val GAP_ANSWER_FAILED_TEXT = "Couldn't save your answer. Please try again."

/** The "a chat is waiting" notice for an export kept for this question (a background check). */
internal const val GAP_NOTICE_TEXT = "Open Chat Mail Sync to choose whether to add older messages it never filed."

/** Both kinds of question are waiting. */
internal const val HELD_AND_GAP_NOTICE_TEXT = "Open Chat Mail Sync to answer the questions waiting for you."

/**
 * BUG-46: the line about the messages that are in the mailbox already, without their photo or file; null when there
 * is none.
 */
internal fun withoutPhotoLine(n: Int): String? = when {
    n <= 0 -> null
    n == 1 -> "1 of these is already in your mailbox, but without its photo or file. If you add it, it is filed a second time, now with it."
    else -> "$n of these are already in your mailbox, but without their photos or files. If you add them, they are filed a second time, now with them."
}

/** The "Ask me later" key of one chat's gap question. It shares the one saved snooze set with the "same chat?" pairs. */
internal fun gapQuestionKey(q: Map<String, Any?>): String = "gap|${q["chat_id"]}"

internal fun gapCount(q: Map<String, Any?>, field: String): Int = (q[field] as? Number)?.toInt() ?: 0

/** The first open gap question whose chat is not snoozed, or null. */
internal fun pickOpenGapQuestion(questions: List<Map<String, Any?>>, snoozed: Set<String>): Map<String, Any?>? = questions.firstOrNull { gapQuestionKey(it) !in snoozed }

/** The unticked box is only offered when something may already be filed. */
internal fun showMaybeBox(q: Map<String, Any?>): Boolean = gapCount(q, "maybe") > 0

internal fun maybeBoxLabel(n: Int): String = "Also add $n that may already be filed with different wording"

/** Queued file names that hold an open gap question (the Home row says "Waiting for your answer"). */
internal fun gapWaitingFiles(questions: List<Map<String, Any?>>): Set<String> = questions.flatMap { q -> (q["file_names"] as? List<*>).orEmpty().mapNotNull { (it as? String)?.let { n -> File(n).name } } }.toSet()

/** Reopening from the Home row clears the snooze of every chat that has a question in this file. */
internal fun reopenGapFor(snoozed: Set<String>, questions: List<Map<String, Any?>>, fileName: String): Set<String> {
    val keys = questions.filter { q ->
        (q["file_names"] as? List<*>).orEmpty().any { (it as? String)?.let { n -> File(n).name == File(fileName).name } == true }
    }.map { gapQuestionKey(it) }.toSet()
    return snoozed - keys
}

/** What the three buttons do. "Ask me later" (and Back) is not a choice: it stores nothing. */
internal enum class GapChoice { SKIP, ADD }

/**
 * UX-22: whether "Add them" would add anything: something certain is open, or the box for the messages that may
 * already be filed is ticked and there are some.
 */
internal fun canAdd(before: Int, between: Int, maybe: Int, ticked: Boolean): Boolean = before + between > 0 || (ticked && maybe > 0)

/** The arguments of `CoreApi.answerGaps` for a choice: (add, includeMaybe). "Add them" approves MAYBE only with the box ticked. */
internal fun gapAnswerArgs(choice: GapChoice, maybeTicked: Boolean): Pair<Boolean, Boolean> = when (choice) {
    GapChoice.SKIP -> false to false
    GapChoice.ADD -> true to maybeTicked
}

/**
 * Stores the answer for a chat through the core and says whether it worked. A refusal (a sync is running) or an
 * error leaves the question open, so it comes back; nothing is dropped.
 */
internal fun saveGapAnswer(answer: () -> Map<String, Any?>, log: (String) -> Unit = {}): Boolean = try {
    answer()["ok"] == true
} catch (e: Exception) {
    log("gap answer failed: ${e.javaClass.simpleName}")
    false
}
