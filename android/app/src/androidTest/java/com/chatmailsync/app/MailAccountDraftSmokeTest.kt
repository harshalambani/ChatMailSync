package com.chatmailsync.app

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chatmailsync.app.AppScreenSupport.has
import com.chatmailsync.app.AppScreenSupport.hop
import com.chatmailsync.app.AppScreenSupport.openTab
import com.chatmailsync.app.AppScreenSupport.waitForText
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * BUG-33: an address typed on the Mail account screen but never saved must not show up on Home or in
 * Settings, and is gone when the screen is opened again. Fresh state: no account, no credentials. Nothing
 * is saved and "Save & connect" is never tapped. Synthetic address.
 *
 * On the old code every keypress went into the shared state, so Home's "Not connected" row became
 * "Connected as ..." and the field kept the typed text when reopened: those steps fail there.
 */
@RunWith(AndroidJUnit4::class)
class MailAccountDraftSmokeTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun setUp() {
        AppScreenSupport.clearInbox()
        AppScreenSupport.prefs(firstRunDone = true)
    }

    @After
    fun tearDown() {
        scenario?.close()
        AppScreenSupport.clearInbox()
        AppScreenSupport.prefs(firstRunDone = true, dryRun = false)
    }

    private fun back() {
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    }

    @Test
    fun aTypedButUnsavedAddressIsShownNowhere() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        rule.waitForText("PRIVATE MAIL ARCHIVE")
        rule.waitForText("Not connected")

        rule.openTab("Settings")
        rule.waitForText("Theme")
        rule.hop("Mail account", leaves = "Theme", arrives = "Set up again, step by step")
        rule.onNode(hasSetTextAction() and hasText("Email address *")).performScrollTo().performTextInput(EMAIL)
        rule.waitForText(EMAIL)

        back()
        rule.waitForText("Theme")
        rule.waitForText("Not connected")
        assertFalse("the typed address is on Settings", rule.has(EMAIL, substring = true))

        rule.openTab("Home")
        rule.waitForText("Not connected")
        assertFalse("the typed address is on Home", rule.has(EMAIL, substring = true))

        rule.openTab("Settings")
        rule.waitForText("Theme")
        rule.hop("Mail account", leaves = "Theme", arrives = "Set up again, step by step")
        assertFalse("the typed address came back", rule.has(EMAIL, substring = true))
    }

    private companion object {
        const val EMAIL = "meera@example.com"
    }
}
