package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
 * BUG-43: exports with dots (German), no comma (Portuguese, Brazil) and the year first (English, Canada), and the
 * words WhatsApp writes in them. Made-up chats only (Meera Iyer, Rohan Mehta).
 */
class Bug43DateStylesTest {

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
        val date: String,
        val namePrefix: String,
        val attached: String,
        val leftOut: String,
        val deleted: String,
        val edited: String,
    ) {
        val fileName = "${namePrefix}Rohan Mehta"
        fun line(t: LocalDateTime, text: String) = "${t.format(DateTimeFormatter.ofPattern(date))} - $text"
    }

    private val english = Style("dd/MM/yy, HH:mm", "WhatsApp Chat with ", "(file attached)", "<Media omitted>", "You deleted this message", "<This message was edited>")
    private val german = Style(
        "dd.MM.yy, HH:mm",
        "WhatsApp-Chat mit ",
        "(Datei angeh\u00e4ngt)",
        "<Medien ausgeschlossen>",
        "Du hast diese Nachricht gel\u00f6scht.",
        "<Diese Nachricht wurde bearbeitet.>",
    )
    private val brazil = Style("dd/MM/yyyy HH:mm", "Conversa do WhatsApp com ", "(arquivo anexado)", "<M\u00eddia oculta>", "Mensagem apagada", "<Mensagem editada>")
    private val canada = Style("yyyy-MM-dd, HH:mm", "WhatsApp Chat with ", "(file attached)", "<Media omitted>", "You deleted this message", "<This message was edited>")
    private val all = listOf(english, german, brazil, canada)

    private val day1 = LocalDateTime.of(2025, 3, 3, 9, 5)
    private val files = listOf("IMG-20250303-WA0001.jpg", "IMG-20250303-WA0002.jpg", "notes.pdf")

    /** The same chat in the words of [s]; without media, WhatsApp writes the left-out note and no caption. */
    private fun text(s: Style, media: Boolean = true): String {
        fun file(name: String, caption: String?) = if (media) {
            "\u200E$name ${s.attached}" + (caption?.let { "\n$it" } ?: "")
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

    private fun export(s: Style, media: Boolean = true, dir: File = tmp.newFolder()) = zip(dir, s.fileName, text(s, media), if (media) files else emptyList())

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

    // ---- 1 and 9 -------------------------------------------------------------------------------------------

    @Test
    fun eachLanguageGivesTheSameMessagesAsEnglish() {
        val expected = read(export(english)).messages
        assertEquals("the deleted note is no message", 7, expected.size)
        assertEquals(files, expected.mapNotNull { it.attachmentFilename })
        for (s in all) {
            val f = export(s)
            val got = read(f)
            assertEquals(s.date, expected, got.messages)
            assertEquals(0, got.unreadable)
            assertEquals(0, countUnmatchedFiles(f, got.messages))
            assertFalse(got.messages.any { it.body == s.deleted || isLeftOutMediaNote(it.body) })
            val e = env()
            export(s, dir = e.inbox)
            val stats = sync(e)
            assertEquals(7, stats.messagesSynced)
            assertEquals(0, stats.filesUnmatched)
            assertEquals(0, stats.filesFailed)
            assertEquals(listOf("Rohan Mehta"), e.repo.listChats().map { it.displayName })
        }
    }

    @Test
    fun parseFileAndDetectFormatKnowNothingOfTheNewStyles() {
        for (s in listOf(german, brazil, canada)) {
            val f = export(s)
            assertNull(detectFormat(text(s).lines()))
            assertEquals(0, parseFile(f, "rohan_mehta").count())
        }
        val f = export(english)
        assertEquals(parseFile(f, "rohan_mehta").toList(), read(f).messages)
    }

    // ---- 2 -------------------------------------------------------------------------------------------------

    @Test
    fun aChatExportedInASecondLanguageSendsNothingTwice() {
        for (order in listOf(all, all.reversed(), listOf(german, english, canada, brazil))) {
            val e = env()
            for ((i, s) in order.withIndex()) {
                val f = export(s, dir = e.inbox)
                assertTrue("no question", findLinkProposals(e.repo, f, chatInfoFor(e.repo, f)).isEmpty())
                val t = CountingTransport()
                val stats = sync(e, t)
                assertEquals("${s.date} at place $i", if (i == 0) 7 else 0, stats.messagesSynced)
                if (i > 0) assertEquals(0, t.insertCalls)
                assertEquals(0, stats.filesHeld)
                assertEquals(0, stats.gapsOpen)
                assertEquals(1, e.repo.listChats().size)
            }
        }
    }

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
            for (s in listOf(german, brazil, canada)) {
                assertEquals(s.date, asEnglish, second(english, a, s, b))
                assertEquals(s.date, asEnglish, second(s, a, english, b))
                assertEquals(s.date, asEnglish, second(s, a, s, b))
            }
        }
    }

    // ---- 3 -------------------------------------------------------------------------------------------------

    @Test
    fun thePhonesRegionDoesNotTurnTheNewStylesRound() {
        val days = listOf(LocalDateTime.of(2025, 3, 5, 9, 0), LocalDateTime.of(2025, 4, 6, 9, 0))
        for (order in listOf("MDY", "DMY")) {
            useRegion(order)
            for (s in listOf(german, brazil, canada)) {
                assertEquals("$order ${s.date}", 7, read(export(s)).messages.size)
                val short = txt(s.fileName, days.joinToString("") { s.line(it, "Meera Iyer: hello") + "\n" })
                assertEquals("$order ${s.date}", days, read(short).messages.map { it.timestamp })
            }
        }
    }

    // ---- 4 -------------------------------------------------------------------------------------------------

    @Test
    fun aPastedLineOfAnotherStyleDoesNotDecide() {
        val pasted = "12/3/25, 9:41 - Rohan Mehta: hi"
        val f = txt(german.fileName, german.line(day1, "Meera Iyer: look at this") + "\nit said\n$pasted\n" + german.line(day1.plusDays(1), "Rohan Mehta: yes") + "\n")
        val got = read(f).messages
        assertEquals(2, got.size)
        assertEquals("look at this\nit said\n$pasted", got[0].body)

        val other = txt(english.fileName, english.line(day1, "Meera Iyer: look") + "\n25.12.25, 09:05 - Rohan: hallo\n" + english.line(day1, "Rohan Mehta: yes") + "\n")
        assertEquals(parseFile(other, "rohan_mehta").toList(), read(other).messages)
    }

    @Test
    fun aPastedLineOfAnotherNewStyleDoesNotDecideEither() {
        for ((own, other) in listOf(canada to german, canada to brazil, brazil to german)) {
            val line = other.line(day1, "Rohan Mehta: hi")
            val chat = own.line(day1, "Meera Iyer: look at this") + "\nit said\n$line\n" + own.line(day1.plusDays(1), "Rohan Mehta: yes") + "\n"
            val got = read(txt(own.fileName, chat)).messages
            assertEquals("${own.date} with ${other.date}", listOf(day1, day1.plusDays(1)), got.map { it.timestamp })
            assertEquals("look at this\nit said\n$line", got[0].body)
            assertEquals("yes", got[1].body)
        }
    }

    // ---- 5 -------------------------------------------------------------------------------------------------

    @Test
    fun otherWordsInAnOldStyleStayAsTheyAre() {
        val f = txt(
            english.fileName,
            listOf(
                english.line(day1, "Meera Iyer: IMG-1.jpg (arquivo anexado)"),
                english.line(day1, "Rohan Mehta: <M\u00eddia oculta>"),
                english.line(day1, "Meera Iyer: Mensagem apagada"),
                english.line(day1, "Rohan Mehta: later <Mensagem editada>"),
            ).joinToString("") { "$it\n" },
        )
        val got = read(f).messages
        assertEquals(parseFile(f, "rohan_mehta").toList(), got)
        assertEquals(
            listOf("IMG-1.jpg (arquivo anexado)", "<M\u00eddia oculta>", "Mensagem apagada", "later <Mensagem editada>"),
            got.map { it.body },
        )
        assertTrue(got.all { it.attachmentFilename == null })
    }

    // ---- 6 -------------------------------------------------------------------------------------------------

    @Test
    fun otherDateFormsAreNotReadAndTheExportIsKept() {
        val forms = listOf(
            "25.12.25 09:05",
            "2025-12-25, 6:05 p.m.",
            "2025-12-25, 6:05 PM",
            "25-12-25, 09:05",
            "2025.12.25, 09:05",
        )
        for (form in forms) {
            val chat = "$form - Meera Iyer: one\n$form - Rohan Mehta: two\n"
            assertTrue(form, read(txt(english.fileName, chat)).messages.isEmpty())
            val e = env()
            txt(english.fileName, chat, e.inbox)
            val t = CountingTransport()
            val stats = sync(e, t)
            assertEquals(form, 0, t.insertCalls)
            assertEquals(1, stats.filesFailed)
            assertEquals(chat, File(e.unreadable, "${english.fileName}.txt").readText())
        }
    }

    // ---- 7 -------------------------------------------------------------------------------------------------

    @Test
    fun aWordInTheMiddleIsNoNote() {
        val bodies = listOf(
            "<Medien ausgeschlossen> stand da",
            "schau\nIMG-1.jpg (Datei angeh\u00e4ngt)",
            "<Diese Nachricht wurde bearbeitet.> stand da",
            "er schrieb: Du hast diese Nachricht gel\u00f6scht.",
        )
        val f = txt(german.fileName, bodies.joinToString("") { german.line(day1, "Meera Iyer: $it") + "\n" })
        val got = read(f).messages
        assertEquals(bodies, got.map { it.body })
        assertTrue(got.all { it.attachmentFilename == null })
    }

    // ---- 8 -------------------------------------------------------------------------------------------------

    @Test
    fun theWordsBeforeTheChatsNameAreDropped() {
        val cyrillic = "\u041c\u0438\u0440\u0430"
        for (prefix in listOf("WhatsApp Chat with ", "WhatsApp-Chat mit ", "WhatsApp Chat mit ", "Conversa do WhatsApp com ", "CONVERSA DO WHATSAPP COM ")) {
            fun nameOf(rest: String) = chatInfoFor(null, File("$prefix$rest.zip"))
            assertEquals(prefix, ChatInfo("rohan_mehta", "Rohan Mehta"), nameOf("Rohan Mehta"))
            assertEquals(prefix, ChatInfo("rohan_mehta", "Rohan Mehta"), nameOf("Rohan Mehta (1)"))
            assertEquals(prefix, "Goa Trip (2024)", nameOf("Goa Trip (2024)").displayName)
            assertEquals(prefix, ChatInfo(nameDerivedChatId(cyrillic), cyrillic), nameOf(cyrillic))
            assertEquals("Rohan Mehta", nameWithoutExportPrefix("${prefix}Rohan Mehta"))
        }
        val f = export(german)
        assertEquals("Meera Iyer", deriveFromOneToOne(chatInfoFor(null, f).displayName, read(f).messages.map { it.sender }))
    }

    @Test
    fun aChatFiledUnderTheWholePortugueseNameKeepsItsId() {
        val whole = "Conversa do WhatsApp com Rohan Mehta"
        val chat = "03/03/2025, 09:05 - Meera Iyer: one\n03/03/2025, 09:06 - Rohan Mehta: two\n"
        val e = env()
        // The name an earlier version gave this chat: the whole file name.
        txt("WhatsApp Chat with $whole", chat, e.inbox)
        assertEquals(2, sync(e).messagesSynced)
        val id = e.repo.listChats().single().chatId
        assertEquals("conversa_do_whatsapp_com_rohan_mehta", id)

        val f = txt(whole, chat, e.inbox)
        assertEquals(ChatInfo(id, whole), chatInfoFor(e.repo, f))
        val t = CountingTransport()
        assertEquals(0, sync(e, t).messagesSynced)
        assertEquals(0, t.insertCalls)
        assertEquals(listOf(id), e.repo.listChats().map { it.chatId })
    }

    @Test
    fun theGermanNameWithASpaceIsTheSameChat() {
        val meera = ChatInfo("meera_iyer", "Meera Iyer")
        for (prefix in listOf("WhatsApp Chat mit ", "WhatsApp-Chat mit ", "WhatsApp Chat with ")) {
            assertEquals(prefix, meera, chatInfoFor(null, File("${prefix}Meera Iyer.zip")))
            assertEquals(prefix, meera, chatInfoFor(null, File("${prefix}Meera Iyer (1).zip")))
            assertEquals(prefix, "Meera Iyer", nameWithoutExportPrefix("${prefix}Meera Iyer"))
        }
    }

    @Test
    fun aChatFiledUnderTheWholeGermanNameWithASpaceKeepsItsId() {
        val whole = "WhatsApp Chat mit Meera Iyer"
        val chat = "03/03/2025, 09:05 - Meera Iyer: one\n03/03/2025, 09:06 - Rohan Mehta: two\n"
        val e = env()
        // The name an earlier version gave this chat: the whole file name.
        txt("WhatsApp Chat with $whole", chat, e.inbox)
        assertEquals(2, sync(e).messagesSynced)
        val id = e.repo.listChats().single().chatId
        assertEquals("whatsapp_chat_mit_meera_iyer", id)

        repeat(2) {
            val f = txt(whole, chat, e.inbox)
            assertEquals(ChatInfo(id, whole), chatInfoFor(e.repo, f))
            val t = CountingTransport()
            assertEquals(0, sync(e, t).messagesSynced)
            assertEquals(0, t.insertCalls)
            assertEquals(listOf(id), e.repo.listChats().map { it.chatId })
        }
    }

    @Test
    fun theGermanWordsWithASpaceAreNotCutFromOtherNames() {
        for (alone in listOf("WhatsApp Chat mit", "WhatsApp Chat mit ")) {
            assertEquals(alone, alone, nameWithoutExportPrefix(alone))
            assertEquals(alone, extractChatInfo("$alone.zip"), chatInfoFor(null, File("$alone.zip")))
        }
        val named = "WhatsApp Chat with mit Meera Iyer"
        assertEquals("mit Meera Iyer", chatInfoFor(null, File("$named.zip")).displayName)
        assertEquals("mit Meera Iyer", nameWithoutExportPrefix(named))
    }

    // ---- 10 ------------------------------------------------------------------------------------------------

    @Test
    fun thePreviewCountsPhotosAndLeftOutNotesInEveryLanguage() {
        for (s in all) {
            val info = api().preview(export(s).path)
            assertEquals(s.date, 7, info["message_count"])
            assertEquals(s.date, 3, info["media_count"])
            assertEquals(s.date, 1, info["media_omitted_count"])
            assertNull(info["files_unmatched"])
        }
    }

    // ---- 11 ------------------------------------------------------------------------------------------------

    @Test
    fun anInterruptedGermanRunSendsTheRestOnce() {
        val e = env()
        export(german, dir = e.inbox)
        val before = CountingTransport(crashAt = 2)
        try {
            sync(e, before)
            fail("the simulated process death should escape run()")
        } catch (_: ProcessDeath) {
            // expected
        }
        val after = CountingTransport()
        val stats = sync(e, after)
        assertEquals("one day went before the stop, two days are left", 2, after.insertCalls)
        assertEquals(0, stats.filesFailed)
        assertEquals(0, stats.gapsOpen)
        export(german, dir = e.inbox)
        val again = CountingTransport()
        sync(e, again)
        assertEquals(0, again.insertCalls)
    }

    // ---- 12 ------------------------------------------------------------------------------------------------

    @Test
    fun aLanguageThatIsNotKnownIsReadWordForWord() {
        val bodies = listOf("IMG-20250303-WA0001.jpg (words the app does not know)", "<some other note>", "hello")
        val chat = bodies.joinToString("") { german.line(day1, "Meera Iyer: $it") + "\n" }
        val f = zip(tmp.newFolder(), "Czat z Rohan Mehta", chat, listOf("IMG-20250303-WA0001.jpg"))
        val got = read(f).messages
        assertEquals(bodies, got.map { it.body })
        val a = api()
        val info = a.preview(f.path)
        assertEquals(1, info["files_unmatched"])
        assertTrue(a.formatPreview(info).contains(previewUnmatchedLine(1)))
        val e = env()
        zip(e.inbox, "Czat z Rohan Mehta", chat, listOf("IMG-20250303-WA0001.jpg"))
        val stats = sync(e)
        assertEquals(3, stats.messagesSynced)
        assertEquals(1, stats.filesUnmatched)
    }
}
