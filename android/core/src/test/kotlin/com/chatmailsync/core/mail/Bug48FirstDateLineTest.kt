package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * BUG-48: the first line that starts like a date decides how a chat's dates are read, so a line pasted into a message
 * cannot. Made-up chats only (Meera Iyer, Rohan Mehta, Asha Rao).
 */
class Bug48FirstDateLineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var region: () -> String? = { null }

    @Before
    fun setRegion() {
        region = DateOrderRegion.provider
        DateOrderRegion.provider = { "DMY" }
    }

    @After
    fun resetRegion() {
        DateOrderRegion.provider = region
    }

    private val name = "WhatsApp Chat with Rohan Mehta"
    private val start = LocalDateTime.of(2026, 12, 1, 8, 5)

    private val slash = "dd/MM/yyyy, HH:mm"
    private val dashes = "dd-MM-yyyy HH:mm"
    private val unknown = "yyyy.MM.dd HH:mm"
    private val twelveHour = "dd/MM/yy, h:mm a"
    private val german = "dd.MM.yy, HH:mm"

    private val pastedTwelveHour = "25/11/26, 9:05 AM - Asha Rao: pasted"
    private val pasted24 = "25/11/2026, 09:05 - Asha Rao: pasted"

    private fun line(format: String, i: Int): String {
        val t = start.plusMinutes(i.toLong())
        val who = if (i % 2 == 0) "Meera Iyer" else "Rohan Mehta"
        return "${t.format(DateTimeFormatter.ofPattern(format, Locale.US))} - $who: message $i"
    }

    private fun lines(format: String, count: Int = 40) = (0 until count).map { line(format, it) }

    /** [chat] with [pasted] pasted into the message that ends just before line [at]. */
    private fun withPasted(chat: List<String>, pasted: String, at: Int = 3) = chat.take(at) + pasted + chat.drop(at)

    private fun txt(chat: List<String>, dir: File = tmp.newFolder()) = File(dir, "$name.txt").also { f -> f.writeText(chat.joinToString("") { "$it\n" }) }

    private fun read(chat: List<String>) = readChat(txt(chat), "rohan_mehta")

    /** The messages of [chat] without the pasted line, the line added to the message it was pasted into. */
    private fun expected(chat: List<String>, pasted: String, at: Int = 3) = read(chat).messages.mapIndexed { i, m -> if (i == at - 1) m.copy(body = "${m.body}\n$pasted") else m }

    // ---- 1 -------------------------------------------------------------------------------------------------

    @Test
    fun aPastedLineDoesNotReplaceAChatOfAKnownStyle() {
        for ((format, pasted) in listOf(slash to pastedTwelveHour, dashes to pasted24)) {
            val got = read(withPasted(lines(format), pasted)).messages
            assertEquals("$format: messages", 40, got.size)
            assertEquals(format, expected(lines(format), pasted), got)
        }
    }

    @Test
    fun aPastedLineDoesNotStandInForAChatInAnUnknownForm() {
        val chat = withPasted(lines(unknown), pasted24)
        assertEquals(emptyList<ParsedMessage>(), read(chat).messages)
        assertNull(detectAnyFormat(chat))
    }

    // ---- 2 -------------------------------------------------------------------------------------------------

    @Test
    fun whatWasReadRightBeforeIsReadTheSame() {
        val cases = listOf(
            Triple(twelveHour, pasted24, 3),
            Triple(slash, "25-11-2026 09:05 - Asha Rao: pasted", 3),
            Triple(german, "25/11/26, 09:05 - Asha Rao: pasted", 3),
            Triple(slash, pastedTwelveHour, 25),
            Triple(slash, "2026.11.25 09:05 - Asha Rao: pasted", 3),
        )
        for ((format, pasted, at) in cases) {
            val chat = withPasted(lines(format), pasted, at)
            val got = read(chat).messages
            assertEquals("$format, $pasted", expected(lines(format), pasted, at), got)
            assertEquals("$format, $pasted", 40, got.size)
            if (format != german) assertEquals("$format, $pasted", parseFile(txt(chat), "rohan_mehta").toList(), got)
        }
    }

    // ---- 3 -------------------------------------------------------------------------------------------------

    @Test
    fun anEncryptionNoticeDecidesAndThePastedLineAfterItDoesNot() {
        val notice = "01/12/2026, 08:05 - Messages and calls are end-to-end encrypted."
        val got = read(listOf(notice) + withPasted(lines(slash), pastedTwelveHour)).messages
        assertEquals(40, got.size)
        assertEquals(expected(lines(slash), pastedTwelveHour), got)
    }

    // ---- 4 -------------------------------------------------------------------------------------------------

    @Test
    fun textAboveTheFirstDateLineDoesNotStopTheChatBeingRead() {
        val cases = listOf(
            listOf("Kept from my old phone"),
            listOf("3 friends and one trip", "see below"),
            // Numbers, but not three: the rest of a message that was cut by hand.
            listOf("1,500 rupees for the trip"),
            listOf("10-15 people are coming"),
            listOf("10:30 at the gate"),
        )
        for (above in cases) {
            for (format in listOf(slash, german)) {
                assertEquals("$format, $above", read(lines(format)).messages, read(above + lines(format)).messages)
                assertEquals("$format, $above", 40, read(above + lines(format)).messages.size)
            }
        }
    }

    // ---- 5 -------------------------------------------------------------------------------------------------

    @Test
    fun aLineOfEveryStyleStartsLikeADateAndFitsThatStyleOnly() {
        val samples = mapOf(
            "bracketed_ampm_seconds" to "[3/4/25, 2:05:33 PM]",
            "bracketed_24h_seconds" to "[14/03/25, 09:41:23]",
            "plain_ampm" to "3/14/25, 9:41 AM",
            "plain_24h" to "23/05/26, 16:42",
            "dash_24h" to "14-03-2025 09:41",
            DOTTED_24H to "14.03.25, 09:41",
            SLASH_NOCOMMA_24H to "14/03/2025 09:41",
            ISO_24H to "2025-03-14, 09:41",
            SLASH_DOT_24H to "14/03/25 9.41",
            DOTTED_NOCOMMA_24H to "14.03.2025 09:41",
            HYPHEN_SHORT_24H to "14-03-25 09:41",
            ARABIC_COMMA_24H to "14/03/2025\u060c 09:41",
            YEAR_SLASH_24H to "2025/03/14 09:41",
        )
        val all = TIMESTAMP_PATTERNS + EXTRA_TIMESTAMP_PATTERNS
        assertEquals("a sample for every style", all.map { it.key }.toSet(), samples.keys)
        for ((key, stamp) in samples) {
            val line = "$stamp - Meera Iyer: hello"
            assertEquals(key, detectAnyFormat(listOf(line))?.formatKey)
            val fitting = all.filter { buildLineRegex(it.pattern).matcher(line).matches() }
            assertEquals(key, listOf(key), fitting.map { it.key })
        }
    }

    // ---- 6 -------------------------------------------------------------------------------------------------

    @Test
    fun anUnknownFormWithAPastedLineIsNotRead() {
        val beginnings = listOf(
            "25/12/26 9:05\u202fa.\u202fm.",
            "25/12/2026, 9:06 a. m.",
            "2026/12/25 \u4e0a\u53489:06",
            "2026-12-25, 9:06 a.m.",
            "2026. 12. 25. 09:05",
            "09:05, 25/12/2026",
        )
        for (beginning in beginnings) {
            val chat = withPasted((0 until 10).map { "$beginning - Meera Iyer: message $it" }, pasted24)
            assertEquals(beginning, emptyList<ParsedMessage>(), read(chat).messages)
        }
    }

    @Test
    fun anUnknownFormWithSignsAfterTheNumbersIsNotRead() {
        val beginning = "2026\ub144 12\uc6d4 25\uc77c 09:05"
        val chat = withPasted((0 until 10).map { "$beginning - Meera Iyer: message $it" }, pasted24)
        assertEquals(emptyList<ParsedMessage>(), read(chat).messages)
        assertNull(detectAnyFormat(chat))
    }

    // ---- 7 -------------------------------------------------------------------------------------------------

    private class Env(val root: File) {
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val processed = File(root, "processed")
        val unreadable = File(root, "unreadable")
        val repo = newRepo(root, "state.db")
    }

    private fun env() = Env(tmp.newFolder())

    private fun sync(e: Env, t: MailTransport) = SyncManager(
        e.repo,
        t,
        e.inbox,
        e.processed,
        sleeper = { },
        unreadableDir = e.unreadable,
        detectGaps = true,
    ).run()

    @Test
    fun aSyncMailsTheChatAndNothingOfThePastedLineAsAMessage() {
        val e = env()
        txt(withPasted(lines(slash), pastedTwelveHour), e.inbox)
        val stats = sync(e, CountingTransport())
        assertEquals(40, stats.messagesSynced)
        val id = e.repo.listChats().single().chatId
        assertEquals(listOf("Meera Iyer", "Rohan Mehta"), e.repo.listChatSenders(id).map { it.sender }.sorted())
    }

    @Test
    fun aSyncOfAnUnknownFormWithAPastedLineKeepsTheExportAndWritesNothing() {
        val e = env()
        val chat = withPasted(lines(unknown), pasted24)
        txt(chat, e.inbox)
        val t = CountingTransport()
        val stats = sync(e, t)
        assertEquals(0, t.insertCalls)
        assertEquals(1, stats.filesFailed)
        assertTrue(e.repo.listChats().isEmpty())
        assertEquals(chat.joinToString("") { "$it\n" }, File(e.unreadable, "$name.txt").readText())
    }

    // ---- 8 -------------------------------------------------------------------------------------------------

    @Test
    fun aChatCutShortBeforeIsMailedInFullOnce() {
        val e = env()
        // What the old reader made of the chat: the pasted line as its only message.
        txt(listOf(pasted24), e.inbox)
        assertEquals(1, sync(e, CountingTransport()).messagesSynced)

        val chat = withPasted(lines(dashes), pasted24)
        txt(chat, e.inbox)
        val second = sync(e, CountingTransport())
        assertEquals(40, second.messagesSynced)
        assertEquals(0, second.gapsOpen)
        assertTrue(listGapQuestions(e.repo, e.inbox).isEmpty())

        txt(chat, e.inbox)
        val t = CountingTransport()
        assertEquals(0, sync(e, t).messagesSynced)
        assertEquals(0, t.insertCalls)
    }

    // ---- 9 -------------------------------------------------------------------------------------------------

    @Test
    fun thePreviewCountsTheWholeChat() {
        val api = CoreApi(tmp.newFolder(), { SqliteJdbcStateDb(it.absolutePath) })
        val info = api.preview(txt(withPasted(lines(slash), pastedTwelveHour)).path)
        val clean = api.preview(txt(lines(slash)).path)
        assertEquals(40, info["message_count"])
        assertEquals(clean["participant_count"], info["participant_count"])
        assertEquals(clean["media_omitted_count"], info["media_omitted_count"])
    }
}
