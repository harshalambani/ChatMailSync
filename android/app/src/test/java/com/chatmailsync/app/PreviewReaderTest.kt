package com.chatmailsync.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * BUG-39: the preview card reads a queued export off the main thread. Plain JVM: the scope runs on Dispatchers.Unconfined and
 * the reading on a one-thread executor, so a test can hold a reading open with a latch. Made-up file names only.
 */
class PreviewReaderTest {

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "preview-reading").also { laneThreads.add(it) } }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val gates = ConcurrentHashMap<String, CountDownLatch>()
    private val started = ConcurrentHashMap<String, CountDownLatch>()
    private val readOn = ConcurrentHashMap<String, Thread>()
    private val laneThreads = java.util.Collections.synchronizedList(ArrayList<Thread>())
    private val running = AtomicInteger(0)
    private val mostAtOnce = AtomicInteger(0)
    private val readNames = java.util.Collections.synchronizedList(ArrayList<String>())

    private fun gate(name: String) = gates.getOrPut(name) { CountDownLatch(1) }
    private fun startedLatch(name: String) = started.getOrPut(name) { CountDownLatch(1) }

    /** A reading that waits for [gate] of its file and answers "text of NAME". */
    private val blockingRead: PreviewRead = { name ->
        readNames.add(name)
        readOn[name] = Thread.currentThread()
        mostAtOnce.accumulateAndGet(running.incrementAndGet()) { a, b -> maxOf(a, b) }
        startedLatch(name).countDown()
        try {
            assertTrue("gate of $name never opened", gate(name).await(10, TimeUnit.SECONDS))
            "text of $name"
        } finally {
            running.decrementAndGet()
        }
    }

    private fun reader(read: PreviewRead = blockingRead) = PreviewReader(scope, read, executor.asCoroutineDispatcher())

    private fun waitUntil(what: String, cond: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!cond()) {
            if (System.nanoTime() > end) throw AssertionError("timed out: $what")
            Thread.sleep(5)
        }
    }

    /** Lets everything queued on the reading lane run, so "nothing was written after the reading finished" can be asserted. */
    private fun drainLane() {
        executor.submit { }.get(10, TimeUnit.SECONDS)
        Thread.sleep(50)
    }

    @After
    fun tearDown() {
        gates.values.forEach { it.countDown() }
        scope.cancel()
        executor.shutdownNow()
    }

    @Test
    fun openReturnsWhileTheReadingIsBlockedAndTheCardSaysStillReading() {
        val r = reader()
        r.open("a.txt")
        assertEquals("a.txt", r.card?.name)
        assertTrue("the card is in the reading state", r.card!!.reading)
        assertNull(r.card!!.text)
        assertTrue(startedLatch("a.txt").await(10, TimeUnit.SECONDS))
        assertTrue("still reading after the reading began", r.card!!.reading)
        gate("a.txt").countDown()
        waitUntil("text") { r.card?.text != null }
        assertEquals("text of a.txt", r.card!!.text)
        assertFalse(r.card!!.reading)
    }

    @Test
    fun theReadingDoesNotRunOnTheThreadThatCalledOpen() {
        val r = reader()
        r.open("a.txt")
        assertTrue(startedLatch("a.txt").await(10, TimeUnit.SECONDS))
        assertNotEquals(Thread.currentThread(), readOn["a.txt"])
        assertEquals("it is the thread of the reading lane", laneThreads.single(), readOn["a.txt"])
        gate("a.txt").countDown()
    }

    @Test
    fun theLatestTapWinsAndTwoReadingsNeverRunAtTheSameTime() {
        val r = reader()
        r.open("a.txt")
        assertTrue(startedLatch("a.txt").await(10, TimeUnit.SECONDS))
        r.open("b.txt")
        assertEquals("b.txt", r.card?.name)
        assertFalse("B waits for A on the one lane", startedLatch("b.txt").await(200, TimeUnit.MILLISECONDS))
        gate("a.txt").countDown()
        gate("b.txt").countDown()
        waitUntil("B text") { r.card?.text == "text of b.txt" }
        drainLane()
        assertEquals("A's late result never shows", "text of b.txt", r.card!!.text)
        assertEquals("b.txt", r.card!!.name)
        assertEquals("never two readings at once", 1, mostAtOnce.get())
    }

    @Test
    fun aReadingThatHasNotStartedIsCancelledByTheNextTap() {
        val r = reader()
        r.open("a.txt")
        assertTrue(startedLatch("a.txt").await(10, TimeUnit.SECONDS))
        r.open("b.txt")
        r.open("c.txt")
        gate("a.txt").countDown()
        gate("c.txt").countDown()
        waitUntil("C text") { r.card?.text == "text of c.txt" }
        drainLane()
        assertEquals("B was never read", listOf("a.txt", "c.txt"), readNames.toList())
        assertEquals(1, mostAtOnce.get())
    }

    @Test
    fun closeWhileReadingLeavesNoCardAlsoAfterTheReadingFinished() {
        val r = reader()
        r.open("a.txt")
        assertTrue(startedLatch("a.txt").await(10, TimeUnit.SECONDS))
        r.close()
        assertNull(r.card)
        gate("a.txt").countDown()
        waitUntil("reading ended") { running.get() == 0 }
        drainLane()
        assertNull("the result of a closed card is dropped", r.card)
    }

    @Test
    fun filesChangedWithoutTheCardsFileTakesTheCardAwayAlsoAfterTheReadingFinished() {
        val r = reader()
        r.open("a.txt")
        assertTrue(startedLatch("a.txt").await(10, TimeUnit.SECONDS))
        r.filesChanged(listOf("b.txt"))
        assertNull(r.card)
        gate("a.txt").countDown()
        waitUntil("reading ended") { running.get() == 0 }
        drainLane()
        assertNull(r.card)
    }

    @Test
    fun filesChangedWithTheFileStillThereKeepsTheCard() {
        val r = reader()
        r.open("a.txt")
        assertTrue(startedLatch("a.txt").await(10, TimeUnit.SECONDS))
        r.filesChanged(listOf("a.txt", "b.txt"))
        assertNotNull(r.card)
        gate("a.txt").countDown()
        waitUntil("text") { r.card?.text != null }
        r.filesChanged(listOf("a.txt"))
        assertEquals("text of a.txt", r.card?.text)
        r.filesChanged(emptyList())
        assertNull(r.card)
    }

    @Test
    fun aReadingThatThrowsGivesThePlainLineWithoutTheExceptionTextAndTheNextOpenWorks() {
        val r = reader { name ->
            if (name == "bad.txt") throw IllegalStateException("secret path C:/x/Meera Iyer/bad.txt") else "text of $name"
        }
        r.open("bad.txt")
        waitUntil("plain line") { r.card?.text != null }
        assertEquals("This file could not be read.", r.card!!.text)
        assertFalse(r.card!!.text!!.contains("Meera"))
        assertFalse(r.card!!.text!!.contains("secret"))
        assertFalse(r.card!!.text!!.contains("bad.txt"))
        r.open("good.txt")
        waitUntil("text") { r.card?.text == "text of good.txt" }
    }

    @Test
    fun aCancelledScopeWritesNoResult() {
        val ownScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val r = PreviewReader(ownScope, blockingRead, executor.asCoroutineDispatcher())
        r.open("a.txt")
        assertTrue(startedLatch("a.txt").await(10, TimeUnit.SECONDS))
        ownScope.cancel()
        gate("a.txt").countDown()
        waitUntil("reading ended") { running.get() == 0 }
        drainLane()
        assertTrue("no text was written after the screen was left", r.card?.reading != false)
    }

    @Test
    fun twoReadersOnTheSameLaneNeverReadAtOnceAndTheSecondOneGetsItsText() {
        val lane = executor.asCoroutineDispatcher()
        val scopeA = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val a = PreviewReader(scopeA, blockingRead, lane)
        val b = PreviewReader(scope, blockingRead, lane)
        a.open("a.txt")
        assertTrue(startedLatch("a.txt").await(10, TimeUnit.SECONDS))
        scopeA.cancel()
        b.open("b.txt")
        assertFalse("B waits for A on the shared lane", startedLatch("b.txt").await(200, TimeUnit.MILLISECONDS))
        gate("a.txt").countDown()
        gate("b.txt").countDown()
        waitUntil("B text") { b.card?.text == "text of b.txt" }
        assertEquals("never two readings at once", 1, mostAtOnce.get())
        assertTrue("A shows nothing", a.card?.reading != false)
    }

    @Test
    fun theUnreadableLineIsTheOneTheCoreAlreadyUses() {
        assertEquals("This file could not be read.", PreviewReader.UNREADABLE)
        assertEquals("Reading the export\u2026", PreviewReader.READING)
    }
}
