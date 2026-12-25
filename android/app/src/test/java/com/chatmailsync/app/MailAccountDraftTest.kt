package com.chatmailsync.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** BUG-33: Home, Settings and the wizard show the saved mail account; what is typed lives in a draft. Addresses are made up (example.com). */
class MailAccountDraftTest {

    private val presets = listOf(
        ImapProviderInfo("gmail", "Gmail", "imap.example.com", 993),
        ImapProviderInfo("yahoo", "Yahoo", "imap.yahoo.example.com", 1993),
    )

    @Test
    fun theDraftStartsWithTheGivenValuesAndTypingChangesOnlyTheDraft() {
        val saved = listOf("custom", "mail.example.com", 143, "meera@example.com")
        val d = MailAccountDraft("custom", "mail.example.com", 143, "meera@example.com")
        assertEquals(saved, listOf(d.imapProvider, d.imapHost, d.imapPort, d.imapEmail))
        d.imapEmail = "rohan@example.com"
        d.imapHost = "other.example.com"
        d.imapPort = 465
        assertEquals("what the draft was made from is a plain list and cannot change", saved, listOf("custom", "mail.example.com", 143, "meera@example.com"))
        assertEquals("rohan@example.com", d.imapEmail)
    }

    @Test
    fun aPresetFillsInItsHostAndPort() {
        val d = MailAccountDraft("custom", "mail.example.com", 143, "")
        d.pickProvider("yahoo", presets)
        assertEquals(listOf("yahoo", "imap.yahoo.example.com", 1993), listOf(d.imapProvider, d.imapHost, d.imapPort))
        d.pickProvider("gmail", presets)
        assertEquals(listOf("gmail", "imap.example.com", 993), listOf(d.imapProvider, d.imapHost, d.imapPort))
    }

    @Test
    fun customAndAnUnknownKeyKeepHostAndPort() {
        val d = MailAccountDraft("gmail", "imap.example.com", 993, "")
        d.pickProvider("custom", presets)
        assertEquals(listOf("custom", "imap.example.com", 993), listOf(d.imapProvider, d.imapHost, d.imapPort))
        d.pickProvider("nobody", presets)
        assertEquals(listOf("nobody", "imap.example.com", 993), listOf(d.imapProvider, d.imapHost, d.imapPort))
    }

    @Test
    fun anEmptyPresetListChangesTheProviderOnly() {
        val d = MailAccountDraft("gmail", "imap.example.com", 993, "")
        d.pickProvider("yahoo", emptyList())
        assertEquals(listOf("yahoo", "imap.example.com", 993), listOf(d.imapProvider, d.imapHost, d.imapPort))
    }

    // ---- the Home rule ----------------------------------------------------

    private fun label(passwordSaved: Boolean, host: String, email: String): String? = homeAccountLabelFor(passwordSaved && host.isNotBlank(), email)

    @Test
    fun homeShowsTheAddressOnlyWhenTheAppCanUseTheAccount() {
        assertNull("no password, also with a stored address", label(false, "imap.example.com", "meera@example.com"))
        assertEquals("meera@example.com", label(true, "imap.example.com", "meera@example.com"))
        assertNull("password but no host", label(true, "", "meera@example.com"))
        assertNull("password and host but a blank address", label(true, "imap.example.com", "  "))
    }

    // ---- source guards ----------------------------------------------------

    private val writer = Regex("""\bmail\.imap(Provider|Host|Port|Email)\s*=(?!=)""")

    /** What is wrong with a set of main sources (file name to text); empty when the saved account is written only where it should be. */
    private fun writerProblems(sources: Map<String, String>): List<String> {
        val out = ArrayList<String>()
        for ((name, text) in sources) {
            val n = text.lines().count { writer.containsMatchIn(it) }
            if (name != "MainActivity.kt" && n > 0) out.add("$name assigns the saved account ($n line(s))")
            if (name == "MainActivity.kt" && n != 17) out.add("MainActivity.kt has $n writer lines, expected 17 (retired-provider step, save, wizard, forget, restore)")
            if (name == "MainActivity.kt" && "fun onImapProviderChange" in text) out.add("onImapProviderChange is still there")
        }
        return out
    }

