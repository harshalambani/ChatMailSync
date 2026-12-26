package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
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
 * BUG-37, the proof behind the new Help text, with real zips and the detection of missing messages on:
 *  (i) a chat first exported "Without media", then again "Include media": the photos come as a question about
 *      certain gaps, and "Add them" sends exactly the photos, each with its file and its caption;
 *  (ii) a chat first exported with WhatsApp in German, then in English: the photos come as "may already be filed"
 *      only; "Add them" without the box sends none, and with the box sends them with their files and nothing else.
 * If one of these fails, the Help text is wrong. Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class Bug37TopUpProofTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val chatId = "meera_iyer"
    private val base = "WhatsApp Chat with Meera Iyer"
    private val meera = "Meera Iyer"
    private val rohan = "Rohan Mehta"

    private fun line(day: Int, time: String, who: String, body: String) = "%02d/03/25, %s - %s: %s".format(day, time, who, body)

    private val photoOne = "JPEGDATA-ONE-".repeat(8).toByteArray(Charsets.UTF_8)
    private val photoTwo = "JPEGDATA-TWO-".repeat(8).toByteArray(Charsets.UTF_8)

    private fun zipOf(target: File, lines: List<String>, photos: Boolean) {
        ZipOutputStream(target.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("_chat.txt"))
            z.write((lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
            z.closeEntry()
            if (photos) {
                z.putNextEntry(ZipEntry("IMG-1.jpg"))
                z.write(photoOne)
                z.closeEntry()
                z.putNextEntry(ZipEntry("IMG-2.jpg"))
                z.write(photoTwo)
                z.closeEntry()
            }
        }
    }

    private inner class Env {
        val root: File = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val repo = newRepo(root)
        val fake = FakeMailTransport()

        fun sync() = SyncManager(repo, fake, inbox, File(root, "processed"), sleeper = { }, detectGaps = true).run()

        fun answer(includeMaybe: Boolean) = answerGaps(repo, inbox, null, chatId, add = true, includeMaybe = includeMaybe)

        fun report(): GapReport {
            val file = inbox.listFiles()!!.single()
            return gapReportFor(repo, chatId, parseFile(file, chatId).toList(), null)
        }

        fun sent() = fake.inserted.size

        /** What the emails after the first [skip] say, base64 parts decoded, one string per email. */
        fun textsAfter(skip: Int): List<String> = fake.inserted.drop(skip).map { decoded(it.bytes) }
    }

    private fun decoded(bytes: ByteArray): String {
        val raw = String(bytes, Charsets.ISO_8859_1)
        val out = StringBuilder(raw)
        Regex("(?:[A-Za-z0-9+/]{4}\\r?\\n?){8,}={0,2}").findAll(raw).forEach { m ->
            try {
                out.append('\n').append(String(java.util.Base64.getMimeDecoder().decode(m.value), Charsets.ISO_8859_1))
            } catch (_: IllegalArgumentException) {
                // not base64
            }
        }
        return out.toString()
    }

    private val reached = line(20, "09:00", meera, "Reached")
    private val lovely = line(20, "09:10", rohan, "Lovely view")
    private val later = line(22, "10:00", rohan, "Later message")

    // ---- (i) Without media, then Include media -----------------------------------------------------------------

    private fun withoutMedia() = listOf(
        reached,
        line(20, "09:05", meera, "<Media omitted>"),
        lovely,
        line(20, "09:15", rohan, "<Media omitted>"),
        later,
    )

    private fun includeMedia() = listOf(
        reached,
        line(20, "09:05", meera, "IMG-1.jpg (file attached)"),
        "First caption",
        lovely,
        line(20, "09:15", rohan, "IMG-2.jpg (file attached)"),
        "Second caption",
        later,
    )

    private fun topUp(firstAsZip: Boolean) {
        val e = Env()
        if (firstAsZip) zipOf(File(e.inbox, "$base.zip"), withoutMedia(), photos = false) else File(e.inbox, "$base.txt").writeText(withoutMedia().joinToString("\n") + "\n")
        assertEquals("the text of the first export goes out", 3, e.sync().messagesSynced)
        val sentBefore = e.sent()
        assertTrue(e.inbox.listFiles()!!.isEmpty())

        zipOf(File(e.inbox, "$base.zip"), includeMedia(), photos = true)
        val asked = e.sync()
        assertEquals("nothing older is sent before the answer", 0, asked.messagesSynced)
        assertEquals(sentBefore, e.sent())
        assertEquals(2, asked.gapsOpen)
        val report = e.report()
        assertEquals("the question counts the photos as certain gaps", 2, report.count(GapKind.BETWEEN))
        assertEquals(0, report.count(GapKind.MAYBE))

        e.answer(includeMaybe = false)
        val added = e.sync()
        assertEquals("exactly the photos go out", 2, added.messagesSynced)
        val texts = e.textsAfter(sentBefore)
        assertTrue(texts.isNotEmpty())
        assertTrue("photo one with its caption in one email", texts.any { it.contains("First caption") && it.contains("JPEGDATA-ONE-") })
        assertTrue("photo two with its caption in one email", texts.any { it.contains("Second caption") && it.contains("JPEGDATA-TWO-") })
        // NEGATIVE: no text goes out a second time.
        for (t in texts) {
            assertFalse(t.contains("Reached"))
            assertFalse(t.contains("Lovely view"))
            assertFalse(t.contains("Later message"))
        }
        assertEquals("and nothing more on the next run", 0, e.sync().messagesSynced)
    }

    @Test
    fun withoutMediaAsAZipThenIncludeMediaBringsExactlyThePhotosWithCaptions() = topUp(firstAsZip = true)

    @Test
    fun withoutMediaAsAPlainTextThenIncludeMediaBringsExactlyThePhotosWithCaptions() = topUp(firstAsZip = false)

    // ---- (ii) German first, English after ----------------------------------------------------------------------

    private fun german() = listOf(
        reached,
        line(20, "09:05", meera, "IMG-1.jpg (Datei angeh\u00e4ngt)"),
        lovely,
        line(20, "09:15", rohan, "IMG-2.jpg (Datei angeh\u00e4ngt)"),
        later,
    )

    private fun english() = listOf(
        reached,
        line(20, "09:05", meera, "IMG-1.jpg (file attached)"),
        lovely,
        line(20, "09:15", rohan, "IMG-2.jpg (file attached)"),
        later,
    )

    private fun germanThenEnglish(): Pair<Env, Int> {
        val e = Env()
        zipOf(File(e.inbox, "$base.zip"), german(), photos = true)
        assertEquals("the German export goes out, its photo lines as plain text", 5, e.sync().messagesSynced)
        val sentBefore = e.sent()
        zipOf(File(e.inbox, "$base.zip"), english(), photos = true)
        val asked = e.sync()
        assertEquals(0, asked.messagesSynced)
        assertEquals(2, asked.gapsOpen)
        assertEquals(sentBefore, e.sent())
        val report = e.report()
        assertEquals("the photos are counted under 'maybe' only", 2, report.count(GapKind.MAYBE))
        assertEquals(0, report.count(GapKind.BETWEEN))
        assertEquals(0, report.count(GapKind.BEFORE))
        return e to sentBefore
    }

    @Test
    fun addWithoutTheBoxSendsNoneOfThem() {
        val (e, sentBefore) = germanThenEnglish()
        e.answer(includeMaybe = false)
        assertEquals(0, e.sync().messagesSynced)
        assertEquals(sentBefore, e.sent())
    }

    @Test
    fun addWithTheBoxSendsThePhotosWithTheirFilesAndNothingElse() {
        val (e, sentBefore) = germanThenEnglish()
        e.answer(includeMaybe = true)
        assertEquals(2, e.sync().messagesSynced)
        val texts = e.textsAfter(sentBefore)
        assertTrue(texts.any { it.contains("JPEGDATA-ONE-") })
        assertTrue(texts.any { it.contains("JPEGDATA-TWO-") })
        for (t in texts) {
            assertFalse(t.contains("Reached"))
            assertFalse(t.contains("Lovely view"))
            assertFalse(t.contains("Later message"))
        }
        assertEquals(0, e.sync().messagesSynced)
    }
}
