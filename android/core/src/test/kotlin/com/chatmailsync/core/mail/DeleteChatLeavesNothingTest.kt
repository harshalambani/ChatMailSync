package com.chatmailsync.core.mail

import com.chatmailsync.core.mail.SyncTestSupport.newRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * SEC-30 (N-05): "Delete from list" leaves nothing of the chat behind. The tables and columns are read from the
 * database itself (sqlite_master and PRAGMA table_info), so a table added later cannot be forgotten: a table this
 * test cannot fill makes it fail and names the table. Synthetic ids only.
 */
class DeleteChatLeavesNothingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val gone = "meera_iyer"
    private val stays = "rohan_mehta"
    private val t = "2025-03-14T09:40:00"

    private class Fill(val holdsChatId: Boolean, val rows: (id: String, runId: Int) -> List<Pair<String, List<Any?>>>)

    /** One entry per table the schema has. A table not listed here fails the test, by name. */
    private val fills: Map<String, Fill> = mapOf(
        "chats" to Fill(true) { id, _ ->
            listOf("INSERT INTO chats (chat_id, display_name, source_filename, created_at, updated_at) VALUES (?, 'x', 'x.txt', ?, ?)" to listOf(id, t, t))
        },
        "sync_runs" to Fill(true) { id, run ->
            listOf("INSERT INTO sync_runs (run_id, chat_id, status, started_at) VALUES (?, ?, 'complete', ?)" to listOf(run, id, t))
        },
        "message_hashes" to Fill(true) { id, run ->
            listOf("INSERT INTO message_hashes (hash, chat_id, message_ts, run_id) VALUES (?, ?, ?, ?)" to listOf("h-$id", id, t, run))
        },
        "chat_cutoffs" to Fill(true) { id, _ ->
            listOf("INSERT INTO chat_cutoffs (chat_id, cutoff_ts, set_at) VALUES (?, ?, ?)" to listOf(id, t, t))
        },
        "chat_senders" to Fill(true) { id, _ ->
            listOf("INSERT INTO chat_senders (chat_id, sender, msg_count) VALUES (?, 'Someone', 1)" to listOf(id))
        },
        "gap_answers" to Fill(true) { id, _ ->
            listOf("INSERT INTO gap_answers (chat_id, hash, answer, answered_at) VALUES (?, ?, 'add', ?)" to listOf(id, "h-$id", t))
        },
        "pending_messages" to Fill(true) { id, _ ->
            listOf("INSERT INTO pending_messages (chat_id, message_id, message_hash, recorded_at) VALUES (?, ?, ?, ?)" to listOf(id, "<m-$id@local>", "h-$id", t))
        },
        "pending_uploads" to Fill(true) { id, _ ->
            listOf("INSERT INTO pending_uploads (chat_id, content_key, message_id, recorded_at) VALUES (?, 'k', ?, ?)" to listOf(id, "<u-$id@local>", t))
        },
        "chat_links" to Fill(true) { id, _ ->
            listOf(
                "INSERT INTO chat_links (alias_id, target_id, linked_at) VALUES (?, ?, ?)" to listOf(id, "zz_target_$id", t),
                "INSERT INTO chat_links (alias_id, target_id, linked_at) VALUES (?, ?, ?)" to listOf("alias_to_$id", id, t),
            )
        },
        "link_declines" to Fill(true) { id, _ ->
            listOf(
                "INSERT INTO link_declines (new_id, old_id, declined_at) VALUES (?, ?, ?)" to listOf(id, "zz_old_$id", t),
                "INSERT INTO link_declines (new_id, old_id, declined_at) VALUES (?, ?, ?)" to listOf("zz_new_$id", id, t),
            )
        },
        // Holds no chat id (a key and a value of the app's own): filled so it is there, and must be untouched.
        "app_state" to Fill(false) { id, _ ->
            listOf("INSERT OR IGNORE INTO app_state (key, value) VALUES ('note', 'x')" to emptyList<Any?>())
        },
    )

    private fun tablesOf(db: StateDb): List<String> = db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name")
        .map { it["name"] as String }

    private fun columnsOf(db: StateDb, table: String): List<String> = db.query("PRAGMA table_info($table)").map { it["name"] as String }

    /** Rows of [table] holding [id] in ANY column. */
    private fun holding(db: StateDb, table: String, id: String): Int {
        val cols = columnsOf(db, table)
        val where = cols.joinToString(" OR ") { "\"$it\" = ?" }
        return (db.query("SELECT COUNT(*) AS n FROM \"$table\" WHERE $where", cols.map { id }).first()["n"] as Number).toInt()
    }

    private fun total(db: StateDb, table: String): Int = (db.query("SELECT COUNT(*) AS n FROM \"$table\"").first()["n"] as Number).toInt()

    private fun setup(): Pair<StateRepository, File> {
        val dir = tmp.newFolder()
        val repo = newRepo(dir, "state.db")
        val file = File(dir, "state.db")
        SqliteJdbcStateDb(file.absolutePath).use { db ->
            val missing = tablesOf(db).filter { it !in fills }
            assertTrue("this test cannot fill the table(s) $missing: add them to fills", missing.isEmpty())
            for (fill in fills.values) {
                for ((id, run) in listOf(gone to 1, stays to 2)) {
                    for ((sql, args) in fill.rows(id, run)) db.exec(sql, args)
                }
            }
            for ((table, fill) in fills) {
                if (!fill.holdsChatId) continue
                assertTrue("$table holds a row of the chat that goes", holding(db, table, gone) >= 1)
                assertTrue("$table holds a row of the chat that stays", holding(db, table, stays) >= 1)
            }
        }
        return repo to file
    }

    @Test
    fun deletingOneOfTwoChatsLeavesNoRowOfItInAnyTableAndTheOtherChatIntact() {
        val (repo, file) = setup()
        val before = SqliteJdbcStateDb(file.absolutePath).use { db ->
            tablesOf(db).associateWith { Triple(total(db, it), holding(db, it, gone), holding(db, it, stays)) }
        }
        repo.deleteChat(gone)
        SqliteJdbcStateDb(file.absolutePath).use { db ->
            val tables = tablesOf(db)
            assertEquals("no table appeared or went", before.keys, tables.toSet())
            for (table in tables) {
                val (totalBefore, goneBefore, staysBefore) = before.getValue(table)
                assertEquals("$table: no row still holds the deleted chat's id in any column", 0, holding(db, table, gone))
                assertEquals("$table: the other chat's rows are all still there", staysBefore, holding(db, table, stays))
                assertEquals("$table: only the deleted chat's rows went", totalBefore - goneBefore, total(db, table))
            }
        }
    }

    @Test
    fun theTwoPendingTablesAreClearedForTheDeletedChatAndForNoOther() {
        val (repo, file) = setup()
        repo.deleteChat(gone)
        for (table in listOf("pending_messages", "pending_uploads")) {
            val left = SyncRunSupport.rows(file.absolutePath, "SELECT chat_id FROM $table", listOf("chat_id"))
            assertEquals(table, listOf(listOf<String?>(stays)), left)
        }
    }

    @Test
    fun aChatOfTheSameNameAddedLaterDoesNotInheritTheForgottenEmail() {
        val (repo, file) = setup()
        repo.deleteChat(gone)
        // The same name makes the same chat id; nothing of the old chat's unknown uploads may come with it.
        assertTrue(repo.idsFor(gone, listOf("h-$gone")).isEmpty())
        assertEquals(
            0,
            SyncRunSupport.rows(file.absolutePath, "SELECT 1 AS x FROM pending_messages WHERE chat_id = '$gone'", listOf("x")).size,
        )
    }

    @Test
    fun linkRowsOfTheDeletedChatGoAsBeforeAndOthersStay() {
        val (repo, file) = setup()
        SqliteJdbcStateDb(file.absolutePath).use { db ->
            db.exec("INSERT INTO chat_links (alias_id, target_id, linked_at) VALUES ('unrelated_alias', 'unrelated_target', ?)", listOf(t))
        }
        repo.deleteChat(gone)
        val links = SyncRunSupport.rows(file.absolutePath, "SELECT alias_id, target_id FROM chat_links ORDER BY alias_id", listOf("alias_id", "target_id"))
        assertEquals(
            listOf(
                listOf<String?>("alias_to_$stays", stays),
                listOf<String?>(stays, "zz_target_$stays"),
                listOf<String?>("unrelated_alias", "unrelated_target"),
            ).sortedBy { it[0] },
            links.sortedBy { it[0] },
        )
    }
}
