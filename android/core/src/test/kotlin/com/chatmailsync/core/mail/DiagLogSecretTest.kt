package com.chatmailsync.core.mail

import java.time.LocalDateTime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * QA-05: no secret in any diagnostic line. Drives the REAL [ImapTransport] and the REAL
 * [JvmImapConnection] against a scripted server whose replies echo a marker password, and asserts
 * the marker (raw and in its IMAP-quoted form) never reaches a `diagLog` line. The `:app` side of
 * the same rule (ConnectionCheck, ChaquopyCleanup, LinkAnswer and the Log calls) is in
 * `LogLinesSecretGuardTest` in the `:app` module.
 */
class DiagLogSecretTest {

    private val marker = "MARKERpw-7f3a-9c21"
    private val quotedMarker = ImapUtf7.quoteMailbox(marker)
    private val email = "meera.iyer@example.com"
    private val folder = "WhatsApp/Rohan Mehta"

    private fun forbidden() = listOf(marker, quotedMarker, quotedMarker.trim('"'))

    private fun assertNoMarker(text: String) {
        for (f in forbidden()) assertFalse("marker '$f' found in: $text", text.contains(f))
    }

    private fun raw(): ByteArray {
        val chunk = listOf(
            ParsedMessage(
                chatId = "c", timestamp = LocalDateTime.of(2019, 5, 3, 10, 15, 0),
                sender = "Meera Iyer", body = "hello",
            ),
        )
        val (b64, _) = MimeBuilder.buildMimeMessage(
            displayName = "Rohan Mehta", chunk = chunk, chunkSize = ChunkSize.Day,
            labelId = folder, messageId = "<wa-sync-qa05@local>",
        )
        return java.util.Base64.getUrlDecoder().decode(b64)
    }

    /**
     * A server that echoes the marker in its reply to LOGIN ([loginReply]) and in its reply to APPEND
     * ([appendStatus] plus [appendText]). Returns every diag line the transport wrote.
     */
    private fun drive(loginReply: String, appendStatus: String, appendText: String): Pair<List<String>, Throwable?> {
        val lines = mutableListOf<String>()
        var thrown: Throwable? = null
        ScriptedImapServer { c ->
            c.send("* OK [CAPABILITY IMAP4rev1] scripted server ready")
            while (true) {
                val line = c.readLine() ?: return@ScriptedImapServer
                val tag = line.substringBefore(' ')
                val cmd = line.substringAfter(' ', "")
                when {
                    cmd.startsWith("LOGIN ") -> {
                        c.send("$tag $loginReply")
                        if (!loginReply.startsWith("OK")) return@ScriptedImapServer
                    }
                    cmd == "LOGOUT" -> {
                        c.send("* BYE bye")
                        c.send("$tag OK LOGOUT completed")
                        return@ScriptedImapServer
                    }
                    cmd.startsWith("APPEND ") -> {
                        val size = Regex("\\{(\\d+)\\+?}$").find(cmd)!!.groupValues[1].toInt()
                        c.send("+ Ready")
                        c.readExactly(size)
                        c.readLine()
                        c.send("$tag $appendStatus $appendText")
                    }
                    else -> c.send("$tag OK done")
                }
            }
        }.use { server ->
            val t = ImapTransport(
                host = "127.0.0.1", port = server.port, email = email, password = marker,
                connectionFactory = {
                    JvmImapConnection.connectVia(server.plainOpener(), "127.0.0.1", server.port, email, marker, 5)
                },
                diagLog = { lines.add(it) },
            )
            try {
                t.messagesInsert(raw(), folder, null)
            } catch (e: Throwable) {
                thrown = e
            }
        }
        return lines to thrown
    }

    @Test(timeout = 30_000)
    fun markerEchoedInTheLoginReplyAndInAnAcceptedAppendNeverReachesADiagLine() {
        val (lines, thrown) = drive(
            loginReply = "OK LOGIN completed for $email with $marker / $quotedMarker",
            appendStatus = "OK",
            appendText = "[APPENDUID 1 7] stored, echo $marker and $quotedMarker",
        )
        assertTrue("the APPEND line must exist, or this test proves nothing: $lines $thrown", lines.any { it.startsWith("APPEND:") })
        lines.forEach { assertNoMarker(it) }
    }

