package com.chatmailsync.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** UX-25: the amber backup label follows the theme chosen in the app, whatever the phone is set to. */
@RunWith(AndroidJUnit4::class)
class AmberPillColorsTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun theLabelFollowsTheThemeGivenToTheApp() {
        var dark: Pair<Color, Color>? = null
        var light: Pair<Color, Color>? = null
        rule.setContent {
            ChatMailTheme(darkTheme = true) { dark = AmberPillColors() }
            ChatMailTheme(darkTheme = false) { light = AmberPillColors() }
        }
        rule.waitForIdle()
        assertEquals(Color(0xFF5C4300) to Color(0xFFF7E4B8), dark)
        assertEquals(Color(0xFFF7E4B8) to Color(0xFF4A3200), light)
    }
}
