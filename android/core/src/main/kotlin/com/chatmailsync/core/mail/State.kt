package com.chatmailsync.core.mail

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Kotlin port of `src/state.py` (Phase 2 "state" of the Kotlin core port --
 * see `2026-09-17-kotlin-core-fdroid-plan-and-windows-audit.md`, sections
 * D/E). A faithful behavioural twin of the Python module's schema,
 * `user_version` migration logic, and every query helper, except where a
 * section below explicitly says otherwise.
 *
 * This is the state store the app runs; `src/state.py` is the reference it
 * was ported from.
 *
 * `compute_message_hash` is deliberately **not** redeclared here -- it
 * already has a Kotlin twin, [computeMessageHash] in `MailIndex.kt`, ported
 * there in the Phase 2 "parser" PR (#92) because `mail_index.py` imports it
 * from `state.py`. This file reuses that one function so there is exactly
 * one hash implementation in `:core`, matching the plan document's
 * insistence on byte-exact parity for it.
 *
 * Every public function takes a `db: () -> StateDb` factory, called once per
 * operation and closed before returning -- the same shape as `state.py`'s
 * `_connect()` context manager (fresh `sqlite3.connect()` per call, commit
 * on success, rollback and re-raise on exception, always close). This is
 * *not* a connection pool or a persistent handle; callers (`CoreApi`)
 * pass a factory that knows how to
 * open the one on-device database, the same way every `state.py` function
 * defaults to `config.STATE_DB_PATH`.
 */
class StateRepository(
    /** The timestamp source for every stamp the repository writes. Real time by default;
     * the fixture generator passes a frozen one so the REAL write methods can produce a
     * deterministic file (ST-04) instead of raw INSERTs that bypass them. It comes first
     * so that `openDb` stays the trailing lambda: `StateRepository { openIt() }`. */
    private val clock: () -> String = { now() },
    private val openDb: () -> StateDb,
) : PendingUploads {

    // -----------------------------------------------------------------
    // Schema DDL -- verbatim copy of state.py's `_DDL` (SQL text and table/
    // column/index names unchanged; only the host-language comment markers
    // around each block were translated, never the SQL itself).
    // -----------------------------------------------------------------

    companion object {
        // ST-02: state.py's _DDL also opens with `PRAGMA journal_mode = WAL` and
        // `PRAGMA foreign_keys = ON`. SQLite refuses the first inside a transaction and
        // silently ignores the second there, and [withDb] always runs inside one, so they
        // never took effect here. They are now [StateDb.configure], run outside any
        // transaction (WAL on; foreign keys stay OFF by parity -- see [StateDb.configure]).
        /** BUG-24: the app_state key that holds the moment identical copies began to be numbered. */
        const val OCCURRENCE_SINCE_KEY = "occurrence_hash_since"

        internal val DDL: String = """
            CREATE TABLE IF NOT EXISTS chats (
                chat_id           TEXT PRIMARY KEY,
                display_name      TEXT NOT NULL,
                gmail_thread_id   TEXT,
                gmail_label_id    TEXT,
                anchor_message_id TEXT,
                source_filename   TEXT NOT NULL,
                created_at        TEXT NOT NULL,
                updated_at        TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS sync_runs (
                run_id           INTEGER PRIMARY KEY AUTOINCREMENT,
                chat_id          TEXT    NOT NULL REFERENCES chats(chat_id),
                status           TEXT    NOT NULL CHECK(status IN ('pending', 'complete', 'failed')),
                trigger          TEXT    NOT NULL DEFAULT 'manual',
                last_synced_ts   TEXT,
                last_synced_hash TEXT,
                messages_parsed  INTEGER NOT NULL DEFAULT 0,
                messages_synced  INTEGER NOT NULL DEFAULT 0,
                messages_skipped INTEGER NOT NULL DEFAULT 0,
                messages_cutoff  INTEGER NOT NULL DEFAULT 0,
                stopped          INTEGER NOT NULL DEFAULT 0,
                utc_offset_min   INTEGER,
                error_message    TEXT,
                started_at       TEXT    NOT NULL,
                completed_at     TEXT
            );

            CREATE TABLE IF NOT EXISTS message_hashes (
                hash       TEXT    PRIMARY KEY,
                chat_id    TEXT    NOT NULL REFERENCES chats(chat_id),
                message_ts TEXT    NOT NULL,
                run_id     INTEGER NOT NULL REFERENCES sync_runs(run_id)
            );

            CREATE TABLE IF NOT EXISTS chat_cutoffs (
                chat_id   TEXT PRIMARY KEY,
                cutoff_ts TEXT NOT NULL,
                set_at    TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS chat_senders (
                chat_id    TEXT NOT NULL,
                sender     TEXT NOT NULL,
                first_seen TEXT,
                last_seen  TEXT,
                msg_count  INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (chat_id, sender)
            );

            CREATE TABLE IF NOT EXISTS app_state (
                key   TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );

            -- BUG-05 (schema 3, Kotlin only): a confirmed rename. Exports named [alias_id] now belong
            -- to the existing chat [target_id], so their fingerprints, cutoff, thread and history
            -- carry on unchanged. Created by IF NOT EXISTS: a 2.9.1 database just gains the tables.
            CREATE TABLE IF NOT EXISTS chat_links (
                alias_id  TEXT PRIMARY KEY,
                target_id TEXT NOT NULL,
                linked_at TEXT NOT NULL
            );

            -- BUG-05: a pair the user said is NOT the same chat, so it is never asked again.
            CREATE TABLE IF NOT EXISTS link_declines (
                new_id      TEXT NOT NULL,
                old_id      TEXT NOT NULL,
                declined_at TEXT NOT NULL,
                PRIMARY KEY (new_id, old_id)
            );

            -- D177 (Kotlin only): an email whose upload outcome was not learned (cut connection, timeout,
            -- Stop mid-upload). [content_key] identifies the messages in it, so the next run builds the
            -- same email with the SAME Message-ID and asks the server before sending it again. Message-IDs
            -- and hashes only. Created by IF NOT EXISTS: no ALTER, so nothing new runs on every open.
            CREATE TABLE IF NOT EXISTS pending_uploads (
                chat_id     TEXT NOT NULL,
                content_key TEXT NOT NULL,
                message_id  TEXT NOT NULL,
                recorded_at TEXT NOT NULL,
                PRIMARY KEY (chat_id, content_key)
            );

            -- D185 (Kotlin only): one row per MESSAGE of an email whose upload outcome was not learned,
            -- with the Message-ID it was uploaded under. Hashes and ids only, no text. The next run asks
            -- the server for each old id, however the messages are packed into emails by then.
            -- The older pending_uploads above is no longer written and stays only so an upgraded file is unchanged.
            CREATE TABLE IF NOT EXISTS pending_messages (
                chat_id      TEXT NOT NULL,
                message_id   TEXT NOT NULL,
                message_hash TEXT NOT NULL,
                recorded_at  TEXT NOT NULL,
                PRIMARY KEY (chat_id, message_id, message_hash)
            );

            -- UX-19 (Kotlin only): the user's answer to "add the messages the app never filed?", one row per
            -- MESSAGE (its fingerprint), so a fill that stops or crashes halfway carries on with exactly the
            -- approved ones. [answer] is 'add' or 'skip'. Fingerprints only: no text, name or number.
            -- Created by IF NOT EXISTS: an existing database just gains the table, no data changes.
            CREATE TABLE IF NOT EXISTS gap_answers (
                chat_id     TEXT NOT NULL,
                hash        TEXT NOT NULL,
                answer      TEXT NOT NULL CHECK(answer IN ('add', 'skip')),
                answered_at TEXT NOT NULL,
                PRIMARY KEY (chat_id, hash)
            );

            CREATE INDEX IF NOT EXISTS idx_message_hashes_chat  ON message_hashes(chat_id);
            CREATE INDEX IF NOT EXISTS idx_sync_runs_chat       ON sync_runs(chat_id);
            CREATE INDEX IF NOT EXISTS idx_sync_runs_status     ON sync_runs(status);
        """.trimIndent()

        /**
         * Twin of `state.py:RUN_NATURAL_KEY`. `messages_cutoff` is
         * deliberately absent -- see that module's comment: this tuple is
         * also the exact column list `migration.py` SELECTs out of an
         * incoming bundle, and a bundle written before the column existed
         * has no such column to select. `stopped` (BUG-15) is absent for the same reason.
         */
        val RUN_NATURAL_KEY: List<String> = listOf(
            "chat_id", "status", "trigger", "last_synced_ts", "last_synced_hash",
            "messages_parsed", "messages_synced", "messages_skipped", "error_message",
            "started_at", "completed_at",
        )

        private val STOPPED_TEXT = Regex("^stopped by the user after ([0-9]+) of ([0-9]+) messages")

        /** Twin of `state.py:_SCHEMA_VERSION`. */
        const val SCHEMA_VERSION: Int = 3

        /** Most bound values one statement may carry (SQLITE_MAX_VARIABLE_NUMBER before 3.32). */
        internal const val MAX_BOUND_VALUES: Int = 999

        /** UX-19: the two answers a stored gap can have. */
        const val GAP_ADD: String = "add"
        const val GAP_SKIP: String = "skip"

        const val SELF_SENDER_OVERRIDE: String = "self_sender_override"
        const val SELF_SENDER_LEARNED: String = "self_sender_learned"
        const val SELF_SENDER_LEARNED_PENDING: String = "self_sender_learned_pending"

        private val TIMESTAMP_ISO_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

        /** Twin of `state.py:_now`. Naive local time, seconds precision --
         * `LocalDateTime.now().toString()` would drop a `:00` seconds
         * component and silently change every hash/comparison downstream,
         * so this always uses the explicit formatter (see the plan
         * document's warning under section D, "parser"). */
        internal fun now(): String = LocalDateTime.now().format(TIMESTAMP_ISO_FORMAT)

        /** Twin of `state.py:compute_message_hash`, reusing the single
         * implementation in `MailIndex.kt` -- see this class's doc comment. */
        fun computeMessageHash(chatId: String, timestampIso: String, sender: String, body: String, occurrence: Int = 1): String =
            com.chatmailsync.core.mail.computeMessageHash(chatId, timestampIso, sender, body, occurrence)
    }

    // -----------------------------------------------------------------
    // Connection helper -- twin of state.py's `_connect` context manager.
    // -----------------------------------------------------------------

    /**
     * Opens a connection, runs [block] in one transaction, commits, closes.
     * [configure] runs [StateDb.configure] first, outside any transaction (only [initDb]
     * needs it: WAL is stored in the file and persists). A failing rollback or close never
     * replaces the error that caused it; it is attached to it as a suppressed exception.
     */
    private fun <T> withDb(configure: Boolean = false, block: (StateDb) -> T): T {
        val db = openDb()
        var began = false
        var failure: Throwable? = null
        try {
            if (configure) db.configure()
            db.beginTransaction()
            began = true
            val result = block(db)
            db.commit()
            return result
        } catch (t: Throwable) {
            failure = t
            if (began) {
                try {
                    db.rollback()
                } catch (r: Throwable) {
                    t.addSuppressed(r)
                }
            }
            throw t
        } finally {
            try {
                db.close()
            } catch (c: Throwable) {
                failure?.addSuppressed(c) ?: throw c
            }
        }
    }

    // -----------------------------------------------------------------
    // Initialisation -- twin of state.py:init_db
    // -----------------------------------------------------------------

    fun initDb() {
        withDb(configure = true) { db ->
            db.execScript(DDL)
            // Migration for DBs created before the `trigger` column existed.
            try {
                db.exec("ALTER TABLE sync_runs ADD COLUMN trigger TEXT NOT NULL DEFAULT 'manual'")
            } catch (e: StateDbException) {
                // column already exists
            }
            try {
                db.exec("ALTER TABLE sync_runs ADD COLUMN messages_cutoff INTEGER NOT NULL DEFAULT 0")
            } catch (e: StateDbException) {
                // column already exists
            }
            // BUG-15: a run the user stopped keeps status 'failed' (the CHECK allows nothing else)
            // and is told apart by this flag. Added without a table rebuild or a version bump.
            var stoppedColumnAdded = false
            try {
                db.exec("ALTER TABLE sync_runs ADD COLUMN stopped INTEGER NOT NULL DEFAULT 0")
                stoppedColumnAdded = true
            } catch (e: StateDbException) {
                // column already exists
            }
            if (stoppedColumnAdded) backfillStoppedRuns(db)
            // BUG-49: the phone's GMT offset when the run started, in minutes; NULL when not known.
            try {
                db.exec("ALTER TABLE sync_runs ADD COLUMN utc_offset_min INTEGER")
            } catch (e: StateDbException) {
                // column already exists
            }

            val version = db.userVersion()
            if (version < 1) {
                dedupeSyncRuns(db)
            }
            if (version < SCHEMA_VERSION) {
                db.setUserVersion(SCHEMA_VERSION)
            }
        }
    }

    /**
     * BUG-15: runs a user Stop closed before this column existed carry the text
     * "stopped by the user after N of M messages" and a count of 0. Mark them stopped and
     * recover N from the text. Runs only in the one open that adds the column.
     */
    private fun backfillStoppedRuns(db: StateDb) {
        val rows = db.query(
            "SELECT run_id, error_message FROM sync_runs WHERE status = 'failed' AND error_message LIKE ?",
            listOf("stopped by the user after %"),
        )
        for (row in rows) {
            val id = (row["run_id"] as Number).toLong()
            val n = STOPPED_TEXT.find(row["error_message"] as String)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            db.exec("UPDATE sync_runs SET stopped = 1, messages_synced = ? WHERE run_id = ?", listOf(n, id))
        }
    }

    // -----------------------------------------------------------------
    // Key/value app state
    // -----------------------------------------------------------------

    fun getAppState(key: String): String? =
        withDb { db ->
            db.query("SELECT value FROM app_state WHERE key = ?", listOf(key))
                .firstOrNull()?.get("value") as? String
        }

    fun setAppState(key: String, value: String?) {
        withDb { db ->
            if (value == null || value.trim().isEmpty()) {
                db.exec("DELETE FROM app_state WHERE key = ?", listOf(key))
            } else {
                db.exec(
                    "INSERT INTO app_state (key, value) VALUES (?, ?) " +
                        "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                    listOf(key, value.trim()),
                )
            }
        }
    }

    /**
     * Twin of `state.py:_dedupe_sync_runs`. Collapses runs identical on
     * every [RUN_NATURAL_KEY] column but `run_id`, keeping the lowest
     * `run_id` of each set and repointing any `message_hashes` off the
     * copies before dropping them. Returns how many rows were removed.
     */
    private fun dedupeSyncRuns(db: StateDb): Int {
        val cols = RUN_NATURAL_KEY.joinToString(", ")
        val rows = db.query("SELECT run_id, $cols FROM sync_runs ORDER BY run_id")
        val seen = LinkedHashMap<List<Any?>, Long>()
        val doomed = mutableListOf<Pair<Long, Long>>() // (copy, original)
        for (row in rows) {
            val key = RUN_NATURAL_KEY.map { row[it] }
            // BUG-09: a hand-edited file can hold text, NULL or a real here; refuse, do not throw a cast.
            val rawId = row["run_id"]
            val runId = if (rawId is Long || rawId is Int) (rawId as Number).toLong()
            else throw StateDbException("sync_runs.run_id is not an integer")
            val original = seen[key]
            if (original == null) {
                seen[key] = runId
            } else {
                doomed.add(runId to original)
            }
        }
        for ((copy, original) in doomed) {
            db.exec("UPDATE message_hashes SET run_id = ? WHERE run_id = ?", listOf(original, copy))
        }
        if (doomed.isNotEmpty()) {
            // ST-01: SQLite before 3.32 (Android 11 and older) refuses more than 999 bound
            // values in one statement, so the DELETE goes in batches.
            for (batch in doomed.map { it.first }.chunked(MAX_BOUND_VALUES)) {
                val placeholders = batch.joinToString(", ") { "?" }
                db.exec("DELETE FROM sync_runs WHERE run_id IN ($placeholders)", batch)
            }
        }
        return doomed.size
    }

    // -----------------------------------------------------------------
    // Chat helpers
    // -----------------------------------------------------------------

    fun getChat(chatId: String): Chat? =
        withDb { db -> db.query("SELECT * FROM chats WHERE chat_id = ?", listOf(chatId)).firstOrNull()?.let(::rowToChat) }

    fun upsertChat(
        chatId: String,
        displayName: String,
        sourceFilename: String,
        gmailThreadId: String? = null,
        gmailLabelId: String? = null,
        anchorMessageId: String? = null,
    ) {
        val now = clock()
        withDb { db ->
            db.exec(
                """
                INSERT INTO chats (chat_id, display_name, gmail_thread_id, gmail_label_id,
                                   anchor_message_id, source_filename, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(chat_id) DO UPDATE SET
                    gmail_thread_id   = COALESCE(excluded.gmail_thread_id,   gmail_thread_id),
                    gmail_label_id    = COALESCE(excluded.gmail_label_id,    gmail_label_id),
                    anchor_message_id = COALESCE(excluded.anchor_message_id, anchor_message_id),
                    updated_at        = excluded.updated_at
                """.trimIndent(),
                listOf(chatId, displayName, gmailThreadId, gmailLabelId, anchorMessageId, sourceFilename, now, now),
            )
        }
    }

    /** D185: the distinct old Message-IDs under which any of [hashes] was uploaded without a confirmed outcome. */
    override fun idsFor(chatId: String, hashes: Collection<String>): List<String> = withDb { db ->
        val out = linkedSetOf<String>()
        for (h in hashes) {
            db.query(
                "SELECT DISTINCT message_id FROM pending_messages WHERE chat_id = ? AND message_hash = ?",
                listOf(chatId, h),
            ).forEach { row -> row["message_id"]?.toString()?.let { out.add(it) } }
        }
        out.toList()
    }

    /** D185: every message hash that was in the email uploaded as [messageId]. */
    override fun hashesFor(chatId: String, messageId: String): Set<String> = withDb { db ->
        db.query(
            "SELECT message_hash FROM pending_messages WHERE chat_id = ? AND message_id = ?",
            listOf(chatId, messageId),
        ).mapNotNull { it["message_hash"]?.toString() }.toSet()
    }

    /** D185: written BEFORE the upload starts, so a kill or cut connection leaves it behind. */
    override fun record(chatId: String, messageId: String, hashes: Collection<String>) {
        withDb { db ->
            // Rows older than a month can never match a live retry; drop them as we go.
            db.exec("DELETE FROM pending_messages WHERE recorded_at < ?", listOf(pendingCutoff()))
            val at = clock()
            for (h in hashes) {
                db.exec(
                    "INSERT OR REPLACE INTO pending_messages (chat_id, message_id, message_hash, recorded_at) VALUES (?, ?, ?, ?)",
                    listOf(chatId, messageId, h, at),
                )
            }
        }
    }

    /** D185: the email is confirmed on the server, was refused outright, or was looked up and is not there. */
    override fun clear(messageId: String) {
        withDb { db -> db.exec("DELETE FROM pending_messages WHERE message_id = ?", listOf(messageId)) }
    }

    /** D185: these messages are known to be stored, so no id needs to be asked about them again. */
    override fun clearHashes(chatId: String, hashes: Collection<String>) {
        withDb { db ->
            for (h in hashes) {
                db.exec("DELETE FROM pending_messages WHERE chat_id = ? AND message_hash = ?", listOf(chatId, h))
            }
        }
    }

    private fun pendingCutoff(): String = try {
        java.time.LocalDateTime.parse(clock().take(19)).minusDays(30).toString()
    } catch (_: java.time.format.DateTimeParseException) {
        "" // an unparseable clock: prune nothing
    }

    fun updateChatGmailIds(
        chatId: String,
        gmailThreadId: String? = null,
        gmailLabelId: String? = null,
        anchorMessageId: String? = null,
    ) {
        withDb { db ->
            db.exec(
                """
                UPDATE chats
                SET gmail_thread_id   = COALESCE(?, gmail_thread_id),
                    gmail_label_id    = COALESCE(?, gmail_label_id),
                    anchor_message_id = COALESCE(?, anchor_message_id),
                    updated_at        = ?
                WHERE chat_id = ?
                """.trimIndent(),
                listOf(gmailThreadId, gmailLabelId, anchorMessageId, clock(), chatId),
            )
        }
    }

    // -----------------------------------------------------------------
    // BUG-05: chat links (a confirmed rename) and declined pairs
    // -----------------------------------------------------------------

    /** The chat an export named [chatId] really belongs to: [chatId] itself unless a link says otherwise. */
    fun resolveChatId(chatId: String): String =
        withDb { db ->
            var current = chatId
            // A chain is flattened when written, so one hop is the norm; the bound only guards a cycle.
            repeat(8) {
                val next = db.query("SELECT target_id FROM chat_links WHERE alias_id = ?", listOf(current))
                    .firstOrNull()?.get("target_id") as? String ?: return@withDb current
                current = next
            }
            current
        }

    /** True when [chatId] has been linked to another chat (it is an alias, not a chat of its own). */
    fun isAlias(chatId: String): Boolean =
        withDb { db -> db.query("SELECT 1 FROM chat_links WHERE alias_id = ?", listOf(chatId)).isNotEmpty() }

    /** True when other names have been linked into [chatId]. */
    fun hasAliases(chatId: String): Boolean =
        withDb { db -> db.query("SELECT 1 FROM chat_links WHERE target_id = ?", listOf(chatId)).isNotEmpty() }

    /**
     * Records that exports named [aliasId] belong to [targetId]. [targetId] is first resolved to
     * its root and anything already linked to [aliasId] is re-pointed, so the table never holds a
     * chain and a cycle cannot form.
     */
    fun addChatLink(aliasId: String, targetId: String) {
        val now = clock()
        withDb { db ->
            var root = targetId
            repeat(8) {
                root = db.query("SELECT target_id FROM chat_links WHERE alias_id = ?", listOf(root))
                    .firstOrNull()?.get("target_id") as? String ?: root
            }
            if (root == aliasId) return@withDb
            db.exec("UPDATE chat_links SET target_id = ? WHERE target_id = ?", listOf(root, aliasId))
            db.exec(
                "INSERT INTO chat_links (alias_id, target_id, linked_at) VALUES (?, ?, ?) " +
                    "ON CONFLICT(alias_id) DO UPDATE SET target_id = excluded.target_id",
                listOf(aliasId, root, now),
            )
        }
    }

    fun declineChatLink(newId: String, oldId: String) {
        val now = clock()
        withDb { db ->
            db.exec(
                "INSERT OR IGNORE INTO link_declines (new_id, old_id, declined_at) VALUES (?, ?, ?)",
                listOf(newId, oldId, now),
            )
        }
    }

    fun isLinkDeclined(newId: String, oldId: String): Boolean =
        withDb { db ->
            db.query("SELECT 1 FROM link_declines WHERE new_id = ? AND old_id = ?", listOf(newId, oldId)).isNotEmpty()
        }

    /** Every stored fingerprint of [chatId]. Fingerprints only: no message text is stored or read. */
    fun hashesForChat(chatId: String): Set<String> =
        withDb { db ->
            db.query("SELECT hash FROM message_hashes WHERE chat_id = ?", listOf(chatId))
                .mapNotNull { StoredValue.id(it["hash"]) }
                .toSet()
        }

    /**
     * The newest message time archived for [chatId], whatever run it belonged to; null if none.
     * SEC-30: a time that is not usable, or lies more than two days ahead of the phone's clock, is never
     * the answer (a database restored from an edited backup, or by an older version, may hold one):
     * as a mark it would skip every new message. The fingerprint rows stay; only the time is not trusted.
     * [now] is the phone's clock (a parameter so that tests can set it; not the repository's stamp clock).
     */
    fun newestArchivedTs(chatId: String, now: LocalDateTime = LocalDateTime.now()): String? = withDb { db ->
        // The common case in one cheap query: the largest value is null (no rows) or already a trusted mark.
        // It may be a blob (SQLite sorts blobs above text), so only a trusted one is returned as it is.
        val top = db.query("SELECT MAX(message_ts) AS ts FROM message_hashes WHERE chat_id = ?", listOf(chatId))
            .firstOrNull()?.get("ts")
        if (top == null) return@withDb null
        if (StoredTime.isTrustedMark(top, now)) return@withDb top as String
        db.query("SELECT message_ts AS ts FROM message_hashes WHERE chat_id = ?", listOf(chatId))
            .map { it["ts"] }
            .filter { StoredTime.isTrustedMark(it, now) }
            .maxOfOrNull { it as String }
    }

    /** Shows [displayName] (and the export it came from) for [chatId]; nothing else about the chat changes. */
    fun setChatDisplayName(chatId: String, displayName: String, sourceFilename: String) {
        withDb { db ->
            db.exec(
                "UPDATE chats SET display_name = ?, source_filename = ?, updated_at = ? WHERE chat_id = ?",
                listOf(displayName, sourceFilename, clock(), chatId),
            )
        }
    }

    fun listChats(): List<Chat> =
        withDb { db -> db.query("SELECT * FROM chats ORDER BY display_name, chat_id").mapNotNull(::rowToChat) }

    /** Twin of `state.py:resolve_chat`. */
    fun resolveChat(target: String): Chat? {
        getChat(target)?.let { return it }
        return listChats().firstOrNull { it.displayName.lowercase() == target.lowercase() }
    }

    // -----------------------------------------------------------------
    // Sync run helpers
    // -----------------------------------------------------------------

    /**
     * BUG-24: the moment identical copies began to get their own fingerprint. Written once, just before
     * the first run this code starts, and never moved: a run that started before it filed identical
     * copies as ONE row, and [isMessageFiled] reads such a row as covering all its copies. Until it is
     * written, every row in the ledger is such a row. [SyncManager] calls this before it starts any run.
     */
    fun markOccurrenceSince() {
        withDb { db ->
            db.exec("INSERT OR IGNORE INTO app_state (key, value) VALUES (?, ?)", listOf(OCCURRENCE_SINCE_KEY, clock()))
        }
    }

    fun startSyncRun(chatId: String, trigger: String = "manual"): Long =
        withDb { db ->
            val startedAt = clock()
            val zone = PhoneZone.current()
            // BUG-49: the offset only, never the zone's name.
            val offset = if (zone == null) null else StoredTime.parse(startedAt.take(19))?.let { offsetMinutes(zone, it) }
            db.exec(
                "INSERT INTO sync_runs (chat_id, status, trigger, started_at, utc_offset_min) VALUES (?, 'pending', ?, ?, ?)",
                listOf(chatId, trigger, startedAt, offset),
            )
            db.lastInsertRowId()
        }

    fun completeSyncRun(
        runId: Long,
        lastSyncedTs: String?,
        lastSyncedHash: String?,
        messagesParsed: Int,
        messagesSynced: Int,
        messagesSkipped: Int,
        messagesCutoff: Int = 0,
    ) {
        withDb { db ->
            db.exec(
                """
                UPDATE sync_runs
                SET status           = 'complete',
                    last_synced_ts   = ?,
                    last_synced_hash = ?,
                    messages_parsed  = ?,
                    messages_synced  = ?,
                    messages_skipped = ?,
                    messages_cutoff  = ?,
                    completed_at     = ?,
                    error_message    = CASE WHEN stopped = 1 THEN NULL ELSE error_message END,
                    stopped          = 0
                WHERE run_id = ?
                """.trimIndent(),
                listOf(lastSyncedTs, lastSyncedHash, messagesParsed, messagesSynced, messagesSkipped, messagesCutoff, clock(), runId),
            )
        }
    }

    fun failSyncRun(runId: Long, errorMessage: String) {
        withDb { db ->
            db.exec(
                "UPDATE sync_runs SET status = 'failed', stopped = 0, error_message = ?, completed_at = ? WHERE run_id = ?",
                listOf(errorMessage, clock(), runId),
            )
        }
    }

    /**
     * BUG-15: close a run the user stopped. Status stays 'failed' (the CHECK allows only
     * pending/complete/failed) with `stopped = 1`, and `messages_synced` holds what was really
     * delivered. last_synced_ts / last_synced_hash stay NULL, so a stopped run can never move
     * the overlap baseline; getLastSuccessfulRun only reads 'complete' rows.
     */
    fun stopSyncRun(runId: Long, delivered: Int, total: Int) {
        withDb { db ->
            db.exec(
                "UPDATE sync_runs SET status = 'failed', stopped = 1, messages_synced = ?, " +
                    "error_message = ?, completed_at = ? WHERE run_id = ?",
                listOf(delivered, "stopped by the user after $delivered of $total messages", clock(), runId),
            )
        }
    }

    /**
     * BUG-16: a Stop during recovery. The run stays 'pending' so [getPendingRuns] still picks it
     * up next time, exactly as before; `stopped = 1` and the real delivered count make it read
     * as stopped (not "Still running"). [completeSyncRun] and [failSyncRun] clear the flag.
     */
    fun markPendingRunStopped(runId: Long, delivered: Int, total: Int) {
        withDb { db ->
            db.exec(
                "UPDATE sync_runs SET stopped = 1, messages_synced = ?, error_message = ?, " +
                    "completed_at = ? WHERE run_id = ? AND status = 'pending'",
                listOf(delivered, "stopped by the user after $delivered of $total messages", clock(), runId),
            )
        }
    }

    fun getLastSuccessfulRun(chatId: String): SyncRun? =
        withDb { db ->
            db.query(
                "SELECT * FROM sync_runs WHERE chat_id = ? AND status = 'complete' ORDER BY run_id DESC LIMIT 1",
                listOf(chatId),
            ).firstOrNull()?.let(::rowToSyncRun)
        }

    /**
     * The NEWEST NON-EMPTY `last_synced_ts` across a chat's completed runs, or null.
     *
     * BUG-04 made this look past a completed run that synced nothing. BUG-07 changes it
     * from "the latest run's time" to "the MAXIMUM time": a recovered run can close with an
     * OLDER time than an earlier run already recorded, and reading the latest run then
     * stepped the overlap baseline BACK (the time rule gets more lenient). The maximum can
     * never step back. It is a read-side fix on purpose, so databases that already hold a
     * stepped-back row are repaired too. Plain text MAX is correct because every stored time
     * is `yyyy-MM-ddTHH:mm:ss` (fixed width, naive local time, same in Python).
     *
     * DELIBERATE DIFFERENCE from `state.py:get_last_synced_ts` (frozen, D38), which still
     * reads the latest non-empty run by run_id.
     */
    fun getLastSyncedTs(chatId: String): String? =
        withDb { db ->
            db.query(
                """
                SELECT MAX(last_synced_ts) AS last_synced_ts FROM sync_runs
                WHERE chat_id = ? AND status = 'complete'
                  AND last_synced_ts IS NOT NULL AND last_synced_ts != ''
                  AND typeof(last_synced_ts) = 'text'
                """.trimIndent(),
                listOf(chatId),
            ).firstOrNull()?.get("last_synced_ts") as? String
        }

    fun getPendingRuns(): List<SyncRun> =
        withDb { db -> db.query("SELECT * FROM sync_runs WHERE status = 'pending' ORDER BY run_id").mapNotNull(::rowToSyncRun) }

    fun getRun(runId: Long): SyncRun? =
        withDb { db -> db.query("SELECT * FROM sync_runs WHERE run_id = ?", listOf(runId)).firstOrNull()?.let(::rowToSyncRun) }

    // -----------------------------------------------------------------
    // Message hash helpers
    // -----------------------------------------------------------------

    fun hashExists(msgHash: String): Boolean =
        withDb { db -> db.query("SELECT 1 FROM message_hashes WHERE hash = ?", listOf(msgHash)).isNotEmpty() }

    /**
     * BUG-24: is [m] already filed? Its own fingerprint is in the ledger, or it is the 2nd or later
     * copy of a text whose FIRST copy was filed by a run that started before [OCCURRENCE_SINCE_KEY]:
     * before that moment identical copies shared one row, so that row stands for all of them. A first
     * copy filed after the moment says nothing about later copies; they are filed on their own.
     */
    fun isMessageFiled(m: ParsedMessage): Boolean {
        if (hashExists(computeMessageHash(m.chatId, m.timestampIso, m.sender, m.body, m.occurrence))) return true
        if (m.occurrence < 2) return false
        return isLegacyRow(computeMessageHash(m.chatId, m.timestampIso, m.sender, m.body, 1))
    }

    /**
     * True when the ledger row [hash] was filed by a run that started before the switch, or when that
     * cannot be told (no switch recorded, or the row's run is gone): the answer then protects against a
     * second send. False when there is no such row, or it is newer than the switch.
     */
    fun isLegacyRow(hash: String): Boolean = withDb { db ->
        val since = db.query("SELECT value FROM app_state WHERE key = ?", listOf(OCCURRENCE_SINCE_KEY))
            .firstOrNull()?.get("value") as? String
        val rows = db.query(
            "SELECT r.started_at AS started_at FROM message_hashes h " +
                "LEFT JOIN sync_runs r ON r.run_id = h.run_id WHERE h.hash = ?",
            listOf(hash),
        )
        rows.isNotEmpty() && isLegacyStart(since, rows.first()["started_at"])
    }

    /** The one rule behind [isLegacyRow] and [legacyRowsAmong]: [since] is the switch, [startedAt] what the row's run has stored. */
    private fun isLegacyStart(since: String?, startedAt: Any?): Boolean {
        // SEC-33: a start time that is not usable counts as unknown (older than the switch), as no run does.
        val started = startedAt?.let { StoredValue.startedAt(it, readNow()) }
        return since == null || started == null || started < since
    }

    /**
     * BUG-44: [isMessageFiled] for a whole export in ONE opening of the database (one per message made a
     * large chat slow). Holds the message OBJECTS that are filed, by identity. True for this moment only:
     * never keep it.
     */
    fun filedAmong(messages: List<ParsedMessage>): Set<ParsedMessage> {
        val filed: MutableSet<ParsedMessage> = Collections.newSetFromMap(IdentityHashMap<ParsedMessage, Boolean>())
        if (messages.isEmpty()) return filed
        val hasher = FastHasher()
        val own = messages.map { hasher.hash(it.chatId, it.timestampIso, it.sender, it.body, it.occurrence) }
        withDb { db ->
            val there = queryByHash(db, "SELECT hash FROM message_hashes WHERE hash IN", own).mapTo(HashSet()) { it["hash"] }
            // A 2nd or later copy that has no row of its own is filed if the first copy's row covers it.
            val firstOf = IdentityHashMap<ParsedMessage, String>()
            messages.forEachIndexed { i, m ->
                if (own[i] in there) {
                    filed.add(m)
                } else if (m.occurrence >= 2) {
                    firstOf[m] = hasher.hash(m.chatId, m.timestampIso, m.sender, m.body, 1)
                }
            }
            val legacy = legacyAmong(db, firstOf.values)
            for ((m, first) in firstOf) if (first in legacy) filed.add(m)
        }
        return filed
    }

    /** BUG-44: the [hashes] for which [isLegacyRow] is true, in ONE opening of the database. */
    fun legacyRowsAmong(hashes: Collection<String>): Set<String> = if (hashes.isEmpty()) emptySet() else withDb { db -> legacyAmong(db, hashes) }

    private fun legacyAmong(db: StateDb, hashes: Collection<String>): Set<String> {
        if (hashes.isEmpty()) return emptySet()
        val since = db.query("SELECT value FROM app_state WHERE key = ?", listOf(OCCURRENCE_SINCE_KEY))
            .firstOrNull()?.get("value") as? String
        val sql = "SELECT h.hash AS hash, r.started_at AS started_at FROM message_hashes h " +
            "LEFT JOIN sync_runs r ON r.run_id = h.run_id WHERE h.hash IN"
        return queryByHash(db, sql, hashes)
            .filter { isLegacyStart(since, it["started_at"]) }
            .mapTo(HashSet()) { it["hash"] as String }
    }

    /** Runs [sqlUpToIn] followed by the list of marks, as often as [MAX_BOUND_VALUES] makes necessary. */
    private fun queryByHash(db: StateDb, sqlUpToIn: String, hashes: Collection<String>) = hashes.distinct().chunked(MAX_BOUND_VALUES).flatMap { batch ->
        db.query("$sqlUpToIn (${batch.joinToString(",") { "?" }})", batch)
    }

    /**
     * D185 and BUG-24: an unconfirmed upload recorded before the switch put identical copies in one
     * email under ONE hash, so if the server has it, every copy of that text is in it.
     */
    override fun isLegacyPending(chatId: String, messageId: String): Boolean = withDb { db ->
        val since = db.query("SELECT value FROM app_state WHERE key = ?", listOf(OCCURRENCE_SINCE_KEY))
            .firstOrNull()?.get("value") as? String
        val at = db.query(
            "SELECT MIN(recorded_at) AS at FROM pending_messages WHERE chat_id = ? AND message_id = ?",
            listOf(chatId, messageId),
        ).firstOrNull()?.get("at") as? String
        since == null || at == null || at < since
    }

    /**
     * UX-19: one archived row as the gap finder needs it: fingerprint, message time, and whether it predates numbering of copies.
     * SEC-30: [ts] is "" when the stored time is not usable (see [StoredTime]); the row still stands for its fingerprint.
     */
    class ArchivedRow(
        val hash: String,
        val ts: String,
        val legacy: Boolean,
        /** BUG-35: the run that filed this row (null when unknown). */
        val runId: Long? = null,
        /** BUG-35: when that run ended (completed_at, else started_at); "" when unusable (see [StoredTime]). */
        val runEnd: String = "",
        /** BUG-49: the phone's GMT offset in minutes when that run started (null when not known). */
        val utcOffsetMin: Int? = null,
        /** BUG-49: when that run started; "" when unusable. */
        val runStart: String = "",
    )

    /**
     * UX-19: every archived row of [chatId]. Fingerprints and times only; no text exists to read. A row
     * is [ArchivedRow.legacy] under the same rule as [isLegacyRow] (filed by a run that started before
     * copies were numbered, or that cannot be told).
     */
    fun archivedRows(chatId: String): List<ArchivedRow> = withDb { db ->
        val since = db.query("SELECT value FROM app_state WHERE key = ?", listOf(OCCURRENCE_SINCE_KEY))
            .firstOrNull()?.get("value") as? String
        db.query(
            "SELECT h.hash AS hash, h.message_ts AS ts, h.run_id AS run_id, r.started_at AS started_at, " +
                "r.completed_at AS completed_at, r.utc_offset_min AS utc_offset_min FROM message_hashes h " +
                "LEFT JOIN sync_runs r ON r.run_id = h.run_id WHERE h.chat_id = ?",
            listOf(chatId),
        ).mapNotNull {
            // A restored or damaged database may hold NULL or a number where text is expected: read every value loosely,
            // leave out a row that has no text fingerprint, and let a start time that is not text count as legacy.
            val hash = it["hash"] as? String ?: return@mapNotNull null
            val started = (it["started_at"] as? String)?.takeIf { v -> StoredTime.isUsable(v) }
            // SEC-30: an unusable time (empty, short, not text) is kept as "" so the row still accounts for its fingerprint.
            val ts = it["ts"].let { v -> if (StoredTime.isUsable(v)) v as String else "" }
            val ended = (it["completed_at"] as? String)?.takeIf { v -> StoredTime.isUsable(v) } ?: started ?: ""
            val offset = storedUtcOffset(it["utc_offset_min"])
            ArchivedRow(hash, ts, since == null || started == null || started < since, (it["run_id"] as? Number)?.toLong(), ended, offset, started ?: "")
        }
    }

    // -----------------------------------------------------------------
    // UX-19: answers to "add the messages the app never filed?"
    // -----------------------------------------------------------------

    /** The stored answers of [chatId]: fingerprint to "add" or "skip". */
    fun gapAnswers(chatId: String): Map<String, String> = withDb { db ->
        db.query("SELECT hash, answer FROM gap_answers WHERE chat_id = ?", listOf(chatId))
            .mapNotNull { row ->
                val hash = StoredValue.id(row["hash"]) ?: return@mapNotNull null
                val answer = StoredValue.id(row["answer"]) ?: return@mapNotNull null
                hash to answer
            }
            .toMap()
    }

    /** Stores [answers] (fingerprint to "add" or "skip") for [chatId] in one transaction; a repeat overwrites. */
    fun setGapAnswers(chatId: String, answers: Map<String, String>) {
        require(answers.values.all { it == GAP_ADD || it == GAP_SKIP }) { "an answer is add or skip" }
        val now = clock()
        withDb { db ->
            for ((hash, answer) in answers) {
                db.exec(
                    "INSERT INTO gap_answers (chat_id, hash, answer, answered_at) VALUES (?, ?, ?, ?) " +
                        "ON CONFLICT(chat_id, hash) DO UPDATE SET answer = excluded.answer, answered_at = excluded.answered_at",
                    listOf(chatId, hash, answer, now),
                )
            }
        }
    }

    /** When each stored answer of [chatId] was given: fingerprint to the stored time (null when it is not text). */
    fun gapAnswerTimes(chatId: String): Map<String, String?> = withDb { db ->
        val out = LinkedHashMap<String, String?>()
        for (r in db.query("SELECT hash, answered_at FROM gap_answers WHERE chat_id = ?", listOf(chatId))) {
            val h = r["hash"] as? String ?: continue
            out[h] = r["answered_at"] as? String
        }
        out
    }

    /** How many of [chatId]'s stored answers are [answer]. */
    fun countGapAnswers(chatId: String, answer: String): Int = withDb { db ->
        (
            db.query(
                "SELECT COUNT(*) AS n FROM gap_answers WHERE chat_id = ? AND answer = ?",
                listOf(chatId, answer),
            ).first()["n"] as Number
            ).toInt()
    }

    /** Forgets [chatId]'s answers that are [answer]; those messages become open questions again. Returns how many. */
    fun clearGapAnswers(chatId: String, answer: String): Int = withDb { db ->
        db.exec("DELETE FROM gap_answers WHERE chat_id = ? AND answer = ?", listOf(chatId, answer))
        (db.query("SELECT changes() AS n").first()["n"] as Number).toInt()
    }

    data class HashEntry(val hash: String, val chatId: String, val messageTs: String, val runId: Long)

    fun insertMessageHashes(entries: List<HashEntry>) {
        withDb { db ->
            for (e in entries) {
                db.exec(
                    "INSERT OR IGNORE INTO message_hashes (hash, chat_id, message_ts, run_id) VALUES (?, ?, ?, ?)",
                    listOf(e.hash, e.chatId, e.messageTs, e.runId),
                )
            }
        }
    }

    /**
     * BUG-11: everything one accepted email changes, in ONE transaction: its message hashes,
     * the chat's mail ids (thread id, label id, and the anchor Message-ID only while the chat
     * has none), and the per-sender pushed counts for exactly the messages it carried.
     * Called once per email, after the transport accepted it and before the next one is sent,
     * so an interrupted push leaves hashes, ids and counts agreeing with the mailbox.
     *
     * Atomicity: if the hash insert or the ids update throws, the whole transaction rolls back
     * and the counts are not recorded either, so a chunk is never counted without its hashes.
     * The counts are the LAST statements and a failure there is swallowed inside the
     * transaction, so the hashes and ids still commit (a partial count write is possible).
     */
    fun recordChunkDelivered(
        chatId: String,
        hashes: List<HashEntry>,
        senderCounts: Map<String, Int>,
        threadId: String?,
        labelId: String?,
        anchorMessageId: String?,
    ) {
        val counts = senderCounts.filterValues { it > 0 }
        val ts = clock()
        withDb { db ->
            for (e in hashes) {
                db.exec(
                    "INSERT OR IGNORE INTO message_hashes (hash, chat_id, message_ts, run_id) VALUES (?, ?, ?, ?)",
                    listOf(e.hash, e.chatId, e.messageTs, e.runId),
                )
            }
            db.exec(
                """
                UPDATE chats
                SET gmail_thread_id   = CASE WHEN gmail_thread_id IS NULL OR gmail_thread_id = ''
                                             THEN COALESCE(?, gmail_thread_id) ELSE gmail_thread_id END,
                    gmail_label_id    = COALESCE(?, gmail_label_id),
                    anchor_message_id = CASE WHEN anchor_message_id IS NULL OR anchor_message_id = ''
                                             THEN COALESCE(?, anchor_message_id) ELSE anchor_message_id END,
                    updated_at        = ?
                WHERE chat_id = ?
                """.trimIndent(),
                listOf(threadId, labelId, anchorMessageId, ts, chatId),
            )
            try {
                for ((sender, count) in counts) {
                    db.exec(
                        """
                        INSERT INTO chat_senders (chat_id, sender, first_seen, last_seen, msg_count)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT(chat_id, sender) DO UPDATE SET
                            first_seen = MIN(first_seen, excluded.first_seen),
                            last_seen = MAX(last_seen, excluded.last_seen),
                            msg_count = msg_count + excluded.msg_count
                        """.trimIndent(),
                        listOf(chatId, sender, ts, ts, count),
                    )
                }
            } catch (_: Exception) {
                // best effort: a count failure never loses the hashes or ids above
            }
        }
    }

    fun getHashesForRun(runId: Long): Set<String> =
        withDb { db ->
            db.query("SELECT hash FROM message_hashes WHERE run_id = ?", listOf(runId))
                .mapNotNull { StoredValue.id(it["hash"]) }
                .toSet()
        }

    // -----------------------------------------------------------------
    // Status / reporting helpers
    // -----------------------------------------------------------------

    fun getSyncSummary(): List<SyncSummaryRow> =
        withDb { db ->
            db.query(
                """
                SELECT
                    c.chat_id,
                    c.display_name,
                    c.source_filename,
                    c.gmail_thread_id,
                    c.gmail_thread_id IS NOT NULL AS has_thread,
                    CASE WHEN r.stopped = 1 THEN 'stopped' ELSE r.status END AS last_run_status,
                    r.last_synced_ts,
                    r.messages_synced,
                    r.started_at        AS last_run_at,
                    (SELECT COUNT(*) FROM message_hashes h WHERE h.chat_id = c.chat_id) AS total_filed
                FROM chats c
                LEFT JOIN sync_runs r ON r.run_id = (
                    SELECT run_id FROM sync_runs
                    WHERE chat_id = c.chat_id
                    ORDER BY run_id DESC LIMIT 1
                )
                ORDER BY c.display_name, c.chat_id
                """.trimIndent(),
            ).mapNotNull { row ->
                val chatId = StoredValue.id(row["chat_id"]) ?: return@mapNotNull null
                // SEC-33: a last run whose start is not usable shows no time at all, never 1970.
                val lastStart = if (row["last_run_status"] == null) null else StoredValue.startedAt(row["last_run_at"], readNow())
                SyncSummaryRow(
                    chatId = chatId,
                    displayName = StoredValue.nonBlank(row["display_name"]) ?: chatId,
                    sourceFilename = StoredValue.fileName(row["source_filename"]) ?: chatId,
                    gmailThreadId = row["gmail_thread_id"] as? String,
                    hasThread = asBoolean(row["has_thread"]),
                    lastRunStatus = row["last_run_status"] as? String,
                    lastSyncedTs = row["last_synced_ts"] as? String,
                    messagesSynced = row["messages_synced"]?.let { StoredValue.count(it).toInt() },
                    lastRunAt = lastStart?.takeIf { it != StoredValue.UNKNOWN_START },
                    totalFiled = StoredValue.count(row["total_filed"]).toInt(),
                )
            }
        }

    fun getRecentRuns(days: Int = 90): List<SyncRun> {
        val cutoff = LocalDateTime.now().minusDays(days.toLong()).format(TIMESTAMP_ISO_FORMAT)
        return withDb { db ->
            // SEC-33: the 90 days and the order are decided AFTER a start time that is not usable became
            // UNKNOWN_START, so 'zzzz' or a date in 2099 is never the newest run.
            db.query(
                """
                SELECT sync_runs.*, COALESCE(chats.display_name, sync_runs.chat_id) AS display_name
                FROM sync_runs
                LEFT JOIN chats ON chats.chat_id = sync_runs.chat_id
                """.trimIndent(),
            ).mapNotNull { row -> rowToSyncRun(row)?.copy(displayName = row["display_name"] as? String) }
                .filter { it.startedAt >= cutoff }
                .sortedWith(compareByDescending<SyncRun> { it.startedAt }.thenByDescending { it.runId })
        }
    }

    /** Twin of `state.py:is_uneventful_run`. Pure -- no database access. */
    fun isUneventfulRun(status: String, messagesSynced: Int?): Boolean =
        status == "complete" && (messagesSynced ?: 0) == 0

    fun summarizeRecentRuns(days: Int = 90): RunsSummary {
        val runs = getRecentRuns(days)
        val finished = runs.filter { it.status == "complete" || it.status == "failed" || it.stopped }
        val last = finished.firstOrNull()
        return RunsSummary(
            windowDays = days,
            totalRuns = runs.size,
            failedRuns = runs.count { it.status == "failed" && !it.stopped },
            runningRuns = runs.count { it.status == "pending" && !it.stopped },
            lastRunId = last?.runId,
            lastStatus = if (last?.stopped == true) "stopped" else last?.status,
            lastDisplayName = last?.displayName,
            lastStartedAt = last?.startedAt,
            lastCompletedAt = last?.completedAt,
            lastMessagesSynced = last?.messagesSynced ?: 0,
            lastMessagesSkipped = last?.messagesSkipped ?: 0,
        )
    }

    // -----------------------------------------------------------------
    // Reset helper
    // -----------------------------------------------------------------

    class MailboxNotClearedError(val chatId: String, val archivedCount: Int) : RuntimeException(
        "'$chatId' has $archivedCount message(s) already archived in the mailbox. " +
            "Delete them there first, then reset with confirmedMailboxCleared=true.",
    )

    fun countArchivedMessages(chatId: String): Int =
        withDb { db ->
            val row = db.query("SELECT COUNT(*) AS n FROM message_hashes WHERE chat_id = ?", listOf(chatId)).first()
            (row["n"] as Number).toInt()
        }

    fun resetChat(chatId: String, confirmedMailboxCleared: Boolean = false) {
        if (!confirmedMailboxCleared) {
            val archived = countArchivedMessages(chatId)
            if (archived > 0) {
                throw MailboxNotClearedError(chatId, archived)
            }
        }
        withDb { db ->
            db.exec("DELETE FROM message_hashes WHERE chat_id = ?", listOf(chatId))
            db.exec("DELETE FROM sync_runs WHERE chat_id = ?", listOf(chatId))
            // UX-19: the answers are about messages of the history that was just forgotten.
            db.exec("DELETE FROM gap_answers WHERE chat_id = ?", listOf(chatId))
            db.exec(
                """
                UPDATE chats
                SET gmail_thread_id   = NULL,
                    gmail_label_id    = NULL,
                    anchor_message_id = NULL,
                    updated_at        = ?
                WHERE chat_id = ?
                """.trimIndent(),
                listOf(clock(), chatId),
            )
        }
    }

    /** UX-18: how many chats there are, and how many archived messages they hold in all. */
    fun countChatsAndArchived(): Pair<Int, Int> = withDb { db ->
        val chats = (db.query("SELECT COUNT(*) AS n FROM chats", emptyList()).first()["n"] as Number).toInt()
        val archived = (
            db.query(
                "SELECT COUNT(*) AS n FROM message_hashes WHERE chat_id IN (SELECT chat_id FROM chats)",
                emptyList(),
            ).first()["n"] as Number
            ).toInt()
        chats to archived
    }

    /**
     * UX-18: [resetChat] for every chat, in ONE transaction: all chats or none. It clears exactly what
     * [resetChat] clears (message hashes, sync runs, gap answers, and the three thread fields with updated_at) and
     * nothing else: the chats rows, cutoffs, senders, links, declines and pending records stay. With
     * archived mail and no confirmation it throws [MailboxNotClearedError] and changes nothing.
     * Returns (chats reset, archived messages forgotten). Opens no mail connection.
     */
    fun resetAllChats(confirmedMailboxCleared: Boolean = false): Pair<Int, Int> = withDb { db ->
        val chats = (db.query("SELECT COUNT(*) AS n FROM chats", emptyList()).first()["n"] as Number).toInt()
        val archived = (
            db.query(
                "SELECT COUNT(*) AS n FROM message_hashes WHERE chat_id IN (SELECT chat_id FROM chats)",
                emptyList(),
            ).first()["n"] as Number
            ).toInt()
        if (chats == 0) return@withDb 0 to 0
        if (!confirmedMailboxCleared && archived > 0) throw MailboxNotClearedError("all chats", archived)
        db.exec("DELETE FROM message_hashes WHERE chat_id IN (SELECT chat_id FROM chats)", emptyList())
        db.exec("DELETE FROM sync_runs WHERE chat_id IN (SELECT chat_id FROM chats)", emptyList())
        db.exec("DELETE FROM gap_answers WHERE chat_id IN (SELECT chat_id FROM chats)", emptyList())
        db.exec(
            """
            UPDATE chats
            SET gmail_thread_id   = NULL,
                gmail_label_id    = NULL,
                anchor_message_id = NULL,
                updated_at        = ?
            """.trimIndent(),
            listOf(clock()),
        )
        chats to archived
    }

    // -----------------------------------------------------------------
    // Cutoff helpers
    // -----------------------------------------------------------------

    fun getChatCutoff(chatId: String): String? =
        withDb { db -> storedCutoff(db.query("SELECT cutoff_ts FROM chat_cutoffs WHERE chat_id = ?", listOf(chatId)).firstOrNull()?.get("cutoff_ts")) }

    fun setChatCutoff(chatId: String, cutoff: String?) {
        val normalised = comparableCutoff(cutoff)
        if (normalised == null) {
            clearChatCutoff(chatId)
            return
        }
        withDb { db ->
            db.exec(
                "INSERT INTO chat_cutoffs (chat_id, cutoff_ts, set_at) VALUES (?, ?, ?) " +
                    "ON CONFLICT(chat_id) DO UPDATE SET cutoff_ts = excluded.cutoff_ts, set_at = excluded.set_at",
                listOf(chatId, normalised, clock()),
            )
        }
    }

    fun clearChatCutoff(chatId: String) {
        withDb { db -> db.exec("DELETE FROM chat_cutoffs WHERE chat_id = ?", listOf(chatId)) }
    }

    fun listChatCutoffs(): Map<String, String> =
        withDb { db ->
            val out = LinkedHashMap<String, String>()
            for (row in db.query("SELECT chat_id, cutoff_ts FROM chat_cutoffs")) {
                val id = StoredValue.id(row["chat_id"]) ?: continue
                out[id] = storedCutoff(row["cutoff_ts"]) ?: continue
            }
            out
        }

    // -----------------------------------------------------------------
    // Chat senders
    // -----------------------------------------------------------------

    fun recordChatSenders(chatId: String, counts: Map<String, Int>, seenTs: String? = null) {
        if (counts.isEmpty()) return
        val ts = seenTs ?: clock()
        withDb { db ->
            for ((sender, countRaw) in counts) {
                val count = countRaw
                if (count < 0) continue
                if (count == 0) {
                    db.exec(
                        "INSERT OR IGNORE INTO chat_senders (chat_id, sender, first_seen, last_seen, msg_count) VALUES (?, ?, ?, ?, 0)",
                        listOf(chatId, sender, ts, ts),
                    )
                    continue
                }
                db.exec(
                    """
                    INSERT INTO chat_senders (chat_id, sender, first_seen, last_seen, msg_count)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT(chat_id, sender) DO UPDATE SET
                        first_seen = MIN(first_seen, excluded.first_seen),
                        last_seen = MAX(last_seen, excluded.last_seen),
                        msg_count = msg_count + excluded.msg_count
                    """.trimIndent(),
                    listOf(chatId, sender, ts, ts, count),
                )
            }
        }
    }

    fun listChatSenders(chatId: String? = null): List<ChatSender> =
        withDb { db ->
            val rows = if (chatId == null) {
                db.query("SELECT chat_id, sender, first_seen, last_seen, msg_count FROM chat_senders ORDER BY msg_count DESC, chat_id, sender")
            } else {
                db.query(
                    "SELECT chat_id, sender, first_seen, last_seen, msg_count FROM chat_senders WHERE chat_id = ? ORDER BY msg_count DESC, sender",
                    listOf(chatId),
                )
            }
            rows.mapNotNull { row ->
                ChatSender(
                    chatId = StoredValue.id(row["chat_id"]) ?: return@mapNotNull null,
                    sender = StoredValue.id(row["sender"]) ?: return@mapNotNull null,
                    firstSeen = row["first_seen"] as? String,
                    lastSeen = row["last_seen"] as? String,
                    msgCount = StoredValue.count(row["msg_count"]).toInt(),
                )
            }
        }

    /** One archived message of a shared legacy record, as it was fingerprinted ([oldHash]) and as it will be ([newHash]). */
    class AdoptEntry(val oldHash: String, val newHash: String, val messageTs: String)

    /**
     * BUG-06: splits one chat out of the shared legacy `unknown_chat` record in ONE transaction.
     * The listed fingerprints move to [newChatId] under their new value, [newChatId] gets a chat
     * row (the folder is carried over only when it is this chat's own), the legacy cutoff, and a
     * completed run at the newest moved time so nothing older is mailed again. The legacy record's
     * other rows are left exactly as they were. Returns how many fingerprints moved.
     */
    fun adoptFromLegacy(
        legacyId: String,
        newChatId: String,
        displayName: String,
        sourceFilename: String,
        entries: List<AdoptEntry>,
    ): Int {
        if (entries.isEmpty()) return 0
        val now = clock()
        return withDb { db ->
            val legacy = db.query("SELECT * FROM chats WHERE chat_id = ?", listOf(legacyId)).firstOrNull()
            val ownFolder = fullLabelName(displayName)
            val carriedLabel = (legacy?.get("gmail_label_id") as? String)?.takeIf { it == ownFolder }
            db.exec(
                "INSERT OR IGNORE INTO chats (chat_id, display_name, gmail_thread_id, gmail_label_id, " +
                    "anchor_message_id, source_filename, created_at, updated_at) VALUES (?, ?, NULL, ?, NULL, ?, ?, ?)",
                listOf(newChatId, displayName, carriedLabel, sourceFilename, now, now),
            )
            val newest = entries.maxOf { it.messageTs }
            // BUG-24: a row filed before copies were numbered keeps that fact when it moves: it goes under
            // a run stamped with the OLD run's start, never "now", or the move would make an old pair look
            // newly filed and its second copy would be sent again.
            val since = db.query("SELECT value FROM app_state WHERE key = ?", listOf(OCCURRENCE_SINCE_KEY))
                .firstOrNull()?.get("value") as? String
            val oldStart = HashMap<String, String?>()
            for (e in entries) {
                val r = db.query(
                    "SELECT r.started_at AS started_at FROM message_hashes h LEFT JOIN sync_runs r ON r.run_id = h.run_id " +
                        "WHERE h.hash = ? AND h.chat_id = ?",
                    listOf(e.oldHash, legacyId),
                ).firstOrNull() ?: continue
                oldStart[e.oldHash] = r["started_at"]?.let { StoredValue.startedAt(it, readNow()) }
            }
            fun isOldRow(e: AdoptEntry): Boolean =
                e.oldHash in oldStart && (since == null || oldStart[e.oldHash] == null || oldStart[e.oldHash]!! < since)
            val oldRows = entries.filter { isOldRow(it) }
            fun newRun(count: Int, startedAt: String): Long {
                db.exec(
                    "INSERT INTO sync_runs (chat_id, status, trigger, last_synced_ts, last_synced_hash, messages_parsed, " +
                        "messages_synced, messages_skipped, messages_cutoff, stopped, error_message, started_at, completed_at) " +
                        "VALUES (?, 'complete', 'manual', ?, NULL, ?, ?, 0, 0, 0, NULL, ?, ?)",
                    listOf(newChatId, newest, count, count, startedAt, now),
                )
                return db.lastInsertRowId()
            }
            val freshRun = if (oldRows.size < entries.size) newRun(entries.size - oldRows.size, now) else -1L
            val oldRun = if (oldRows.isNotEmpty()) {
                newRun(oldRows.size, oldRows.mapNotNull { oldStart[it.oldHash] }.minOrNull() ?: StoredValue.UNKNOWN_START)
            } else {
                -1L
            }
            // UX-19: answers are keyed by fingerprint, and these rows change their fingerprint and chat here. Gaps
            // are never offered for the shared record, so none should exist; clearing both ids guarantees no
            // answer about a message of the old record can survive into the new chat.
            db.exec("DELETE FROM gap_answers WHERE chat_id = ? OR chat_id = ?", listOf(legacyId, newChatId))
            var moved = 0
            for (e in entries) {
                val runId = if (isOldRow(e)) oldRun else freshRun
                val exists = db.query("SELECT 1 FROM message_hashes WHERE hash = ?", listOf(e.newHash)).isNotEmpty()
                if (exists) continue
                db.exec(
                    "UPDATE message_hashes SET hash = ?, chat_id = ?, run_id = ? WHERE hash = ? AND chat_id = ?",
                    listOf(e.newHash, newChatId, runId, e.oldHash, legacyId),
                )
                moved += (db.query("SELECT changes() AS n").first()["n"] as Number).toInt()
            }
            db.exec(
                "INSERT OR IGNORE INTO chat_cutoffs (chat_id, cutoff_ts, set_at) " +
                    "SELECT ?, cutoff_ts, ? FROM chat_cutoffs WHERE chat_id = ?",
                listOf(newChatId, now, legacyId),
            )
            moved
        }
    }

    fun deleteChat(chatId: String) {
        withDb { db ->
            db.exec("DELETE FROM chat_links WHERE alias_id = ? OR target_id = ?", listOf(chatId, chatId))
            db.exec("DELETE FROM link_declines WHERE new_id = ? OR old_id = ?", listOf(chatId, chatId))
            db.exec("DELETE FROM message_hashes WHERE chat_id = ?", listOf(chatId))
            db.exec("DELETE FROM sync_runs WHERE chat_id = ?", listOf(chatId))
            db.exec("DELETE FROM chat_cutoffs WHERE chat_id = ?", listOf(chatId))
            db.exec("DELETE FROM chat_senders WHERE chat_id = ?", listOf(chatId))
            db.exec("DELETE FROM gap_answers WHERE chat_id = ?", listOf(chatId))
            // N-05: the ids of emails whose upload outcome was never learned. pending_messages is the one in use;
            // pending_uploads is no longer written, but an upgraded phone can still hold rows. Their chat_id is
            // made from the chat's name, so a chat of the same name added later would inherit them. This chat only.
            db.exec("DELETE FROM pending_messages WHERE chat_id = ?", listOf(chatId))
            db.exec("DELETE FROM pending_uploads WHERE chat_id = ?", listOf(chatId))
            db.exec("DELETE FROM chats WHERE chat_id = ?", listOf(chatId))
        }
    }

    // -----------------------------------------------------------------
    // Row mapping
    // -----------------------------------------------------------------

    /** SEC-33: null for a row without a usable chat id; every other wrong value becomes a stand-in. */
    private fun rowToChat(row: Map<String, Any?>): Chat? {
        val chatId = StoredValue.id(row["chat_id"]) ?: return null
        return Chat(
            chatId = chatId,
            displayName = StoredValue.nonBlank(row["display_name"]) ?: chatId,
            gmailThreadId = row["gmail_thread_id"] as? String,
            gmailLabelId = row["gmail_label_id"] as? String,
            anchorMessageId = row["anchor_message_id"] as? String,
            sourceFilename = StoredValue.fileName(row["source_filename"]) ?: chatId,
            createdAt = row["created_at"] as? String ?: "",
            updatedAt = row["updated_at"] as? String ?: "",
        )
    }

    /** SEC-33: null for a row without a usable run id or chat id; every other wrong value becomes a stand-in. */
    private fun rowToSyncRun(row: Map<String, Any?>): SyncRun? {
        val runId = row["run_id"] as? Number ?: return null
        val chatId = StoredValue.id(row["chat_id"]) ?: return null
        val now = readNow()
        return SyncRun(
            runId = runId.toLong(),
            chatId = chatId,
            status = row["status"] as? String ?: "failed",
            trigger = row["trigger"] as? String ?: "manual",
            lastSyncedTs = row["last_synced_ts"] as? String,
            lastSyncedHash = row["last_synced_hash"] as? String,
            messagesParsed = StoredValue.count(row["messages_parsed"]).toInt(),
            messagesSynced = StoredValue.count(row["messages_synced"]).toInt(),
            messagesSkipped = StoredValue.count(row["messages_skipped"]).toInt(),
            messagesCutoff = StoredValue.count(row["messages_cutoff"]).toInt(),
            stopped = asBoolean(row["stopped"]),
            errorMessage = row["error_message"] as? String,
            startedAt = StoredValue.startedAt(row["started_at"], now),
            completedAt = StoredValue.completedAt(row["completed_at"], now),
            displayName = null,
        )
    }

    /** SEC-33: the repository's own clock as a date (the start times it wrote itself are measured against it). */
    private fun readNow(): LocalDateTime = StoredTime.parse(clock().take(19)) ?: LocalDateTime.now()

    private fun asBoolean(value: Any?): Boolean = when (value) {
        is Boolean -> value
        is Number -> value.toInt() != 0
        else -> false
    }
}

// ---------------------------------------------------------------------------
// Pure functions -- twins of state.py's module-level, non-DB functions.
// ---------------------------------------------------------------------------

/**
 * Twin of `state.py:normalise_cutoff`. Throws [IllegalArgumentException] on
 * a date the app cannot compare -- the Kotlin twin of `datetime.strptime`
 * raising `ValueError` -- rather than storing something that would silently
 * sort wrong against every message timestamp.
 *
 * Deliberately does NOT use `DateTimeFormatter.ofPattern("yyyy-MM-dd")`:
 * that formatter requires exactly 2 digits for `MM`/`dd` (rejecting
 * "2024-1-5", which Python's `datetime.strptime(day, "%Y-%m-%d")` accepts
 * -- `%m`/`%d` match 1-2 digits) and, worse, does not validate the
 * calendar at all when used with a bare `.parse()` (it happily "parses"
 * "2024-02-30" and "2023-02-29", which Python's `strptime` rejects with
 * `ValueError: day is out of range for month`). Both gaps were caught by
 * `cutoff_golden.json` (see `tools/generate_kotlin_core_golden_fixtures.py`'s
 * `generate_cutoff_golden`) and are fixed here by hand-matching Python's
 * exact regex shape (`%Y` = exactly 4 digits, `%m`/`%d` = 1-2 digits each,
 * no extra characters) and then handing the three parsed ints to
 * [java.time.LocalDate.of], which *does* validate the calendar the same
 * way `datetime(...)` does.
 */
private val CUTOFF_DATE_RE = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})$""")

fun normaliseCutoff(value: String?): String? {
    if (value == null) return null
    val text = value.trim()
    if (text.isEmpty()) return null
    val day = if (text.length > 10) text.substring(0, 10) else text
    val match = CUTOFF_DATE_RE.matchEntire(day)
        ?: throw IllegalArgumentException("time data '$day' does not match format '%Y-%m-%d'")
    val (yearStr, monthStr, dayStr) = match.destructured
    try {
        java.time.LocalDate.of(yearStr.toInt(), monthStr.toInt(), dayStr.toInt())
    } catch (e: java.time.DateTimeException) {
        throw IllegalArgumentException("day is out of range for month", e)
    }
    return "${day}T00:00:00"
}

/**
 * SEC-33: a cut-off date written so that it sorts right against message times as text. Every digit (also those of
 * other scripts, which a Hindi or Arabic keyboard types) is turned into 0 to 9 first, then [normaliseCutoff] checks
 * it, so exactly the same inputs are refused with the same message; month and day are then written with two digits
 * ("2024-1-5" becomes "2024-01-05T00:00:00"). [normaliseCutoff] itself stays as it is (golden file).
 * No String.format here: it follows the phone's language.
 */
fun comparableCutoff(value: String?): String? {
    if (value == null) return null
    val ascii = StringBuilder(value.length)
    for (c in value) {
        val digit = Character.digit(c, 10)
        if (digit >= 0 && c !in '0'..'9') ascii.append('0' + digit) else ascii.append(c)
    }
    val normal = normaliseCutoff(ascii.toString()) ?: return null
    val parts = normal.substringBefore('T').split('-')
    return parts[0] + "-" + parts[1].padStart(2, '0') + "-" + parts[2].padStart(2, '0') + "T00:00:00"
}

/**
 * SEC-33: a cut-off date as it comes out of a database or a backup, or null when it cannot be read (then it counts
 * as "not set"). Not text gives null. Only the part before the first "T" is read, so that a stored "2024-1-5T00:00:00"
 * is the day 5 January 2024. A real date in the future stays: it is what the user chose.
 */
internal fun storedCutoff(value: Any?): String? {
    val text = value as? String ?: return null
    return try {
        comparableCutoff(text.substringBefore('T'))
    } catch (_: IllegalArgumentException) {
        null
    }
}

// ---------------------------------------------------------------------------
// Row data classes
// ---------------------------------------------------------------------------

data class Chat(
    val chatId: String,
    val displayName: String,
    val gmailThreadId: String?,
    val gmailLabelId: String?,
    val anchorMessageId: String?,
    val sourceFilename: String,
    val createdAt: String,
    val updatedAt: String,
)

data class SyncRun(
    val runId: Long,
    val chatId: String,
    val status: String,
    val trigger: String,
    val lastSyncedTs: String?,
    val lastSyncedHash: String?,
    val messagesParsed: Int,
    val messagesSynced: Int,
    val messagesSkipped: Int,
    val messagesCutoff: Int,
    /** BUG-15: closed by the user's Stop. [status] is still 'failed'; callers show it as stopped. */
    val stopped: Boolean,
    val errorMessage: String?,
    val startedAt: String,
    val completedAt: String?,
    /** Only populated by [StateRepository.getRecentRuns] (a join with
     * `chats`) -- null everywhere else, matching how `state.py`'s plain
     * `sqlite3.Row` only carries `display_name` when the query selected it. */
    val displayName: String?,
)

data class ChatSender(
    val chatId: String,
    val sender: String,
    val firstSeen: String?,
    val lastSeen: String?,
    val msgCount: Int,
)

data class SyncSummaryRow(
    val chatId: String,
    val displayName: String,
    val sourceFilename: String,
    val gmailThreadId: String?,
    val hasThread: Boolean,
    val lastRunStatus: String?,
    val lastSyncedTs: String?,
    val messagesSynced: Int?,
    val lastRunAt: String?,
    /**
     * UX-08: every message filed for this chat across all runs (rows in `message_hashes`).
     * The same count as [StateRepository.countArchivedMessages], unlike [messagesSynced],
     * which is only what the last run sent.
     */
    val totalFiled: Int = 0,
)

data class RunsSummary(
    val windowDays: Int,
    val totalRuns: Int,
    val failedRuns: Int,
    val runningRuns: Int,
    val lastRunId: Long?,
    val lastStatus: String?,
    val lastDisplayName: String?,
    val lastStartedAt: String?,
    val lastCompletedAt: String?,
    val lastMessagesSynced: Int,
    val lastMessagesSkipped: Int,
)
