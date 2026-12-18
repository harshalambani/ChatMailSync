package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.golden
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Guards for the one named UX-19 (D280 = A) difference in the recovery golden. */
class Ux19DifferencesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val field = Ux19Differences.all.getValue(Ux19Differences.LABEL)

    private fun mustFail(what: String, differences: Map<String, Map<String, Ux19Differences.Diff>>) {
        val fresh = TemporaryFolder(tmp.newFolder())
        fresh.create()
        try {
            SyncRunSupport.checkScenarios(fresh, golden("sync_recovery_golden.json"), differences)
        } catch (_: AssertionError) {
            return
        } finally {
            fresh.delete()
        }
        fail(what)
    }

    @Test
    fun theMapHoldsExactlyOneScenarioAndStepKey() {
        assertEquals(setOf("recovery_ignores_the_overlap_rule step 2"), Ux19Differences.all.keys)
    }

    @Test
    fun withTheNamedDifferenceTheGoldenScenariosPass() {
        SyncRunSupport.checkScenarios(tmp, golden("sync_recovery_golden.json"), Ux19Differences.all)
    }

    @Test
    fun withoutTheDifferenceTheScenarioFailsBecausePythonSentTheOlderDays() {
        mustFail("the golden (old) values must no longer match", emptyMap())
    }

    @Test
    fun aWrongNewValueFails() {
        for (name in field.keys) {
            val broken = field + (name to Ux19Differences.Diff(field.getValue(name).old, "WRONG"))
            mustFail("a wrong new value for $name must fail", mapOf(Ux19Differences.LABEL to broken))
        }
    }

    @Test
    fun aFieldMissingFromTheMapIsStillComparedWithTheGolden() {
        for (name in field.keys) {
            mustFail("without $name in the map the golden value is compared and must differ", mapOf(Ux19Differences.LABEL to (field - name)))
        }
    }

    @Test
    fun theGoldenMustStillHoldTheOldValue() {
        for (name in field.keys) {
            val moved = field + (name to Ux19Differences.Diff("NOT THE GOLDEN", field.getValue(name).new))
            mustFail("the old value of $name is not what the golden holds", mapOf(Ux19Differences.LABEL to moved))
        }
    }

    @Test
    fun aDifferenceForAnotherStepOrFieldChangesNothing() {
        assertEquals(null, Ux19Differences.lookup(Ux19Differences.all, "recovery_ignores_the_overlap_rule step 1", "inserts"))
        assertEquals(null, Ux19Differences.lookup(Ux19Differences.all, Ux19Differences.LABEL, "events"))
        assertTrue(Ux19Differences.all.size == 1)
    }

    private fun compareFails(golden: Any?, actual: Any?, field: String = "runs", label: String = "some_scenario step 1"): Boolean = try {
        Ux19Differences.compare("x", Ux19Differences.all, label, field, golden, actual)
        false
    } catch (_: AssertionError) {
        true
    }

    @Test
    fun anUnlistedFieldKeepsTheStructuredComparison() {
        // Equal rows pass.
        assertEquals(false, compareFails(listOf(listOf<String?>("a", null)), listOf(listOf<String?>("a", null))))
        // A SQL NULL against the text "null" must fail (the same printed text).
        assertEquals(true, compareFails(listOf(listOf<String?>("a", null)), listOf(listOf<String?>("a", "null"))))
        // Cells that join to the same text but split differently must fail.
        assertEquals(true, compareFails(listOf(listOf<String?>("a, b", "c")), listOf(listOf<String?>("a", "b, c"))))
        // An int stat against the same digits as text must fail.
        assertEquals(true, compareFails(2, "2", "stats.messages_synced"))
        // The same holds in the one scenario that has listed fields, for a field it does not list.
        assertEquals(true, compareFails(listOf(listOf<String?>("a", null)), listOf(listOf<String?>("a", "null")), "chats", Ux19Differences.LABEL))
    }
}
