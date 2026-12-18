package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** BUG-31: the plan made before an interrupted run is resumed must not be used after the resume sent part of the file. */
class PlanAfterResumeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val fileName = "WhatsApp Chat with Meera Iyer.txt"

    /** Records every send attempt by the day in its text, and can fail or kill at a given attempt. */
    private class Recording(private val failAt: Int? = null, private val crashAt: Int? = null) : MailTransport {
        val days = ArrayList<Int>()
        override fun labelsList(): List<ImapTransport.Label> = emptyList()
        override fun labelsCreate(name: String): String = "Label_WA"
        override fun messagesInsert(rawMessageBytes: ByteArray, folder: String, threadId: String?): ImapTransport.InsertResult {
            val text = String(rawMessageBytes, Charsets.ISO_8859_1)
            val day = Regex("Date: \\w+, (\\d+) Mar 2025").find(text)?.groupValues?.get(1)?.toInt() ?: fail("send without a day in its Date header").let { 0 }
            days.add(day)
            if (crashAt != null && days.size == crashAt) throw ProcessDeath()
            if (failAt != null && days.size == failAt) throw RuntimeException("simulated failure")
            return ImapTransport.InsertResult("m${days.size}", threadId?.takeIf { it.isNotEmpty() } ?: "t${days.size}")
        }
    }

    private class Env(val root: File, val inbox: File) {
        fun manager(t: MailTransport) = SyncManager(newRepo(root, "state.db"), t, inbox, File(root, "processed"), sleeper = { })
    }

    private fun env(vararg days: Int): Env {
        val root = tmp.newFolder()
        val inbox = File(root, "inbox").also { it.mkdirs() }
        File(inbox, fileName).writeText(days.joinToString("\n") { "%02d/03/25, 09:00 - Meera Iyer: message $it".format(it) } + "\n")
        return Env(root, inbox)
    }

    private fun crashAtSecondSend(e: Env) {
        try {
            e.manager(Recording(crashAt = 2)).run()
            fail("expected the simulated process death")
        } catch (_: ProcessDeath) {
            // expected: day 20 is sent, the run stays pending
        }
    }

    @Test
    fun aResumeThatFailsPartwayIsNotFollowedByAResendOfWhatItDelivered() {
        val e = env(20, 21, 22, 23)
        crashAtSecondSend(e)
        val second = Recording(failAt = 2)
        e.manager(second).run()
        // Resume sends day 21 and fails on day 22; the normal sync then sends 22 and 23. Day 21 is NOT sent again.
        assertEquals(listOf(21, 22, 22, 23), second.days)
    }

    @Test
    fun noMessageIsSentTwiceWithinOneRunAfterAResumeThatFailsPartway() {
        val e = env(20, 21, 22, 23)
        crashAtSecondSend(e)
        val second = Recording(failAt = 2)
        e.manager(second).run()
        val delivered = second.days.filterIndexed { i, _ -> i + 1 != 2 }
        assertEquals("a delivered day went out twice", delivered.distinct(), delivered)
    }

    @Test
    fun aResumeThatCompletesFullyCausesNoResend() {
        val e = env(20, 21, 22, 23)
        crashAtSecondSend(e)
        val second = Recording()
        val stats = e.manager(second).run()
        assertEquals(listOf(21, 22, 23), second.days)
        assertEquals(1, stats.chatsRecovered)
        assertTrue(File(e.inbox, fileName).exists().not())
    }

    @Test
    fun withNothingToRecoverTheFileIsPlannedOnce() {
        val e = env(20, 21, 22)
        val mgr = e.manager(Recording())
        mgr.run()
        assertEquals(1, mgr.plansMade)
    }

    @Test
    fun withNothingToRecoverEveryMessageIsSentOnce() {
        val e = env(20, 21, 22)
        val t = Recording()
        e.manager(t).run()
        assertEquals(listOf(20, 21, 22), t.days)
    }
}
