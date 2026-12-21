package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.time.LocalDateTime
import java.time.OffsetDateTime

/**
 * BUG-27 / D284: the email size limit is the SMALLER of the server's APPENDLIMIT and the provider preset,
 * and it is read after the push has connected, so one day packs the same on every run. Kotlin differs from
 * the frozen Python (advertised first) on purpose.
 */
class Bug27SizeLimitTest {

    private val name = "Meera Iyer"
    private val knownFolder = "WhatsApp/Meera Iyer"
    private val yahoo = "imap.mail.yahoo.com"
    private val mb = 1_000_000L

    private object NoSleep : Sleeper {
        override fun sleep(seconds: Double) {}
    }

    /** A scripted server: counts connections, records every APPEND and lookup. */
    private class Server(val caps: List<String>) {
        var connections = 0
        val appended = mutableListOf<ByteArray>()
        val stored = mutableListOf<String>()
        var appendCalls = 0
        var lookups = 0

        /** Connections numbered from 1 that are dead: every APPEND on them throws before storing anything. */
        val deadConnections = mutableSetOf<Int>()

        /** Connections that cannot even be opened. */
        var refuseConnect = false

        fun connect(): ImapConnection {
            if (refuseConnect) throw IOException("connect refused")
            val number = ++connections
            return object : ImapConnection {
                override val capabilities: List<String> = caps
                override fun list(reference: String, pattern: String) = ImapResult("OK", listOf("(\\HasNoChildren) \"/\" \"INBOX\"", "(\\HasNoChildren) \"/\" \"WhatsApp/Meera Iyer\""))
                override fun create(mailboxWireArg: String) = ImapResult("OK", listOf("Completed"))
                override fun subscribe(mailboxWireArg: String) = ImapResult("OK", listOf("Completed"))
                override fun append(
                    mailboxWireArg: String,
                    flags: String?,
                    internalDate: OffsetDateTime?,
                    message: ByteArray,
                ): ImapResult {
                    appendCalls++
                    if (number in deadConnections) throw IOException("connection reset (idle drop)")
                    appended.add(message)
                    stored.add(MessageHeaders.parse(normalizeCrlf(message))["Message-ID"].orEmpty())
                    return ImapResult("OK", listOf("Completed"))
                }
                override fun examine(mailboxWireArg: String): ImapResult {
                    lookups++
                    return ImapResult("OK", listOf("3 EXISTS"))
                }
                override fun uidSearchMessageId(messageId: String): ImapResult {
                    val uids = stored.withIndex().filter { it.value == messageId }.map { (it.index + 1).toString() }
                    return ImapResult("OK", if (uids.isEmpty()) emptyList() else listOf(uids.joinToString(" ")))
                }
                override fun logout() {}
            }
        }
    }

    private fun transport(host: String, server: Server) = ImapTransport(
        host = host,
        port = 993,
        email = "me@example.com",
        password = "s3cret",
        connectionFactory = { server.connect() },
    )

    /** Wraps a transport and records the order of prepare() and limit reads, and every limit it reported. */
    private class Spy(val inner: ImapTransport) : MailTransport by inner {
        val events = mutableListOf<String>()
        val limits = mutableListOf<Long>()
        override val maxMessageBytes: Long
            get() {
                events.add("limit")
                return inner.maxMessageBytes.also { limits.add(it) }
            }
        override fun prepare() {
            events.add("prepare")
            inner.prepare()
        }
    }

    private fun msgs(count: Int, bodyChars: Int): List<ParsedMessage> = (0 until count).map {
        ParsedMessage(
            chatId = "chat-1",
            timestamp = LocalDateTime.of(2026, 1, 5, 10, 0).plusMinutes(it.toLong()),
            sender = if (it % 2 == 0) "Meera Iyer" else "Rohan Mehta",
            body = "m$it " + "x".repeat(bodyChars),
        )
    }

    /** One tiny push; returns the limit the push saw. [knownChat] = the folder is already stored (no connect before packing). */
    private fun limitSeen(host: String, caps: List<String>, knownChat: Boolean): Long {
        val server = Server(caps)
        val spy = Spy(transport(host, server))
        pushChat(spy, name, msgs(1, 10), labelId = if (knownChat) knownFolder else null, sleeper = NoSleep)
        assertEquals(1, server.stored.size)
        return spy.limits.first()
    }

    // 1. Yahoo advertises more than the preset: 25 MB, whether or not a connection was open at the start.
    @Test
    fun yahooAdvertisingMoreThanThePresetGetsThePresetOnEveryRun() {
        for (known in listOf(false, true)) {
            assertEquals("knownChat=$known", 25 * mb, limitSeen(yahoo, listOf("APPENDLIMIT=27400000"), known))
        }
    }

    // 2. The server advertises less than the preset: the advertised limit wins, on every run.
    @Test
    fun aSmallerAdvertisedLimitWinsOnEveryRun() {
        for (known in listOf(false, true)) {
            assertEquals("knownChat=$known", 10 * mb, limitSeen(yahoo, listOf("APPENDLIMIT=10000000"), known))
        }
    }

