package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** UX-25: the backup label follows the app's theme, and "Ask again" asks at once. */
class Ux25Test {
    @Test
    fun onlyTheThemeAndMainActivityAskForThePhonesDarkSetting() {
        val sources = appMainSourceDir().walkTopDown().filter { it.extension == "kt" }
        val asking = sources.filter { "isSystemInDarkTheme" in it.readText() }.map { it.name }.sorted().toList()
        assertEquals(listOf("ChatMailTheme.kt", "MainActivity.kt"), asking)
    }

    private fun click(result: Map<String, Any?>): List<String> {
        val did = mutableListOf<String>()
        askGapsAgain(
            clear = {
                did += "clear"
                result
            },
            recount = { did += "count" },
            ask = { did += "ask" },
        )
        return did
    }

    @Test
    fun askAgainClearsCountsAndThenAsks() {
        assertEquals(listOf("clear", "count", "ask"), click(mapOf("ok" to true, "cleared" to 2)))
    }

    @Test
    fun nothingClearedAsksNothing() {
        assertEquals(listOf("clear", "count"), click(mapOf("ok" to false, "sync_running" to true, "cleared" to 0)))
        assertEquals(listOf("clear", "count"), click(mapOf("ok" to true, "cleared" to 0)))
        assertEquals(listOf("clear", "count"), click(mapOf("ok" to false, "cleared" to 0, "error" to "no chat")))
    }

    @Test
    fun askAgainEndsAskMeLaterForThisChatOnly() {
        val snoozed = setOf("gap|meera_iyer", "gap|rohan_mehta", "meera_iyer|rohan_mehta")
        assertEquals(setOf("gap|rohan_mehta", "meera_iyer|rohan_mehta"), unsnoozeGap(snoozed, "meera_iyer"))
        assertEquals(snoozed, unsnoozeGap(snoozed, "anita_rao"))
    }

    @Test
    fun theChatRouteAsksAtOnce() {
        val route = File(appMainSourceDir(), "NavChatsTab.kt").readText().substringAfter("onAskGapsAgain = {").substringBefore("selfSenderSource")
        assertTrue(route.contains("link.linkSnoozed = unsnoozeGap(link.linkSnoozed, chatId)"))
        assertTrue(route.contains("link.gapTick++"))
    }

    @Test
    fun theChatPageReadsTheSkippedCountAgainAfterAnAnswer() {
        val route = File(appMainSourceDir(), "NavChatsTab.kt").readText().substringAfter("ChatDetailScreen(")
        assertTrue(route.contains("gapTick = link.gapTick,"))
        val screen = File(appMainSourceDir(), "ChatDetailScreen.kt").readText()
        val effect = Regex("""LaunchedEffect\(([^)]*)\)\s*\{\s*skippedGaps = [^\n]*skippedGapCount""").find(screen)
        assertTrue("no effect reads the skipped count", effect != null)
        assertTrue(effect!!.groupValues[1].split(",").map { it.trim() }.contains("gapTick"))
    }
}
