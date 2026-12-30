package com.chatmailsync.core.mail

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
 * BUG-46: ten more languages, and the messages version 3.0.10 filed from such exports under WhatsApp's own wording.
 * The archives of 3.0.10 are written here by hand, from the lines of the export. Made-up chats only.
 */
class Bug46TenLanguagesTest {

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

    private class Style(
        val code: String,
        val date: String,
        val before: String,
        val after: String,
        val attached: String,
        val leftOut: String,
        val edited: String,
        val deleted: String,
    ) {
        fun fileName(chat: String = "Rohan Mehta") = "$before$chat$after"
        fun line(t: LocalDateTime, text: String) = "${t.format(DateTimeFormatter.ofPattern(date))} - $text"
    }

    private val english = Style("en", "dd/MM/yy, HH:mm", "WhatsApp Chat with ", "", " (file attached)", "<Media omitted>", "<This message was edited>", "You deleted this message")
    private val spanish = Style("es", "dd/MM/yy, H:mm", "Chat de WhatsApp con ", "", " (archivo adjunto)", "<Multimedia omitido>", "<Se edit\u00f3 este mensaje.>", "Eliminaste este mensaje.")
    private val french = Style("fr", "dd/MM/yyyy, HH:mm", "Discussion WhatsApp avec ", "", " (fichier joint)", "<M\u00e9dias omis>", "<Ce message a \u00e9t\u00e9 modifi\u00e9>", "Vous avez supprim\u00e9 ce message")
    private val italian = Style("it", "dd/MM/yy, HH:mm", "Chat WhatsApp con ", "", " (file allegato)", "<Media omessi>", "<Questo messaggio \u00e8 stato modificato>", "Hai eliminato questo messaggio.")
    private val hindi = Style("hi", "dd/MM/yy, HH:mm", "\u200e", " \u0915\u0947 \u0938\u093e\u0925 WhatsApp \u091a\u0948\u091f", " (\u092b\u093c\u093e\u0907\u0932 \u0905\u091f\u0948\u091a \u0915\u0940 \u0917\u0908)", "<\u092e\u0940\u0921\u093f\u092f\u093e \u0915\u0947 \u092c\u093f\u0928\u093e>", "<\u092f\u0939 \u092e\u0948\u0938\u0947\u091c \u090f\u0921\u093f\u091f \u0915\u093f\u092f\u093e \u0917\u092f\u093e \u0939\u0948>", "\u0906\u092a\u0928\u0947 \u092f\u0939 \u092e\u0948\u0938\u0947\u091c \u0921\u093f\u0932\u0940\u091f \u0915\u093f\u092f\u093e")
    private val russian = Style("ru", "dd.MM.yyyy, HH:mm", "\u0427\u0430\u0442 WhatsApp \u0441\u00a0\u043a\u043e\u043d\u0442\u0430\u043a\u0442\u043e\u043c ", "", " (\u0444\u0430\u0439\u043b \u0434\u043e\u0431\u0430\u0432\u043b\u0435\u043d)", "<\u0411\u0435\u0437 \u043c\u0435\u0434\u0438\u0430\u0444\u0430\u0439\u043b\u043e\u0432>", "<\u0421\u043e\u043e\u0431\u0449\u0435\u043d\u0438\u0435 \u0438\u0437\u043c\u0435\u043d\u0435\u043d\u043e>", "\u0412\u044b \u0443\u0434\u0430\u043b\u0438\u043b\u0438 \u0434\u0430\u043d\u043d\u043e\u0435 \u0441\u043e\u043e\u0431\u0449\u0435\u043d\u0438\u0435")
    private val dutch = Style("nl", "dd-MM-yyyy HH:mm", "WhatsApp-chat met ", "", " (bestand bijgevoegd)", "<Media weggelaten>", "<Dit bericht is bewerkt>", "Je hebt dit bericht verwijderd")
    private val polish = Style("pl", "dd.MM.yyyy, HH:mm", "Czat WhatsApp z ", "", " (za\u0142\u0105czony plik)", "<Pomini\u0119to multimedia>", "<Ta wiadomo\u015b\u0107 by\u0142a edytowana>", "Usun\u0105\u0142e\u015b(-\u0119\u0142a\u015b) t\u0119 wiadomo\u015b\u0107")
    private val portuguese = Style("pt", "dd/MM/yy, HH:mm", "Conversa no WhatsApp com ", "", " (ficheiro anexado)", "<Ficheiro n\u00e3o revelado>", "<Esta mensagem foi editada>", "Eliminou esta mensagem")
    private val marathi = Style("mr", "dd/MM/yy, H:mm", "\u200e", " \u092f\u093e\u0902\u091a\u094d\u092f\u093e\u0938\u094b\u092c\u0924\u091a\u0947 WhatsApp \u091a\u0945\u091f", " (\u092b\u093e\u0907\u0932 \u0938\u0902\u0932\u0917\u094d\u0928)", "<\u092e\u0940\u0921\u093f\u092f\u093e \u0935\u0917\u0933\u0923\u094d\u092f\u093e\u0924 \u0906\u0932\u093e>", "<This message was edited>", "\u0924\u0941\u092e\u094d\u0939\u0940 \u0939\u093e \u092e\u0947\u0938\u0947\u091c \u0939\u091f\u0935\u0932\u093e")
    private val tamil = Style("ta", "dd/MM/yy, HH:mm", "\u200e", " \u0b89\u0b9f\u0ba9\u0bcd WhatsApp \u0b89\u0bb0\u0bc8\u0baf\u0bbe\u0b9f\u0bb2\u0bcd", " \u0b87\u0ba3\u0bc8\u0b95\u0bcd\u0b95\u0baa\u0bcd\u0baa\u0b9f\u0bcd\u0b9f\u0ba4\u0bc1", "<\u0bae\u0bc0\u0b9f\u0bbf\u0baf\u0bbe \u0b87\u0ba3\u0bc8\u0b95\u0bcd\u0b95\u0baa\u0bcd\u0baa\u0b9f\u0bb5\u0bbf\u0bb2\u0bcd\u0bb2\u0bc8>", "<\u0b87\u0ba8\u0bcd\u0ba4 \u0bae\u0bc6\u0b9a\u0bc7\u0b9c\u0bcd \u0ba4\u0bbf\u0bb0\u0bc1\u0ba4\u0bcd\u0ba4\u0baa\u0bcd\u0baa\u0b9f\u0bcd\u0b9f\u0ba4\u0bc1>", "\u0b87\u0ba8\u0bcd\u0ba4 \u0bae\u0bc6\u0b9a\u0bc7\u0b9c\u0bc8 \u0ba8\u0bc0\u0b95\u0bcd\u0b95\u0bbf\u0ba9\u0bc0\u0bb0\u0bcd\u0b95\u0bb3\u0bcd")
    private val ten = listOf(spanish, french, italian, hindi, russian, dutch, polish, portuguese, marathi, tamil)
    private val meera = "Meera Iyer"
    private val rohan = "Rohan Mehta"
    private val day1 = LocalDateTime.of(2025, 3, 13, 9, 5)

