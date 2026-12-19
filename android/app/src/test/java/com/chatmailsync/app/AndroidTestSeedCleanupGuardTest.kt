package com.chatmailsync.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * QA-10: an instrumented test that seeds a chat into the app's own state DB must remove it before and after, and
 * assert it is gone. The DB is shared by every later test class in the same emulator run, so a leftover chat shows
 * up as an extra row (QA-09's neighbour: a leaked "Meera Iyer" made RouteSmokeTest find two rows). Source guards,
 * because the instrumented tests themselves only run in CI.
 */
class AndroidTestSeedCleanupGuardTest {

    private fun androidTestSource(name: String): String {
        val rel = "src/androidTest/java/com/chatmailsync/app/$name"
        val f = generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, rel), File(it, "app/$rel")) }
            .first { it.isFile }
        return f.readText()
    }

    private fun section(src: String, from: String, to: String) = src.substringAfter(from).substringBefore(to)

    private fun assertCleansUp(file: String, remover: String, idNames: List<String>) {
        val src = androidTestSource(file)
        assertTrue("$file seeds a chat", src.contains("upsertChat("))
        assertTrue("$file removes before seeding", section(src, "@Before", "@After").contains("$remover()"))
        val after = section(src, "@After", "@Test")
        assertTrue("$file removes after the test", after.contains("$remover()"))
        for (id in idNames) {
            assertTrue("$file asserts $id is gone", after.contains("getChat($id)"))
        }
        assertTrue("$file asserts with assertNull", after.contains("assertNull"))
        assertTrue("$file really deletes", src.contains("deleteChat("))
        assertFalse("$file must not use a plain print instead of an assertion", after.contains("println"))
    }

    @Test
    fun theLinkSnoozeUiTestRemovesBothChatsItCouldLeaveAndChecksThem() {
        assertCleansUp("LinkSnoozeRotationUiTest.kt", "removeSeededChats", listOf("OLD_ID", "NEW_ID"))
    }

    @Test
    fun theGapUiTestStillRemovesItsChatAndChecksIt() {
        assertCleansUp("GapQuestionRotationUiTest.kt", "removeSeededChat", listOf("SEEDED_ID"))
    }

    @Test
    fun theTwoTestsSeedDifferentNames() {
        val link = androidTestSource("LinkSnoozeRotationUiTest.kt")
        val gap = androidTestSource("GapQuestionRotationUiTest.kt")
        assertFalse(gap.contains("Rohan Mehta"))
        assertFalse(link.contains("Tara Deshpande"))
    }

    @Test
    fun theSharedSeedHelperDeletesBeforeSeedingAndOffersARemover() {
        val support = androidTestSource("AppScreenSupport.kt")
        val seed = section(support, "fun seedChatAndRun()", "/** Rotates")
        assertTrue("seedChatAndRun clears an old copy first", seed.indexOf("deleteChat(CHAT_ID)") in 0 until seed.indexOf("upsertChat("))
        assertTrue("a remover exists", section(support, "fun removeSeededChat()", "}").contains("deleteChat(CHAT_ID)"))
    }

    @Test
    fun everyTestThatCallsSeedChatAndRunRemovesTheChatBeforeAndAfterAndChecksIt() {
        val dir = generateSequence(File("").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/androidTest/java/com/chatmailsync/app"), File(it, "app/src/androidTest/java/com/chatmailsync/app")) }
            .first { it.isDirectory }
        val callers = dir.listFiles { f -> f.name.endsWith(".kt") && f.name != "AppScreenSupport.kt" }!!
            .filter { it.readText().contains("seedChatAndRun()") }
        assertTrue("RouteSmokeTest is a caller", callers.any { it.name == "RouteSmokeTest.kt" })
        for (f in callers) {
            val src = f.readText()
            assertTrue("${f.name} removes before seeding", section(src, "@Before", "@After").contains("removeSeededChat()"))
            val after = section(src, "@After", "@Test")
            assertTrue("${f.name} removes after the test", after.contains("removeSeededChat()"))
            assertTrue("${f.name} asserts the chat is gone", after.contains("getChat(AppScreenSupport.CHAT_ID)"))
            assertTrue("${f.name} asserts with assertNull", after.contains("assertNull"))
            assertFalse("${f.name} must not use println", after.contains("println"))
        }
    }
}
