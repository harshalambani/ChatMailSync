package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals

/**
 * UX-19 deliberate difference from the Python goldens (decision D280 = A). Python's recovery re-sends every message of
 * a crashed run's export that it has not filed, even days older than the chat's completed-run mark. The Kotlin
 * recovery decides exactly as a fresh sync of the file would (the overlap rule), so in scenario
 * `recovery_ignores_the_overlap_rule` step 2 the older days 20 and 21 are NOT sent. Only the fields below differ;
 * each carries the OLD value, which must still be what the golden holds (the check fails if the golden ever moves),
 * and the NEW value this port reaches. Every other field, step and scenario still matches Python exactly.
 */
internal object Ux19Differences {
    class Diff(val old: String, val new: String)

    const val LABEL = "recovery_ignores_the_overlap_rule step 2"

    private const val H23 = "7a53c800d9cba4be43accb3ca733d0d8dd2714709627dba216166192975c6af2"
    private const val H21 = "44b5f3f26096bdab954c728fdab31d1c4bf91b52cc382fb0f082497eef05167f"
    private const val H20 = "0e3e102f513f3e00c96da6b9f3d1a021d702464c67441eb3d99eb61f771616c9"

    val all: Map<String, Map<String, Diff>> = mapOf(
        LABEL to mapOf(
            "inserts" to Diff("2", "0"),
            "stats.messages_synced" to Diff("2", "0"),
            "statsText" to Diff(
                "Files   : found=0  synced=0  skipped=0  failed=0\nMessages: parsed=0  synced=2  skipped=0\nRecovered 1 interrupted run(s)",
                "Files   : found=0  synced=0  skipped=0  failed=0\nMessages: parsed=0  synced=0  skipped=0\nRecovered 1 interrupted run(s)",
            ),
            "runs" to Diff(
                "[[1, meera_iyer, complete, manual, 2025-03-23T09:00:00, $H23, 1, 1, 0, 0, null], " +
                    "[2, meera_iyer, complete, manual, 2025-03-21T09:00:00, $H21, 3, 2, 1, 0, null]]",
                "[[1, meera_iyer, complete, manual, 2025-03-23T09:00:00, $H23, 1, 1, 0, 0, null], " +
                    "[2, meera_iyer, complete, manual, 2025-03-23T09:00:00, null, 3, 0, 3, 0, null]]",
            ),
            "hashes" to Diff(
                "[[$H23, meera_iyer, 2025-03-23T09:00:00, 1], [$H20, meera_iyer, 2025-03-20T09:00:00, 2], " +
                    "[$H21, meera_iyer, 2025-03-21T09:00:00, 2]]",
                "[[$H23, meera_iyer, 2025-03-23T09:00:00, 1]]",
            ),
            "senders" to Diff(
                "[[meera_iyer, Meera Iyer, 1], [meera_iyer, Rohan Mehta, 2]]",
                "[[meera_iyer, Meera Iyer, 0], [meera_iyer, Rohan Mehta, 1]]",
            ),
            "appState" to Diff(
                "[[self_sender_learned, Rohan Mehta], [self_sender_learned_pending, Rohan Mehta]]",
                "[]",
            ),
        ),
    )

    fun lookup(differences: Map<String, Map<String, Diff>>, label: String, field: String): Diff? = differences[label]?.get(field)

    /**
     * Compares [actual] with [golden]. A field that is NOT listed keeps the original structured comparison (types, nulls and
     * list shape all count). Only a listed field is compared as text, and then the golden must still hold the old value.
     */
    fun compare(message: String, differences: Map<String, Map<String, Diff>>, label: String, field: String, golden: Any?, actual: Any?) {
        val d = lookup(differences, label, field)
        if (d == null) {
            assertEquals(message, golden, actual)
        } else {
            assertEquals("$message: the golden no longer holds the old value", d.old, golden.toString())
            assertEquals(message, d.new, actual.toString())
        }
    }
}