    private enum class Kind { TEXT, PHOTO, LEFT_OUT, EDITED, DELETED }

    private class M(val at: LocalDateTime, val who: String, val kind: Kind, val value: String = "", val caption: String? = null)

    private val newestPhoto = "IMG-20250320-WA0009.jpg"

    private fun chat(newest: Boolean = false): List<M> = listOfNotNull(
        M(day1, meera, Kind.TEXT, "Reached home"),
        M(day1.plusMinutes(1), rohan, Kind.PHOTO, "IMG-20250313-WA0001.jpg", "the garden"),
        M(day1.plusMinutes(2), meera, Kind.PHOTO, "IMG-20250313-WA0002.jpg"),
        M(day1.plusMinutes(2), meera, Kind.PHOTO, "IMG-20250313-WA0003.jpg"),
        M(day1.plusDays(1), rohan, Kind.LEFT_OUT, caption = "an old picture"),
        M(day1.plusDays(1).plusMinutes(1), meera, Kind.LEFT_OUT),
        M(day1.plusDays(1).plusMinutes(2), meera, Kind.PHOTO, "notes.pdf"),
        M(day1.plusDays(2), rohan, Kind.EDITED, "See you at six"),
        M(day1.plusDays(2).plusMinutes(1), meera, Kind.DELETED),
        M(day1.plusDays(2).plusMinutes(2), meera, Kind.TEXT, "first line\nsecond line"),
        M(day1.plusDays(2).plusMinutes(3), rohan, Kind.TEXT, "note: bring bread"),
        if (newest) M(day1.plusDays(3), rohan, Kind.PHOTO, newestPhoto) else null,
    )

    private fun photosOf(messages: List<M>) = messages.filter { it.kind == Kind.PHOTO }.map { it.value }

    /** What follows "sender: " in the export. Without media WhatsApp writes the left-out note and no caption. */
    private fun body(s: Style, m: M, media: Boolean): String = when (m.kind) {
        Kind.TEXT -> m.value
        Kind.PHOTO -> if (media) "\u200E${m.value}${s.attached}" + (m.caption?.let { "\n$it" } ?: "") else s.leftOut
        Kind.LEFT_OUT -> s.leftOut + (if (media) m.caption?.let { "\n$it" } ?: "" else "")
        Kind.EDITED -> "${m.value} ${s.edited}"
        Kind.DELETED -> s.deleted
    }

    private fun text(s: Style, messages: List<M>, media: Boolean = true) = messages.joinToString("") { s.line(it.at, "${it.who}: ${body(s, it, media)}") + "\n" }

