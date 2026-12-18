package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** UX-19 (2 of 2): the app turns detection on through CoreApi. Synthetic chat (Meera Iyer) only. */
class GapCoreApiSwitchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val fileName = "WhatsApp Chat with Meera Iyer.txt"

    private fun text(vararg days: Int) = days.joinToString("\n") { "%02d/03/25, 09:00 - Meera Iyer: message %d".format(it, it) } + "\n"

    private fun api(detect: Boolean): CoreApi {
        val a = CoreApi(tmp.newFolder(), { SqliteJdbcStateDb(it.absolutePath) }, detectGaps = detect)
        a.paths.inboxDir.mkdirs()
        return a
    }

    private fun write(a: CoreApi, vararg days: Int) = File(a.paths.inboxDir, fileName).writeText(text(*days))

    private fun withGap(detect: Boolean): Pair<CoreApi, FakeMailTransport> {
        val a = api(detect)
        val t = FakeMailTransport()
        write(a, 20, 21, 22, 23)
        a.sync(transport = t)
        write(a, 10, 12, 20, 21, 22, 23)
        return a to t
    }

    @Test
    fun withDetectionOnAnExportWithGapsWaitsAndNothingOlderIsSent() {
        val (a, t) = withGap(true)
        val before = t.inserted.size
        a.sync(transport = t)
        assertEquals(before, t.inserted.size)
        assertEquals(1, a.lastSyncFilesKeptForGaps)
        assertTrue(File(a.paths.inboxDir, fileName).exists())
        val q = a.gapQuestions()
        assertEquals(1, q.size)
        assertEquals(listOf(fileName), q[0]["file_names"])
    }

    @Test
    fun askMeLaterIsNothingStoredAndNothingSentOnTheNextSync() {
        val (a, t) = withGap(true)
        a.sync(transport = t)
        val sent = t.inserted.size
        // "Ask me later" never calls the core; the question is simply still there.
        a.sync(transport = t)
        assertEquals(sent, t.inserted.size)
        assertEquals(0, a.skippedGapCount("Meera Iyer")["skipped"])
        assertEquals(1, a.gapQuestions().size)
    }

    @Test
    fun addThemWithTheBoxUntickedStoresTheMaybeOnesAsSkipAndSendsTheRest() {
        val (a, t) = withGap(true)
        a.sync(transport = t)
        val sent = t.inserted.size
        val q = a.gapQuestions()[0]
        val expected = (q["before"] as Number).toInt() + (q["between"] as Number).toInt()
        val r = a.answerGaps("Meera Iyer", add = true, includeMaybe = false)
        assertEquals(true, r["ok"])
        a.sync(transport = t)
        assertEquals(sent + expected, t.inserted.size)
        assertTrue(a.gapQuestions().isEmpty())
    }

    @Test
    fun afterNoSkipTheChatIsNotAskedAgainUntilUndoneThenItIs() {
        val (a, t) = withGap(true)
        a.sync(transport = t)
        val sent = t.inserted.size
        assertEquals(true, a.answerGaps("Meera Iyer", add = false)["ok"])
        a.sync(transport = t)
        assertEquals(sent, t.inserted.size)
        assertEquals(0, a.lastSyncFilesKeptForGaps)
        assertTrue(a.gapQuestions().isEmpty())
        assertTrue((a.skippedGapCount("Meera Iyer")["skipped"] as Number).toInt() > 0)
        a.clearSkippedGaps("Meera Iyer")
        assertEquals(0, a.skippedGapCount("Meera Iyer")["skipped"])
        write(a, 10, 12, 20, 21, 22, 23)
        assertEquals(1, a.gapQuestions().size)
    }

    @Test
    fun aChatWithNoGapsSendsExactlyAsBeforeWithDetectionOn() {
        val on = api(true)
        val off = api(false)
        val tOn = FakeMailTransport()
        val tOff = FakeMailTransport()
        for ((a, t) in listOf(on to tOn, off to tOff)) {
            write(a, 20, 21, 22, 23)
            a.sync(transport = t)
            write(a, 20, 21, 22, 23, 24, 25)
            a.sync(transport = t)
        }
        assertEquals(tOff.inserted.size, tOn.inserted.size)
        assertEquals(6, tOn.inserted.size)
        assertEquals(0, on.lastSyncFilesKeptForGaps)
        assertFalse(File(on.paths.inboxDir, fileName).exists())
        assertTrue(on.gapQuestions().isEmpty())
    }

    @Test
    fun withDetectionOffNothingIsKeptAndTheCountStaysZero() {
        val (a, t) = withGap(false)
        a.sync(transport = t)
        assertEquals(0, a.lastSyncFilesKeptForGaps)
        assertFalse(File(a.paths.inboxDir, fileName).exists())
    }
}
