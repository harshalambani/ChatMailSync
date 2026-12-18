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
    fun aDifferenceForAnotherStepOrScenarioChangesNothing() {
        assertEquals("x", Ux19Differences.expected(Ux19Differences.all, "recovery_ignores_the_overlap_rule step 1", "inserts", "x"))
        assertEquals("x", Ux19Differences.expected(Ux19Differences.all, Ux19Differences.LABEL, "events", "x"))
        assertTrue(Ux19Differences.all.size == 1)
    }
}
