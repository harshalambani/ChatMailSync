package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BUG-39: source guard. A screen must not read a preview on the thread that draws it: neither the home nor the queue screen
 * takes a function from a name to a String for the click, and the core's previewText( is asked only inside the reading
 * functions the two routes hand to the preview reader, and by the importer, which already runs off the main thread.
 */
class PreviewOffMainSourceTest {

    private val dir = appMainSourceDir()
    private fun src(name: String) = File(dir, name).readText()

    @Test
    fun noScreenHasAPreviewFunctionThatGivesBackAString() {
        val shape = Regex("""[Pp]review\w*\s*:\s*\(String\)\s*->\s*String""")
        for (f in listOf("HomeScreen.kt", "QueueScreen.kt")) {
            assertFalse("$f takes a (String) -> String for the preview", shape.containsMatchIn(src(f)))
            assertFalse("$f assigns a preview from a call on the click", Regex("""previewText\s*=\s*\w+\(""").containsMatchIn(src(f)))
        }
    }

    @Test
    fun theCoresPreviewTextIsCalledOnlyFromTheReadingFunctionsAndTheImporter() {
        val call = Regex("""\.previewText\(""")
        val callers = dir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && call.containsMatchIn(it.readText()) }
            .map { it.name }.sorted().toList()
        assertEquals(listOf("ImportManager.kt", "NavHomeTab.kt", "NavOtherRoutes.kt"), callers)
        for (f in listOf("NavHomeTab.kt", "NavOtherRoutes.kt")) {
            assertEquals("$f calls previewText once", 1, call.findAll(src(f)).count())
            assertTrue("$f calls previewText outside the reading function", Regex("""readPreview\s*=\s*\{[^}]*\.previewText\(""").containsMatchIn(src(f)))
        }
    }

    @Test
    fun bothScreensUseThePreviewReader() {
        for (f in listOf("HomeScreen.kt", "QueueScreen.kt")) {
            assertTrue("$f has no PreviewReader", src(f).contains("PreviewReader("))
        }
    }
}