    private fun zip(dir: File, outer: String, inner: String, chat: String, media: List<String>): File = File(dir, "$outer.zip").also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("$inner.txt"))
            z.write(chat.toByteArray(Charsets.UTF_8))
            z.closeEntry()
            for (name in media) {
                z.putNextEntry(ZipEntry(name))
                z.write("content of $name".toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
    }

    private fun export(
        s: Style,
        dir: File = tmp.newFolder(),
        messages: List<M> = chat(),
        media: Boolean = true,
        name: String = rohan,
    ) = zip(dir, s.fileName(name), s.fileName(name), text(s, messages, media), if (media) photosOf(messages) else emptyList())

    private fun txt(fileName: String, chat: String, dir: File = tmp.newFolder()) = File(dir, "$fileName.txt").also { it.writeText(chat) }

    private fun read(f: File) = readChat(f, "rohan_mehta")

    private class Env(val root: File) {
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val processed = File(root, "processed")
        val unreadable = File(root, "unreadable")
        var opens = 0
        private val path = File(root, "state.db").absolutePath
        val repo = StateRepository(clock = { SyncTestSupport.FROZEN_NOW }) {
            opens++
            SqliteJdbcStateDb(path)
        }.also { it.initDb() }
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

    private enum class Run { COMPLETE, FAILED, PENDING }

    private class Filed(val ts: String, val sender: String, val body: String, val occurrence: Int)

    /** What 3.0.10 filed for [messages]: WhatsApp's own lines, word for word, with copies of a text numbered. */
    private fun rowsOf310(s: Style, messages: List<M>, media: Boolean = true, sender: (String) -> String = { it }): List<Filed> {
        val copies = HashMap<Triple<String, String, String>, Int>()
        return messages.map { m ->
            val lines = body(s, m, media).split('\n')
            val stored = (listOf(cleanText(lines[0])) + lines.drop(1)).joinToString("\n")
            val ts = m.at.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
            val who = sender(m.who)
            Filed(ts, who, stored, copies.merge(Triple(ts, who, stored), 1, Int::plus)!!)
        }
    }

    private fun archive(e: Env, id: String, shown: String, rows: List<Filed>, run: Run = Run.COMPLETE) {
        e.repo.upsertChat(id, shown, "old.zip", gmailThreadId = "T-old", gmailLabelId = fullLabelName(shown), anchorMessageId = "<a@x>")
        val runId = e.repo.startSyncRun(id)
        e.repo.insertMessageHashes(
            rows.map { StateRepository.HashEntry(StateRepository.computeMessageHash(id, it.ts, it.sender, it.body, it.occurrence), id, it.ts, runId) },
        )
        when (run) {
            Run.COMPLETE -> e.repo.completeSyncRun(runId, rows.maxOf { it.ts }, null, rows.size, rows.size, 0)
            Run.FAILED -> e.repo.failSyncRun(runId, "stopped")
            Run.PENDING -> Unit
        }
    }

    /** The id and name 3.0.10 gave the chat of an export in [s]: from the whole file name. */
    private fun chat310(s: Style, name: String = rohan) = extractChatInfo("${s.fileName(name)}.zip")

    private fun env310(s: Style, messages: List<M>, media: Boolean = true, run: Run = Run.COMPLETE): Pair<Env, String> {
        val e = env()
        val info = chat310(s)
        archive(e, info.chatId, info.displayName, rowsOf310(s, messages, media), run)
        return e to info.chatId
    }

    /**
     * Nothing goes out and one question holds exactly [photos] messages, all certain. All of them are without their
     * photo, unless [withoutPhoto] says fewer: the others lack only their caption.
     */
    private fun assertAsksForPhotos(at: String, e: Env, id: String, photos: Int, withoutPhoto: Int = photos) {
        val t = CountingTransport()
        val stats = sync(e, t)
        assertEquals("$at: sent", 0, t.insertCalls)
        assertEquals("$at: open", photos, stats.gapsOpen)
        val q = listGapQuestions(e.repo, e.inbox)
        assertEquals("$at: one question", 1, q.size)
        assertEquals(at, id, q[0].chatId)
        assertEquals("$at: certain", photos, q[0].before + q[0].between)
        assertEquals("$at: doubtful", 0, q[0].maybe)
        assertEquals("$at: without photo", withoutPhoto, q[0].withoutPhoto)
        assertEquals("$at: one chat", listOf(id), e.repo.listChats().map { it.chatId })
    }

    private fun answer(e: Env, id: String, add: Boolean) = answerGaps(e.repo, e.inbox, null, id, add, false)

    /** The decoded text of every part of type [type] of every email sent. */
    private fun sentParts(t: FakeMailTransport, type: String): String {
        val part = Regex("Content-Type: $type[\\s\\S]*?\\r?\\n\\r?\\n([A-Za-z0-9+/=\\r\\n]+)")
        return t.inserted.joinToString("\n") { mail ->
            part.findAll(String(mail.bytes, Charsets.ISO_8859_1)).joinToString("\n") {
                String(java.util.Base64.getMimeDecoder().decode(it.groupValues[1]), Charsets.UTF_8)
            }
        }
    }

    /** What the reader of the emails sees: their HTML texts. */
    private fun sentBodies(t: FakeMailTransport) = sentParts(t, "text/html")

    /** The emails sent as they are, headers included, their texts and their index parts. */
    private fun sentText(t: FakeMailTransport) = t.inserted.joinToString("\n") { String(it.bytes, Charsets.ISO_8859_1) } + "\n" + sentBodies(t) + "\n" + sentParts(t, "application/json")

    private fun times(text: String, part: String) = text.split(part).size - 1

    // ---- 1 -------------------------------------------------------------------------------------------------

    @Test
    fun eachOfTheTenGivesTheMessagesOfTheEnglishExport() {
        val expected = read(export(english)).messages
        assertEquals("the deleted note and the bare left-out note are no messages", 9, expected.size)
        assertEquals(photosOf(chat()), expected.mapNotNull { it.attachmentFilename })
        for (s in ten) {
            val f = export(s)
            val got = read(f)
            assertEquals(s.code, expected, got.messages)
            assertEquals(s.code, 0, got.unreadable)
            assertEquals(s.code, 0, countUnmatchedFiles(f, got.messages))
            val e = env()
            export(s, e.inbox)
            val stats = sync(e)
            assertEquals(s.code, 9, stats.messagesSynced)
            assertEquals(s.code, 0, stats.filesUnmatched)
            assertEquals(s.code, listOf(rohan), e.repo.listChats().map { it.displayName })
        }
    }

    // ---- 2 -------------------------------------------------------------------------------------------------

    @Test
    fun anArchiveOf3010IsSentNothingAndAskedAboutThePhotosOnly() {
        for (s in ten) {
            val (e, id) = env310(s, chat())
            export(s, e.inbox)
            assertAsksForPhotos(s.code, e, id, 4)
        }
    }

    @Test
    fun theNewestMessageBeingAPhotoIsAskedAboutAndNotSent() {
        for (s in ten) {
            val (e, id) = env310(s, chat(newest = true))
            export(s, e.inbox, chat(newest = true))
            assertAsksForPhotos(s.code, e, id, 5)
        }
    }

    @Test
    fun aFirstExportWithoutMediaAndThenOneWithItAsksAboutThePhotos() {
        for (s in ten) {
            val (e, id) = env310(s, chat(), media = false)
            export(s, e.inbox)
            // Four photos, and the caption of the photo that is left out of this export too.
            assertAsksForPhotos(s.code, e, id, 5, withoutPhoto = 4)
            answer(e, id, add = true)
            val t = FakeMailTransport()
            assertEquals(s.code, 5, sync(e, t).messagesSynced)
            assertEquals(s.code, 1, times(sentBodies(t), "an old picture"))
            assertEquals(s.code, 0, times(sentBodies(t), "Reached home"))

            export(s, e.inbox)
            val again = CountingTransport()
            assertEquals(s.code, 0, sync(e, again).gapsOpen)
            assertEquals(s.code, 0, again.insertCalls)
        }
    }

    @Test
    fun anAlbumOfOneMinuteKeepsEveryCaption() {
        val at = day1.plusMinutes(1)
        val album = listOf(
            M(day1, meera, Kind.TEXT, "Reached home"),
            M(at, rohan, Kind.PHOTO, "IMG-20250313-WA0001.jpg", "the harbour"),
            M(at, rohan, Kind.PHOTO, "IMG-20250313-WA0002.jpg"),
            M(at, rohan, Kind.LEFT_OUT, caption = "the old bridge"),
            M(at, rohan, Kind.LEFT_OUT),
        )
        for (s in ten) {
            for (media in listOf(false, true)) {
                val (e, id) = env310(s, album, media = media)
                export(s, e.inbox, album)
                // Filed without media, no caption was mailed; filed with it, the left-out photo's caption was.
                val open = if (media) 2 else 3
                assertAsksForPhotos("${s.code} $media", e, id, open, withoutPhoto = 2)
                answer(e, id, add = true)
                val t = FakeMailTransport()
                assertEquals(s.code, open, sync(e, t).messagesSynced)
                assertEquals(s.code, 1, times(sentBodies(t), "the harbour"))
                assertEquals(s.code, if (media) 0 else 1, times(sentBodies(t), "the old bridge"))

                export(s, e.inbox, album)
                val again = CountingTransport()
                assertEquals(s.code, 0, sync(e, again).gapsOpen)
                assertEquals(s.code, 0, again.insertCalls)
            }
        }
    }

    @Test
    fun afterNoSkipALongerExportSendsOnlyTheNewMessages() {
        for (s in ten) {
            val messages = chat(newest = true)
            val (e, id) = env310(s, messages)
            export(s, e.inbox, messages)
            sync(e)
            answer(e, id, add = false)
            val t = CountingTransport()
            assertEquals(s.code, 0, sync(e, t).messagesSynced)
            assertEquals(s.code, 0, t.insertCalls)
            export(s, e.inbox, messages + M(day1.plusDays(4), meera, Kind.TEXT, "one more"))
            val stats = sync(e)
            assertEquals(s.code, 1, stats.messagesSynced)
            assertEquals(s.code, 0, stats.gapsOpen)
            assertTrue(s.code, listGapQuestions(e.repo, e.inbox).isEmpty())
        }
    }

    @Test
    fun addThemFilesThePhotosOnceAndALaterGapIsStillCertain() {
        for (s in ten) {
            val (e, id) = env310(s, chat())
            export(s, e.inbox)
            sync(e)
            answer(e, id, add = true)
            val t = FakeMailTransport()
            assertEquals(s.code, 4, sync(e, t).messagesSynced)
            for (name in photosOf(chat())) assertTrue("${s.code} $name", sentText(t).contains(name))
            assertFalse(s.code, sentText(t).contains("Reached home"))

            export(s, e.inbox)
            val again = CountingTransport()
            val third = sync(e, again)
            assertEquals(s.code, 0, again.insertCalls)
            assertEquals(s.code, 0, third.gapsOpen)

            val gap = M(day1.plusHours(5), meera, Kind.TEXT, "never filed")
            export(s, e.inbox, (chat() + gap).sortedBy { it.at })
            val last = CountingTransport()
            sync(e, last)
            assertEquals(s.code, 0, last.insertCalls)
            val q = listGapQuestions(e.repo, e.inbox).single()
            assertEquals("${s.code}: certain", 1, q.between)
            assertEquals("${s.code}: doubtful", 0, q.maybe)
            assertEquals(s.code, 0, q.before + q.withoutPhoto)
        }
    }

    @Test
    fun askMeLaterSendsNothingAndKeepsTheExport() {
        for (s in ten) {
            val (e, id) = env310(s, chat())
            val f = export(s, e.inbox)
            assertAsksForPhotos(s.code, e, id, 4)
            assertAsksForPhotos(s.code, e, id, 4)
            assertTrue(s.code, f.exists())
        }
    }

    // ---- 3 -------------------------------------------------------------------------------------------------

    @Test
    fun rowsWithoutAMarkAreNotSentAgainAndThePhotosAreAskedAbout() {
        for (run in listOf(Run.FAILED, Run.PENDING)) {
            for (s in ten) {
                val (e, id) = env310(s, chat(), run = run)
                val f = export(s, e.inbox)
                assertAsksForPhotos("${s.code} $run", e, id, 4)
                assertTrue(s.code, f.exists())
                assertTrue("${s.code} $run", e.repo.getPendingRuns().isEmpty())
            }
        }
    }

    // ---- 4 -------------------------------------------------------------------------------------------------

    @Test
    fun englishAndThenEachOfTheTenSendsNothingTwice() {
        for (s in ten) {
            for (order in listOf(listOf(english, s), listOf(s, english))) {
                val at = "${order[0].code} then ${order[1].code}"
                val e = env()
                export(order[0], e.inbox)
                assertEquals(at, 9, sync(e).messagesSynced)
                val first = e.repo.listChats().map { it.chatId to it.displayName }
                export(order[1], e.inbox)
                val t = CountingTransport()
                val stats = sync(e, t)
                assertEquals(at, 0, t.insertCalls)
                assertEquals(at, 0, stats.filesHeld)
                assertEquals(at, 0, stats.gapsOpen)
                assertEquals(at, first, e.repo.listChats().map { it.chatId to it.displayName })
            }
        }
    }

    /** What a second export of the chat does, for the media choice of each of the two. */
    private fun second(first: Style, firstMedia: Boolean, then: Style, thenMedia: Boolean): List<Int> {
        val e = env()
        export(first, e.inbox, media = firstMedia)
        sync(e)
        export(then, e.inbox, media = thenMedia)
        val stats = sync(e)
        return listOf(stats.messagesSynced, stats.gapsOpen, stats.filesHeld, e.repo.listChats().size)
    }

    @Test
    fun withAndWithoutMediaAcrossLanguagesIsWhatEnglishDoes() {
        for ((a, b) in listOf(true to false, false to true)) {
            val asEnglish = second(english, a, english, b)
            for (s in ten) {
                assertEquals(s.code, asEnglish, second(english, a, s, b))
                assertEquals(s.code, asEnglish, second(s, a, english, b))
                assertEquals(s.code, asEnglish, second(s, a, s, b))
            }
        }
    }

    // ---- 5 -------------------------------------------------------------------------------------------------

    @Test
    fun aRenamedSenderSendsNothingTwice() {
        for (s in ten) {
            val e = env()
            val info = chat310(s)
            val renamed: (String) -> String = { if (it == meera) "Mira" else it }
            archive(e, info.chatId, info.displayName, rowsOf310(s, chat(), sender = renamed))
            val db = SqliteJdbcStateDb(File(e.root, "state.db").absolutePath)
            db.use {
                for (who in listOf("Mira", rohan)) {
                    it.exec(
                        "INSERT INTO chat_senders (chat_id, sender, first_seen, last_seen, msg_count) VALUES (?, ?, ?, ?, ?)",
                        listOf(info.chatId, who, SyncTestSupport.FROZEN_NOW, SyncTestSupport.FROZEN_NOW, 1),
                    )
                }
            }
            export(s, e.inbox)
            assertAsksForPhotos(s.code, e, info.chatId, 4)
        }
    }

    @Test
    fun aLinkedChatSendsNothingTwice() {
        for (s in ten) {
            val (e, id) = env310(s, chat())
            e.repo.addChatLink("rohan_m", id)
            export(s, e.inbox, name = "Rohan M")
            assertAsksForPhotos(s.code, e, id, 4)
        }
    }

    @Test
    fun aLegacyRecordSendsNothingTwiceAndStillAsksAboutThePhotos() {
        for (s in ten) {
            val e = env()
            archive(e, LEGACY_CHAT_ID, "Unknown Chat", rowsOf310(s, chat()).map { it })
            val f = export(s, e.inbox)
            val p = scanLinkProposals(e.repo, e.inbox).single()
            assertEquals(s.code, LinkKind.LEGACY, p.kind)
            applyLink(e.repo, p, f)
            val t = CountingTransport()
            val stats = sync(e, t)
            assertEquals(s.code, 0, t.insertCalls)
            assertEquals(s.code, 4, stats.gapsOpen)
            assertEquals(s.code, 4, listGapQuestions(e.repo, e.inbox).single().withoutPhoto)
        }
    }

    @Test
    fun anEmailOfAnOlderVersionIsNotUploadedAgain() {
        for (s in ten) {
            val messages = read(export(s)).messages
            val info = chat310(s)
            val e = env()
            val old = rowsOf310(s, chat()).map { StateRepository.computeMessageHash("rohan_mehta", it.ts, it.sender, it.body, it.occurrence) }
            e.repo.record(info.chatId, "<old@x>", old)
            var appends = 0
            val delivered = ArrayList<ParsedMessage>()
            val t = object : MailTransport {
                override fun labelsList() = emptyList<ImapTransport.Label>()
                override fun labelsCreate(name: String) = name
                override fun lookupStored(messageId: String, folder: String) = true
                override fun messagesInsert(rawMessageBytes: ByteArray, folder: String, threadId: String?): ImapTransport.InsertResult {
                    appends++
                    return ImapTransport.InsertResult("1", "t")
                }
            }
            pushChunks(
                transport = t,
                displayName = rohan,
                chunks = listOf(messages),
                labelId = "Folder",
                sleeper = { },
                pendingUploads = e.repo,
                pendingChatId = info.chatId,
                onChunk = { _, _, _, _, ms -> delivered += ms },
            )
            assertEquals(s.code, 0, appends)
            assertEquals(s.code, 9, delivered.size)
            assertTrue("${s.code}: a photo is recorded as its old wording", delivered.all { it.attachmentFilename == null })
        }
    }

    @Test
    fun aChatFiledWithDayAndMonthExchangedUnderTheOldWordingIsSentOnlyWhatIsNew() {
        for (s in ten) {
            // Month first, as that phone wrote it. Up to 3.0.9 the app filed it day first and left out the 15th and 16th.
            val monthFirst = Style(s.code, "M/d/yy, H:mm", s.before, s.after, s.attached, s.leftOut, s.edited, s.deleted)
            fun on(day: Int, hour: Int) = LocalDateTime.of(2025, 3, day, hour, 0)
            val filed = listOf(
                M(on(2, 9), meera, Kind.TEXT, "one"),
                M(on(4, 9), rohan, Kind.PHOTO, "IMG-20250304-WA0001.jpg", "the garden"),
                M(on(5, 9), meera, Kind.EDITED, "See you at six"),
                M(on(6, 9), rohan, Kind.LEFT_OUT, caption = "an old picture"),
            )
            val unfiled = listOf(
                M(on(15, 9), meera, Kind.TEXT, "never filed"),
                M(on(16, 9), rohan, Kind.PHOTO, "IMG-20250316-WA0002.jpg"),
            )
            val e = env()
            val info = chat310(monthFirst)
            val exchanged = filed.map {
                M(LocalDateTime.of(2025, it.at.dayOfMonth, it.at.monthValue, it.at.hour, 0), it.who, it.kind, it.value, it.caption)
            }
            archive(e, info.chatId, info.displayName, rowsOf310(monthFirst, exchanged))
            val f = export(monthFirst, e.inbox, filed + unfiled)

            val rows = e.repo.archivedRows(info.chatId)
            val read = readChat(f, info.chatId)
            assertEquals(s.code, 4, findMisreadMessages(info.chatId, read.messages, rows).count)
            // The renamed-chat search finds the photo and the others by their old wording too.
            assertEquals(s.code, 4, matchedExchanged(info.chatId, read.messages, rows).size)

            val t = FakeMailTransport()
            val stats = sync(e, t)
            assertEquals(s.code, 2, stats.messagesSynced)
            assertEquals(s.code, 0, stats.gapsOpen)
            assertTrue(s.code, sentText(t).contains("IMG-20250316-WA0002.jpg"))
            assertFalse(s.code, sentText(t).contains("IMG-20250304-WA0001.jpg"))
            assertTrue(s.code, listGapQuestions(e.repo, e.inbox).isEmpty())

            export(monthFirst, e.inbox, filed + unfiled)
            val again = CountingTransport()
            assertEquals(s.code, 0, sync(e, again).messagesSynced)
            assertEquals(s.code, 0, again.insertCalls)
        }
    }

    /** The same chat as [s] writes it on a phone that puts the month first, which the app up to 3.0.9 read day first. */
    private fun monthFirst(s: Style) = Style(s.code, "M/d/yy, H:mm", s.before, s.after, s.attached, s.leftOut, s.edited, s.deleted)

    private fun march(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2025, 3, day, hour, minute)

    private fun exchanged(messages: List<M>) = messages.map {
        M(LocalDateTime.of(2025, it.at.dayOfMonth, it.at.monthValue, it.at.hour, it.at.minute), it.who, it.kind, it.value, it.caption)
    }

    /**
     * A message of a day after the 12th: it shows that the export puts the month first. The app up to 3.0.9 left it
     * out, because day first it is no date, so it is new.
     */
    private fun late() = M(march(15, 9), meera, Kind.TEXT, "two")

    /** Filed without media: the photo and the left-out photo are one bare line each, and no caption is there. */
    private fun filedWithDayFirst() = listOf(
        M(march(2, 9), meera, Kind.TEXT, "one"),
        M(march(4, 9), rohan, Kind.PHOTO, "IMG-20250304-WA0001.jpg", "the garden"),
        M(march(5, 9), meera, Kind.EDITED, "See you at six"),
        M(march(6, 9), rohan, Kind.LEFT_OUT, caption = "an old picture"),
    )

    @Test
    fun atTheExchangedDateABareRowExplainsAPhotoButNotACaption() {
        for (language in ten) {
            val s = monthFirst(language)
            val filed = filedWithDayFirst()
            // A bare row of the next day's minute after: not the photo's own minute.
            val note = M(march(7, 11), rohan, Kind.LEFT_OUT)
            val other = M(march(7, 10), rohan, Kind.PHOTO, "IMG-20250307-WA0007.jpg")
            val e = env()
            val info = chat310(s)
            archive(e, info.chatId, info.displayName, rowsOf310(s, exchanged(filed + note), media = false))

            val read = readChat(export(s, messages = filed + other + note + late()), info.chatId)
            val misread = findMisreadMessages(info.chatId, read.messages, e.repo.archivedRows(info.chatId))
            assertEquals(s.code, "IMG-20250304-WA0001.jpg", read.messages[1].attachmentFilename)
            assertEquals(s.code, "IMG-20250307-WA0007.jpg", read.messages[4].attachmentFilename)
            // The text, the photo and the edited message; not the caption, and not the photo of another minute.
            assertEquals(s.code, listOf(true, true, true, false, false, false), read.messages.indices.map { misread.isMisread(it) })
        }
    }

    @Test
    fun aCaptionWhoseBareLineIsAtTheExchangedDateIsAskedAboutAndSentOnce() {
        for (language in ten) {
            val s = monthFirst(language)
            val filed = filedWithDayFirst()
            val e = env()
            val info = chat310(s)
            archive(e, info.chatId, info.displayName, rowsOf310(s, exchanged(filed), media = false))
            export(s, e.inbox, filed + late())

            // The new message goes out; the caption is asked about.
            val first = FakeMailTransport()
            val stats = sync(e, first)
            assertEquals(s.code, 1, stats.messagesSynced)
            assertEquals(s.code, 0, times(sentBodies(first), "an old picture"))
            assertEquals(s.code, 1, stats.gapsOpen)
            val q = listGapQuestions(e.repo, e.inbox).single()
            assertEquals(s.code, 1, q.before + q.between)
            assertEquals(s.code, 0, q.maybe)
            assertEquals(s.code, 0, q.withoutPhoto)
            answer(e, info.chatId, add = true)
            val t = FakeMailTransport()
            assertEquals(s.code, 1, sync(e, t).messagesSynced)
            assertEquals(s.code, 1, times(sentBodies(t), "an old picture"))
            assertEquals(s.code, 0, times(sentBodies(t), "the garden"))

            export(s, e.inbox, filed + late())
            val again = CountingTransport()
            assertEquals(s.code, 0, sync(e, again).gapsOpen)
            assertEquals(s.code, 0, again.insertCalls)

            // A chat filed rightly: a bare row that happens to sit at the exchanged date says nothing about the caption.
            val honest = env()
            val right = listOf(filed[0], M(LocalDateTime.of(2025, 6, 3, 9, 0), rohan, Kind.LEFT_OUT))
            archive(honest, info.chatId, info.displayName, rowsOf310(s, right, media = false))
            val new = listOf(filed[0], filed[3], late())
            val read = readChat(export(s, messages = new), info.chatId)
            val rows = honest.repo.archivedRows(info.chatId)
            val misread = findMisreadMessages(info.chatId, read.messages, rows)
            assertEquals(s.code, 0, misread.count)
            val old = findOldWordingMessages(info.chatId, read.messages, read.oldNotes, rows, misread, listOf(meera, rohan))
            assertFalse(s.code, old.isHeld(1))
            assertFalse(s.code, old.isFiled(1))
        }
    }

    // ---- 6 -------------------------------------------------------------------------------------------------

    @Test
    fun anotherRussianChatWithACyrillicNameGetsItsOwnRecord() {
        val mira = "\u041c\u0438\u0440\u0430"
        val anna = "\u0410\u043d\u043d\u0430"
        val first = chat310(russian, mira)
        assertEquals("whatsapp", first.chatId)
        val e = env()
        archive(e, first.chatId, first.displayName, rowsOf310(russian, chat()))
        val others = listOf(
            M(day1.plusDays(5), "Anita Rao", Kind.TEXT, "different chat"),
            M(day1.plusDays(5).plusMinutes(1), meera, Kind.TEXT, "yes, another one"),
        )
        export(russian, e.inbox, others, name = anna)
        val stats = sync(e)
        assertEquals(2, stats.messagesSynced)
        val chats = e.repo.listChats().associate { it.chatId to it.displayName }
        assertEquals(2, chats.size)
        assertEquals(first.displayName, chats["whatsapp"])
        assertEquals(anna, chats.entries.single { it.key != "whatsapp" }.value)
        assertEquals(chat().size, e.repo.countArchivedMessages("whatsapp"))

        export(russian, e.inbox, name = mira)
        val t = CountingTransport()
        sync(e, t)
        assertEquals(0, t.insertCalls)
        assertEquals(2, e.repo.listChats().size)
        assertEquals("whatsapp", listGapQuestions(e.repo, e.inbox).single().chatId)
    }

    @Test
    fun aRenamedRussianChatUnderTheSharedIdDoesNotTakeInAnotherOne() {
        val first = chat310(russian, "\u041c\u0438\u0440\u0430")
        // The user confirmed a rename to a name in Latin letters: the record keeps its id and carries the new name.
        val renamed = chat310(russian, "Mira").displayName
        val e = env()
        archive(e, first.chatId, renamed, rowsOf310(russian, chat()))
        val others = listOf(
            M(day1.plusDays(5), "Anita Rao", Kind.TEXT, "different chat"),
            M(day1.plusDays(5).plusMinutes(1), meera, Kind.TEXT, "yes, another one"),
        )
        export(russian, e.inbox, others, name = "\u0410\u043d\u043d\u0430")
        assertEquals(2, sync(e).messagesSynced)
        assertEquals(2, e.repo.listChats().size)
        assertEquals(renamed, e.repo.getChat("whatsapp")!!.displayName)
        assertEquals(chat().size, e.repo.countArchivedMessages("whatsapp"))
    }

    // ---- 7 -------------------------------------------------------------------------------------------------

    private fun everyWord() = ten.flatMap {
        listOf("IMG-1.jpg${it.attached}", it.leftOut, it.deleted, "later ${it.edited}")
    }.map { cleanText(it) }

    @Test
    fun anEnglishExportHoldingTheWordsKeepsEveryText() {
        val bodies = everyWord()
        val chat = bodies.joinToString("") { english.line(day1, "$meera: $it") + "\n" }
        val files = listOf(txt(english.fileName(), chat), zip(tmp.newFolder(), "Rohan", english.fileName(), chat, emptyList()))
        for (f in files) {
            val name = f.name
            val got = read(f).messages
            assertEquals(name, bodies, got.map { it.body })
            assertTrue(name, got.all { it.attachmentFilename == null && it.old.body == null })
        }
    }

    @Test
    fun aChatCalledByFrenchWordsKeepsItsNameInEnglish() {
        val called = french.fileName()
        val f = export(english, name = called)
        assertEquals(called, chatInfoFor(null, f).displayName)
    }

    @Test
    fun onlyTheWordsOfTheNamesLanguageApply() {
        val f = txt(
            french.fileName(),
            french.line(day1, "$meera: IMG-1.jpg${spanish.attached}") + "\n" +
                french.line(day1.plusMinutes(1), "$meera: IMG-2.jpg${french.attached}") + "\n",
        )
        val got = read(f).messages
        assertEquals("IMG-1.jpg${spanish.attached}", got[0].body)
        assertNull(got[0].attachmentFilename)
        assertEquals("IMG-2.jpg", got[1].attachmentFilename)
    }

    @Test
    fun aCopyNumberAndAChangedOuterNameStillFindTheLanguage() {
        val expected = read(export(english)).messages
        val copy = zip(tmp.newFolder(), french.fileName() + " (1)", french.fileName(), text(french, chat()), photosOf(chat()))
        assertEquals(expected, read(copy).messages)
        val renamed = zip(tmp.newFolder(), "holiday", french.fileName(), text(french, chat()), photosOf(chat()))
        assertEquals(expected, read(renamed).messages)
        assertEquals("holiday", chatInfoFor(null, renamed).displayName)
    }

    @Test
    fun spanishWordsInADottedChatFiledBy3010AreAskedAbout() {
        val dotted = Style("es", "dd.MM.yyyy, HH:mm", spanish.before, spanish.after, spanish.attached, spanish.leftOut, spanish.edited, spanish.deleted)
        val (e, id) = env310(dotted, chat())
        export(dotted, e.inbox)
        assertAsksForPhotos("dotted", e, id, 4)
    }

    @Test
    fun aNoteWithoutARowKeepsItsTime() {
        val messages = listOf(
            M(day1, meera, Kind.TEXT, "one"),
            M(day1.plusMinutes(1), meera, Kind.LEFT_OUT),
            M(day1.plusMinutes(2), meera, Kind.LEFT_OUT),
            M(day1.plusMinutes(3), rohan, Kind.TEXT, "two"),
        )
        val (e, id) = env310(italian, messages.filterIndexed { i, _ -> i != 2 })
        val got = readChat(export(italian, messages = messages), id)
        assertEquals(2, got.noteTimes.size)
        val rows = e.repo.archivedRows(id)
        val old = oldWordingOf(e.repo, id, got.messages, got.oldNotes, findMisreadMessages(id, got.messages, rows), rows)
        assertEquals(listOf(got.noteTimes[1]), old.noteTimesLeft(got.noteTimes))
    }

    @Test
    fun tamilWordsCountOnlyAfterAFileName() {
        val word = tamil.attached.trim()
        val bodies = listOf("the form is $word", "IMG-1.jpg $word", "notes $word")
        val f = zip(
            tmp.newFolder(),
            tamil.fileName(),
            tamil.fileName(),
            bodies.joinToString("") { tamil.line(day1, "$meera: $it") + "\n" },
            listOf("IMG-1.jpg", "notes"),
        )
        val got = read(f).messages
        assertEquals(bodies[0], got[0].body)
        assertNull(got[0].attachmentFilename)
        assertEquals("IMG-1.jpg", got[1].attachmentFilename)
        assertEquals(bodies[2], got[2].body)
        assertNull(got[2].attachmentFilename)
        assertEquals(1, countUnmatchedFiles(f, got))
    }

    // ---- 8, 9 ----------------------------------------------------------------------------------------------

    @Test
    fun thePreviewCountsPhotosAndLeftOutNotes() {
        val api = CoreApi(tmp.newFolder(), { SqliteJdbcStateDb(it.absolutePath) })
        val expected = api.preview(export(english).path)
        assertEquals(4, expected["media_count"])
        for (s in ten) {
            val info = api.preview(export(s).path)
            for (key in listOf("message_count", "media_count", "media_omitted_count")) {
                assertEquals("${s.code} $key", expected[key], info[key])
            }
            assertNull(s.code, info["files_unmatched"])
        }
    }

    @Test
    fun parseFileStillKnowsNothingOfTheWords() {
        for (s in ten) {
            val got = parseFile(export(s), "rohan_mehta").toList()
            // A dotted date is unknown to it, as before; in the other styles every line is a message, word for word.
            val lines = if (s === russian || s === polish) emptyList() else rowsOf310(s, chat()).map { it.body }
            assertEquals(s.code, lines, got.map { it.body })
            assertTrue(s.code, got.all { it.attachmentFilename == null })
        }
    }

    // ---- 11 ------------------------------------------------------------------------------------------------

    private fun long(count: Int): List<M> = (0 until count).map { i ->
        val at = day1.plusMinutes(i * 7L)
        val who = if (i % 2 == 0) meera else rohan
        if (i % 10 == 0) M(at, who, Kind.PHOTO, "IMG-$i.jpg") else M(at, who, Kind.TEXT, "line $i")
    }

    private fun timed(s: Style, count: Int): Pair<Long, Int> {
        val e = env()
        val info = chat310(s)
        archive(e, info.chatId, info.displayName, rowsOf310(s, long(count)))
        txt(s.fileName(), text(s, long(count)), e.inbox)
        e.opens = 0
        val t = CountingTransport()
        val start = System.nanoTime()
        sync(e, t)
        val millis = (System.nanoTime() - start) / 1_000_000
        assertEquals(s.code, 0, t.insertCalls)
        return millis to e.opens
    }

    @Test
    fun aLongArchiveOf3010IsJudgedWithoutADatabaseCallPerMessage() {
        val small = timed(french, 400)
        val large = timed(french, 4000)
        val inEnglish = timed(english, 4000)
        println("BUG-46 speed, 4000 messages: French archive of 3.0.10 ${large.first} ms, English ${inEnglish.first} ms")
        assertEquals("database opened as often for 4000 messages as for 400", small.second, large.second)
    }
}
