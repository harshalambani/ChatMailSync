package com.chatmailsync.app

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** UX-19 (2 of 2): the "Add missing messages?" question. Synthetic chats only. */
class GapQuestionsTest {

    private fun q(chat: String, before: Int = 2, between: Int = 1, maybe: Int = 0, vararg files: String) = mapOf<String, Any?>(
        "chat_id" to chat,
        "display_name" to "Meera Iyer",
        "before" to before,
        "between" to between,
        "maybe" to maybe,
        "file_names" to files.toList(),
    )

    private val a = q("meera_iyer", maybe = 3, files = arrayOf("WhatsApp Chat with Meera Iyer.txt"))
    private val b = q("rohan_mehta", files = arrayOf("WhatsApp Chat with Rohan Mehta.txt"))
    private val scope = SaverScope { true }

    private fun rotate(s: Set<String>): Set<String> = LinkSnoozeSaver.restore(with(LinkSnoozeSaver) { scope.save(s) }!!)!!

    // -- UX-22: when "Add them" can be tapped --------------------------------------------------

    @Test
    fun addThemIsActiveOnlyWhenItWouldAddSomething() {
        // before, between, maybe, ticked -> active
        val cases = listOf(
            listOf(0, 0, 0) to (false to false),
            listOf(0, 0, 3) to (false to true),
            listOf(2, 0, 0) to (true to true),
            listOf(0, 2, 3) to (true to true),
        )
        for ((n, active) in cases) {
            assertEquals("unticked $n", active.first, canAdd(n[0], n[1], n[2], ticked = false))
            assertEquals("ticked $n", active.second, canAdd(n[0], n[1], n[2], ticked = true))
        }
    }

