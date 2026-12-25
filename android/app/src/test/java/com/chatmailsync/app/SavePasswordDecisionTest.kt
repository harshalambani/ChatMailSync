package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * SEC-29: a blank password field on the Mail account screen reuses the saved password only for the
 * same account. Made-up names and addresses only; the passwords are obvious made-up words.
 */
class SavePasswordDecisionTest {

    private val saved = "savedpasswordword"

    private fun decide(
        provider: String = "yahoo",
        typed: String = "",
        savedPassword: String? = saved,
        savedProvider: String = "yahoo",
        savedEmail: String = "meera@example.com",
        savedHost: String = "imap.mail.example.com",
        email: String = "meera@example.com",
        host: String = "imap.mail.example.com",
    ) = decideSavePassword(provider, typed, savedPassword, savedProvider, savedEmail, savedHost, email, host)

    private fun assertRefusedAskingAgain(d: SavePasswordDecision) {
        assertEquals(SavePasswordDecision.Refuse(MESSAGE_ENTER_PASSWORD_AGAIN), d)
        assertFalse("the saved password must not come out", d.toString().contains(saved))
    }

    @Test
    fun `a changed provider with a blank field is refused and the saved password stays in`() {
        assertRefusedAskingAgain(decide(provider = "gmail"))
    }

    @Test
    fun `a changed host with a blank field is refused`() {
        assertRefusedAskingAgain(decide(provider = "custom", savedProvider = "custom", host = "imap.mistyped.example.com"))
    }

    @Test
    fun `a changed address with a blank field is refused`() {
        assertRefusedAskingAgain(decide(email = "rohan@example.com"))
    }

    @Test
    fun `a field with only spaces counts as blank for every provider`() {
        for (p in listOf("gmail", "yahoo", "aol", "icloud", "custom")) {
            assertRefusedAskingAgain(decide(provider = p, typed = "   ", savedProvider = "other", email = "meera@example.com"))
            assertEquals(
                p,
                SavePasswordDecision.Use(saved),
                decide(provider = p, typed = " \t ", savedProvider = p),
            )
        }
    }

    @Test
    fun `case and outer spaces only in the address or host are not a change`() {
        assertEquals(
            SavePasswordDecision.Use(saved),
            decide(email = "  MEERA@Example.COM ", host = " IMAP.Mail.Example.com "),
        )
    }

    @Test
    fun `the same account with a blank field uses the saved password`() {
        assertEquals(SavePasswordDecision.Use(saved), decide())
    }

    @Test
    fun `no saved password gives today's message, changed account or not`() {
        val msg = SavePasswordDecision.Refuse(MESSAGE_ENTER_PASSWORD)
        assertEquals(msg, decide(savedPassword = null))
        assertEquals(msg, decide(savedPassword = ""))
        assertEquals(msg, decide(savedPassword = null, email = "rohan@example.com"))
        assertEquals("Enter the app password to connect with.", MESSAGE_ENTER_PASSWORD)
    }

    @Test
    fun `a typed password is used as typed, changed account or not`() {
        assertEquals(SavePasswordDecision.Use("typedpasswordword"), decide(typed = "typedpasswordword"))
        assertEquals(
            SavePasswordDecision.Use("typedpasswordword"),
            decide(provider = "gmail", typed = "typedpasswordword", email = "rohan@example.com"),
        )
        // Gmail's spaces are still stripped from a typed password.
        assertEquals(SavePasswordDecision.Use("abcdefghijklmnop"), decide(provider = "gmail", typed = "abcd efgh ijkl mnop"))
    }

    @Test
    fun `the text form of a decision never shows a password`() {
        assertFalse(decide().toString().contains(saved))
        assertFalse(decide(typed = "typedpasswordword").toString().contains("typedpasswordword"))
        assertEquals("Use(password not shown)", SavePasswordDecision.Use(saved).toString())
        // The refusal carries a message only.
        assertFalse(decide(email = "rohan@example.com").toString().contains(saved))
    }

