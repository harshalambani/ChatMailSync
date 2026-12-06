package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * QA-05: no secret in any log line, the `:app` half. (The IMAP transport's own diag lines, with a
 * marker password and a server that echoes it, are in `DiagLogSecretTest` in `:core`.)
 *
 * STATIC rule. A message built for `android.util.Log` (`Log.i/w/e/d/v`, 12 calls in `app/src/main`
 * today) or handed to one of the four callback producers (`log(...)` in ConnectionCheck.kt,
 * ChaquopyCleanup.kt and LinkAnswer.kt, `diagLog(...)` in :core's ImapTransport.kt) may not be built
 * from an identifier that names a secret. Only identifiers are examined: the words inside string
 * literals are user-facing text, not values. Pattern: [SECRET_NAME] (case-insensitive) on every
 * identifier in the message argument, including identifiers inside `${...}` templates.
 * A call whose message is the bare lambda parameter `it` is a FORWARDER: it passes on text some producer
 * built, so it is allowed only when listed in [FORWARDERS], each with the producer it forwards and why
 * that producer is clean. A new forwarder fails until it is reviewed and added.
 *
 * ALLOWLIST of secret-named identifiers: none. (Add an entry to [SECRET_ALLOW] with a reason, never a
 * wider pattern.)
 *
 * RUNTIME rule. The producers that run in a JVM test are driven with a marker password that the
 * failing check, or the thrown exception, carries; no log line may contain it.
 */
class LogLinesSecretGuardTest {

    private val marker = "MARKERpw-7f3a-9c21"

    private val androidDir: File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(it, File(it, "android")) }
            .first { File(it, "app/src/main/java/com/chatmailsync/app/MainActivity.kt").isFile }

    private val appMain = File(androidDir, "app/src/main/java/com/chatmailsync/app")
    private val imapTransport = File(androidDir, "core/src/main/kotlin/com/chatmailsync/core/mail/ImapTransport.kt")

    private val logCall = Regex("""\bLog\.[diewv]\(""")
    private val producerLogCall = Regex("""(?<![\w.])log\(""")
    private val diagLogCall = Regex("""(?<![\w.])diagLog\(""")

    private data class Hit(val where: String, val message: String, val identifiers: Set<String>)

    private fun appKotlinFiles() =
        appMain.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()

    // ---- static scan ------------------------------------------------------------------------

    @Test
    fun noLogCallOrProducerMessageIsBuiltFromASecretNamedIdentifier() {
        val logHits = appKotlinFiles().flatMap { scan(it.readText(), logCall, it.name, tagArgs = 1) }
        val producerHits = listOf("ConnectionCheck.kt", "ChaquopyCleanup.kt", "LinkAnswer.kt").flatMap {
            scan(File(appMain, it).readText(), producerLogCall, it, tagArgs = 0)
        }
        val diagHits = scan(imapTransport.readText(), diagLogCall, imapTransport.name, tagArgs = 0)

        // The inventory this guard stands on: if it shrinks, the scanner went blind.
        assertEquals("android.util.Log calls in app/src/main", 12, logHits.size)
        assertTrue("producer log( calls: ${producerHits.size}", producerHits.size >= 4)
        assertTrue("diagLog( calls in ImapTransport.kt: ${diagHits.size}", diagHits.size >= 5)

        val bad = (logHits + producerHits + diagHits).flatMap { h ->
            secretIdentifiers(h).map { "${h.where}: ${h.message.take(100)}  [$it]" }
        }
        if (bad.isNotEmpty()) fail("a log message is built from a secret-named identifier:\n" + bad.joinToString("\n"))
    }

    /** The forwarders found must be exactly the reviewed set. */
    @Test
    fun everyForwardingLogCallIsAReviewedOne() {
        val found = appKotlinFiles()
            .flatMap { scan(it.readText(), logCall, it.name, tagArgs = 1) }
            .filter { it.message.trim() == "it" }
            .map { it.where.substringBefore(" ") }
        assertEquals("forwarding Log calls (file:call index) vs the reviewed list", FORWARDERS.keys.sorted(), found.sorted())
    }

    // ---- planted violations (the scanner must be able to fail) ------------------------------

    @Test
    fun scannerFlagsAPlantedSecretInALogCall() {
        val planted = listOf(
            "Log.i(TAG, \"pw=\$password\")",
            "Log.w(TAG, \"x\" + appPassword)",
            "Log.e(TAG, \"t: \${creds.secretValue}\")",
            "Log.d(TAG, accessToken)",
        )
        for (src in planted) {
            val hits = scan(src, logCall, "Planted.kt", tagArgs = 1)
            assertEquals("one call in: $src", 1, hits.size)
            assertTrue("must be flagged: $src", secretIdentifiers(hits[0]).isNotEmpty())
        }
        val producer = scan("log(\"x: \${cipherText}\")", producerLogCall, "P.kt", tagArgs = 0)
        assertTrue(secretIdentifiers(producer.single()).isNotEmpty())
        val diag = scan("diagLog(\"x: \" + password)", diagLogCall, "D.kt", tagArgs = 0)
        assertTrue(secretIdentifiers(diag.single()).isNotEmpty())
    }

    @Test
    fun scannerLeavesCleanMessagesAlone() {
        val clean = listOf(
            "Log.i(TAG, \"check_connection: finished, ok=\$connected\")",
            "Log.w(TAG, \"link answer failed: \${e.javaClass.simpleName}\")",
            "Log.i(TAG, \"password rejected by the server\")", // words in a literal are text, not a value
            "Log.w(TAG, \"chaquopy cleanup incomplete: \$failures item(s)\")",
        )
        for (src in clean) {
            val hits = scan(src, logCall, "Clean.kt", tagArgs = 1)
            assertEquals(src, 1, hits.size)
            assertTrue("must not be flagged: $src ${hits[0].identifiers}", secretIdentifiers(hits[0]).isEmpty())
        }
    }

    @Test
    fun scannerSeesAForwarder() {
        val hits = scan("x = { Log.w(\"T\", it) }", logCall, "F.kt", tagArgs = 1)
        assertEquals("it", hits.single().message.trim())
    }

    // ---- runtime ----------------------------------------------------------------------------

    @Test(timeout = 30_000)
    fun aFailingConnectionCheckThatCarriesThePasswordLogsNoMarker() {
        val lines = mutableListOf<String>()
        val done = CountDownLatch(1)
        var shown = ""
        runConnectionCheckWithScheduler(
            password = marker,
            post = { it.run() },
            postDelayed = { _, _ -> },
            removeCallbacks = { },
            recordConnection = { },
            onResult = { _, text -> shown = text; done.countDown() },
            check = { throw IllegalStateException("login refused for $marker") },
            log = { synchronized(lines) { lines.add(it) } },
        )
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertTrue("the throwing path must have logged, or this proves nothing: $lines", lines.isNotEmpty())
        lines.forEach { assertFalse("marker in log line: $it", it.contains(marker)) }
        assertFalse("marker shown to the user: $shown", shown.contains(marker))
    }

    @Test(timeout = 30_000)
    fun aWatchdogFiringLogsNoMarker() {
        val lines = mutableListOf<String>()
        val gate = CountDownLatch(1)
        var watchdog: Runnable? = null
        runConnectionCheckWithScheduler(
            password = marker,
            post = { },
            postDelayed = { _, r -> watchdog = r },
            removeCallbacks = { },
            recordConnection = { },
            onResult = { _, _ -> gate.countDown() },
            check = { Thread.sleep(200); true to "ok $marker" },
            log = { synchronized(lines) { lines.add(it) } },
        )
        watchdog!!.run()
        assertTrue(gate.await(10, TimeUnit.SECONDS))
        assertTrue("the watchdog path must have logged: $lines", lines.isNotEmpty())
        lines.forEach { assertFalse(it.contains(marker)) }
    }

    @Test
    fun aLinkAnswerFailureWhoseMessageCarriesThePasswordLogsOnlyTheClassName() {
        val lines = mutableListOf<String>()
        val ok = saveLinkAnswer(save = { throw IllegalArgumentException("bad $marker") }, log = { lines.add(it) })
        assertFalse(ok)
        assertEquals(listOf("link answer failed: IllegalArgumentException"), lines)
        lines.forEach { assertFalse(it.contains(marker)) }
    }

    @Test
    fun aChaquopyCleanupRunWithTheMarkerInThePathLogsNoMarker() {
        val base = java.nio.file.Files.createTempDirectory("qa05-cleanup").toFile()
        val lines = mutableListOf<String>()
        try {
            File(base, "${ChaquopyCleanup.DIR_NAME}/sub/$marker").mkdirs()
            File(base, "${ChaquopyCleanup.DIR_NAME}/sub/$marker/f.txt").writeText("x")
            val outcome = ChaquopyCleanup.run(base, isDone = { false }, markDone = { }, log = { lines.add(it) })
            assertTrue(outcome.done)
            lines.forEach { assertFalse(it.contains(marker)) }
        } finally {
            base.deleteRecursively()
        }
    }

    // ---- scanner ----------------------------------------------------------------------------

    private fun secretIdentifiers(h: Hit): List<String> =
        h.identifiers.filter { SECRET_NAME.containsMatchIn(it) && it !in SECRET_ALLOW }

    /**
     * Every call matched by [open] in [source]: its position, and the identifiers in its message
     * argument (the arguments after the first [tagArgs] ones). String-literal words are dropped; the
     * identifiers inside `${...}` and `$name` templates are kept.
     */
    private fun scan(source: String, open: Regex, fileName: String, tagArgs: Int): List<Hit> {
        val out = mutableListOf<Hit>()
        var index = 0
        for (m in open.findAll(source)) {
            val start = m.range.last + 1
            var depth = 1
            var i = start
            while (i < source.length && depth > 0) {
                val c = source[i]
                if (c == '"') {
                    i++
                    while (i < source.length && source[i] != '"') {
                        if (source[i] == '\\') i++
                        i++
                    }
                } else if (c == '(') {
                    depth++
                } else if (c == ')') {
                    depth--
                }
                i++
            }
            val args = source.substring(start, maxOf(start, i - 1))
            val message = splitTop(args).drop(tagArgs).joinToString(",")
            index++
            out.add(Hit("$fileName:$index (${m.value.trimEnd('(')})", message, identifiersOf(message)))
        }
        return out
    }

    private fun splitTop(args: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var cur = StringBuilder()
        var i = 0
        while (i < args.length) {
            val c = args[i]
            if (c == '"') {
                cur.append(c)
                i++
                while (i < args.length && args[i] != '"') {
                    if (args[i] == '\\') {
                        cur.append(args[i])
                        i++
                    }
                    if (i < args.length) {
                        cur.append(args[i])
                        i++
                    }
                }
                if (i < args.length) cur.append(args[i])
            } else if (c == '(' || c == '{' || c == '[') {
                depth++
                cur.append(c)
            } else if (c == ')' || c == '}' || c == ']') {
                depth--
                cur.append(c)
            } else if (c == ',' && depth == 0) {
                parts.add(cur.toString())
                cur = StringBuilder()
            } else {
                cur.append(c)
            }
            i++
        }
        parts.add(cur.toString())
        return parts
    }

    private fun identifiersOf(message: String): Set<String> {
        val ids = linkedSetOf<String>()
        val word = Regex("[A-Za-z_][A-Za-z0-9_]*")
        var i = 0
        while (i < message.length) {
            if (message[i] == '"') {
                i++
                while (i < message.length && message[i] != '"') {
                    if (message[i] == '\\') {
                        i += 2
                        continue
                    }
                    if (message[i] == '$' && i + 1 < message.length) {
                        if (message[i + 1] == '{') {
                            var d = 1
                            var j = i + 2
                            while (j < message.length && d > 0) {
                                if (message[j] == '{') d++ else if (message[j] == '}') d--
                                j++
                            }
                            word.findAll(message.substring(i + 2, maxOf(i + 2, j - 1))).forEach { ids.add(it.value) }
                            i = j
                            continue
                        }
                        val w = word.matchAt(message, i + 1)
                        if (w != null) {
                            ids.add(w.value)
                            i += 1 + w.value.length
                            continue
                        }
                    }
                    i++
                }
                i++
            } else {
                val w = word.matchAt(message, i)
                if (w != null) i += w.value.length.also { ids.add(w.value) } else i++
            }
        }
        return ids
    }

    companion object {
        /** Identifiers (case-insensitive) that name a secret. */
        val SECRET_NAME = Regex("(?i)(pass(word|wd|phrase|code)|pwd|secret|token|credential|cipher)")

        /** Secret-named identifiers allowed in a log message, each with a reason. None today. */
        val SECRET_ALLOW: Set<String> = emptySet()

        /**
         * `Log.x(tag, it)` forwarders, as "file:call index" -> the producer whose text they pass on.
         * Each producer is clean by the static rule above and the runtime tests in this class (and
         * `DiagLogSecretTest` in :core for the IMAP transport).
         */
        val FORWARDERS: Map<String, String> = mapOf(
            "ChatMailApplication.kt:1" to "ChaquopyCleanup.run log: a count only (static + runtime)",
            "ConnectionCheck.kt:1" to "runConnectionCheckWithScheduler log: constant strings (static + runtime)",
            "MainActivity.kt:7" to "saveLinkAnswer log: exception class name only (runtime)",
            "MainActivity.kt:8" to "saveLinkAnswer log: exception class name only (runtime)",
            "SyncWorker.kt:1" to "ImapTransport diagLog: DiagLogSecretTest in :core (runtime, marker echoed by the server)",
        )
    }
}
