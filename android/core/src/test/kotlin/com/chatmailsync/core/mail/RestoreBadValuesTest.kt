package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime

/**
 * SEC-30 (part 1): a backup is a file the user can edit. A bad message time or run time must do no harm:
 * the restore succeeds, no fingerprint is ever dropped, the next sync of the same export sends nothing,
 * and a new message still goes out. Synthetic chats only (Meera Iyer).
 */
class RestoreBadValuesTest {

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

        fun sync() = SyncManager(repo, fake, inbox, File(root, "processed"), dryRun = false, sleeper = { }).run()

        fun q(sql: String, vararg cols: String) = SyncRunSupport.rows(dbFile.absolutePath, sql, cols.toList())

        fun hashes(): Set<String> = q("SELECT hash FROM message_hashes", "hash").map { it[0]!! }.toSet()

        fun count(table: String) = q("SELECT COUNT(*) AS n FROM $table", "n")[0][0]!!.toInt()

        fun exec(sql: String, args: List<Any?> = emptyList()) = openDb(dbFile).use { it.exec(sql, args) }
    }

    /** An app that synced days 20 to 23 once, so it holds one run and four fingerprints. */
    private fun origin(): Env = Env().also {
        it.write(20, 21, 22, 23)
        assertEquals(4, it.sync().messagesSynced)
    }

    private fun backupWith(e: Env, vararg statements: Pair<String, List<Any?>>): File {
        val copy = File(tmp.newFolder(), "backup.db")
        Files.copy(e.dbFile.toPath(), copy.toPath())
        openDb(copy).use { db -> for ((sql, args) in statements) db.exec(sql, args) }
        return copy
    }

    private fun restore(backup: File, into: Env = Env()): Env {
        mergeDb(into.dbFile, backup, openDb)
        return into
    }

    private val linkSql = "INSERT INTO chat_links (alias_id, target_id, linked_at) VALUES ('rohan_mehta', '$chat', '2025-03-01T09:00:00')"

    /** The values a hand edit can leave in message_ts or last_synced_ts, as SQL. */
    private val badValues = linkedMapOf(
        "empty" to "''",
        "short" to "'2025-03'",
        "text" to "'yesterday morning'",
        "wrong month" to "'2025-13-20T09:00:00'",
        "blob" to "X'0102'",
        "year 2099" to "'2099-01-01T00:00:00'",
    )

    private fun assertNothingLost(origin: Env, restored: Env) {
        assertEquals("every fingerprint is kept", origin.hashes(), restored.hashes())
        assertEquals(4, restored.count("message_hashes"))
    }

    private fun assertSyncStillWorks(restored: Env) {
        val sentBefore = restored.fake.inserted.size
        restored.write(20, 21, 22, 23)
        val again = restored.sync()
        assertEquals("the same export sends nothing", 0, again.messagesSynced)
        assertEquals(sentBefore, restored.fake.inserted.size)
        restored.write(20, 21, 22, 23, 24)
        val next = restored.sync()
        assertEquals("a new message still goes out", 1, next.messagesSynced)
        assertEquals(sentBefore + 1, restored.fake.inserted.size)
    }

    // ---- (a) message_ts -----------------------------------------------------------------------------

    private fun messageTsCase(name: String) {
        val o = origin()
        // The chat has a linked name, so the newest archived time counts as a mark (CORE/Gaps.kt).
        val backup = backupWith(
            o,
            linkSql to emptyList(),
            "UPDATE message_hashes SET message_ts = ${badValues.getValue(name)} WHERE rowid = 2" to emptyList(),
        )
        val restored = restore(backup)
        assertNothingLost(o, restored)
        assertSyncStillWorks(restored)
    }

    @Test fun messageTsEmpty() = messageTsCase("empty")

    @Test fun messageTsShort() = messageTsCase("short")

    @Test fun messageTsText() = messageTsCase("text")

    @Test fun messageTsWrongMonth() = messageTsCase("wrong month")

    @Test fun messageTsBlob() = messageTsCase("blob")

    @Test fun messageTsIn2099WithLinkedNames() = messageTsCase("year 2099")

    @Test
    fun anUnusableMessageTsIsStoredAsEmptyTextAndAFutureOneIsKept() {
        val o = origin()
        val backup = backupWith(
            o,
            "UPDATE message_hashes SET message_ts = X'0102' WHERE rowid = 1" to emptyList(),
            "UPDATE message_hashes SET message_ts = '2025-03' WHERE rowid = 2" to emptyList(),
            "UPDATE message_hashes SET message_ts = '2099-01-01T00:00:00' WHERE rowid = 3" to emptyList(),
        )
        val r = restore(backup)
        val rows = r.q("SELECT typeof(message_ts) AS t, message_ts FROM message_hashes ORDER BY rowid", "t", "message_ts")
        assertEquals(listOf("text", ""), rows[0])
        assertEquals(listOf("text", ""), rows[1])
        assertEquals("a usable time in the future is kept as it is", listOf("text", "2099-01-01T00:00:00"), rows[2])
        assertEquals(listOf("text", ts(23)), rows[3])
    }

    @Test
    fun aProperBackupRestoresTimesExactlyAsBefore() {
        val o = origin()
        val r = restore(backupWith(o))
        assertEquals(
            o.q("SELECT hash, message_ts FROM message_hashes ORDER BY hash", "hash", "message_ts"),
            r.q("SELECT hash, message_ts FROM message_hashes ORDER BY hash", "hash", "message_ts"),
        )
        assertEquals(
            o.q("SELECT last_synced_ts, last_synced_hash, status FROM sync_runs", "last_synced_ts", "last_synced_hash", "status"),
            r.q("SELECT last_synced_ts, last_synced_hash, status FROM sync_runs", "last_synced_ts", "last_synced_hash", "status"),
        )
    }

    // ---- (c) last_synced_ts -------------------------------------------------------------------------

    private fun runTsCase(name: String) {
        val o = origin()
        val backup = backupWith(o, "UPDATE sync_runs SET last_synced_ts = ${badValues.getValue(name)}" to emptyList())
        val restored = restore(backup)
        assertNothingLost(o, restored)
        assertEquals("the run is kept, its fingerprints hang on it", 1, restored.count("sync_runs"))
        assertSyncStillWorks(restored)
    }

    @Test fun runTsEmpty() = runTsCase("empty")

    @Test fun runTsShort() = runTsCase("short")

    @Test fun runTsText() = runTsCase("text")

    @Test fun runTsWrongMonth() = runTsCase("wrong month")

    @Test fun runTsBlob() = runTsCase("blob")

    @Test fun runTsIn2099() = runTsCase("year 2099")

    @Test
    fun anUnusableRunTimeAndItsHashAreStoredEmptyButAProperEmptyOneStaysAsItWas() {
        val o = origin()
        for (name in listOf("short", "text", "wrong month", "blob", "year 2099")) {
            val r = restore(backupWith(o, "UPDATE sync_runs SET last_synced_ts = ${badValues.getValue(name)}" to emptyList()))
            val run = r.q("SELECT last_synced_ts, last_synced_hash FROM sync_runs", "last_synced_ts", "last_synced_hash").single()
            assertEquals(name, listOf<String?>(null, null), run)
            assertNull(name, r.repo.getLastSyncedTs(chat))
        }
        val empty = restore(backupWith(o, "UPDATE sync_runs SET last_synced_ts = ''" to emptyList()))
        assertEquals(listOf<String?>("", o.q("SELECT last_synced_hash FROM sync_runs", "last_synced_hash")[0][0]), empty.q("SELECT last_synced_ts, last_synced_hash FROM sync_runs", "last_synced_ts", "last_synced_hash").single())
    }

    @Test
    fun aRunTimeJustInsideTwoDaysAheadIsKeptAndOneBeyondIsNot() {
        val now = LocalDateTime.of(2026, 5, 10, 12, 0, 0)
        val key = listOf<Any?>("c", "complete", "manual", "2026-05-12T11:59:59", "h", 1, 1, 0, null, "2026-05-10T11:00:00", "2026-05-10T11:01:00")
        assertEquals(key, checkedRunKey(key, now))
        val far = key.toMutableList().also { it[3] = "2026-05-12T12:00:01" }
        val checked = checkedRunKey(far, now)
        assertNull(checked[3])
        assertNull(checked[4])
        assertEquals(far.drop(5), checked.drop(5))
    }

    @Test
    fun theSameBadBackupRestoredTwiceAddsNoSecondRunAndNoSecondFingerprint() {
        val o = origin()
        for (name in badValues.keys) {
            val backup = backupWith(
                o,
                "UPDATE sync_runs SET last_synced_ts = ${badValues.getValue(name)}" to emptyList(),
                "UPDATE message_hashes SET message_ts = ${badValues.getValue(name)} WHERE rowid = 1" to emptyList(),
            )
            val target = Env()
            restore(backup, target)
            val runs = target.count("sync_runs")
            val hashes = target.hashes()
            val second = mergeDb(target.dbFile, backup, openDb)
            assertEquals(name, 0, second.runs)
            assertEquals(name, 0, second.hashes)
            assertEquals(name, runs, target.count("sync_runs"))
            assertEquals(name, hashes, target.hashes())
            assertEquals(name, 4, target.count("message_hashes"))
        }
    }

    // ---- A database that already holds bad times (restored by an older version) ---------------------

    @Test
    fun aDatabaseThatAlreadyHoldsAShortTimeAndATimeIn2099StillSyncsWithTheRightMark() {
        val e = origin()
        e.exec(linkSql)
        e.exec("UPDATE message_hashes SET message_ts = '2025-03' WHERE rowid = 1")
        e.exec("UPDATE message_hashes SET message_ts = '2099-01-01T00:00:00' WHERE rowid = 2")
        e.exec("UPDATE message_hashes SET message_ts = X'0102' WHERE rowid = 3")
        assertEquals("the newest usable time is the mark", ts(23), e.repo.newestArchivedTs(chat))
        assertEquals(ts(23), baselineTsFor(e.repo, chat))
        assertEquals(4, e.count("message_hashes"))
        assertSyncStillWorks(e)
    }

    @Test
    fun newestArchivedTsNeverReturnsAnUnusableTimeOrOneBeyondTwoDaysAhead() {
        val e = origin()
        e.exec("UPDATE message_hashes SET message_ts = '2099-01-01T00:00:00' WHERE rowid IN (1, 2)")
        e.exec("UPDATE message_hashes SET message_ts = 'xx' WHERE rowid = 3")
        e.exec("UPDATE message_hashes SET message_ts = X'0102' WHERE rowid = 4")
        assertNull("nothing usable is left", e.repo.newestArchivedTs(chat))
        assertNull(e.repo.newestArchivedTs("someone_else"))
        // The clock is a parameter: a phone whose clock is in 2099 does believe that time.
        assertEquals("2099-01-01T00:00:00", e.repo.newestArchivedTs(chat, LocalDateTime.of(2099, 1, 1, 0, 0, 0)))
        // A time a little ahead of the clock is believed (a wrongly read date order can make one).
        e.exec("UPDATE message_hashes SET message_ts = '2026-05-11T10:00:00' WHERE rowid = 3")
        assertEquals("2026-05-11T10:00:00", e.repo.newestArchivedTs(chat, LocalDateTime.of(2026, 5, 10, 12, 0, 0)))
        assertNull(e.repo.newestArchivedTs(chat, LocalDateTime.of(2026, 5, 8, 9, 0, 0)))
    }

    @Test
    fun archivedRowsGivesEmptyTextForAnUnusableTimeAndKeepsEveryRow() {
        val e = origin()
        e.exec("UPDATE message_hashes SET message_ts = X'0102' WHERE rowid = 1")
        e.exec("UPDATE message_hashes SET message_ts = '2025-03' WHERE rowid = 2")
        e.exec("UPDATE message_hashes SET message_ts = '' WHERE rowid = 3")
        val rows = e.repo.archivedRows(chat)
        assertEquals(4, rows.size)
        assertEquals(3, rows.count { it.ts == "" })
        assertEquals(1, rows.count { it.ts == ts(23) })
    }

    // ---- The gap finder with an unusable row --------------------------------------------------------

    private fun m(day: Int) = ParsedMessage(chat, LocalDateTime.of(2025, 3, day, 9, 0), "Meera Iyer", "message $day", null, 1)

    private fun rowOf(msg: ParsedMessage, ts: String = msg.timestampIso): StateRepository.ArchivedRow {
        val hash = computeMessageHash(msg.chatId, msg.timestampIso, msg.sender, msg.body, msg.occurrence)
        return StateRepository.ArchivedRow(hash, ts, false)
    }

    private val export = listOf(10, 12, 20, 21, 22, 23).map(::m)
    private val baseline = "2025-03-24T09:00:00"

    private fun gaps(rows: List<StateRepository.ArchivedRow>) = findGaps(chat, export, rows, listOf("Meera Iyer"), baseline, null)

    private fun kinds(r: GapReport) = r.gaps.map { it.message.timestamp.dayOfMonth to it.kind }

    @Test
    fun anUnusableRowMatchedByItsFingerprintChangesNothingExceptThatItSetsNoTime() {
        val clean = gaps(listOf(20, 21, 22, 23).map { rowOf(m(it)) })
        for (bad in listOf("", "2025-03", "2025-13-20T09:00:00", "not a time")) {
            val r = gaps(listOf(rowOf(m(20), bad)) + listOf(21, 22, 23).map { rowOf(m(it)) })
            assertEquals(bad, kinds(clean), kinds(r))
            assertEquals(bad, ts(21), r.archiveFirstTs)
            assertEquals(bad, ts(23), r.archiveLastTs)
        }
        assertEquals(listOf(10 to GapKind.BEFORE, 12 to GapKind.BEFORE), kinds(clean))
    }

    @Test
    fun anUnusableRowThatNothingExplainsMakesEveryCandidateMaybe() {
        for (bad in listOf("", "2025-03", "2025-13-20T09:00:00", "not a time")) {
            val stray = StateRepository.ArchivedRow("0".repeat(64), bad, false)
            val r = gaps(listOf(20, 21, 22, 23).map { rowOf(m(it)) } + stray)
            assertEquals(bad, listOf(10 to GapKind.MAYBE, 12 to GapKind.MAYBE), kinds(r))
            assertEquals("it sets no time", ts(20), r.archiveFirstTs)
            assertEquals(ts(23), r.archiveLastTs)
        }
    }

    @Test
    fun whenEveryRowIsUnusableThereIsNoFailureAndNoArchiveTime() {
        val rows = listOf(20, 21, 22, 23).map { rowOf(m(it), "") } + StateRepository.ArchivedRow("1".repeat(64), "2025-03", false)
        val r = gaps(rows)
        assertNull(r.archiveFirstTs)
        assertNull(r.archiveLastTs)
        assertEquals(listOf(10 to GapKind.MAYBE, 12 to GapKind.MAYBE), kinds(r))
        // All four matched by fingerprint and one stray unusable row: still no failure on the shortest time.
        assertNotNull(gaps(listOf(StateRepository.ArchivedRow("2".repeat(64), "x", false))))
    }

    @Test
    fun aUsableMatchedArchiveStaysCertainSoTheMaybeAboveComesFromTheUnusableRowAlone() {
        val r = gaps(listOf(20, 21, 22, 23).map { rowOf(m(it)) })
        assertTrue(r.gaps.all { it.kind != GapKind.MAYBE })
        assertFalse(r.gaps.isEmpty())
    }

    // ---- The helper itself --------------------------------------------------------------------------

    @Test
    fun aStoredTimeIsUsableOnlyWhenItIsTextInTheAppsFormatAndARealDate() {
        for (ok in listOf("2025-03-20T09:00:00", "2099-01-01T00:00:00", "2024-02-29T23:59:59")) assertTrue(ok, StoredTime.isUsable(ok))
        val bad = listOf(
            "", "2025-03", "2025-03-20", "2025-03-20 09:00:00", "2025-13-20T09:00:00", "2025-02-30T09:00:00",
            "2025-03-20T25:00:00", " 2025-03-20T09:00:00", "2025-03-20T09:00:00Z", "2025-03-20T09:00:00\n", "abc",
        )
        for (b in bad) assertFalse("[$b]", StoredTime.isUsable(b))
        assertFalse(StoredTime.isUsable(null))
        assertFalse(StoredTime.isUsable(byteArrayOf(1, 2)))
        assertFalse(StoredTime.isUsable(20250320L))
    }

    @Test
    fun theTwoDayLimitIsExactAndOnlyForUsableTimes() {
        val now = LocalDateTime.of(2026, 5, 10, 12, 0, 0)
        assertFalse(StoredTime.isTooFarAhead("2026-05-12T12:00:00", now))
        assertTrue(StoredTime.isTooFarAhead("2026-05-12T12:00:01", now))
        assertFalse(StoredTime.isTooFarAhead("short", now))
        assertFalse(StoredTime.isTrustedMark("short", now))
        assertFalse(StoredTime.isTrustedMark("2099-01-01T00:00:00", now))
        assertTrue(StoredTime.isTrustedMark("2020-01-01T00:00:00", now))
    }
}
