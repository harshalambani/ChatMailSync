package com.chatmailsync.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * UX-15: every in-app Settings path in the Help answers is a link that only
 * navigates. Plain JUnit: AnnotatedString and LinkAnnotation are pure Kotlin.
 */
class HelpPathLinksTest {

    private fun repoFile(relative: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("could not locate $relative from ${File("").absolutePath}")
    }

    private fun appSources(): String {
        val dir = repoFile("app/src/main/java/com/chatmailsync/app/MainActivity.kt").parentFile
        return dir.listFiles { f -> f.name == "MainActivity.kt" || (f.name.startsWith("Nav") && f.extension == "kt") }!!
            .joinToString("\n") { it.readText() }
    }

    /** An answer with every known path (and the Android system paths) taken out. */
    private fun withoutKnownPaths(answer: String): String {
        var rest = answer
        for (path in (HELP_PATH_LINKS.keys + HELP_SYSTEM_PATHS).sortedByDescending { it.length }) {
            rest = rest.replace(path, "")
        }
        return rest
    }

    @Test
    fun `each path maps to a route a user can reach from Settings`() {
        // The table, spelled out: path text -> route.
        assertEquals(
            mapOf(
                "Settings -> Advanced -> Chunk size" to "advancedSettings",
                "Settings -> Advanced -> Watched folder" to "advancedSettings",
                "Settings -> Advanced -> Cutoff date" to "advancedSettings",
                "Settings -> Advanced" to "advancedSettings",
                "Settings -> Troubleshooting -> Sync log" to "syncLog",
                "Settings -> Troubleshooting -> \"Run setup again\"" to "troubleshooting",
                "Settings -> Backup & restore -> \"Save a backup\"" to "backupRestore",
                "Settings -> Backup & restore" to "backupRestore",
                "Settings -> Mail account" to "mailAccount",
                "Settings -> Your messages" to "me",
            ),
            HELP_PATH_LINKS,
        )
        for ((path, route) in HELP_PATH_LINKS) {
            assertTrue("$path -> $route is not in SETTINGS_REACHABLE_ROUTES", route in SETTINGS_REACHABLE_ROUTES)
        }
    }

    @Test
    fun `no Settings path in the Help text is left unlinked`() {
        for ((question, answer) in FAQ) {
            val left = withoutKnownPaths(answer)
            assertFalse("\"$question\" has an unlinked Settings path: $left", Regex("""Settings\s*(->|>|→)""").containsMatchIn(left))
            assertFalse("\"$question\" names an old Advanced path for a moved row", left.contains("Advanced -> Sync log"))
        }
    }

    @Test
    fun `every path in the table still appears in an answer`() {
        val answers = FAQ.map { it.second }
        for (path in HELP_PATH_LINKS.keys) {
            assertTrue("No answer contains \"$path\" any more, so it links to nothing.", answers.any { it.contains(path) })
        }
    }

    @Test
    fun `no link targets first_run or an action`() {
        for ((path, route) in HELP_PATH_LINKS) {
            assertNotEquals("$path must not open the first_run walkthrough", "first_run", route)
            assertFalse("$path must not name an action route ($route)", route.startsWith("first_run") || route.contains("sync_now") || route.contains("reset"))
        }
        // "Run setup again" only opens the screen that holds the row.
        assertEquals("troubleshooting", HELP_PATH_LINKS["Settings -> Troubleshooting -> \"Run setup again\""])
    }

    @Test
    fun `no link is dead`() {
        val sources = appSources()
        for (route in HELP_PATH_LINKS.values.toSet()) {
            assertTrue("$route has no composable", sources.contains("composable(\"$route\")"))
            assertNotEquals("$route has a bare Back label", "Back", backLabelForRoute(route))
        }
    }

    @Test
    fun `a path in an answer becomes a clickable annotation covering exactly the path text`() {
        val path = "Settings -> Advanced -> Cutoff date"
        val opened = mutableListOf<String>()
        val built = linkify("Yes. $path takes a day.", onOpenRoute = { opened += it }, pathColor = Color.Blue)
        assertEquals("Yes. $path takes a day.", built.text)
        val link = built.getLinkAnnotations(0, built.length).single()
        assertEquals(built.text.indexOf(path), link.start)
        assertEquals(built.text.indexOf(path) + path.length, link.end)
        val clickable = link.item as LinkAnnotation.Clickable
        assertEquals("advancedSettings", clickable.tag)
        clickable.linkInteractionListener!!.onClick(clickable)
        assertEquals(listOf("advancedSettings"), opened)
    }

    @Test
    fun `links use the theme colour and an underline`() {
        val built = linkify("See Settings -> Mail account.", pathColor = Color.Red)
        val clickable = built.getLinkAnnotations(0, built.length).single().item as LinkAnnotation.Clickable
        val style = clickable.styles!!.style!!
        assertEquals(Color.Red, style.color)
        assertEquals(TextDecoration.Underline, style.textDecoration)
    }

    @Test
    fun `the longest path wins when one is a prefix of another`() {
        val built = linkify("Use Settings -> Backup & restore -> \"Save a backup\" now.")
        val link = built.getLinkAnnotations(0, built.length).single()
        assertEquals("backupRestore", (link.item as LinkAnnotation.Clickable).tag)
        assertEquals("Settings -> Backup & restore -> \"Save a backup\"", built.text.substring(link.start, link.end))
    }

    @Test
    fun `an Android system path is not linked`() {
        val built = linkify("Stock Android: Settings -> Apps -> Chat Mail Sync.")
        assertTrue(built.getLinkAnnotations(0, built.length).isEmpty())
    }

    @Test
    fun `the url link still works next to path links`() {
        val host = FAQ_LINKS.keys.first()
        val built = linkify("Settings -> Mail account and $host")
        val kinds = built.getLinkAnnotations(0, built.length).map { it.item.javaClass.simpleName }.sorted()
        assertEquals(listOf("Clickable", "Url"), kinds)
    }

    @Test
    fun `every answer link is a path or the one url`() {
        for ((question, answer) in FAQ) {
            val built = linkify(answer)
            for (a in built.getLinkAnnotations(0, built.length)) {
                val item = a.item
                if (item is LinkAnnotation.Clickable) {
                    assertTrue("\"$question\" links to an unknown route ${item.tag}", item.tag in HELP_PATH_LINKS.values)
                } else {
                    assertNotNull(item)
                }
            }
        }
    }

    @Test
    fun `the user guide uses the same separator and the Troubleshooting paths`() {
        val guide = repoFile("docs/user-guide.md").readText()
        assertFalse("guide still shows Settings with an arrow glyph", Regex("""Settings\s*→""").containsMatchIn(guide))
        assertFalse("guide still shows Settings >", Regex("""Settings\s*>\s""").containsMatchIn(guide))
        assertTrue(guide.contains("Settings -> Troubleshooting -> Sync log"))
        assertTrue(guide.contains("Settings -> Troubleshooting -> \"Run setup again\""))
        assertFalse(guide.contains("Advanced -> Sync log"))
        assertFalse(guide.contains("Advanced -> \"Run setup again\""))
    }
}
