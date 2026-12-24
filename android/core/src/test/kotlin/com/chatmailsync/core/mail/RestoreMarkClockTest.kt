package com.chatmailsync.core.mail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * SEC-30 (part 1, second commit): how far ahead a restored run time may lie is measured from the LATER of the
 * phone's clock and the backup's own creation time, so a proper backup restored on a phone whose clock is far
 * behind keeps every mark. Everything here goes through [importBundle] with a real bundle. Synthetic chats only.
 */
class RestoreMarkClockTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val openDb: OpenDb = { f -> SqliteJdbcStateDb(f.absolutePath) }
    private val chat = "meera_iyer"
    private val fileName = "WhatsApp Chat with Meera Iyer.txt"

    private fun text(vararg days: Int) = days.joinToString("\n") { "%02d/03/25, 09:00 - Meera Iyer: message %d".format(it, it) } + "\n"

    private val phoneIn2020 = "2020-01-01T00:00:00"
    private val phoneInMay2026 = "2026-05-01T12:00:00"

    private val run2025 = "2025-03-23T09:00:00"
    private val run2026 = "2026-05-01T09:00:00"
    private val run2099 = "2099-01-01T09:00:00"

    /** A database that synced days 20 to 23 once (one run, last time 2025-03-23), plus the runs asked for. */
    private fun originDb(vararg extraRunTimes: String): File {
        val dir = tmp.newFolder()
        val inbox = File(dir, "inbox").also { it.mkdirs() }
        File(inbox, fileName).writeText(text(20, 21, 22, 23))
        val repo = SyncTestSupport.newRepo(dir)
        assertEquals(4, SyncManager(repo, FakeMailTransport(), inbox, File(dir, "processed"), dryRun = false, sleeper = { }).run().messagesSynced)
        val db = File(dir, "state.db")
        openDb(db).use { d ->
            extraRunTimes.forEachIndexed { i, t ->
                d.exec(
                    "INSERT INTO sync_runs (chat_id, status, last_synced_ts, last_synced_hash, started_at) VALUES (?, 'complete', ?, ?, ?)",
                    listOf(chat, t, "extra-hash-$i", "2025-04-%02dT08:00:00".format(i + 1)),
                )
            }
        }
        return db
    }

    private fun bundle(db: File, id: String, createdAt: String?): File {
        val manifest = buildString {
            append("{\"schema_version\":1,\"bundle_id\":\"$id\",")
            if (createdAt != null) append("\"created_at\":\"$createdAt\",")
            append("\"app_version\":\"t\",\"counts\":{}}")
        }
        val f = File(tmp.newFolder(), "x.cmsbackup")
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("manifest.json"))
            z.write(manifest.toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry(BUNDLE_DB_NAME))
            z.write(db.readBytes())
            z.closeEntry()
        }
        return f
    }

    private class Target(val root: File, val repo: StateRepository) {
        val db = bundleDbPath(root)
        fun runs(): List<List<String?>> = SyncRunSupport.rows(
            db.absolutePath,
            "SELECT last_synced_ts, last_synced_hash FROM sync_runs ORDER BY started_at, run_id",
            listOf("last_synced_ts", "last_synced_hash"),
        )
    }

    private fun target(): Target {
        val root = tmp.newFolder()
        return Target(root, SyncTestSupport.newRepo(File(root, "data"), BUNDLE_DB_NAME))
    }

    private fun restore(db: File, createdAt: String?, phone: String, id: String): Target {
        val t = target()
        val r = importBundle(t.root, bundle(db, id, createdAt), openDb, importedAt = phone)
        assertTrue(r.error, r.ok)
        return t
    }

    /** The runs as stored in [db] itself: the "exactly as before" side of every comparison. */
    private fun runsOf(db: File): List<List<String?>> = SyncRunSupport.rows(
        db.absolutePath,
        "SELECT last_synced_ts, last_synced_hash FROM sync_runs ORDER BY started_at, run_id",
        listOf("last_synced_ts", "last_synced_hash"),
    )

    private fun sendNothingTwice(t: Target) {
        val inbox = File(t.root, "inbox").also { it.mkdirs() }
        File(inbox, fileName).writeText(text(20, 21, 22, 23))
        val fake = FakeMailTransport()
        val again = SyncManager(t.repo, fake, inbox, File(t.root, "processed"), dryRun = false, sleeper = { }).run()
        assertEquals("the same export sends nothing", 0, again.messagesSynced)
        assertEquals(0, fake.inserted.size)
    }

    @Test
    fun aBackupMadeInMay2026KeepsEveryRunMarkOnAPhoneWhoseClockSaysThe2020() {
        val db = originDb(run2026)
        val t = restore(db, "2026-05-01T10:00:00", phoneIn2020, "b-1")
        assertEquals(runsOf(db), t.runs())
        assertEquals(2, t.runs().count { it[0] != null && it[1] != null })
        sendNothingTwice(t)
    }

    @Test
    fun theSameBundleWithOneRunDatedIn2099EmptiesThatRunOnly() {
        val db = originDb(run2026, run2099)
        val t = restore(db, "2026-05-01T10:00:00", phoneIn2020, "b-2")
        val expected = runsOf(db).map { if (it[0] == run2099) listOf(null, null) else it }
        assertEquals(expected, t.runs())
        assertEquals(1, t.runs().count { it[0] == null && it[1] == null })
        assertEquals(1, t.runs().count { it[0] == run2025 })
        assertEquals(1, t.runs().count { it[0] == run2026 })
        sendNothingTwice(t)
    }

    @Test
    fun aMissingEmptyTextOrBadlyShapedCreationTimeLeavesTheDecisionToThePhonesClock() {
        val db = originDb(run2026, run2099)
        for ((i, created) in listOf(null, "", "yesterday", "2026-5-1").withIndex()) {
            val t = restore(db, created, phoneIn2020, "b-3-$i")
            val allEmpty = t.runs().map { it[0] to it[1] }
            assertEquals("created_at=$created", List(3) { null to null }, allEmpty)
            // And the phone's clock alone is a believable one: the same bundle on a phone that knows the date.
            val ok = restore(db, created, phoneInMay2026, "b-3-ok-$i")
            val expected = runsOf(db).map { if (it[0] == run2099) listOf(null, null) else it }
            assertEquals("created_at=$created", expected, ok.runs())
        }
    }

    @Test
    fun aCreationTimeOlderThanThePhonesClockLeavesTheDecisionToThePhonesClock() {
        // Made in March 2025; restored in May 2026. A run dated in between stays; the 2099 one does not.
        val db = originDb(run2026, run2099)
        val t = restore(db, "2025-03-01T10:00:00", phoneInMay2026, "b-4")
        val expected = runsOf(db).map { if (it[0] == run2099) listOf(null, null) else it }
        assertEquals(expected, t.runs())
        assertEquals(1, t.runs().count { it[0] == run2025 })
    }

    @Test
    fun theLimitIsMeasuredFromTheLaterOfTheTwoClocks() {
        val made = "2026-05-01T10:00:00"
        assertEquals(StoredTime.parse(made), markClock(phoneIn2020, made))
        assertEquals(StoredTime.parse(phoneInMay2026), markClock(phoneInMay2026, "2025-03-01T10:00:00"))
        for (bad in listOf("", "yesterday", "2026-5-1", "2026-13-01T10:00:00")) {
            assertEquals(bad, StoredTime.parse(phoneIn2020), markClock(phoneIn2020, bad))
        }
    }
}
