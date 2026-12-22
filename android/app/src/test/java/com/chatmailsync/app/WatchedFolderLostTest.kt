package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BUG-30: a watched folder that is gone, or whose saved permission is gone, must not look like
 * "nothing new". Plain JUnit: the decisions are pure functions, the worker only reads the
 * provider and posts. Synthetic values only.
 */
class WatchedFolderLostTest {

    private val tree = "content://example.provider/tree/exports"

    @Test
    fun aMissingFolderIsLost() {
        assertFalse(isWatchedFolderReadable(folderPresent = false, exists = false, canRead = false, hasReadGrant = true))
        assertFalse(isWatchedFolderReadable(folderPresent = true, exists = false, canRead = true, hasReadGrant = true))
    }

    @Test
    fun aRevokedPermissionIsLostEvenIfTheFolderStillExists() {
        assertFalse(isWatchedFolderReadable(folderPresent = true, exists = true, canRead = true, hasReadGrant = false))
        assertFalse(isWatchedFolderReadable(folderPresent = true, exists = true, canRead = false, hasReadGrant = true))
    }

    @Test
    fun aPresentReadableGrantedFolderIsNotLost() {
        assertTrue(isWatchedFolderReadable(folderPresent = true, exists = true, canRead = true, hasReadGrant = true))
    }

    @Test
    fun theGrantMustBeForThisTreeAndAllowReading() {
        assertTrue(hasPersistedReadGrant(listOf(tree to true), tree))
        assertFalse(hasPersistedReadGrant(emptyList(), tree))
        assertFalse(hasPersistedReadGrant(listOf(tree to false), tree))
        assertFalse(hasPersistedReadGrant(listOf("content://example.provider/tree/other" to true), tree))
    }

    @Test
    fun theFirstLostRunTellsTheUser() {
        val step = lostFolderStep(lost = true, alreadyNotified = false)
        assertEquals(FOLDER_LOST_TEXT, step.noticeText)
        assertTrue(step.notifiedAfter)
    }

    @Test
    fun theSameLossIsNotToldTwice() {
        val step = lostFolderStep(lost = true, alreadyNotified = true)
        assertNull(step.noticeText)
        assertTrue(step.notifiedAfter)
    }

    @Test
    fun aReadableFolderIsSilentAndClearsTheFlagSoALaterLossIsToldAgain() {
        val ok = lostFolderStep(lost = false, alreadyNotified = true)
        assertNull(ok.noticeText)
        assertFalse(ok.notifiedAfter)
        assertNotNull(lostFolderStep(lost = true, alreadyNotified = ok.notifiedAfter).noticeText)
    }

    @Test
    fun theNormalNoNewFilesPathStaysSilent() {
        val step = lostFolderStep(lost = false, alreadyNotified = false)
        assertNull(step.noticeText)
        assertFalse(step.notifiedAfter)
    }

    @Test
    fun theTextNamesTheFixAndNoFolderName() {
        assertTrue(FOLDER_LOST_TEXT.contains("Settings -> Advanced -> Watched folder"))
        assertFalse(FOLDER_LOST_TEXT.contains("content:"))
    }

    // REL-3.0.9: the notice writes the path the way Help does, "Settings -> ...". The old "Settings >" form is gone.
    @Test
    fun theNoticeUsesTheArrowFormAndNeverSettingsGreaterThan() {
        assertFalse(FOLDER_LOST_TEXT.contains("Settings >"))
        assertTrue(FOLDER_LOST_TEXT.contains("Settings -> Advanced -> Watched folder"))
    }
}