    private fun mainSources(): Map<String, String> = appMainSourceDir().listFiles { f -> f.isFile && f.name.endsWith(".kt") }!!.associate { it.name to it.readText().replace("\r\n", "\n") }

    private fun routeBody(text: String): String {
        val at = text.indexOf("composable(\"mailAccount\")")
        return text.substring(at, text.indexOf("composable(", at + 10))
    }

    private fun routeProblems(settingsTab: String): List<String> {
        val out = ArrayList<String>()
        val body = routeBody(settingsTab)
        for (f in listOf("Provider", "Host", "Port", "Email")) {
            if ("imap$f = draft.imap$f," !in body) out.add("the route does not take imap$f from the draft")
        }
        if (!Regex("""remember\(\s*mail\.imapProvider,\s*mail\.imapHost,\s*mail\.imapPort,\s*mail\.imapEmail\s*\)""").containsMatchIn(body)) out.add("the draft is not keyed on the four saved values")
        return out
    }

    private fun withoutComments(text: String): String = text.replace(Regex("""/\*[\s\S]*?\*/"""), "").lines().joinToString("\n") { it.substringBefore("//") }

    @Test
    fun onlyTheRealWritersAssignTheSavedAccount() {
        assertEquals(emptyList<String>(), writerProblems(mainSources()))
    }

    @Test
    fun theWriterGuardFailsOnTheOldText() {
        val old = mainSources().toMutableMap()
        old["NavSettingsTab.kt"] = "            onImapHostChange = { mail.imapHost = it },\n"
        old["MainActivity.kt"] = old.getValue("MainActivity.kt") + "\n    fun onImapProviderChange(p: String) { mail.imapProvider = p }\n"
        val found = writerProblems(old)
        assertTrue(found.toString(), found.size >= 2)
    }

    @Test
    fun theMailAccountRouteUsesTheDraftKeyedOnTheSavedValues() {
        val text = mainSources().getValue("NavSettingsTab.kt")
        assertEquals(emptyList<String>(), routeProblems(text))
    }

    @Test
    fun theRouteGuardFailsOnTheOldText() {
        val old = """
            composable("mailAccount") {
                MailAccountScreen(
                    imapProvider = mail.imapProvider,
                    imapHost = mail.imapHost,
                    imapPort = mail.imapPort,
                    imapEmail = mail.imapEmail,
                )
            }
            composable("help") {
        """.trimIndent()
        assertEquals(5, routeProblems(old).size)
    }

    private fun homeProblems(navHome: String): List<String> {
        val out = ArrayList<String>()
        if ("homeAccountLabelFor(homeBackendReady, mail.imapEmail)" !in navHome) out.add("Home does not use homeAccountLabelFor")
        if ("val homeBackendReady = mail.imapPasswordSaved && mail.imapHost.isNotBlank()" !in navHome) out.add("Home readiness is not password + host")
        return out
    }

    @Test
    fun homeLabelFollowsTheUsableAccountRule() {
        assertEquals(emptyList<String>(), homeProblems(mainSources().getValue("NavHomeTab.kt")))
        assertEquals(2, homeProblems("val homeAccountLabel = mail.imapEmail.ifBlank { null }").size)
    }

    @Test
    fun theDraftFileNeverMentionsAPassword() {
        val code = withoutComments(File(appMainSourceDir(), "MailAccountDraft.kt").readText())
        assertFalse(code.lowercase().contains("password"))
        assertFalse("no Context in the draft", code.contains("Context"))
        assertFalse("no AppPrefs in the draft", code.contains("AppPrefs"))
        // The check itself sees a password when there is one.
        assertTrue(withoutComments("val imapPassword = 1 // x").lowercase().contains("password"))
    }
}
