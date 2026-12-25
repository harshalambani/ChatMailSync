package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.time.OffsetDateTime
import java.util.Base64

/**
 * SEC-30 (N-06): a Stop that arrives while the transport is reconnecting sends nothing more. The reconnect is
 * the factory call; the test presses Stop from inside it. Stop at the other moments stays as it was.
 * N-10: markPossiblySent is gone.
 */
class StopDuringReconnectTest {

    /** One in-memory server. [onAppend] runs inside the APPEND, after the message was stored when [store] is true. */
    private class Server {
        val stored = mutableListOf<String>()
        val log = mutableListOf<String>()
        var connections = 0
        var onConnect: (Int) -> Unit = {}
        var onAppend: (Int) -> Unit = {}
        var appendFails = ArrayDeque<String>()

        fun appends() = log.count { it == "APPEND" }

        fun connect(): ImapConnection {
            connections++
            onConnect(connections)
            return object : ImapConnection {
                override val capabilities: List<String> = emptyList()
                override fun list(reference: String, pattern: String) = ImapResult("OK", listOf("(\\HasNoChildren) \"/\" \"INBOX\"", "(\\HasNoChildren) \"/\" \"WhatsApp/Meera Iyer\""))
                override fun create(mailboxWireArg: String) = ImapResult("OK", listOf("Completed"))
                override fun subscribe(mailboxWireArg: String) = ImapResult("OK", listOf("Completed"))
                override fun append(mailboxWireArg: String, flags: String?, internalDate: OffsetDateTime?, message: ByteArray): ImapResult {
                    log.add("APPEND")
                    val id = MessageHeaders.parse(normalizeCrlf(message))["Message-ID"].orEmpty()
                    onAppend(appends())
                    return when (appendFails.removeFirstOrNull() ?: "ok") {
                        "ok" -> {
                            stored.add(id)
                            ImapResult("OK", listOf("Completed"))
                        }

                        "abort" -> throw ImapAbortError("connection dropped")

                        "store-abort" -> {
                            stored.add(id)
                            throw ImapAbortError("connection dropped after store")
                        }

                        else -> error("bad step")
                    }
                }
                override fun examine(mailboxWireArg: String): ImapResult {
                    log.add("EXAMINE")
                    return ImapResult("OK", listOf("3 EXISTS"))
                }
                override fun uidSearchMessageId(messageId: String): ImapResult {
                    log.add("SEARCH")
                    val uids = stored.withIndex().filter { it.value == messageId }.map { (it.index + 1).toString() }
                    return ImapResult("OK", if (uids.isEmpty()) emptyList() else listOf(uids.joinToString(" ")))
                }
                override fun abort() {}
                override fun logout() {}
            }
        }
    }

    private val folder = "WhatsApp/Meera Iyer"
    private val id = "<wa-sync-stop1@local>"

    private fun raw(): ByteArray {
        val chunk = listOf(
            ParsedMessage(
                chatId = "c",
                timestamp = java.time.LocalDateTime.of(2019, 5, 3, 10, 15, 0),
                sender = "Meera Iyer",
                body = "hello",
            ),
        )
        val (b64, _) = MimeBuilder.buildMimeMessage(
            displayName = "Meera Iyer",
            chunk = chunk,
            chunkSize = ChunkSize.Day,
            labelId = folder,
            messageId = id,
        )
        return Base64.getUrlDecoder().decode(b64)
    }

    /** Lets the server press Stop on the transport that is connecting. */
    private class Holder {
        lateinit var t: ImapTransport
    }

    private fun transport(server: Server, holder: Holder = Holder()): ImapTransport = ImapTransport(
        host = "imap.example.com",
        port = 993,
        email = "me@example.com",
        password = "s3cret",
        connectionFactory = { server.connect() },
    ).also { holder.t = it }

    private fun assertStopped(t: ImapTransport) {
        try {
            t.messagesInsert(raw(), folder, null)
            fail("expected StopRequestedException")
        } catch (_: StopRequestedException) {
            // as wanted
        }
    }

    // ---- the new check -------------------------------------------------------------------------------