    @Test(timeout = 30_000)
    fun markerEchoedInARefusedAppendNeverReachesADiagLineOrTheError() {
        val (lines, thrown) = drive(
            loginReply = "OK LOGIN completed $marker",
            appendStatus = "NO",
            appendText = "[PERMISSIONDENIED] rejected $marker / $quotedMarker",
        )
        assertTrue("the APPEND line must exist: $lines", lines.any { it.startsWith("APPEND:") && it.contains(", NO") })
        assertTrue("a refusal must be thrown", thrown is MailTransportError)
        lines.forEach { assertNoMarker(it) }
        assertNoMarker(thrown!!.message.orEmpty())
    }

    @Test(timeout = 30_000)
    fun markerEchoedInARefusedLoginLeavesNoMarkerInAnyLineOrTheError() {
        val (lines, thrown) = drive(
            loginReply = "NO [AUTHENTICATIONFAILED] bad login $marker $quotedMarker",
            appendStatus = "OK",
            appendText = "done",
        )
        assertTrue("a failed login must be thrown", thrown is MailTransportError)
        lines.forEach { assertNoMarker(it) }
        assertNoMarker(thrown!!.message.orEmpty())
    }

    /**
     * The F-02 lookup (EXAMINE then UID SEARCH, reached through [ImapTransport.lookupStored], as
     * PushChunks does after an uncertain APPEND). Every reply the server gives carries the marker.
     * [examineReply] and [searchReply] are the tagged replies; [dropOnSearch] closes the socket
     * instead of answering SEARCH. Returns every diag line and what was thrown (or the result).
     */
    private fun lookup(
        examineReply: String,
        searchReply: String,
        listsFolder: Boolean = true,
        dropOnSearch: Boolean = false,
    ): Triple<List<String>, Throwable?, Boolean?> {
        val lines = mutableListOf<String>()
        var thrown: Throwable? = null
        var result: Boolean? = null
        ScriptedImapServer { c ->
            c.send("* OK [CAPABILITY IMAP4rev1] scripted server ready")
            while (true) {
                val line = c.readLine() ?: return@ScriptedImapServer
                val tag = line.substringBefore(' ')
                val cmd = line.substringAfter(' ', "")
                when {
                    cmd.startsWith("LOGIN ") -> c.send("$tag OK LOGIN completed $marker $quotedMarker")
                    cmd.startsWith("EXAMINE ") -> {
                        c.send("* OK echo $marker $quotedMarker")
                        c.send("$tag $examineReply")
                    }
                    cmd.startsWith("LIST ") -> {
                        if (listsFolder) c.send("* LIST () \"/\" \"$folder\"")
                        c.send("$tag OK LIST completed $marker")
                    }
                    cmd.startsWith("UID SEARCH ") -> {
                        if (dropOnSearch) return@ScriptedImapServer
                        c.send("* SEARCH 41 $marker")
                        c.send("$tag $searchReply")
                    }
                    cmd == "LOGOUT" -> {
                        c.send("* BYE bye $marker")
                        c.send("$tag OK LOGOUT completed")
                        return@ScriptedImapServer
                    }
                    else -> c.send("$tag OK done")
                }
            }
        }.use { server ->
            val t = ImapTransport(
                host = "127.0.0.1", port = server.port, email = email, password = marker,
                connectionFactory = {
                    JvmImapConnection.connectVia(server.plainOpener(), "127.0.0.1", server.port, email, marker, 5)
                },
                diagLog = { lines.add(it) },
            )
            try {
                result = t.lookupStored("<wa-sync-qa05@local>", folder)
            } catch (e: Throwable) {
                thrown = e
            }
        }
        return Triple(lines, thrown, result)
    }

