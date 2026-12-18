package com.chatmailsync.app

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chatmailsync.app.AppScreenSupport.has
import com.chatmailsync.app.AppScreenSupport.tap
import com.chatmailsync.app.AppScreenSupport.waitForText
import com.chatmailsync.app.AppScreenSupport.waitGone
import com.chatmailsync.core.mail.StateRepository
import com.chatmailsync.core.mail.extractChatInfo
import com.chatmailsync.core.mail.parseFile
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * UX-19 (2 of 2): "Add missing messages?" on the real MainActivity. Ask me later keeps the question hidden across a
 * rotation (the one saved snooze set), Home still lists the file as waiting, and with no "may already be filed"
 * messages the unticked box is not shown. Synthetic data, placeholder names. Runs in CI only.
 */
@RunWith(AndroidJUnit4::class)
class GapQuestionRotationUiTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private companion object {
        const val SEEDED_FILE = "WhatsApp Chat with Tara Deshpande.txt"
        val SEEDED_ID: String = extractChatInfo(SEEDED_FILE).chatId
    }

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        AppScreenSupport.clearInbox()
        // A crashed earlier run must not poison this one.
        removeSeededChat()
        seedChatWithOlderMessagesInTheExport()
    }

    @After
    fun tearDown() {
        scenario?.let { AppScreenSupport.unrotate(it) }
        scenario?.close()
        AppScreenSupport.clearInbox()
        removeSeededChat()
        AppScreenSupport.prefs(firstRunDone = true)
        // Nothing may stay in the app's state DB for the next test class (a leftover chat shows as a second list row).
        assertNull("the seeded chat was left behind", repo().getChat(SEEDED_ID))
    }

    private fun repo(): StateRepository {
        val db = ChatMailApplication.core(AppScreenSupport.context).paths.stateDbPath
        return StateRepository { AndroidStateDb(db) }.also { it.initDb() }
    }

    /** Also clears the chat's runs, message hashes and gap answers. */
    private fun removeSeededChat() = repo().deleteChat(SEEDED_ID)

    private fun line(day: Int, who: String, text: String) = "%02d/03/24, 09:00 - %s: %s".format(day, who, text)

    /** The archive holds days 20 to 22; the export now waiting also holds days 5 and 8 (before) and nothing similar. */
    private fun seedChatWithOlderMessagesInTheExport() {
        val name = SEEDED_FILE
        val id = SEEDED_ID
        val inbox = ChatMailApplication.inboxDir(AppScreenSupport.context)
        val later = listOf(20, 21, 22).joinToString("\n") { line(it, "Tara Deshpande", "Gap check later $it") } + "\n"
        val older = listOf(5, 8).joinToString("\n") { line(it, "Tara Deshpande", "Gap check older $it") } + "\n"
        val archived = File(inbox, "seed.txt")
        archived.writeText(later)

        val repo = repo()
        repo.upsertChat(id, "Tara Deshpande", name)
        val run = repo.startSyncRun(id)
        val entries = parseFile(archived, id).toList().map {
            StateRepository.HashEntry(
                StateRepository.computeMessageHash(id, it.timestampIso, it.sender, it.body, it.occurrence),
                id,
                it.timestampIso,
                run,
            )
        }
        repo.insertMessageHashes(entries)
        repo.completeSyncRun(run, "2024-03-22T09:00:00", null, entries.size, entries.size, 0, 0)
        archived.delete()
        File(inbox, name).writeText(older + later)
    }

    @Test
    fun theQuestionShowsItsCountsWithoutTheMaybeBox() {
        AppScreenSupport.prefs(firstRunDone = true)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitForText(GAP_DIALOG_TITLE)
        rule.waitForText(GAP_BEFORE_LABEL, substring = true)
        rule.waitForText(GAP_BUTTON_ADD)
        rule.waitForText(GAP_BUTTON_SKIP)
        rule.waitForText(GAP_BUTTON_LATER)
        // NEGATIVE: nothing may already be filed, so the unticked box is not offered.
        assertFalse(rule.has("Also add", substring = true))
    }

    @Test
    fun askMeLaterStaysSnoozedAcrossARotationAndHomeKeepsTheRow() {
        AppScreenSupport.prefs(firstRunDone = true)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitForText(GAP_DIALOG_TITLE)
        rule.tap(GAP_BUTTON_LATER)
        rule.waitGone(GAP_DIALOG_TITLE)
        rule.waitForText(WAITING_ROW_TEXT)

        AppScreenSupport.rotate(scenario!!, rule)

        rule.waitForText(WAITING_ROW_TEXT)
        // NEGATIVE: the snooze survived, so the question is not asked again.
        assertFalse("the snoozed gap question came back after a rotation", rule.has(GAP_DIALOG_TITLE))
    }
}