    @Test
    fun onlyAddThemIsEverGreyedOut() {
        val main = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, "app/src/main/java/com/chatmailsync/app/MainActivity.kt") }
            .first { it.isFile }
            .readText()
        val buttons = main.substringAfter("title = { Text(GAP_DIALOG_TITLE) }").substringBefore("Text(GAP_BUTTON_SKIP) }")
        assertTrue(buttons.substringBefore("Text(GAP_BUTTON_ADD)").contains("enabled = canAdd(gBefore, gBetween, gMaybe, maybeTicked)"))
        assertFalse(buttons.substringAfter("dismissButton").contains("enabled"))
    }

    // -- What each button stores ----------------------------------------------------------------

    @Test
    fun addThemWithTheBoxUntickedNeverApprovesTheMaybeOnes() {
        assertEquals(true to false, gapAnswerArgs(GapChoice.ADD, maybeTicked = false))
    }

    @Test
    fun addThemWithTheBoxTickedApprovesEverything() {
        assertEquals(true to true, gapAnswerArgs(GapChoice.ADD, maybeTicked = true))
    }

    @Test
    fun noSkipStoresEverythingAsSkipEvenWithTheBoxTicked() {
        assertEquals(false to false, gapAnswerArgs(GapChoice.SKIP, maybeTicked = true))
        assertEquals(false to false, gapAnswerArgs(GapChoice.SKIP, maybeTicked = false))
    }

    @Test
    fun askMeLaterIsNotAChoiceSoItCannotStoreAnything() {
        assertEquals(setOf("ADD", "SKIP"), GapChoice.values().map { it.name }.toSet())
    }

    // -- The box -------------------------------------------------------------------------------

    @Test
    fun theMaybeBoxIsHiddenAtZeroAndShownAboveZero() {
        assertFalse(showMaybeBox(b))
        assertFalse(showMaybeBox(q("x", maybe = 0)))
        assertTrue(showMaybeBox(a))
        assertEquals("Also add 3 that may already be filed with different wording", maybeBoxLabel(3))
    }

    @Test
    fun aMissingCountReadsAsZero() {
        assertEquals(0, gapCount(mapOf("chat_id" to "x"), "before"))
        assertFalse(showMaybeBox(mapOf("chat_id" to "x")))
    }

    // -- Ask me later: nothing stored, survives rotation, only that chat is hidden -------------

    @Test
    fun askMeLaterHidesOnlyThatChatAndSurvivesARotation() {
        val snoozed = snoozePair(emptySet(), gapQuestionKey(a))
        val after = rotate(snoozed)
        assertEquals(snoozed, after)
        assertEquals(b, pickOpenGapQuestion(listOf(a, b), after))
        assertNull(pickOpenGapQuestion(listOf(a), after))
    }

    @Test
    fun aGapKeyNeverCollidesWithASameChatKey() {
        val link = mapOf<String, Any?>("new_chat_id" to "meera_iyer", "old_chat_id" to "o1", "file_name" to "f.txt")
        assertEquals("meera_iyer|o1", linkQuestionKey(link))
        assertEquals("gap|meera_iyer", gapQuestionKey(a))
        assertNotNull(pickOpenGapQuestion(listOf(a), setOf(linkQuestionKey(link))))
    }

    @Test
    fun theLineAboutPhotosAlreadyInTheMailboxFitsTheCount() {
        assertNull(withoutPhotoLine(0))
        assertNull(withoutPhotoLine(gapCount(a, "without_photo")))
        assertEquals(
            "1 of these is already in your mailbox, but without its photo or file. If you add it, it is filed a second time, now with it.",
            withoutPhotoLine(1),
        )
        assertEquals(
            "3 of these are already in your mailbox, but without their photos or files. If you add them, they are filed a second time, now with them.",
            withoutPhotoLine(3),
        )
    }

    @Test
    fun theSavedFormHoldsChatIdsOnly() {
        val saved = with(LinkSnoozeSaver) { scope.save(snoozePair(emptySet(), gapQuestionKey(a))) }!!
        assertEquals(listOf("gap|meera_iyer"), saved.toList())
        for (s in saved) for (bad in listOf("Meera", "Iyer", ".txt", "WhatsApp")) assertFalse(s.contains(bad))
    }

    // -- Home row ------------------------------------------------------------------------------

    @Test
    fun theHomeRowListsFilesHoldingAGapQuestion() {
        assertEquals(setOf("WhatsApp Chat with Meera Iyer.txt", "WhatsApp Chat with Rohan Mehta.txt"), gapWaitingFiles(listOf(a, b)))
        assertTrue(gapWaitingFiles(emptyList()).isEmpty())
        assertTrue(gapWaitingFiles(listOf(mapOf<String, Any?>("chat_id" to "x"))).isEmpty())
    }

    @Test
    fun reopeningFromHomeClearsOnlyThatFilesGapSnooze() {
        val snoozed = setOf("gap|meera_iyer", "gap|rohan_mehta")
        val after = reopenGapFor(snoozed, listOf(a, b), "WhatsApp Chat with Meera Iyer.txt")
        assertEquals(setOf("gap|rohan_mehta"), after)
        assertEquals(snoozed, reopenGapFor(snoozed, listOf(a, b), "Unrelated.txt"))
    }

    // -- The answer is saved only when the core says ok ----------------------------------------

    @Test
    fun aRefusedAnswerIsNotTreatedAsSaved() {
        assertTrue(saveGapAnswer({ mapOf("ok" to true) }, {}))
        assertFalse(saveGapAnswer({ mapOf("ok" to false, "sync_running" to true) }, {}))
        assertFalse(saveGapAnswer({ emptyMap() }, {}))
    }

    @Test
    fun aFailedAnswerLogsTheTypeOnly() {
        val logs = mutableListOf<String>()
        assertFalse(saveGapAnswer({ throw IllegalStateException("Meera Iyer disk full") }, { logs += it }))
        assertEquals(1, logs.size)
        assertTrue(logs[0].contains("IllegalStateException"))
        for (bad in listOf("Meera", "disk full")) assertFalse(logs[0].contains(bad))
    }

    // -- Notice and held line ------------------------------------------------------------------

    @Test
    fun aBackgroundCheckNotifiesForAGapQuestionAlone() {
        val n = heldNotice(filesHeld = 0, trigger = "scheduled", dryRun = false, filesKeptForGaps = 1)
        assertNotNull(n)
        assertEquals(GAP_NOTICE_TEXT, n!!.text)
    }

    @Test
    fun noNoticeWhenNothingIsWaitingOrForManualOrDryRun() {
        assertNull(heldNotice(0, "scheduled", false, 0))
        assertNull(heldNotice(0, "manual", false, 2))
        assertNull(heldNotice(0, "scheduled", true, 2))
    }

    @Test
    fun theOldRenameNoticeIsUnchangedAndBothKindsGetTheGenericText() {
        assertEquals(HELD_NOTICE_TEXT, heldNotice(1, "scheduled", false)!!.text)
        assertEquals(HELD_NOTICE_TEXT, heldNotice(1, "scheduled", false, 0)!!.text)
        assertEquals(HELD_AND_GAP_NOTICE_TEXT, heldNotice(1, "scheduled", false, 1)!!.text)
    }

    @Test
    fun theManualHeldLineMentionsAGapQuestionOnlyForAManualRun() {
        val line = manualHeldLine(0, "manual", false, filesKeptForGaps = 1)
        assertNotNull(line)
        assertTrue(line!!.contains(GAP_NOTICE_TEXT))
        assertNull(manualHeldLine(0, "manual", false, 0))
        assertNull(manualHeldLine(0, "manual", true, 1))
        assertNull(manualHeldLine(0, "scheduled", false, 1))
    }

    @Test
    fun theWorkerPassesTheKeptCountToBothNotices() {
        val src = java.io.File(appMainSourceDir(), "SyncWorker.kt").readText()
        assertTrue(Regex("""heldNotice\([^)]*lastSyncFilesKeptForGaps""").containsMatchIn(src))
        assertTrue(Regex("""manualHeldLine\([^)]*lastSyncFilesKeptForGaps""").containsMatchIn(src))
    }

    // -- Screen wiring (source guards) ---------------------------------------------------------

    @Test
    fun theDialogIgnoresOutsideTapsAndBackIsAskMeLater() {
        val src = appMainSources()
        val dlg = src.substringAfter("val gKey = gapQuestionKey(openGapQuestion)").substringBefore("title = { Text(GAP_DIALOG_TITLE) }")
        assertTrue(dlg.contains("dismissOnClickOutside = false"))
        assertTrue(dlg.contains("onDismissRequest = { link.linkSnoozed = snoozePair(link.linkSnoozed, gKey) }"))
    }

    @Test
    fun theDialogWaitsForAnyOtherQuestionAndForARunningSync() {
        val src = appMainSources()
        assertTrue(src.contains("if (openLinkQuestion == null && !anySyncRunning) pickOpenGapQuestion"))
    }

    @Test
    fun noSecondSaveableIsAddedForTheGapSnooze() {
        val src = appMainSources()
        assertFalse(Regex("""rememberSaveable[^\n]*[Gg]ap""").containsMatchIn(src))
        assertEquals(1, Regex("""rememberSaveable\(stateSaver = LinkSnoozeSaver\)""").findAll(src).count())
        assertFalse(src.contains("GAP_SNOOZE"))
    }

    @Test
    fun theChatPageUndoIsDisabledDuringASync() {
        val src = java.io.File(appMainSourceDir(), "ChatDetailScreen.kt").readText()
        assertTrue(src.contains("skippedGapsLabel(skippedGaps)"))
        assertTrue(src.contains("enabled = !syncInProgress"))
        assertTrue(src.contains("clearSkippedGaps"))
    }

    @Test
    fun theFailureTextMatchesTheSameChatOne() {
        assertEquals(LINK_ANSWER_FAILED_TEXT, GAP_ANSWER_FAILED_TEXT)
    }

    @Test
    fun theLabelsAreThoseApproved() {
        assertEquals("Add missing messages?", GAP_DIALOG_TITLE)
        assertEquals("Before the archive starts", GAP_BEFORE_LABEL)
        assertEquals("Missing in between", GAP_BETWEEN_LABEL)
        assertEquals("No, skip", GAP_BUTTON_SKIP)
        assertEquals("Ask me later", GAP_BUTTON_LATER)
        assertEquals("Add them", GAP_BUTTON_ADD)
        assertEquals("Skipped older messages: 4", skippedGapsLabel(4))
    }

    @Test
    fun applicationTurnsDetectionOn() {
        val src = java.io.File(appMainSourceDir(), "ChatMailApplication.kt").readText()
        assertTrue(src.contains("detectGaps = true"))
    }

    // -- The instrumented test leaves nothing behind (a leaked chat made RouteSmokeTest see two rows) ------------

    private fun gapUiTestSource(): String {
        val rel = "src/androidTest/java/com/chatmailsync/app/GapQuestionRotationUiTest.kt"
        val f = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(java.io.File(it, rel), java.io.File(it, "app/$rel")) }
            .first { it.isFile }
        return f.readText()
    }

    @Test
    fun theGapUiTestDeletesItsSeededChatBeforeAndAfterAndChecksItIsGone() {
        val src = gapUiTestSource()
        assertTrue(src.substringAfter("@Before").substringBefore("@After").contains("removeSeededChat()"))
        val after = src.substringAfter("@After").substringBefore("@Test")
        assertTrue(after.contains("removeSeededChat()"))
        assertTrue(after.contains("getChat(SEEDED_ID)"))
        assertTrue(after.contains("assertNull"))
    }

    @Test
    fun theGapUiTestSeedsANameNoOtherAndroidTestSeeds() {
        val src = gapUiTestSource()
        assertTrue(src.contains("WhatsApp Chat with Tara Deshpande.txt"))
        assertFalse(src.contains("with Meera Iyer"))
        assertFalse(src.contains("with Rohan Mehta"))
    }
}
