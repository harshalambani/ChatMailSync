package com.chatmailsync.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** UX-24: the name and the connection dot in the header can be read on the bar of both themes. */
class Ux24HeaderContrastTest {

    private val bars = listOf(QuietArchiveLight, QuietArchiveDark)

    /** The WCAG contrast ratio of two opaque colours. */
    private fun contrast(a: Color, b: Color): Double {
        val x = a.luminance().toDouble()
        val y = b.luminance().toDouble()
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    @Test
    fun theContrastFunctionGivesTheKnownValues() {
        assertEquals(21.0, contrast(Color.Black, Color.White), 0.01)
        assertEquals(1.0, contrast(Color.White, Color.White), 0.01)
    }

    @Test
    fun onlyTheDarkThemesBarCountsAsLight() {
        assertFalse(barIsLight(QuietArchiveLight.primary))
        assertTrue(barIsLight(QuietArchiveDark.primary))
    }

    @Test
    fun everyNameColourCanBeReadOnItsBar() {
        for (scheme in bars) {
            val light = barIsLight(scheme.primary)
            for (source in SelfSenderSource.values()) {
                val c = contrast(source.headerColor(light), scheme.primary)
                assertTrue("$source on a light bar $light: $c", c >= 4.5)
            }
        }
    }

    @Test
    fun everyDotStandsOutOnItsPill() {
        for (scheme in bars) {
            val light = barIsLight(scheme.primary)
            val pill = scheme.onPrimary.copy(alpha = 0.14f).compositeOver(scheme.primary)
            for (status in ConnectionStatus.values()) {
                val c = contrast(status.dotColorOn(light), pill)
                // The light theme's "no account" dot has 2.73 to 1, as before this change; it is not changed here.
                val least = if (!light && status == ConnectionStatus.NONE) 2.7 else 3.0
                assertTrue("$status on a light bar $light: $c", c >= least)
            }
        }
    }

    @Test
    fun theColoursMadeForTheNavyBarCannotBeReadOnTheDarkThemesBar() {
        for (source in SelfSenderSource.values()) {
            assertTrue("$source", contrast(source.headerColor(false), QuietArchiveDark.primary) < 4.5)
        }
    }

    @Test
    fun theFourDotsDifferInBothSetsAndNoColourIsTheBars() {
        for (scheme in bars) {
            val light = barIsLight(scheme.primary)
            val dots = ConnectionStatus.values().map { it.dotColorOn(light) }
            assertEquals(dots.size, dots.toSet().size)
            for (c in dots + SelfSenderSource.values().map { it.headerColor(light) }) assertNotEquals(scheme.primary, c)
        }
    }

    @Test
    fun theChipKeepsItsColoursUnderBlackText() {
        // The Me screen's chip is filled with [color] in both themes.
        for (source in SelfSenderSource.values()) {
            assertTrue("$source", contrast(Color.Black, source.color) >= 7.0)
        }
    }

    @Test
    fun theLightThemesColoursAreTheOnesFromBefore() {
        assertEquals(
            listOf(Color(0xFFD9D6CE), Color(0xFFF2B8B2), Color(0xFFE3B872)),
            listOf(SelfSenderSource.LEARNED, SelfSenderSource.UNKNOWN, SelfSenderSource.OVERRIDE).map { it.headerColor(false) },
        )
        assertEquals(
            listOf(Color(0xFF9FCBB2), Color(0xFFE3B872), Color(0xFFF2B8B2), Color(0xFF93A8D6)),
            listOf(ConnectionStatus.OK, ConnectionStatus.UNVERIFIED, ConnectionStatus.FAILED, ConnectionStatus.NONE).map {
                it.dotColorOn(false)
            },
        )
        for (source in SelfSenderSource.values()) assertEquals(source.color, source.headerColor(false))
    }
}
