package app.aaps.pump.lumipod.manager

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import app.aaps.shared.tests.TestBase

/**
 * PLAN O.2 (`doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md`): before [LumipodCommandOwner]
 * existed, AAPS's CommandQueue-driven traffic (bolus/TBR/basal profile) and the fill screen's own
 * worker both called `equilManager.executeCmd` directly, coordinated only by an `AtomicBoolean`
 * that neither call site actually consulted. Nothing stopped the two from interleaving on the
 * wire. These tests are the O.2 acceptance test: a command submitted while another is still
 * executing must never run concurrently with it -- it must be serialised behind it.
 */
class LumipodCommandOwnerTest : TestBase() {

    @Test
    fun `a command submitted while another is executing never runs concurrently, and completes after it`() {
        val owner = LumipodCommandOwner(aapsLogger)
        val concurrentEntries = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val executedOrder = Collections.synchronizedList(mutableListOf<String>())

        val fillStarted = CountDownLatch(1)
        val fillMayFinish = CountDownLatch(1)

        // Simulates a fill pulse already executing on the owner when a bolus is submitted.
        val fillThread = thread(start = true, isDaemon = true) {
            owner.runBlocking(false) {
                val entries = concurrentEntries.incrementAndGet()
                maxConcurrent.updateAndGet { current -> maxOf(current, entries) }
                executedOrder += "fill-start"
                fillStarted.countDown()
                fillMayFinish.await(2, TimeUnit.SECONDS)
                executedOrder += "fill-end"
                concurrentEntries.decrementAndGet()
                true
            }
        }
        assertTrue(fillStarted.await(2, TimeUnit.SECONDS), "fill command never started")

        val bolusStarted = CountDownLatch(1)
        val bolusThread = thread(start = true, isDaemon = true) {
            owner.runBlocking(false) {
                val entries = concurrentEntries.incrementAndGet()
                maxConcurrent.updateAndGet { current -> maxOf(current, entries) }
                executedOrder += "bolus-start"
                bolusStarted.countDown()
                executedOrder += "bolus-end"
                concurrentEntries.decrementAndGet()
                true
            }
        }

        // Give the bolus every chance to (wrongly) start while the fill command is still
        // executing -- this is what "interleaved" would look like.
        assertFalse(
            bolusStarted.await(200, TimeUnit.MILLISECONDS),
            "bolus started while a fill command was still executing on the pump link -- interleaved"
        )

        fillMayFinish.countDown()
        assertTrue(bolusStarted.await(2, TimeUnit.SECONDS), "bolus never ran after the fill command released")
        fillThread.join(2000)
        bolusThread.join(2000)

        assertEquals(1, maxConcurrent.get(), "more than one command touched the pump link at the same instant")
        assertEquals(listOf("fill-start", "fill-end", "bolus-start", "bolus-end"), executedOrder)
        owner.shutdown()
    }

    @Test
    fun `runBlocking returns the default once the owner has been shut down`() {
        val owner = LumipodCommandOwner(aapsLogger)
        owner.shutdown()

        val result = owner.runBlocking("default-result") { "should never run" }

        assertEquals("default-result", result)
    }

    @Test
    fun `a wait that never completes is bounded and does not hang`() {
        // Regression for the defect that hung the whole test JVM for 10+ minutes: runBlocking used
        // to end on a bare, untimed latch.await(). With this driver's BLE layer known to stall for
        // minutes (PLAN N.0 recorded a 2-minute CommandReadStatus stall), an unbounded wait blocks
        // AAPS's CommandQueue worker permanently instead of temporarily.
        val owner = LumipodCommandOwner(aapsLogger)
        owner.waitTimeoutMs = 200
        val released = CountDownLatch(1)

        val started = System.currentTimeMillis()
        val outcome = runCatching {
            owner.runBlocking("default") {
                released.await(10, TimeUnit.SECONDS)   // never released within the bound
                "late"
            }
        }
        val elapsed = System.currentTimeMillis() - started

        assertTrue(elapsed < 5_000, "the wait was not bounded: took ${elapsed}ms")
        assertTrue(outcome.isFailure, "a timed-out wait must not be reported as a clean result")
        released.countDown()
        owner.shutdown()
    }

    @Test
    fun `an exception from the action is propagated to the caller, not swallowed`() {
        val owner = LumipodCommandOwner(aapsLogger)

        assertThrows(IllegalStateException::class.java) {
            owner.runBlocking(Unit) { error("boom") }
        }

        // A later, unrelated call must still work -- one action throwing must not corrupt the
        // single worker thread or leave the owner unusable.
        val result = owner.runBlocking(false) { true }
        assertTrue(result)
        owner.shutdown()
    }
}
