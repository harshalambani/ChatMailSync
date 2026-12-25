package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * BUG-37: photos or files of an export that no message names are counted, and the preview says so instead of
 * "No photos or files in this export.". Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class Bug37UnmatchedFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val meera = "Meera Iyer"
    private val rohan = "Rohan Mehta"

    private fun api() = CoreApi(tmp.newFolder(), { SqliteJdbcStateDb(it.absolutePath) })

    private fun chatText(vararg bodies: String): String {
        val who = listOf(meera, rohan)
        return bodies.mapIndexed { i, b -> "20/03/25, 09:%02d - %s: %s".format(i, who[i % 2], b) }.joinToString("\n") + "\n"
    }

    private fun zip(name: String = "WhatsApp Chat with Meera Iyer.zip", vararg entries: Pair<String, ByteArray>): File {
        val f = File(tmp.newFolder(), name)
        ZipOutputStream(f.outputStream()).use { z ->
            for ((n, data) in entries) {
                z.putNextEntry(ZipEntry(n))
                z.write(data)
                z.closeEntry()
            }
        }
        return f
    }

    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8)

    private fun unmatched(f: File): Int = countUnmatchedFiles(f, parseFile(f, "meera_iyer").toList())

    private fun english() = zip(
        entries = arrayOf(
            "_chat.txt" to bytes(chatText("Reached", "IMG-1.jpg (file attached)", "IMG-2.jpg (file attached)")),
            "IMG-1.jpg" to bytes("one"),
            "IMG-2.jpg" to bytes("two"),
        ),
    )

    private fun german() = zip(
        entries = arrayOf(
            "_chat.txt" to bytes(chatText("Reached", "IMG-1.jpg (Datei angeh\u00e4ngt)", "IMG-2.jpg (Datei angeh\u00e4ngt)")),
            "IMG-1.jpg" to bytes("one"),
            "IMG-2.jpg" to bytes("two"),
        ),
    )

    private fun spanish() = zip(
        entries = arrayOf(
            "_chat.txt" to bytes(chatText("Reached", "IMG-1.jpg (archivo adjunto)", "IMG-2.jpg (archivo adjunto)", "IMG-3.jpg (archivo adjunto)")),
            "IMG-1.jpg" to bytes("one"),
            "IMG-2.jpg" to bytes("two"),
            "IMG-3.jpg" to bytes("three"),
        ),
    )

    // ---- 1: the count -----------------------------------------------------------------------------------------

    @Test
    fun anEnglishZipHasNoUnmatchedFile() {
        assertEquals(0, unmatched(english()))
    }

    @Test
    fun aGermanAndASpanishZipCountTheirFiles() {
        assertEquals(2, unmatched(german()))
        assertEquals(3, unmatched(spanish()))
    }

    @Test
    fun oneLinkedAndOneNotCountsOne() {
        val f = zip(
            entries = arrayOf(
                "_chat.txt" to bytes(chatText("Reached", "IMG-1.jpg (file attached)", "IMG-2.jpg (Datei angeh\u00e4ngt)")),
                "IMG-1.jpg" to bytes("one"),
                "IMG-2.jpg" to bytes("two"),
            ),
        )
        assertEquals(1, unmatched(f))
    }

    @Test
    fun upperAndLowerCaseASubfolderAndANamedSecondTextAreNotCounted() {
        val f = zip(
            entries = arrayOf(
                "_chat.txt" to bytes(chatText("Reached", "img-1.JPG (file attached)", "notes.txt (file attached)", "IMG-3.jpg (file attached)")),
                "IMG-1.jpg" to bytes("one"),
                "notes.txt" to bytes("a second text a message names"),
                "media/IMG-3.jpg" to bytes("three"),
            ),
        )
        assertEquals(0, unmatched(f))
    }

    @Test
    fun aSecondTextNobodyNamesIsCounted() {
        val f = zip(
            entries = arrayOf(
                "_chat.txt" to bytes(chatText("Reached", "IMG-1.jpg (file attached)")),
                "IMG-1.jpg" to bytes("one"),
                "other.txt" to bytes("nobody names this"),
            ),
        )
        assertEquals(1, unmatched(f))
    }

    @Test
    fun aDotFileTheMacFolderAFolderEntryAndTheChatTextAreNeverCounted() {
        val f = zip(
            entries = arrayOf(
                "_chat.txt" to bytes(chatText("Reached", "IMG-1.jpg (Datei angeh\u00e4ngt)")),
                ".DS_Store" to bytes("x"),
                "media/.hidden" to bytes("x"),
                "__MACOSX/._IMG-1.jpg" to bytes("x"),
                "__MACOSX/media/other.jpg" to bytes("x"),
                "media/" to ByteArray(0),
            ),
        )
        assertEquals("only the German photo is left, and it is not in the zip at all", 0, unmatched(f))
        val withPhoto = zip(
            entries = arrayOf(
                "_chat.txt" to bytes(chatText("Reached", "IMG-1.jpg (Datei angeh\u00e4ngt)")),
                "IMG-1.jpg" to bytes("one"),
                ".DS_Store" to bytes("x"),
                "__MACOSX/._IMG-1.jpg" to bytes("x"),
                "media/" to ByteArray(0),
            ),
        )
        assertEquals("exactly the photo", 1, unmatched(withPhoto))
    }

    @Test
    fun aPlainTextAndABrokenZipGiveZeroAndNeverThrow() {
        val txt = File(tmp.newFolder(), "WhatsApp Chat with Meera Iyer.txt").also { it.writeText(chatText("Reached", "IMG-1.jpg (file attached)")) }
        assertEquals(0, countUnmatchedFiles(txt, parseFile(txt, "meera_iyer").toList()))
        val broken = File(tmp.newFolder(), "WhatsApp Chat with Meera Iyer.zip").also { it.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 1, 2, 3)) }
        assertEquals(0, countUnmatchedFiles(broken, emptyList()))
        assertEquals(0, countUnmatchedFiles(File(tmp.root, "not-there.zip"), emptyList()))
    }

    // ---- 2: the same answer as MediaExtractor ---------------------------------------------------------------------

    @Test
    fun aFileIsCountedExactlyWhenMediaExtractorFindsItForNoMessage() {
        // Every file has its own bytes, so the bytes say which file a message reaches.
        val files = listOf("IMG-1.jpg", "IMG-2.jpg", "media/IMG-3.JPG", "other.txt", "doc.pdf", "clip.mp4", "sub/dir/photo.png")
        val f = zip(
            entries = arrayOf(
                "_chat.txt" to bytes(chatText("Reached", "img-1.jpg (file attached)", "other.txt (file attached)", "IMG-3.jpg (file attached)", "missing.jpg (file attached)")),
            ) + files.map { it to bytes("content of $it") }.toTypedArray() + arrayOf(
                ".DS_Store" to bytes("ds"),
                "__MACOSX/._IMG-1.jpg" to bytes("mac"),
                "media/" to ByteArray(0),
            ),
        )
        val messages = parseFile(f, "meera_iyer").toList()
        val reached = HashSet<String>()
        MediaExtractor(f).use { ex ->
            for (m in messages) {
                val name = m.attachmentFilename ?: continue
                ex.resolve(name)?.let { reached.add(String(it.first, Charsets.UTF_8)) }
            }
        }
        val expected = files.count { "content of $it" !in reached }
        assertEquals("IMG-2.jpg, doc.pdf, clip.mp4, photo.png", 4, expected)
        assertEquals(expected, countUnmatchedFiles(f, messages))
    }

    // ---- 3: the preview -------------------------------------------------------------------------------------

    @Test
    fun thePreviewOfAGermanZipSaysHowManyAreNotLinkedAndAddsTheHint() {
        val a = api()
        val info = a.preview(german().path)
        assertEquals(2, info["files_unmatched"])
        assertEquals(0, info["media_count"])
        val out = a.formatPreview(info)
        val lines = out.lines()
        assertTrue(out, lines.contains("2 photos or files in this export are not linked to a message, so they would be left out."))
        assertTrue(
            out,
            lines.contains(
                "This usually means WhatsApp was not set to English. To include them, remove this file, set WhatsApp to English and export the chat again.",
            ),
        )
        // NEGATIVE: the line that says the zip holds nothing is not there.
        assertFalse(out, out.contains(PREVIEW_NO_MEDIA_LINE))
    }

    @Test
    fun theSingularLinesReadRight() {
        val f = zip(
            entries = arrayOf(
                "_chat.txt" to bytes(chatText("Reached", "IMG-1.jpg (Datei angeh\u00e4ngt)")),
                "IMG-1.jpg" to bytes("one"),
            ),
        )
        val a = api()
        val out = a.formatPreview(a.preview(f.path))
        assertTrue(out, out.lines().contains("1 photo or file in this export is not linked to a message, so it would be left out."))
        assertTrue(out, out.contains("To include it, remove this file"))
        assertFalse(out, out.contains("1 photos"))
        assertFalse(out, out.contains(PREVIEW_NO_MEDIA_LINE))
    }

    @Test
    fun theHintIsNotSaidWhenSomePhotoWasLinked() {
        val f = zip(
            entries = arrayOf(
                "_chat.txt" to bytes(chatText("Reached", "IMG-1.jpg (file attached)", "IMG-2.jpg (Datei angeh\u00e4ngt)")),
                "IMG-1.jpg" to bytes("one"),
                "IMG-2.jpg" to bytes("two"),
            ),
        )
        val a = api()
        val out = a.formatPreview(a.preview(f.path))
        assertTrue(out, out.lines().contains("1 photo or file in this export is not linked to a message, so it would be left out."))
        assertFalse("some photo was linked, so the language is not the cause to name", out.contains("WhatsApp was not set to English"))
        assertTrue(out, out.contains("1 media"))
    }

    @Test
    fun anEnglishZipAndAPlainTextHaveNoNewKeyAndNoNewLine() {
        val a = api()
        val eng = a.preview(english().path)
        assertFalse(eng.containsKey("files_unmatched"))
        val engText = a.formatPreview(eng)
        assertFalse(engText, engText.contains("not linked"))
        assertTrue(engText, engText.contains("2 media"))

        val txt = File(tmp.newFolder(), "WhatsApp Chat with Meera Iyer.txt").also { it.writeText(chatText("Reached", "Lovely view")) }
        val plain = a.preview(txt.path)
        assertFalse(plain.containsKey("files_unmatched"))
        assertEquals(
            "the same keys as before this item",
            listOf(
                "ok", "display_name", "message_count", "participant_count", "media_count", "media_omitted_count",
                "first_message_ts", "last_message_ts", "cutoff_date", "error",
            ),
            plain.keys.toList(),
        )
        assertTrue(a.formatPreview(plain).lines().contains(PREVIEW_NO_MEDIA_LINE))
    }

    @Test
    fun aZipWithOnlyTheChatTextStillSaysThereAreNoPhotosOrFiles() {
        val f = zip(entries = arrayOf("_chat.txt" to bytes(chatText("Reached", "Lovely view"))))
        val a = api()
        val info = a.preview(f.path)
        assertFalse(info.containsKey("files_unmatched"))
        assertTrue(a.formatPreview(info).lines().contains(PREVIEW_NO_MEDIA_LINE))
    }
}