    private fun assertLookupClean(lines: List<String>, thrown: Throwable?) {
        assertTrue("an F-02 line must exist, or this proves nothing: $lines", lines.any { it.startsWith("F-02 lookup:") })
        lines.forEach { assertNoMarker(it) }
        if (thrown != null) assertNoMarker(thrown.message.orEmpty())
    }

    @Test(timeout = 30_000)
    fun markerEchoedInEveryReplyOfAFoundLookupNeverReachesADiagLine() {
        val (lines, thrown, result) = lookup("OK [READ-ONLY] EXAMINE completed $marker", "OK SEARCH completed $marker $quotedMarker")
        assertTrue("found expected: $lines $thrown", result == true && lines.contains("F-02 lookup: found"))
        assertLookupClean(lines, thrown)
    }

    @Test(timeout = 30_000)
    fun markerEchoedInAMissingFolderExamineReplyNeverReachesADiagLine() {
        val (lines, thrown, result) = lookup("NO [NONEXISTENT] no such mailbox $marker $quotedMarker", "OK x", listsFolder = false)
        assertTrue("not found expected: $lines $thrown", result == false && lines.contains("F-02 lookup: not found"))
        assertLookupClean(lines, thrown)
    }

    @Test(timeout = 30_000)
    fun markerEchoedInARefusedExamineLeavesNoMarkerInAnyLineOrTheError() {
        val (lines, thrown, _) = lookup("NO [SERVERBUG] refused $marker $quotedMarker", "OK x")
        assertTrue("a refused EXAMINE must be thrown: $lines $thrown", thrown is MailTransportError)
        assertTrue(thrown!!.message.orEmpty().startsWith("lookup: EXAMINE refused"))
        assertTrue(lines.contains("F-02 lookup: failed (MailTransportError)"))
        assertLookupClean(lines, thrown)
    }

    @Test(timeout = 30_000)
    fun markerEchoedInAThrottledExamineLeavesNoMarkerInAnyLineOrTheError() {
        val (lines, thrown, _) = lookup("NO [THROTTLED] too many requests $marker $quotedMarker", "OK x")
        assertTrue("a throttled EXAMINE must be thrown: $lines $thrown", thrown is MailTransportError)
        assertLookupClean(lines, thrown)
    }

    @Test(timeout = 30_000)
    fun markerEchoedInARefusedSearchLeavesNoMarkerInAnyLineOrTheError() {
        val (lines, thrown, _) = lookup("OK [READ-ONLY] ok", "NO [SERVERBUG] search refused $marker $quotedMarker")
        assertTrue("a refused SEARCH must be thrown: $lines $thrown", thrown is MailTransportError)
        assertTrue(thrown!!.message.orEmpty().startsWith("lookup: SEARCH refused"))
        assertLookupClean(lines, thrown)
    }

    @Test(timeout = 30_000)
    fun aConnectionDroppedDuringSearchLeavesNoMarkerInAnyLineOrTheError() {
        val (lines, thrown, _) = lookup("OK [READ-ONLY] ok $marker", "OK x", dropOnSearch = true)
        assertTrue("a dropped SEARCH must be thrown: $lines $thrown", thrown is MailTransportError)
        assertTrue(lines.any { it.startsWith("F-02 lookup: failed (") })
        assertLookupClean(lines, thrown)
    }

    // NEGATIVE (planted violation): the assertion really fails on a line that carries the marker,
    // raw or quoted, so the three tests above cannot pass just because the helper is blind.
    @Test
    fun theMarkerAssertionFailsOnAPlantedLeak() {
        for (leak in listOf("APPEND: 1 bytes, 0.1 s, NO: x $marker", "APPEND: 1 bytes, 0.1 s, NO: x $quotedMarker")) {
            var caught = false
            try {
                assertNoMarker(leak)
            } catch (_: AssertionError) {
                caught = true
            }
            if (!caught) fail("a planted leak must be caught: $leak")
        }
        assertNoMarker("APPEND: 1 bytes, 0.1 s, OK")
    }
}
