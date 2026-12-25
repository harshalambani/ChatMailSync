package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * BUG-39: source guard. A screen must not read a preview on the thread that draws it: neither the home nor the queue screen
 * takes a function from a name to a String for it, and the core's previewText( is asked only by the reading function
 * (PreviewReader.kt) and by the importer, which already runs off the main thread.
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
    fun theCoresPreviewTextIsCalledOnlyFromTheReadingFunctionAndTheImporter() {
        val callers = dir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && Regex("""\.previewText\(""").containsMatchIn(it.readText()) }
            .map { it.name }.sorted().toList()
        assertEquals(listOf("ImportManager.kt", "PreviewReader.kt"), callers)
    }

    @Test
    fun bothScreensUseThePreviewReaderAndTheNavFilesOnlyHandOverTheReadingFunction() {
        for (f in listOf("HomeScreen.kt", "QueueScreen.kt")) {
            assertTrue("$f has no PreviewReader", src(f).contains("PreviewReader("))
        }
        for (f in listOf("NavHomeTab.kt", "NavOtherRoutes.kt")) {
            assertTrue(src(f).contains("readPreview = previewReadFor(context)"))
            assertFalse(src(f).contains("previewText("))
        }
    }
}
