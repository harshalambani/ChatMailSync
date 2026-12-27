package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * BUG-46: nine more WhatsApp languages on the 24-hour clock. Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class Bug46NineLanguagesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var region: () -> String? = { null }

    @Before
    fun setRegion() {
        region = DateOrderRegion.provider
        useRegion("DMY")
    }

    @After
    fun resetRegion() {
        DateOrderRegion.provider = region
    }

    private fun useRegion(order: String) {
        DateOrderRegion.provider = { order }
    }

    /** One way WhatsApp writes an export. */
    private class Style(
        val code: String,
        val date: String,
        val zero: Char,
        val mark: String,
        val before: String,
        val after: String,
        val attached: String,
        val leftOut: String,
        val edited: String,
        val deleted: String,
    ) {
        fun fileName(chat: String = "Rohan Mehta") = "$before$chat$after"
        fun time(t: LocalDateTime): String = t.format(DateTimeFormatter.ofPattern(date))
            .map { if (it in '0'..'9') zero + (it - '0') else it }.joinToString("")
        fun line(t: LocalDateTime, text: String) = "${time(t)} - $text"
    }

    private val english = Style(
        "en", "dd/MM/yy, HH:mm", '0', "\u200E", "WhatsApp Chat with ", "", " (file attached)", "<Media omitted>",
        "<This message was edited>", "You deleted this message",
    )
    private val spanish = Style("es", "dd/MM/yy HH:mm", '0', "\u200E", "Chat de WhatsApp con ", "", " (archivo adjunto)", "<Multimedia omitido>", "<Se edit\u00f3 este mensaje.>", "Eliminaste este mensaje.")
    private val indonesian = Style("id", "dd/MM/yy HH.mm", '0', "\u200E", "Chat WhatsApp dengan ", "", " (file terlampir)", "<Media tidak disertakan>", "<Pesan ini diedit>", "Anda menghapus pesan ini")
    private val turkish = Style("tr", "dd.MM.yyyy HH:mm", '0', "\u200E", "\u200e", " ile WhatsApp Sohbeti", " (dosya ekli)", "<Medya dahil edilmedi>", "<Bu mesaj d\u00fczenlendi>", "Bu mesaj\u0131 sildiniz")
    private val arabic = Style("ar", "dd'\u200F'/MM'\u200F'/yyyy'\u060C' HH:mm", '\u0660', "\u200F", "\u200f\u062f\u0631\u062f\u0634\u0629 \u0641\u064a \u0648\u0627\u062a\u0633\u0627\u0628 \u0645\u0639 ", "", " (\u0627\u0644\u0645\u0644\u0641 \u0645\u0631\u0641\u0642)", "<\u062a\u0645 \u0627\u0633\u062a\u0628\u0639\u0627\u062f \u0627\u0644\u0648\u0633\u0627\u0626\u0637>", "<\u062a\u0645 \u062a\u0639\u062f\u064a\u0644 \u0647\u0630\u0647 \u0627\u0644\u0631\u0633\u0627\u0644\u0629>", "\u200f\u0644\u0642\u062f \u062d\u0630\u0641\u062a \u0623\u0646\u062a \u0647\u0630\u0647 \u0627\u0644\u0631\u0633\u0627\u0644\u0629")
    private val gujarati = Style("gu", "dd/MM/yy HH:mm", '0', "\u200E", "\u200e", " \u0ab8\u0abe\u0aa5\u0ac7\u0aa8\u0ac0 WhatsApp \u0a9a\u0ac7\u0a9f", " (\u0aab\u0abe\u0a87\u0ab2 \u0a9c\u0acb\u0aa1\u0abe\u0aaf\u0ac7\u0ab2)", "<\u0aae\u0abf\u0aa1\u0abf\u0aaf\u0abe \u0a9b\u0acb\u0aa1\u0ac0 \u0aae\u0ac2\u0a95\u0abe\u0aaf\u0ac1\u0a82>", "<\u0a86 \u0aae\u0ac7\u0ab8\u0ac7\u0a9c\u0aae\u0abe\u0a82 \u0aab\u0ac7\u0ab0\u0aab\u0abe\u0ab0 \u0a95\u0ab0\u0acd\u0aaf\u0acb \u0ab9\u0aa4\u0acb>", "\u0aa4\u0aae\u0ac7 \u0a86 \u0aae\u0ac7\u0ab8\u0ac7\u0a9c \u0aa1\u0abf\u0ab2\u0ac0\u0a9f \u0a95\u0ab0\u0acd\u0aaf\u0acb")
    private val telugu = Style("te", "dd-MM-yy HH:mm", '0', "\u200E", "\u200e", "\u0c24\u0c4b WhatsApp \u0c1a\u0c3e\u0c1f\u0c4d", " (\u0c2b\u0c48\u0c32\u0c4d \u0c1c\u0c4b\u0c21\u0c3f\u0c02\u0c1a\u0c2c\u0c21\u0c3f\u0c28\u0c26\u0c3f)", "<\u0c2e\u0c40\u0c21\u0c3f\u0c2f\u0c3e \u0c35\u0c3f\u0c38\u0c4d\u0c2e\u0c30\u0c3f\u0c02\u0c1a\u0c2c\u0c21\u0c3f\u0c02\u0c26\u0c3f>", "<\u0c08 \u0c2e\u0c46\u0c38\u0c47\u0c1c\u0c4d \u0c0e\u0c21\u0c3f\u0c1f\u0c4d \u0c1a\u0c47\u0c2f\u0c2c\u0c21\u0c3f\u0c02\u0c26\u0c3f>", "\u0c2e\u0c40\u0c30\u0c41 \u0c08 \u0c2e\u0c46\u0c38\u0c47\u0c1c\u0c4d\u200c\u0c28\u0c41 \u0c24\u0c4a\u0c32\u0c17\u0c3f\u0c02\u0c1a\u0c3e\u0c30\u0c41")
    private val bengali = Style("bn", "dd/MM/yy HH:mm", '\u09E6', "\u200E", "\u200e", " \u098f\u09b0 \u09b8\u09be\u09a5\u09c7 WhatsApp \u099a\u09cd\u09af\u09be\u099f", " (\u09ab\u09be\u0987\u09b2 \u0985\u09cd\u09af\u09be\u099f\u09be\u099a \u0995\u09b0\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7)", "<\u09ae\u09bf\u09a1\u09bf\u09af\u09bc\u09be \u09ac\u09be\u09a6 \u09a6\u09c7\u0993\u09af\u09bc\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7>", "<\u098f\u0987 \u09ae\u09c7\u09b8\u09c7\u099c\u099f\u09bf \u098f\u09a1\u09bf\u099f \u0995\u09b0\u09be \u09b9\u09af\u09bc\u09c7\u099b\u09c7>", "\u0986\u09aa\u09a8\u09bf \u098f\u0987 \u09ae\u09c7\u09b8\u09c7\u099c\u099f\u09bf \u09ac\u09be\u09a6 \u09a6\u09bf\u09af\u09bc\u09c7\u099b\u09c7\u09a8")
    private val chinese = Style("zh", "yyyy/MM/dd HH:mm", '0', "\u200E", "\u4e0e", "\u7684 WhatsApp \u804a\u5929", " (\u6587\u4ef6\u9644\u4ef6)", "<\u7701\u7565\u5f71\u97f3\u5185\u5bb9>", "<\u8fd9\u6761\u6d88\u606f\u5df2\u7ecf\u8fc7\u7f16\u8f91>", "\u4f60\u5df2\u5220\u9664\u8fd9\u6761\u6d88\u606f")
    private val japanese = Style("ja", "yyyy/MM/dd H:mm", '0', "\u200E", "\u200e", "\u3068\u306eWhatsApp\u30c1\u30e3\u30c3\u30c8", "(\u6dfb\u4ed8\u30d5\u30a1\u30a4\u30eb)", "<\u30e1\u30c7\u30a3\u30a2\u306a\u3057>", "<\u3053\u306e\u30e1\u30c3\u30bb\u30fc\u30b8\u306f\u7de8\u96c6\u3055\u308c\u307e\u3057\u305f>", "\u3053\u306e\u30e1\u30c3\u30bb\u30fc\u30b8\u3092\u524a\u9664\u3057\u307e\u3057\u305f")
    private val nine = listOf(spanish, indonesian, turkish, arabic, gujarati, telugu, bengali, chinese, japanese)

    private val cyrillic = "\u041c\u0438\u0440\u0430"
    private val day1 = LocalDateTime.of(2025, 3, 3, 9, 5)
    private val files = listOf("IMG-20250303-WA0001.jpg", "IMG-20250303-WA0002.jpg", "notes.pdf")

    /** The same chat in the words of [s]; without media, WhatsApp writes the left-out note and no caption. */
    private fun text(s: Style, media: Boolean = true): String {
        fun file(name: String, caption: String?) = if (media) {
            "${s.mark}$name${s.attached}" + (caption?.let { "\n$it" } ?: "")
        } else {
            s.leftOut
        }
        return listOf(
            s.line(day1, "Messages and calls are end-to-end\u00a0encrypted."),
            s.line(day1, "Meera Iyer: Reached home"),
            s.line(day1.plusMinutes(1), "Rohan Mehta: ${file(files[0], "the garden")}"),
            s.line(day1.plusMinutes(2), "Meera Iyer: ${file(files[1], null)}"),
            s.line(day1.plusDays(1), "Rohan Mehta: ${s.leftOut}" + (if (media) "\nan old picture" else "")),
            s.line(day1.plusDays(1).plusMinutes(1), "Meera Iyer: ${file(files[2], null)}"),
            s.line(day1.plusDays(2), "Rohan Mehta: See you at six ${s.edited}"),
            s.line(day1.plusDays(2).plusMinutes(1), "Meera Iyer: ${s.deleted}"),
            s.line(day1.plusDays(2).plusMinutes(2), "Meera Iyer: first line\nsecond line"),
            s.line(day1.plusDays(2).plusMinutes(3), "Rohan Mehta: note: bring bread"),
        ).joinToString("") { "$it\n" }
    }

    private fun zip(dir: File, fileName: String, chat: String, media: List<String>): File = File(dir, "$fileName.zip").also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("$fileName.txt"))
            z.write(chat.toByteArray(Charsets.UTF_8))
            z.closeEntry()
            for (name in media) {
                z.putNextEntry(ZipEntry(name))
                z.write("content of $name".toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
    }

    private fun export(s: Style, media: Boolean = true, dir: File = tmp.newFolder(), chat: String = "Rohan Mehta") = zip(dir, s.fileName(chat), text(s, media), if (media) files else emptyList())

    private fun txt(fileName: String, chat: String, dir: File = tmp.newFolder()) = File(dir, "$fileName.txt").also { it.writeText(chat) }

    private fun read(f: File) = readChat(f, "rohan_mehta")

    private class Env(val root: File) {
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val processed = File(root, "processed")
        val unreadable = File(root, "unreadable")
        val repo = newRepo(root, "state.db")
    }

    private fun env() = Env(tmp.newFolder())

    private fun sync(e: Env, t: MailTransport = CountingTransport()) = SyncManager(
        e.repo,
        t,
        e.inbox,
        e.processed,
        sleeper = { },
        unreadableDir = e.unreadable,
        detectGaps = true,
    ).run()

    private fun api() = CoreApi(tmp.newFolder(), { SqliteJdbcStateDb(it.absolutePath) })

    // ---- 1 -------------------------------------------------------------------------------------------------

    @Test
    fun eachOfTheNineGivesTheMessagesOfTheEnglishExport() {
        val expected = read(export(english)).messages
        assertEquals("the deleted note is no message", 8, expected.size)
        assertEquals(files, expected.mapNotNull { it.attachmentFilename })
        for (s in nine) {
            val f = export(s)
            val got = read(f)
            assertEquals(s.code, expected, got.messages)
            assertEquals(s.code, 0, got.unreadable)
            assertEquals(s.code, 0, countUnmatchedFiles(f, got.messages))
            assertFalse(s.code, got.messages.any { it.body == s.deleted || isLeftOutMediaNote(it.body) })
            val e = env()
            export(s, dir = e.inbox)
            val stats = sync(e)
            assertEquals(s.code, 8, stats.messagesSynced)
            assertEquals(s.code, 0, stats.filesUnmatched)
            assertEquals(s.code, 0, stats.filesFailed)
            assertEquals(s.code, listOf("Rohan Mehta"), e.repo.listChats().map { it.displayName })
        }
    }

    // ---- 2 -------------------------------------------------------------------------------------------------

    @Test
    fun theSameChatInEnglishAndThenInAnotherLanguageSendsNothingTwice() {
        for (chat in listOf("Rohan Mehta", cyrillic)) {
            for (s in nine) {
                for (order in listOf(listOf(english, s), listOf(s, english))) {
                    val at = "${order[0].code} then ${order[1].code} $chat"
                    val e = env()
                    export(order[0], dir = e.inbox, chat = chat)
                    assertEquals(at, 8, sync(e).messagesSynced)
                    val first = e.repo.listChats().map { it.chatId to it.displayName }
                    assertEquals(at, listOf(chat), first.map { it.second })

                    val f = export(order[1], dir = e.inbox, chat = chat)
                    assertTrue("$at: no question", findLinkProposals(e.repo, f, chatInfoFor(e.repo, f)).isEmpty())
                    val t = CountingTransport()
                    val stats = sync(e, t)
                    assertEquals(at, 0, stats.messagesSynced)
                    assertEquals(at, 0, t.insertCalls)
                    assertEquals(at, 0, stats.filesHeld)
                    assertEquals(at, 0, stats.gapsOpen)
                    assertEquals(at, first, e.repo.listChats().map { it.chatId to it.displayName })
                }
            }
        }
    }

    // ---- 3 -------------------------------------------------------------------------------------------------

    /** What a second export of the chat does, for the media choice of each of the two. */
    private fun second(first: Style, firstMedia: Boolean, then: Style, thenMedia: Boolean): List<Int> {
        val e = env()
        export(first, firstMedia, e.inbox)
        sync(e)
        export(then, thenMedia, e.inbox)
        val stats = sync(e)
        return listOf(stats.messagesSynced, stats.gapsOpen, stats.filesHeld, e.repo.listChats().size)
    }

    @Test
    fun withAndWithoutMediaAcrossLanguagesIsWhatEnglishDoes() {
        for ((a, b) in listOf(true to false, false to true)) {
            val asEnglish = second(english, a, english, b)
            for (s in nine) {
                assertEquals(s.code, asEnglish, second(english, a, s, b))
                assertEquals(s.code, asEnglish, second(s, a, english, b))
                assertEquals(s.code, asEnglish, second(s, a, s, b))
            }
        }
    }

    // ---- 4 -------------------------------------------------------------------------------------------------

    @Test
    fun aTwelveHourClockIsNotReadAndTheExportIsKept() {
        val forms = listOf(
            "25/12/26 9:05 a.\u202fm.",
            "25/12/26 9:06 \u0ab8\u0ab5\u0abe\u0ab0\u0ac7",
            "\u0662\u0665\u200f/\u0661\u0662\u200f/\u0662\u0660\u0662\u0666\u060c \u0669:\u0660\u0666 \u0635",
            "2026/12/25 \u4e0a\u53489:06",
        )
        for (form in forms) {
            for (pasted in listOf(false, true)) {
                val lines = mutableListOf("$form - Meera Iyer: one", "$form - Rohan Mehta: two", "$form - Meera Iyer: three")
                if (pasted) lines.add(2, "25/12/26 09:05 - Rohan Mehta: hi")
                val chat = lines.joinToString("") { "$it\n" }
                assertTrue(form, read(txt(english.fileName(), chat)).messages.isEmpty())
                val e = env()
                txt(english.fileName(), chat, e.inbox)
                val t = CountingTransport()
                val stats = sync(e, t)
                assertEquals(form, 0, t.insertCalls)
                assertEquals(form, 1, stats.filesFailed)
                assertEquals(form, chat, File(e.unreadable, "${english.fileName()}.txt").readText())
            }
        }
    }

    // ---- 5 -------------------------------------------------------------------------------------------------

    @Test
    fun theNewWordsInAnEnglishExportStayAsTheyAre() {
        val bodies = nine.flatMap {
            listOf("IMG-1.jpg${it.attached}", it.leftOut, it.deleted, "later ${it.edited}")
        }.map { cleanText(it) }
        val f = txt(english.fileName(), bodies.joinToString("") { english.line(day1, "Meera Iyer: $it") + "\n" })
        val got = read(f).messages
        assertEquals(parseFile(f, "rohan_mehta").toList(), got)
        assertEquals(bodies, got.map { it.body })
        assertTrue(got.all { it.attachmentFilename == null })
    }

    @Test
    fun aWordInTheMiddleIsNoNote() {
        for (s in nine) {
            val bodies = listOf(
                "${s.leftOut} was there",
                "look\nIMG-1.jpg${s.attached}",
                "${s.edited} was there",
                "they wrote: ${s.deleted}",
            )
            val f = txt(s.fileName(), bodies.joinToString("") { s.line(day1, "Meera Iyer: $it") + "\n" })
            val got = read(f).messages
            // The reader removes invisible marks on a message's first line.
            assertEquals(s.code, bodies.map { if ('\n' in it) it else cleanText(it) }, got.map { it.body })
            assertTrue(s.code, got.all { it.attachmentFilename == null })
        }
    }

    @Test
    fun onlyJapaneseWritesTheBracketWithoutABlank() {
        val body = "hello${japanese.attached}"
        val f = txt(turkish.fileName(), turkish.line(day1, "Meera Iyer: $body") + "\n")
        assertEquals(listOf("hello (file attached)"), read(f).messages.map { it.body })
        for (s in nine - japanese) {
            val tight = "hello${s.attached.trimStart()}"
            val g = txt(turkish.fileName(), turkish.line(day1, "Meera Iyer: $tight") + "\n")
            assertEquals(s.code, listOf(tight), read(g).messages.map { it.body })
        }
    }

    // ---- 6 -------------------------------------------------------------------------------------------------

    private fun nameOf(fileName: String) = chatInfoFor(null, File("$fileName.zip"))

    @Test
    fun theWordsAroundTheChatsNameAreDropped() {
        val rohan = ChatInfo("rohan_mehta", "Rohan Mehta")
        for (s in nine) {
            val name = s.fileName()
            assertEquals(s.code, rohan, nameOf(name))
            assertEquals(s.code, "Rohan Mehta", nameWithoutExportPrefix(name))
            assertEquals(s.code, rohan, nameOf("\uFEFF\u200F\u200E$name"))
            assertEquals(s.code, ChatInfo(nameDerivedChatId(cyrillic), cyrillic), nameOf(s.fileName(cyrillic)))
        }
    }

    @Test
    fun aNameWithTheEnglishPrefixIsNeverLookedInto() {
        for (s in nine) {
            val chat = s.fileName("Rohan").trimStart('\u200E', '\u200F')
            assertEquals(s.code, chat, nameOf("WhatsApp Chat with $chat").displayName)
            assertEquals(s.code, chat, nameWithoutExportPrefix("WhatsApp Chat with $chat"))
        }
    }

    @Test
    fun aCopyNumberBelongsToTheFileAndAYearToTheName() {
        for (s in nine) {
            val copy = "${s.fileName()} (1)"
            assertEquals(s.code, "Rohan Mehta (1)", nameWithoutExportPrefix(copy))
            assertEquals(s.code, ChatInfo("rohan_mehta", "Rohan Mehta"), nameOf(copy))
            assertEquals(s.code, "Goa Trip (2024)", nameOf(s.fileName("Goa Trip (2024)")).displayName)
            assertEquals(s.code, "Goa Trip (2024)", nameOf(s.fileName("Goa Trip (2024)") + " (2)").displayName)
        }
    }

    @Test
    fun theWordsAloneStayTheWholeName() {
        for (s in nine) {
            val alone = s.fileName("")
            assertEquals(s.code, alone, nameWithoutExportPrefix(alone))
            assertEquals(s.code, extractChatInfo("$alone.zip"), nameOf(alone))
        }
    }

    @Test
    fun aChatFiledUnderTheWholeSpanishNameKeepsItsId() {
        val whole = spanish.fileName()
        val chat = "03/03/2025, 09:05 - Meera Iyer: one\n03/03/2025, 09:06 - Rohan Mehta: two\n"
        val e = env()
        // The name an earlier version gave this chat: the whole file name.
        txt("WhatsApp Chat with $whole", chat, e.inbox)
        assertEquals(2, sync(e).messagesSynced)
        val id = e.repo.listChats().single().chatId
        assertEquals("chat_de_whatsapp_con_rohan_mehta", id)

        val f = txt(whole, chat, e.inbox)
        assertEquals(ChatInfo(id, whole), chatInfoFor(e.repo, f))
        val t = CountingTransport()
        assertEquals(0, sync(e, t).messagesSynced)
        assertEquals(0, t.insertCalls)
        assertEquals(listOf(id), e.repo.listChats().map { it.chatId })
    }

    @Test
    fun anArabicNameDoesNotTakeOverTheEnglishChat() {
        val e = env()
        export(english, dir = e.inbox)
        sync(e)
        val f = export(arabic, dir = e.inbox)
        assertEquals(ChatInfo("rohan_mehta", "Rohan Mehta"), chatInfoFor(e.repo, f))
    }

    // ---- 7 -------------------------------------------------------------------------------------------------

    @Test
    fun thePhonesRegionChangesNothingForTheNine() {
        val days = listOf(LocalDateTime.of(2025, 3, 5, 9, 0), LocalDateTime.of(2025, 4, 6, 9, 0))
        for (order in listOf("MDY", "DMY")) {
            useRegion(order)
            for (s in nine) {
                val short = txt(s.fileName(), days.joinToString("") { s.line(it, "Meera Iyer: hello") + "\n" })
                assertEquals("$order ${s.code}", days, read(short).messages.map { it.timestamp })
            }
        }
    }

    // ---- 8 -------------------------------------------------------------------------------------------------

    @Test
    fun thePreviewCountsPhotosAndLeftOutNotes() {
        for (s in nine) {
            val info = api().preview(export(s).path)
            assertEquals(s.code, 8, info["message_count"])
            assertEquals(s.code, 3, info["media_count"])
            assertEquals(s.code, 1, info["media_omitted_count"])
            assertNull(s.code, info["files_unmatched"])
        }
    }

    // ---- 9 -------------------------------------------------------------------------------------------------

    @Test
    fun aPastedLineOfAnotherNewStyleDoesNotDecide() {
        val sameForm = listOf(setOf(spanish, gujarati, bengali), setOf(chinese, japanese))
        for (own in nine) {
            for (other in nine) {
                // Some languages write one form (\d covers the Bengali digits; 9:05 and 09:05 are both read).
                if (other == own || sameForm.any { own in it && other in it }) continue
                val line = other.line(day1, "Rohan Mehta: hi")
                val chat = own.line(day1, "Meera Iyer: look at this") + "\nit said\n$line\n" +
                    own.line(day1.plusDays(1), "Rohan Mehta: yes") + "\n"
                val got = read(txt(own.fileName(), chat)).messages
                val at = "${own.code} with ${other.code}"
                assertEquals(at, listOf(day1, day1.plusDays(1)), got.map { it.timestamp })
                assertEquals(at, "yes", got[1].body)
            }
        }
    }

    // ---- 10 ------------------------------------------------------------------------------------------------

    @Test
    fun parseFileAndDetectFormatKnowNothingOfTheNine() {
        for (s in nine) {
            val f = export(s)
            assertNull(s.code, detectFormat(text(s).lines().map { cleanText(it) }))
            assertEquals(s.code, 0, parseFile(f, "rohan_mehta").count())
        }
    }
}