    @Test
    fun `the new message names the three things that can change and is ASCII`() {
        assertEquals(
            "You changed the provider, server or address. Enter the app password for this account to connect.",
            MESSAGE_ENTER_PASSWORD_AGAIN,
        )
        assertTrue(MESSAGE_ENTER_PASSWORD_AGAIN.all { it.code < 128 })
    }

    // ---- source guards: saveImapSettings, the readers of the saved password, the status line ----

    private fun src(name: String) = File(appMainSourceDir(), name).readText()

    /** The text of saveImapSettings up to the wizard's connectWithStages. */
    internal fun saveBody(main: String): String = main.substring(main.indexOf("fun saveImapSettings("), main.indexOf("fun connectWithStages("))

    /** Problems found in the shape of saveImapSettings; empty when it asks before it connects. */
    internal fun saveProblems(body: String): List<String> {
        val out = mutableListOf<String>()
        val decide = body.indexOf("decideSavePassword(")
        val check = body.indexOf("runConnectionCheck(")
        if (decide < 0) return listOf("no decideSavePassword call")
        if (check < 0) return listOf("no runConnectionCheck call")
        if (decide > check) out.add("the decision comes after the connection check starts")
        val before = body.substring(0, check)
        for (need in listOf("AppPrefs.getImapProvider(context)", "AppPrefs.getImapEmail(context)", "AppPrefs.getImapHost(context)")) {
            if (!before.contains(need)) out.add("the saved account is not read with $need")
        }
        if (before.indexOf("val effectiveHost") !in 0 until decide) out.add("effectiveHost is not computed before the decision")
        val refuse = before.indexOf("is SavePasswordDecision.Refuse")
        val ret = before.indexOf("return", refuse)
        if (refuse < 0 || ret < 0 || ret > before.indexOf("is SavePasswordDecision.Use")) out.add("a refusal does not return before the check")
        if (Regex("""mail\.imap(Provider|Host|Email|Port)\b""").containsMatchIn(before)) out.add("the decision reads typed mail.* values")
        if (Regex("""AppPrefs\.set|SecretStore\.putSecret|ConnectionState\.|mail\.\w+\s*=[^=]""").containsMatchIn(before)) {
            out.add("something is written before the check")
        }
        if (Regex("""SecretStore\.getSecret\(""").findAll(body).count() != 1) out.add("the saved password is read more than once")
        if (!Regex("""savedPassword\s*=\s*SecretStore\.getSecret\(""").containsMatchIn(before)) out.add("the saved password is not read into the decision")
        if (body.contains("existingPassword")) out.add("the old existingPassword path is still there")
        val call = body.indexOf("checkConnection(").let { if (it < 0) "" else body.substring(it) }
        if (!Regex("""checkConnection\(\s*effectiveHost,\s*port,\s*email,\s*effectivePassword\s*\)""").containsMatchIn(call)) {
            out.add("checkConnection does not take effectivePassword")
        }
        return out
    }

    @Test
    fun `saveImapSettings asks before it connects and sends the saved password by no other way`() {
        val problems = saveProblems(saveBody(appMainSources()))
        assertTrue(problems.joinToString("; "), problems.isEmpty())
    }

    @Test
    fun `the guard fails on the old shape of saveImapSettings`() {
        val old = """
            fun saveImapSettings(provider: String) {
                val effectiveHost = host
                val existingPassword = SecretStore.getSecret(context, key)
                val effectivePassword = normalizedInput.ifBlank { existingPassword ?: "" }
                runConnectionCheck(context = context) {
                    checkConnection(effectiveHost, port, email, effectivePassword)
                }
            }
            fun connectWithStages(
        """.trimIndent()
        assertEquals(listOf("no decideSavePassword call"), saveProblems(saveBody(old)))
        val late = """
            fun saveImapSettings(provider: String) {
                val effectiveHost = host
                runConnectionCheck(context = context) { }
                val d = decideSavePassword(provider)
            }
            fun connectWithStages(
        """.trimIndent()
        assertTrue(saveProblems(saveBody(late)).contains("the decision comes after the connection check starts"))
    }

