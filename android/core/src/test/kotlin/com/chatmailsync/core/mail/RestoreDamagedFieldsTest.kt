package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/**
 * SEC-33 (after SEC-30, which checks the times): a backup is a file the user can edit, or that can be damaged.
 * A wrong value in any other field must not stop the chat list, the Sync log or a sync, and a row that cannot be
 * tied to its chat or message is left out and counted. A good backup restores exactly as before. Synthetic chats
 * only (Meera Iyer, Rohan Mehta).
 */
class RestoreDamagedFieldsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val openDb: OpenDb = { f -> SqliteJdbcStateDb(f.absolutePath) }
    private val chat = "meera_iyer"
    private val fileName = "WhatsApp Chat with Meera Iyer.txt"

    private fun line(d: Int) = "%02d/03/25, 09:00 - Meera Iyer: message %d".format(d, d)

    private fun text(vararg days: Int) = days.joinToString("\n") { line(it) } + "\n"

    private fun ts(day: Int) = "2025-03-%02dT09:00:00".format(day)

    private inner class Env(val root: File = tmp.newFolder()) {
        val inbox = File(root, "inbox").also { it.mkdirs() }
        val repo = SyncTestSupport.newRepo(root)
        val dbFile = File(root, "state.db")
        val fake = FakeMailTransport()

        fun write(vararg days: Int) = File(inbox, fileName).writeText(text(*days))

        fun sync(cutoff: String? = null) = SyncManager(
            repo,
            fake,
            inbox,
            File(root, "processed"),
            dryRun = false,
            cutoffDate = cutoff,
            sleeper = { },
        ).run()

        fun q(sql: String, vararg cols: String) = SyncRunSupport.rows(dbFile.absolutePath, sql, cols.toList())

        fun hashes(): Set<String> = q("SELECT hash FROM message_hashes", "hash").map { it[0]!! }.toSet()

        fun count(table: String) = q("SELECT COUNT(*) AS n FROM $table", "n")[0][0]!!.toInt()

        fun exec(sql: String, args: List<Any?> = emptyList()) = openDb(dbFile).use { it.exec(sql, args) }
    }

    /** An app that synced days 20 to 23 once. */
    private fun origin(): Env = Env().also {
        it.write(20, 21, 22, 23)
        assertEquals(4, it.sync().messagesSynced)
    }

    /** The same, with every table filled. */
    private fun fullOrigin(): Env = origin().also { e ->
        e.exec(
            "INSERT OR REPLACE INTO chat_cutoffs (chat_id, cutoff_ts, set_at) VALUES (?, ?, ?)",
            listOf(chat, "2025-03-01T00:00:00", "2025-03-01T09:00:00"),
        )
        e.exec(
            "INSERT OR REPLACE INTO chat_senders (chat_id, sender, first_seen, last_seen, msg_count) VALUES (?, ?, ?, ?, ?)",
            listOf(chat, "Meera Iyer", ts(20), ts(23), 4),
        )
        e.exec("INSERT OR REPLACE INTO app_state (key, value) VALUES (?, ?)", listOf(StateRepository.SELF_SENDER_OVERRIDE, "Meera Iyer"))
        e.exec("INSERT OR REPLACE INTO chat_links (alias_id, target_id, linked_at) VALUES (?, ?, ?)", listOf("rohan_mehta", chat, "2025-03-01T09:00:00"))
        e.exec("INSERT OR REPLACE INTO link_declines (new_id, old_id, declined_at) VALUES (?, ?, ?)", listOf("rohan_other", chat, "2025-03-01T09:00:00"))
        e.exec(
            "INSERT OR REPLACE INTO gap_answers (chat_id, hash, answer, answered_at) VALUES (?, ?, ?, ?)",
            listOf(chat, e.hashes().first(), "skip", "2025-03-24T09:00:00"),
        )
    }

    private fun copyOf(e: Env): File {
        val copy = File(tmp.newFolder(), "backup.db")
        Files.copy(e.dbFile.toPath(), copy.toPath())
        return copy
    }

    /**
     * A backup database whose tables have no types, no NOT NULL and no key (so NULL, bytes and text can sit
     * anywhere), filled with the rows of [good] and then changed by [statements].
     */
    private fun looseBackup(good: File, statements: List<String>): File {
        val f = File(tmp.newFolder(), "loose.db")
        openDb(f).use { db ->
            db.exec("CREATE TABLE chats (chat_id, display_name, gmail_thread_id, gmail_label_id, anchor_message_id, source_filename, created_at, updated_at)")
            db.exec(
                "CREATE TABLE sync_runs (run_id, chat_id, status, trigger, last_synced_ts, last_synced_hash, messages_parsed, " +
                    "messages_synced, messages_skipped, messages_cutoff, stopped, error_message, started_at, completed_at)",
            )
            db.exec("CREATE TABLE message_hashes (hash, chat_id, message_ts, run_id)")
            db.exec("CREATE TABLE chat_cutoffs (chat_id, cutoff_ts, set_at)")
            db.exec("CREATE TABLE chat_senders (chat_id, sender, first_seen, last_seen, msg_count)")
            db.exec("CREATE TABLE app_state (key, value)")
            db.exec("CREATE TABLE chat_links (alias_id, target_id, linked_at)")
            db.exec("CREATE TABLE link_declines (new_id, old_id, declined_at)")
            db.exec("CREATE TABLE gap_answers (chat_id, hash, answer, answered_at)")
            db.exec("ATTACH DATABASE ? AS good", listOf(good.absolutePath))
            for ((table, cols) in COPIED) db.exec("INSERT INTO $table ($cols) SELECT $cols FROM good.$table")
            for (sql in statements) db.exec(sql)
        }
        return f
    }

    private val tables = listOf(
        "chats", "sync_runs", "message_hashes", "chat_cutoffs", "chat_senders", "app_state",
        "chat_links", "link_declines", "gap_answers",
    )

    private fun tableCounts(e: Env) = tables.associateWith { e.count(it) }

    private fun assertNoMissingIds(e: Env, name: String) {
        for ((table, col) in listOf(
            "chats" to "chat_id", "sync_runs" to "chat_id", "message_hashes" to "hash", "message_hashes" to "chat_id",
            "chat_cutoffs" to "chat_id", "chat_senders" to "chat_id", "chat_senders" to "sender", "chat_links" to "alias_id",
            "chat_links" to "target_id", "link_declines" to "new_id", "link_declines" to "old_id", "app_state" to "key",
        )) {
            assertEquals("$name: $table.$col", "0", e.q("SELECT COUNT(*) AS n FROM $table WHERE $col IS NULL OR typeof($col) != 'text' OR $col = ''", "n")[0][0])
        }
    }

    private fun assertReadsWork(e: Env, name: String) {
        val r = e.repo
        r.getSyncSummary()
        r.listChats()
        r.getRecentRuns(36500)
        r.summarizeRecentRuns(36500)
        r.listChatSenders()
        r.listChatSenders(chat)
        r.listChatCutoffs()
        r.getPendingRuns()
        r.getChatCutoff(chat)
        r.hashesForChat(chat)
        r.getLastSyncedTs(chat)
        assertTrue(name, r.getSyncSummary().none { it.lastRunAt == StoredValue.UNKNOWN_START })
        assertTrue(name, r.getRecentRuns(36500).none { it.startedAt == "zzzz" || it.startedAt.startsWith("2099") })
    }

    private fun assertSyncStillWorks(e: Env, name: String) {
        val sentBefore = e.fake.inserted.size
        e.write(20, 21, 22, 23)
        assertEquals("$name: the same export sends nothing", 0, e.sync().messagesSynced)
        assertEquals(name, sentBefore, e.fake.inserted.size)
        e.write(20, 21, 22, 23, 24)
        assertEquals("$name: a new message still goes out", 1, e.sync().messagesSynced)
        assertEquals(name, sentBefore + 1, e.fake.inserted.size)
    }

    private class Case(val name: String, val statements: List<String>, val leftOut: Int, val fingerprints: Int = 4)

    private val oddValues = listOf("NULL", "X'0102'", "'abc'", "-5", "3000000 * 3333")

    private val oddTimes = listOf("NULL", "X'0102'", "'zzzz'", "'2099-01-01T00:00:00'", "7")

    /** One backup-damage case per table and field named in the change; [leftOut] is what must be counted. */
    private fun cases(): List<Case> {
        val out = mutableListOf<Case>()
        fun add(name: String, leftOut: Int, vararg sql: String) = out.add(Case(name, sql.toList(), leftOut))
        val chatsRow = "'Rohan Mehta', NULL, NULL, NULL, 'r.txt', '2025-03-01T00:00:00', '2025-03-01T00:00:00'"

        // chats
        for (id in listOf("NULL", "X'0102'", "5", "''")) add("chat id $id", 1, "INSERT INTO chats VALUES ($id, $chatsRow)")
        for (v in listOf("NULL", "X'0102'", "-5", "''", "'   '")) add("display_name $v", 0, "UPDATE chats SET display_name = $v")
        for (v in listOf("NULL", "X'0102'", "'../x'", "'..\\x'", "''", "'.'", "'..'", "'a/b'", "5")) add("source_filename $v", 0, "UPDATE chats SET source_filename = $v")
        for (c in listOf("gmail_thread_id", "gmail_label_id", "anchor_message_id")) {
            for (v in listOf("X'0102'", "7")) add("$c $v", 0, "UPDATE chats SET $c = $v")
        }
        for (c in listOf("created_at", "updated_at")) for (v in listOf("NULL", "X'0102'", "7")) add("$c $v", 0, "UPDATE chats SET $c = $v")

        // sync_runs
        for (id in listOf("NULL", "'nobody'", "X'0102'", "5")) {
            // BUG-47: a usable chat id with no chat row is what a failed attempt leaves; it is not counted.
            add("run chat_id $id", if (id == "'nobody'") 0 else 1, "INSERT INTO sync_runs VALUES (2, $id, 'complete', 'manual', NULL, NULL, 1, 1, 0, 0, 0, NULL, '2025-03-14T09:40:00', NULL)")
        }
        for (c in listOf("messages_parsed", "messages_synced", "messages_skipped")) for (v in oddValues) add("$c $v", 0, "UPDATE sync_runs SET $c = $v")
        for (v in listOf("NULL", "X'0102'", "5")) add("trigger $v", 0, "UPDATE sync_runs SET trigger = $v")
        for (c in listOf("last_synced_hash", "error_message")) for (v in listOf("X'0102'", "5")) add("$c $v", 0, "UPDATE sync_runs SET $c = $v")
        for (c in listOf("started_at", "completed_at")) for (v in oddTimes) add("$c $v", 0, "UPDATE sync_runs SET $c = $v")

        // chat_cutoffs
        for (id in listOf("NULL", "X'0102'")) add("cutoff chat_id $id", 1, "INSERT INTO chat_cutoffs VALUES ($id, '2025-03-01T00:00:00', 'x')")
        for (v in listOf("NULL", "X'0102'", "'zzzz'", "5")) add("cutoff_ts $v", 1, "UPDATE chat_cutoffs SET cutoff_ts = $v")
        for (v in listOf("NULL", "X'0102'")) add("cutoff set_at $v", 0, "UPDATE chat_cutoffs SET set_at = $v")

        // chat_senders
        add("sender chat_id NULL", 1, "INSERT INTO chat_senders VALUES (NULL, 'Rohan Mehta', NULL, NULL, 1)")
        add("sender chat_id bytes", 1, "INSERT INTO chat_senders VALUES (X'0102', 'Rohan Mehta', NULL, NULL, 1)")
        add("sender NULL", 1, "INSERT INTO chat_senders VALUES ('$chat', NULL, NULL, NULL, 1)")
        add("sender bytes", 1, "INSERT INTO chat_senders VALUES ('$chat', X'0102', NULL, NULL, 1)")
        for (v in oddValues) add("msg_count $v", 0, "UPDATE chat_senders SET msg_count = $v")
        for (c in listOf("first_seen", "last_seen")) for (v in listOf("X'0102'", "5")) add("$c $v", 0, "UPDATE chat_senders SET $c = $v")

        // app_state
        for (v in listOf("NULL", "X'0102'", "'   '", "5")) add("app_state value $v", 1, "UPDATE app_state SET value = $v WHERE key = '${StateRepository.SELF_SENDER_OVERRIDE}'")

        // chat_links and link_declines
        for (v in listOf("NULL", "X'0102'", "''")) {
            add("alias_id $v", 1, "UPDATE chat_links SET alias_id = $v")
            add("target_id $v", 1, "UPDATE chat_links SET target_id = $v")
            add("new_id $v", 1, "UPDATE link_declines SET new_id = $v")
            add("old_id $v", 1, "UPDATE link_declines SET old_id = $v")
        }
        add("alias is target", 1, "UPDATE chat_links SET alias_id = target_id")
        add("new is old", 1, "UPDATE link_declines SET new_id = old_id")
        for (v in listOf("NULL", "X'0102'")) {
            add("linked_at $v", 0, "UPDATE chat_links SET linked_at = $v")
            add("declined_at $v", 0, "UPDATE link_declines SET declined_at = $v")
        }

        // message_hashes
        for (h in listOf("NULL", "X'0102'", "''", "5")) add("hash $h", 1, "INSERT INTO message_hashes VALUES ($h, '$chat', '2025-03-20T09:00:00', 1)")
        for (id in listOf("NULL", "X'0102'", "'nobody'", "''")) out.add(Case("hash chat_id $id", listOf("INSERT INTO message_hashes VALUES ('extra-${id.hashCode()}', $id, '2025-03-20T09:00:00', 1)"), 0, 5))
        return out
    }

    // ---- 1. table by table ----------------------------------------------------------------------------

    @Test
    fun everyDamagedFieldRestoresAndTheChatListTheSyncLogAndTheSyncStillWork() {
        val good = copyOf(fullOrigin())
        for (c in cases()) {
            val loose = looseBackup(good, c.statements)
            val target = Env()
            val counts = mergeDb(target.dbFile, loose, openDb)
            assertEquals("${c.name}: damaged entries left out", c.leftOut, counts.leftOut)
            assertNoMissingIds(target, c.name)
            assertEquals("${c.name}: every fingerprint is kept", c.fingerprints, target.count("message_hashes"))
            assertReadsWork(target, c.name)
            assertSyncStillWorks(target, c.name)
        }
    }

    @Test
    fun aDamagedChatRowKeepsItsChatWithPlainStandIns() {
        val good = copyOf(fullOrigin())
        val loose = looseBackup(
            good,
            listOf(
                "UPDATE chats SET display_name = NULL, source_filename = '../x', gmail_thread_id = X'0102', created_at = 5, updated_at = NULL",
            ),
        )
        val target = Env()
        assertEquals(0, mergeDb(target.dbFile, loose, openDb).leftOut)
        val row = target.q(
            "SELECT display_name, source_filename, gmail_thread_id, typeof(created_at) AS created_type, " +
                "typeof(updated_at) AS updated_type FROM chats",
            "display_name",
            "source_filename",
            "gmail_thread_id",
            "created_type",
            "updated_type",
        ).single()
        assertEquals(listOf<String?>(chat, chat, null, "text", "text"), row)
    }

    @Test
    fun aDamagedRunKeepsItsRunWithHarmlessValues() {
        val good = copyOf(fullOrigin())
        val loose = looseBackup(
            good,
            listOf(
                "UPDATE sync_runs SET messages_parsed = 'abc', messages_synced = X'0102', messages_skipped = 3000000 * 3333, " +
                    "trigger = NULL, last_synced_hash = 5, error_message = X'0102', started_at = 'zzzz', completed_at = '2099-01-01T00:00:00'",
            ),
        )
        val target = Env()
        assertEquals(0, mergeDb(target.dbFile, loose, openDb).leftOut)
        val row = target.q(
            "SELECT messages_parsed, messages_synced, messages_skipped, trigger, last_synced_hash, error_message, started_at, completed_at FROM sync_runs",
            "messages_parsed", "messages_synced", "messages_skipped", "trigger", "last_synced_hash", "error_message", "started_at", "completed_at",
        ).single()
        assertEquals(listOf<String?>("0", "0", "0", "manual", null, null, StoredValue.UNKNOWN_START, null), row)
    }

    // ---- 1b. a damaged row next to a good fingerprint -------------------------------------------------

    /**
     * The days 20 to 23 synced once, then [statements] damage the backup. Restored twice on an empty phone: every
     * fingerprint is there, [leftOut] is counted, no chat called "nobody" is made and nothing is sent a second time.
     */
    private fun expectFingerprintsKept(leftOut: Int, statement: String) {
        val origin = origin()
        val loose = looseBackup(copyOf(origin), listOf(statement))
        val target = Env()
        val first = mergeDb(target.dbFile, loose, openDb)
        assertEquals("$statement: fingerprints", origin.hashes(), target.hashes())
        assertEquals("$statement: left out", leftOut, first.leftOut)
        assertEquals("$statement: nobody", "0", target.q("SELECT COUNT(*) AS n FROM chats WHERE chat_id = 'nobody'", "n")[0][0])
        assertNoMissingIds(target, statement)
        expectNothingAddedAgain(target, loose, statement)
        assertSyncStillWorks(target, statement)
    }

    private fun expectNothingAddedAgain(target: Env, loose: File, name: String) {
        val before = tableCounts(target)
        val second = mergeDb(target.dbFile, loose, openDb)
        assertEquals("$name: added the second time", listOf(0, 0, 0), listOf(second.chats, second.runs, second.hashes))
        assertEquals("$name: every table has the same rows", before, tableCounts(target))
    }

    @Test
    fun aDamagedChatIdInTheChatsTableDoesNotLoseTheFingerprints() {
        for (v in listOf("NULL", "X'0102'", "''")) expectFingerprintsKept(1, "UPDATE chats SET chat_id = $v")
    }

    @Test
    fun aDamagedChatIdOfTheRunDoesNotLoseTheFingerprints() {
        for (v in listOf("NULL", "X'0102'", "''", "'nobody'")) expectFingerprintsKept(0, "UPDATE sync_runs SET chat_id = $v")
    }

    @Test
    fun aDamagedChatIdOfTheFingerprintsDoesNotLoseThem() {
        for (v in listOf("NULL", "X'0102'", "''", "'nobody'")) expectFingerprintsKept(0, "UPDATE message_hashes SET chat_id = $v")
    }

    /** BUG-47: a failed attempt at an unreadable export names a chat that has no row; only the damaged run counts. */
    @Test
    fun aFailedAttemptNextToADamagedRunIsNotCounted() {
        fun run(runId: Int, id: String) =
            "INSERT INTO sync_runs VALUES ($runId, $id, 'failed', 'manual', NULL, NULL, 0, 0, 0, 0, 0, NULL, '2025-03-14T09:40:00', NULL)"
        val loose = looseBackup(copyOf(origin()), listOf(run(2, "'rohan_mehta'"), run(3, "NULL")))
        val target = Env()
        assertEquals(1, mergeDb(target.dbFile, loose, openDb).leftOut)
        assertEquals(1, target.count("sync_runs"))
        assertEquals(1, target.count("chats"))
    }

    @Test
    fun aRunAndItsFingerprintsThatNameNoChatAreLeftOutAndCounted() {
        val loose = looseBackup(copyOf(origin()), listOf("UPDATE sync_runs SET chat_id = NULL", "UPDATE message_hashes SET chat_id = X'0102'"))
        val target = Env()
        assertEquals(1 + 4, mergeDb(target.dbFile, loose, openDb).leftOut)
        assertEquals(0, target.count("sync_runs"))
        assertEquals(0, target.count("message_hashes"))
        expectNothingAddedAgain(target, loose, "no chat named")
    }

    @Test
    fun aFingerprintWhoseRunIsNotInTheBackupIsNeitherRestoredNorCounted() {
        val origin = origin()
        val loose = looseBackup(
            copyOf(origin),
            listOf(
                "INSERT INTO message_hashes VALUES ('orphan-1', '$chat', '2025-03-20T09:00:00', 99)",
                "INSERT INTO message_hashes VALUES ('orphan-2', 'nobody', '2025-03-20T09:00:00', 99)",
            ),
        )
        val target = Env()
        assertEquals(0, mergeDb(target.dbFile, loose, openDb).leftOut)
        assertEquals(origin.hashes(), target.hashes())
        assertEquals(1, target.count("chats"))
        expectNothingAddedAgain(target, loose, "no run")
    }

    // ---- 2. the same damaged backup twice -------------------------------------------------------------

    @Test
    fun theSameDamagedBackupRestoredTwiceAddsNothingInAnyTable() {
        val good = copyOf(fullOrigin())
        for (c in cases()) {
            val loose = looseBackup(good, c.statements)
            val target = Env()
            mergeDb(target.dbFile, loose, openDb)
            val before = tableCounts(target)
            val second = mergeDb(target.dbFile, loose, openDb)
            assertEquals("${c.name}: chats", 0, second.chats)
            assertEquals("${c.name}: runs", 0, second.runs)
            assertEquals("${c.name}: hashes", 0, second.hashes)
            assertEquals("${c.name}: cutoffs", 0, second.cutoffs)
            assertEquals("${c.name}: senders", 0, second.senders)
            assertEquals("${c.name}: every table has the same rows", before, tableCounts(target))
        }
    }

    @Test
    fun runsThatDifferOnlyInADamagedStartTimeStayTwoRuns() {
        val good = copyOf(origin())
        val row = "'$chat', 'complete', 'manual', NULL, NULL, 0, 0, 0, 0, 0, NULL"
        val loose = looseBackup(
            good,
            listOf(
                "INSERT INTO sync_runs VALUES (2, $row, '2099-01-01T00:00:00', NULL)",
                "INSERT INTO sync_runs VALUES (3, $row, '2099-01-02T00:00:00', NULL)",
                // The very same run twice is still one run.
                "INSERT INTO sync_runs VALUES (4, $row, '2099-01-02T00:00:00', NULL)",
            ),
        )
        val target = Env()
        assertEquals(3, mergeDb(target.dbFile, loose, openDb).runs)
        assertEquals(3, target.count("sync_runs"))
        assertEquals(0, mergeDb(target.dbFile, loose, openDb).runs)
        assertEquals(3, target.count("sync_runs"))
    }

    @Test
    fun aRunTheOlderVersionAlreadyRestoredWithDamagedValuesIsNotAddedAgain() {
        val good = copyOf(fullOrigin())
        val statement = "UPDATE sync_runs SET messages_parsed = 'abc', messages_synced = X'0102', messages_skipped = -5, " +
            "trigger = NULL, last_synced_hash = NULL, started_at = 'zzzz', completed_at = '2099-01-01T00:00:00'"
        val loose = looseBackup(good, listOf(statement))
        val target = Env()
        // What an older version stored as it came: the damaged values themselves.
        target.exec("INSERT INTO chats (chat_id, display_name, source_filename, created_at, updated_at) VALUES (?, 'Meera Iyer', ?, 'a', 'b')", listOf(chat, fileName))
        target.exec(
            "INSERT INTO sync_runs (chat_id, status, trigger, last_synced_ts, last_synced_hash, messages_parsed, messages_synced, " +
                "messages_skipped, error_message, started_at, completed_at) VALUES (?, 'complete', X'0102', ?, NULL, 'abc', X'0102', -5, NULL, 'zzzz', '2099-01-01T00:00:00')",
            listOf(chat, ts(23)),
        )
        val second = mergeDb(target.dbFile, loose, openDb)
        assertEquals("the run already here is recognised", 0, second.runs)
        assertEquals(1, target.count("sync_runs"))
        assertEquals("the run that was already here is never rewritten", "zzzz", target.q("SELECT started_at FROM sync_runs", "started_at").single()[0])
    }

    // ---- 3. NEGATIVE: a good backup restores exactly as before ----------------------------------------

    @Test
    fun aGoodBackupWithEveryTableFilledRestoresTheSameRowsInEveryColumn() {
        val o = fullOrigin()
        val target = Env()
        mergeDb(target.dbFile, copyOf(o), openDb)
        val same = listOf(
            "chats" to "SELECT chat_id, display_name, gmail_thread_id, anchor_message_id, source_filename, created_at, updated_at FROM chats ORDER BY chat_id",
            "sync_runs" to "SELECT run_id, chat_id, status, trigger, last_synced_ts, last_synced_hash, messages_parsed, messages_synced, " +
                "messages_skipped, messages_cutoff, stopped, error_message, started_at, completed_at FROM sync_runs ORDER BY run_id",
            "message_hashes" to "SELECT hash, chat_id, message_ts, run_id FROM message_hashes ORDER BY hash",
            "chat_cutoffs" to "SELECT chat_id, cutoff_ts, set_at FROM chat_cutoffs ORDER BY chat_id",
            "chat_senders" to "SELECT chat_id, sender, first_seen, last_seen, msg_count FROM chat_senders ORDER BY chat_id, sender",
            "app_state" to "SELECT key, value FROM app_state WHERE key = '${StateRepository.SELF_SENDER_OVERRIDE}'",
            "chat_links" to "SELECT alias_id, target_id, linked_at FROM chat_links ORDER BY alias_id",
            "link_declines" to "SELECT new_id, old_id, declined_at FROM link_declines ORDER BY new_id, old_id",
            "gap_answers" to "SELECT chat_id, hash, answer, answered_at FROM gap_answers ORDER BY hash",
        )
        for ((table, sql) in same) {
            val cols = Regex("SELECT (.*) FROM").find(sql)!!.groupValues[1].split(", ").toTypedArray()
            val expected = o.q(sql, *cols)
            assertTrue("$table is filled in the origin", expected.isNotEmpty())
            assertEquals(table, expected, target.q(sql, *cols))
        }
    }

    @Test
    fun aGoodBackupLeavesNothingOutAndTheLeftOutNumberIsZero() {
        val target = Env()
        assertEquals(0, mergeDb(target.dbFile, copyOf(fullOrigin()), openDb).leftOut)
    }

    // ---- 4. a phone that already holds damaged rows ---------------------------------------------------

    @Test
    fun aPhoneThatAlreadyHoldsDamagedRowsStillShowsItsListsAndSyncsWithoutSendingTwice() {
        val e = fullOrigin()
        e.exec("INSERT INTO chats (chat_id, display_name, source_filename, created_at, updated_at) VALUES (NULL, 'Rohan Mehta', 'r.txt', 'a', 'b')")
        e.exec(
            "INSERT INTO sync_runs (chat_id, status, trigger, last_synced_ts, last_synced_hash, messages_parsed, messages_synced, " +
                "messages_skipped, started_at, completed_at) VALUES (?, 'complete', X'0102', X'0102', X'0102', 'abc', X'0102', -5, 'zzzz', '2099-01-01T00:00:00')",
            listOf(chat),
        )
        e.exec("INSERT INTO message_hashes (hash, chat_id, message_ts, run_id) VALUES (NULL, ?, '2025-03-20T09:00:00', 1)", listOf(chat))
        e.exec("INSERT INTO chat_cutoffs (chat_id, cutoff_ts, set_at) VALUES ('rohan_mehta', 'zzzz', 'x')")
        e.exec("INSERT INTO chat_cutoffs (chat_id, cutoff_ts, set_at) VALUES ('rohan_other', X'0102', 'x')")
        e.exec("INSERT INTO chat_senders (chat_id, sender, first_seen, last_seen, msg_count) VALUES (?, 'Rohan Mehta', X'0102', 5, 'abc')", listOf(chat))
        e.exec("INSERT INTO app_state (key, value) VALUES (NULL, 'x')")
        e.exec("INSERT INTO chat_links (alias_id, target_id, linked_at) VALUES (NULL, ?, 'a')", listOf(chat))

        assertReadsWork(e, "old rows")
        assertEquals("the row without an id is left out of the list", 1, e.repo.getSyncSummary().size)
        assertEquals(1, e.repo.listChats().size)
        assertEquals("a wrong count is 0", 0, e.repo.listChatSenders(chat).single { it.sender == "Rohan Mehta" }.msgCount)
        assertEquals(mapOf(chat to "2025-03-01T00:00:00"), e.repo.listChatCutoffs())
        assertEquals("a row without a fingerprint is left out", 4, e.repo.hashesForChat(chat).size)
        assertEquals("a bytes mark is never the mark", ts(23), e.repo.getLastSyncedTs(chat))
        assertEquals("a start of 'zzzz' or 2099 is not the newest run", SyncTestSupport.FROZEN_NOW, e.repo.summarizeRecentRuns(36500).lastStartedAt)
        assertSyncStillWorks(e, "old rows")
    }

    @Test
    fun aPendingRunWithTextCountsIsReadAsZeroAndTheSyncGoesOn() {
        val e = origin()
        e.exec(
            "INSERT INTO sync_runs (chat_id, status, trigger, messages_parsed, messages_synced, messages_skipped, started_at) " +
                "VALUES (?, 'pending', 'manual', 'abc', X'0102', -5, ?)",
            listOf(chat, SyncTestSupport.FROZEN_NOW),
        )
        val pending = e.repo.getPendingRuns().single()
        assertEquals(listOf(0, 0, 0), listOf(pending.messagesParsed, pending.messagesSynced, pending.messagesSkipped))
        val sentBefore = e.fake.inserted.size
        e.write(20, 21, 22, 23)
        assertEquals(0, e.sync().messagesSynced)
        assertEquals(sentBefore, e.fake.inserted.size)
    }

    @Test
    fun aRowWhoseRunStartIsNotUsableCountsAsOlderThanTheNumberingOfCopies() {
        val e = origin()
        e.repo.setAppState(StateRepository.OCCURRENCE_SINCE_KEY, "2025-03-01T00:00:00")
        val hash = e.hashes().first()
        assertFalse("a proper start after the switch is not legacy", e.repo.isLegacyRow(hash))
        for (bad in listOf("'zzzz'", "'2099-01-01T00:00:00'", "X'0102'")) {
            e.exec("UPDATE sync_runs SET started_at = $bad")
            assertTrue("$bad is unknown, so it protects from a second send", e.repo.isLegacyRow(hash))
        }
    }

    // ---- 5. an interrupted run with an odd source name ------------------------------------------------

    @Test
    fun anInterruptedRunWhoseSourceNameIsNotOnePlainFileNameIsNeverReadFromElsewhere() {
        for (name in listOf("../outside.txt", "..\\outside.txt", "", ".", "..", "sub/x.txt")) {
            val e = origin()
            val outside = File(e.root, "outside.txt").also { it.writeText(text(20, 21, 22, 23, 24)) }
            e.exec("UPDATE chats SET source_filename = ? WHERE chat_id = ?", listOf(name, chat))
            val runId = e.repo.startSyncRun(chat)
            val sentBefore = e.fake.inserted.size
            e.sync()
            assertEquals("'$name': nothing is sent", sentBefore, e.fake.inserted.size)
            val run = e.repo.getRun(runId)!!
            assertEquals("'$name'", "failed", run.status)
            assertTrue("'$name': ${run.errorMessage}", run.errorMessage!!.startsWith("source file not found"))
            assertTrue("'$name': the file outside the inbox is not touched", outside.exists())
        }
    }

    @Test
    fun anInterruptedRunWithAProperSourceNameStillRecovers() {
        val e = origin()
        val runId = e.repo.startSyncRun(chat)
        e.write(20, 21, 22, 23, 24)
        assertEquals(0, e.sync().filesFailed)
        assertEquals("complete", e.repo.getRun(runId)!!.status)
        assertEquals(5, e.fake.inserted.size)
    }

    // ---- 6. cut-off dates -----------------------------------------------------------------------------

    private val hindi = "\u0968\u0966\u0968\u096B-\u0966\u0969-\u0968\u0968"
    private val arabic = "\u0662\u0660\u0662\u0665-\u0660\u0663-\u0662\u0662"

    private fun expectSplit(name: String, synced: Int, held: Int, appWide: String? = null, prepare: (Env) -> Unit = {}) {
        val e = Env()
        prepare(e)
        e.write(20, 21, 22, 23, 24)
        val stats = e.sync(appWide)
        assertEquals("$name: sent", synced, stats.messagesSynced)
        assertEquals("$name: held back", held, stats.messagesCutoff)
    }

    @Test
    fun anAppWideDateWithOneDigitMonthAndDayOrOtherDigitsHoldsBackExactlyTheEarlierMessages() {
        expectSplit("one digit", 3, 2, appWide = "2025-3-22")
        expectSplit("hindi digits", 3, 2, appWide = hindi)
        expectSplit("arabic digits", 3, 2, appWide = arabic)
        expectSplit("two digits", 3, 2, appWide = "2025-03-22")
    }

    @Test
    fun aChatDateWithOneDigitMonthAndDayOrOtherDigitsHoldsBackExactlyTheEarlierMessages() {
        expectSplit("typed one digit", 3, 2) { it.repo.setChatCutoff(chat, "2025-3-22") }
        expectSplit("typed hindi", 3, 2) { it.repo.setChatCutoff(chat, hindi) }
        expectSplit("typed arabic", 3, 2) { it.repo.setChatCutoff(chat, arabic) }
        expectSplit("stored by an older version", 3, 2) { it.exec("INSERT INTO chat_cutoffs (chat_id, cutoff_ts, set_at) VALUES (?, '2025-3-22T00:00:00', 'x')", listOf(chat)) }
        expectSplit("stored with other digits", 3, 2) { it.exec("INSERT INTO chat_cutoffs (chat_id, cutoff_ts, set_at) VALUES (?, ?, 'x')", listOf(chat, "${hindi}T00:00:00")) }
    }

    @Test
    fun aTypedDateIsStoredWithTwoDigitsAndLatinDigits() {
        val e = Env()
        e.repo.setChatCutoff(chat, "2024-1-5")
        assertEquals("2024-01-05T00:00:00", e.repo.getChatCutoff(chat))
        e.repo.setChatCutoff(chat, hindi)
        assertEquals("2025-03-22T00:00:00", e.repo.getChatCutoff(chat))
        assertEquals(mapOf(chat to "2025-03-22T00:00:00"), e.repo.listChatCutoffs())
    }

    @Test
    fun aRealFutureDateStillHoldsBackEverything() {
        expectSplit("app-wide", 0, 5, appWide = "2099-01-01")
        expectSplit("per chat", 0, 5) { it.repo.setChatCutoff(chat, "2099-01-01") }
    }

    @Test
    fun aDateThatCannotBeReadCountsAsNotSet() {
        for (bad in listOf("'zzzz'", "X'0102'", "5")) {
            val stored = { e: Env -> e.exec("INSERT INTO chat_cutoffs (chat_id, cutoff_ts, set_at) VALUES (?, $bad, 'x')", listOf(chat)) }
            expectSplit("$bad with an app-wide date", 3, 2, appWide = "2025-03-22", prepare = stored)
            expectSplit("$bad and none set", 5, 0, prepare = stored)
        }
    }

    @Test
    fun whatNormaliseCutoffRefusesIsStillRefusedWithTheSameMessage() {
        for (bad in listOf("next tuesday", "01/01/2026", "2024-02-30", "2023-02-29", "2024-13-01", "2024-00-10", "2024-04-31", "2024-1-5-7")) {
            val expected = try {
                normaliseCutoff(bad)
                fail("'$bad' was accepted")
                ""
            } catch (e: IllegalArgumentException) {
                e.message
            }
            try {
                comparableCutoff(bad)
                fail("'$bad' was accepted by comparableCutoff")
            } catch (e: IllegalArgumentException) {
                assertEquals(bad, expected, e.message)
            }
        }
        assertNull(comparableCutoff(null))
        assertNull(comparableCutoff("   "))
        assertEquals("2024-02-29T00:00:00", comparableCutoff("2024-02-29"))
        assertEquals("2024-1-5T00:00:00", normaliseCutoff("2024-1-5"))
    }

    @Test
    fun aStoredCutoffIsReadAsTheDayBeforeTheFirstT() {
        assertEquals("2024-01-05T00:00:00", storedCutoff("2024-1-5T00:00:00"))
        assertEquals("2024-01-05T00:00:00", storedCutoff("2024-01-05T00:00:00"))
        assertEquals("2024-01-05T00:00:00", storedCutoff("2024-1-5"))
        for (bad in listOf<Any?>(null, 5, byteArrayOf(1, 2), "zzzz", "", "2024-02-30T00:00:00")) assertNull(bad.toString(), storedCutoff(bad))
    }

    // ---- the small checks themselves ------------------------------------------------------------------

    @Test
    fun theSmallChecksTurnWrongValuesIntoStandIns() {
        assertEquals("a", StoredValue.id("a"))
        for (bad in listOf<Any?>(null, "", 5, byteArrayOf(1))) assertNull(StoredValue.id(bad))
        assertEquals(7L, StoredValue.count(7))
        assertEquals(0L, StoredValue.count(0L))
        assertEquals(Int.MAX_VALUE.toLong(), StoredValue.count(Int.MAX_VALUE.toLong()))
        for (bad in listOf<Any?>(null, "abc", "7", -5, 9999999999L, 1.5, byteArrayOf(1))) assertEquals(bad.toString(), 0L, StoredValue.count(bad))
        assertEquals("Rohan Mehta.txt", StoredValue.fileName("Rohan Mehta.txt"))
        for (bad in listOf<Any?>(null, "", ".", "..", "../x", "a/b", "a\\b", "a\u0000b", "a\nb", 5)) assertNull(bad.toString(), StoredValue.fileName(bad))
        val now = java.time.LocalDateTime.of(2026, 5, 10, 12, 0, 0)
        assertEquals("2026-05-10T11:00:00", StoredValue.startedAt("2026-05-10T11:00:00", now))
        assertEquals("2026-05-12T11:59:59", StoredValue.startedAt("2026-05-12T11:59:59", now))
        for (bad in listOf<Any?>(null, "", "zzzz", "2026-05", 5, byteArrayOf(1), "2026-05-12T12:00:01", "2099-01-01T00:00:00")) {
            assertEquals(bad.toString(), StoredValue.UNKNOWN_START, StoredValue.startedAt(bad, now))
        }
        assertNull(StoredValue.completedAt("2099-01-01T00:00:00", now))
        assertEquals("2026-05-10T11:01:00", StoredValue.completedAt("2026-05-10T11:01:00", now))
    }

    @Test
    fun theTestDatabaseRefusesBytesAsAParameterLikeThePhone() {
        openDb(File(tmp.newFolder(), "x.db")).use { db ->
            db.exec("CREATE TABLE t (a)")
            try {
                db.exec("INSERT INTO t VALUES (?)", listOf(byteArrayOf(1, 2)))
                fail("bytes were bound")
            } catch (_: StateDbException) {
                // the phone refuses them too
            }
            try {
                db.query("SELECT * FROM t WHERE a = ?", listOf(byteArrayOf(1, 2)))
                fail("bytes were bound in a query")
            } catch (_: StateDbException) {
                // the phone refuses them too
            }
        }
    }

    private companion object {
        /** The columns copied from the good backup into the loose one, per table. */
        val COPIED = listOf(
            "chats" to "chat_id, display_name, gmail_thread_id, gmail_label_id, anchor_message_id, source_filename, created_at, updated_at",
            "sync_runs" to "run_id, chat_id, status, trigger, last_synced_ts, last_synced_hash, messages_parsed, messages_synced, " +
                "messages_skipped, messages_cutoff, stopped, error_message, started_at, completed_at",
            "message_hashes" to "hash, chat_id, message_ts, run_id",
            "chat_cutoffs" to "chat_id, cutoff_ts, set_at",
            "chat_senders" to "chat_id, sender, first_seen, last_seen, msg_count",
            "app_state" to "key, value",
            "chat_links" to "alias_id, target_id, linked_at",
            "link_declines" to "new_id, old_id, declined_at",
            "gap_answers" to "chat_id, hash, answer, answered_at",
        )
    }
}