    @Test
    fun aStopDuringTheReconnectBeforeTheFirstUploadSendsNothingAndTheNextRunSendsItOnce() {
        val s = Server()
        val h = Holder()
        s.onConnect = { n -> if (n == 1) h.t.abort() }
        val t = transport(s, h)
        assertStopped(t)
        assertEquals("no APPEND went out", 0, s.appends())
        assertTrue("nothing was filed", s.stored.isEmpty())

        // The next run: a new transport, as after the app is reopened. The email goes out exactly once.
        s.onConnect = {}
        val result = transport(s).messagesInsert(raw(), folder, null)
        assertEquals(id, result.threadId)
        assertEquals(1, s.appends())
        assertEquals(listOf(id), s.stored)
    }

    @Test
    fun aStopDuringTheReconnectInsideTheLookupSendsNothingMoreAndTheNextRunSendsItOnce() {
        val s = Server()
        val h = Holder()
        // First APPEND is cut before the server kept it (conn 1); the lookup reconnects (conn 2): Stop comes there.
        s.appendFails.add("abort")
        s.onConnect = { n -> if (n == 2) h.t.abort() }
        assertStopped(transport(s, h))
        assertEquals("only the first, cut, upload: no second APPEND after the Stop", 1, s.appends())
        assertTrue(s.stored.isEmpty())

        s.onConnect = {}
        transport(s).messagesInsert(raw(), folder, null)
        assertEquals("sent once by the next run", 2, s.appends())
        assertEquals(listOf(id), s.stored)
    }

    // ---- Stop at the other moments: as today ---------------------------------------------------------

    @Test
    fun aStopBeforeTheLoopSendsNothing() {
        val s = Server()
        val t = transport(s)
        t.abort()
        assertStopped(t)
        assertEquals(0, s.appends())
        assertEquals("not even connected", 0, s.connections)
    }

    @Test
    fun aStopDuringTheUploadEndsTheEmailAfterThatOneUpload() {
        val s = Server()
        val h = Holder()
        s.onAppend = { h.t.abort() }
        s.appendFails.add("store-abort")
        assertStopped(transport(s, h))
        assertEquals(1, s.appends())
        // The server kept it. The next run looks it up only when it knows the id; a fresh transport sends blind,
        // which is why the app writes the pending row (SyncManager) -- here only the transport's own part.
        assertEquals(listOf(id), s.stored)
    }

    @Test
    fun aStopAfterTheReplyDoesNotUndoTheUpload() {
        val s = Server()
        val h = Holder()
        s.onAppend = { h.t.abort() }
        val result = transport(s, h).messagesInsert(raw(), folder, null)
        assertEquals(id, result.threadId)
        assertEquals(1, s.appends())
        assertEquals(listOf(id), s.stored)
    }

    @Test
    fun aLostReplyIsStillLookedUpBeforeAnythingIsSentAgain() {
        val s = Server()
        s.appendFails.add("store-abort")
        val result = transport(s).messagesInsert(raw(), folder, null)
        assertEquals("found, so not sent again", 1, s.appends())
        assertEquals(listOf(id), s.stored)
        assertEquals("1", result.id)
        assertTrue(s.log.indexOf("SEARCH") > s.log.indexOf("APPEND"))
    }

    // ---- N-10 ----------------------------------------------------------------------------------------

    @Test
    fun markPossiblySentIsGoneFromTheSources() {
        val main = mainSources()
        val hits = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { "markPossiblySent" in it.readText(Charsets.UTF_8) }.map { it.name }.toList()
        assertFalse("still named in $hits", hits.isNotEmpty())
        assertTrue(main.walkTopDown().any { it.name == "ImapTransport.kt" })
    }

    private fun mainSources(): File {
        val marker = "src/main/kotlin/com/chatmailsync/core/mail/ImapTransport.kt"
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        var depth = 0
        while (dir != null && depth < 8) {
            for (candidate in listOf(dir, File(dir, "core"), File(dir, "android/core"))) {
                if (File(candidate, marker).isFile) return File(candidate, "src/main/kotlin")
            }
            dir = dir.parentFile
            depth++
        }
        throw IllegalStateException("Could not find the core sources from user.dir=${System.getProperty("user.dir")}")
    }
}