    /** Files (relative to the app source folder) and how many `SecretStore.getSecret(` calls each holds. */
    internal fun secretReaders(dir: File): Map<String, Int> = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }
        .map { it.name to Regex("""SecretStore\.getSecret\(""").findAll(it.readText()).count() }
        .filter { it.second > 0 }.toMap()

    @Test
    fun `every reader of the saved password is known, and none is a path that takes typed values`() {
        val known = mapOf(
            "MainActivity.kt" to 2, // saveImapSettings (decided above) and testImapConnection (saved values only)
            "SyncWorker.kt" to 3, // the IMAP pre-check, the transport (both saved host and address) and the scrubber
            "ChatMailApplication.kt" to 1, // redacts the secret from log lines; sends nothing
            "AppPrefs.kt" to 1, // hasImapPassword: a yes/no, the value is dropped
        )
        assertEquals("a new reader of the saved password needs a place in this list and a look", known, secretReaders(appMainSourceDir()))
        val main = appMainSources()
        val testBody = main.substring(
            main.indexOf("fun testImapConnection("),
            main.indexOf("// ---- Which name in an export is yours"),
        )
        assertTrue(testBody.contains("AppPrefs.getImapHost(context)") && testBody.contains("AppPrefs.getImapEmail(context)"))
        assertFalse("test connection must use saved values only", Regex("""mail\.imap(Host|Email|Provider)""").containsMatchIn(testBody))
        val wizard = main.substring(main.indexOf("fun connectWithStages("), main.indexOf("fun forgetImapPassword("))
        assertFalse("the wizard never reads the saved password", wizard.contains("getSecret("))
        assertTrue(wizard.contains("normalizeAppPassword(provider, password)"))
        val worker = src("SyncWorker.kt")
        assertEquals(2, Regex("""AppPrefs\.getImapHost\(applicationContext\)""").findAll(worker).count())
        assertEquals(2, Regex("""AppPrefs\.getImapEmail\(applicationContext\)""").findAll(worker).count())
    }

    @Test
    fun `the reader guard sees a new reader`() {
        val dir = java.nio.file.Files.createTempDirectory("sec29-readers").toFile()
        try {
            File(dir, "New.kt").writeText("val p = SecretStore.getSecret(context, key)")
            assertEquals(mapOf("New.kt" to 1), secretReaders(dir))
            assertEquals(emptyMap<String, Int>(), secretReaders(File(dir, "none")))
        } finally {
            dir.deleteRecursively()
        }
    }

    /** True when the status line names the saved address and never the typed one. */
    internal fun statusLineOk(screen: String): Boolean {
        val line = screen.lines().firstOrNull { it.contains("An app password is saved for") } ?: return false
        return line.contains("\$savedImapEmail") && !Regex("""\$\{?imapEmail""").containsMatchIn(line)
    }

    @Test
    fun `the status line names the saved address, never the typed one`() {
        assertTrue(statusLineOk(src("MailAccountScreen.kt")))
        assertFalse(statusLineOk("""if (imapPasswordSaved) "An app password is saved for ${'$'}imapEmail.""""))
        assertFalse(statusLineOk("nothing here"))
        val main = appMainSources()
        // set after a successful save, after the wizard, after Forget and after a restore
        assertEquals(4, Regex("""mail\.savedImapEmail\s*=""").findAll(main).count())
    }

    /** The sentence under the password field, with Kotlin string joins removed. */
    internal fun lineUnderFieldOk(screen: String): Boolean = screen.replace(Regex("\"\\s*\\+\\s*\""), "").contains(
        "Leave the password field blank to keep the currently saved password. " +
            "If you change the provider, server or address, enter the app password again. " +
            "The password is never shown or logged.",
    )

    @Test
    fun `the line under the field names provider, server and address`() {
        assertTrue(lineUnderFieldOk(src("MailAccountScreen.kt")))
        assertFalse(lineUnderFieldOk("\"Leave the password field blank to keep the currently saved password. \" +\n \"The password is never shown or logged.\""))
    }
}