    // 3. Advertised 0 or missing: the preset.
    @Test
    fun zeroOrMissingAppendLimitUsesThePreset() {
        for (caps in listOf(listOf("APPENDLIMIT=0"), emptyList(), listOf("APPENDLIMIT"))) {
            for (known in listOf(false, true)) {
                assertEquals("caps=$caps known=$known", 25 * mb, limitSeen(yahoo, caps, known))
            }
        }
    }

    // 4. A custom host has no preset: the advertised limit, else the 25 MB default.
    @Test
    fun aCustomHostUsesTheAdvertisedLimitElseTheDefault() {
        for (known in listOf(false, true)) {
            assertEquals(30 * mb, limitSeen("imap.custom.example.com", listOf("APPENDLIMIT=30000000"), known))
            assertEquals(DEFAULT_MAX_MESSAGE_BYTES, limitSeen("imap.custom.example.com", emptyList(), known))
        }
    }

    // 5. The original symptom: one day of big messages, packed the same on both runs, never above the 25 MB budget.
    @Test
    fun oneDayIsPackedIdenticallyWhetherOrNotAConnectionWasOpen() {
        val probe = HtmlRenderer.renderChunk(msgs(8, 100_000), name, null, "").wireBytes.toDouble()
        val perChar = probe / (8 * 100_000)
        // About 23.6 MB in total: above Yahoo's 22.5 MB budget, below the 24.7 MB budget of a 27.4 MB limit.
        val bodyChars = (23_600_000 / perChar / 8).toInt()
        val day = msgs(8, bodyChars)
        val total = HtmlRenderer.renderChunk(day, name, null, "").wireBytes
        assertTrue("precondition $total", total > effectiveBudget(25 * mb) && total < effectiveBudget(27_400_000L))

        fun run(known: Boolean): List<Int> {
            val server = Server(listOf("APPENDLIMIT=27400000"))
            pushChat(transport(yahoo, server), name, day, labelId = if (known) knownFolder else null, sleeper = NoSleep)
            return server.appended.map { it.size }
        }
        val newChat = run(false)
        val knownChat = run(true)
        assertEquals("same packing on both runs", newChat, knownChat)
        assertTrue("the day must be split: $newChat", newChat.size > 1)
        // Negative: no email is larger than the 25 MB limit's budget as the app measures it.
        val prepared = prepareEmails(listOf(day), name, null, 25 * mb)
        for (e in prepared) {
            assertTrue(e.rendered.wireBytes <= effectiveBudget(25 * mb))
        }
        assertEquals(prepared.size, newChat.size)
    }

    // 6. The limit is not read before the connection is open: prepare() comes first, and it opens the connection.
    @Test
    fun thePushConnectsBeforeItReadsTheLimit() {
        val server = Server(listOf("APPENDLIMIT=10000000"))
        val spy = Spy(transport(yahoo, server))
        pushChat(spy, name, msgs(1, 10), labelId = knownFolder, sleeper = NoSleep)
        assertEquals("prepare", spy.events.first())
        assertEquals("prepare", spy.events[spy.events.indexOfFirst { it == "limit" } - 1])
        assertEquals(1, server.connections)
    }

    // A dry run never connects and uses the preset.
    @Test
    fun aDryRunNeverConnectsAndUsesThePreset() {
        val server = Server(listOf("APPENDLIMIT=10000000"))
        val spy = Spy(transport(yahoo, server))
        pushChat(spy, name, msgs(1, 10), dryRun = true, sleeper = NoSleep)
        assertFalse("prepare" in spy.events)
        assertEquals(0, server.connections)
        assertEquals(25 * mb, spy.limits.first())
    }

    // 7. The early connection drops while the day is being packed: the first upload recovers through the
    // existing F-02 lookup, so nothing is lost and nothing is duplicated.
    @Test
    fun aConnectionThatDiedWhileIdleIsRecoveredWithoutDuplicates() {
        val server = Server(emptyList())
        server.deadConnections.add(1)
        val result = pushChat(transport(yahoo, server), name, msgs(3, 20), labelId = knownFolder, sleeper = NoSleep)
        assertEquals(1, result.results.size)
        assertEquals("one email stored, once", 1, server.stored.size)
        assertEquals(server.stored.toSet().size, server.stored.size)
        assertEquals("a second connection was opened", 2, server.connections)
        assertEquals("the lookup ran before the resend", 1, server.lookups)
        assertEquals(2, server.appendCalls)
    }

    // 8. A failed early connect fails the run exactly as a failed first upload does: the same error, nothing sent.
    @Test
    fun aFailedEarlyConnectFailsLikeAFailedFirstUpload() {
        val server = Server(emptyList())
        server.refuseConnect = true
        try {
            pushChat(transport(yahoo, server), name, msgs(1, 10), labelId = knownFolder, sleeper = NoSleep)
            fail("expected the run to fail")
        } catch (exc: MailTransportError) {
            assertEquals(503, exc.status)
            assertTrue(exc.message.orEmpty(), exc.message.orEmpty().startsWith("APPEND: network error"))
        }
        assertEquals(0, server.appendCalls)
        assertTrue(server.stored.isEmpty())
    }
}
