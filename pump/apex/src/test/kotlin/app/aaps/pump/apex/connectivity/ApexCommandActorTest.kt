package app.aaps.pump.apex.connectivity

import app.aaps.pump.apex.connectivity.commands.device.Bolus
import app.aaps.pump.apex.connectivity.commands.device.CancelBolus
import app.aaps.pump.apex.connectivity.commands.device.GetValue
import app.aaps.pump.apex.connectivity.commands.pump.CommandResponse
import app.aaps.pump.apex.connectivity.commands.pump.Heartbeat
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpObject
import app.aaps.pump.apex.connectivity.commands.pump.PumpObjectModel
import app.aaps.pump.apex.connectivity.commands.pump.Version
import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import app.aaps.pump.apex.utils.ApexCrypto
import app.aaps.shared.tests.TestBase
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Drives the real [ApexCommandActor] against [FakeApexBluetoothIO], covering the scenarios
 * doc/APEX_CONCURRENCY_REWRITE_PLAN.md's Test strategy section requires before the actor may be
 * wired into the live bolus path, plus the priority-lane, empty-history and stale-completion
 * invariants that only exist because of the actor.
 *
 * The actor is a pure serialiser: retry-after-reconnect lives in `ApexService`, so it is exercised
 * there, not here.
 *
 * [FakeApexBluetoothIOTest] still covers the fake's own contract; this covers what consumes it.
 *
 * Note the deliberate use of `runCurrent()` rather than `advanceUntilIdle()` after enqueuing a
 * request: the latter burns virtual time, which would fire the request's own timeout before the
 * test gets a chance to script a reply.
 */
class ApexCommandActorTest : TestBase() {

    private val info = object : ApexDeviceInfo {
        override var serialNumber = "12345678"
        override val version: Version? = null
    }

    /**
     * A CommandResponse frame carrying [code]. Built with a freshly computed CRC rather than a
     * copy-pasted one, so the frame actually verifies — CommandResponse reads its code from
     * objectData[0], so the sample bytes in CommandsTest (0xA0) are StandardBolusProgress, not
     * Accepted, and would route to the bolus-progress branch instead of completing a request.
     */
    private fun responseFrame(code: CommandResponse.Code): PumpCommand {
        val head = ubyteArrayOf(0xaau, 0x0au, 0x00u, 0xa1u).toByteArray()
        val body = byteArrayOf(code.raw.toByte(), 0xaa.toByte(), 0x0c, 0x00)
        val data = head + body
        return PumpCommand(data + ApexCrypto.crc16(data))
    }

    /** Any well-formed frame; what it parses to is decided by the harness's parseQueue. */
    private fun anyFrame() = responseFrame(CommandResponse.Code.Accepted)

    private class Harness(
        val io: FakeApexBluetoothIO = FakeApexBluetoothIO(),
        var linkUp: Boolean = true,
    ) {
        val unsolicited = mutableListOf<PumpObjectModel>()

        /** What parseObject should return for each inbound frame, in call order. */
        val parseQueue = ArrayDeque<Pair<PumpObject, PumpObjectModel>?>()

        /** Frames the actor should treat as the pump's empty-history marker. */
        val emptyResultFrames = mutableSetOf<PumpCommand>()
    }

    // Runs on the test scope (not backgroundScope) so the scheduler helpers deterministically
    // drive the actor's loops; withActor() then stops them, since they never terminate on their own.
    private fun TestScope.actorFor(h: Harness) = ApexCommandActor(
        io = h.io,
        scope = this,
        buildGetValue = { value -> GetValue(info, value) },
        parseObject = { if (h.parseQueue.isEmpty()) null else h.parseQueue.removeFirst() },
        isEmptyResult = { it in h.emptyResultFrames },
        onUnsolicited = { h.unsolicited.add(it) },
        onBolusProgress = {},
        onBolusCompleted = {},
        isLinkUp = { h.linkUp },
    ).also { it.start() }

    private suspend fun TestScope.withActor(h: Harness, block: suspend (ApexCommandActor) -> Unit) {
        val actor = actorFor(h)
        try {
            block(actor)
        } finally {
            actor.stop()
        }
    }

    /** Deliver one frame the actor will parse as [type] -> [obj]. */
    private fun Harness.deliver(type: PumpObject, obj: PumpObjectModel) {
        parseQueue.add(type to obj)
    }

    private fun mockChunk(): PumpObjectModel = object : PumpObjectModel() {}

    @Test
    fun `bolus accept round-trips through the actor`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            val result = async { actor.execute(Bolus(info, dose = 40)) }
            runCurrent()

            assertEquals(1, h.io.sentCommands.size)
            assertTrue(h.io.sentCommands[0] is Bolus)

            h.deliver(PumpObject.CommandResponse, CommandResponse(responseFrame(CommandResponse.Code.Accepted)))
            h.io.emitFromPump(anyFrame())
            runCurrent()

            assertEquals(CommandResponse.Code.Accepted, result.await()?.code)
        }
    }

    @Test
    fun `bolus timeout returns null, and a late reply cannot satisfy the next request`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            val first = async { actor.execute(Bolus(info, dose = 40)) }
            runCurrent()
            advanceTimeBy(ApexCommandActor.COMMAND_RESPONSE_TIMEOUT + 1000)
            runCurrent()
            assertNull(first.await())

            // The reply for the timed-out request arrives late, while the next one is in flight.
            val second = async { actor.execute(Bolus(info, dose = 20)) }
            runCurrent()
            assertEquals(2, h.io.sentCommands.size)

            advanceTimeBy(ApexCommandActor.COMMAND_RESPONSE_TIMEOUT + 1000)
            runCurrent()
            assertNull(second.await())
        }
    }

    @Test
    fun `lost ACK — write recorded but pump never confirms`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            val result = async { actor.execute(Bolus(info, dose = 40)) }
            runCurrent()
            assertEquals(1, h.io.sentCommands.size)   // the pump did receive it

            advanceTimeBy(ApexCommandActor.COMMAND_RESPONSE_TIMEOUT + 1000)
            runCurrent()
            assertNull(result.await())
        }
    }

    @Test
    fun `chunked history accumulates and completes after the debounce window`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            val result = async { actor.fetch(GetValue.Value.BolusHistory) }
            runCurrent()

            val chunkA = mockChunk()
            val chunkB = mockChunk()
            h.deliver(PumpObject.BolusEntry, chunkA)
            h.io.emitFromPump(anyFrame())
            runCurrent()
            advanceTimeBy(100)                       // inside the debounce window
            h.deliver(PumpObject.BolusEntry, chunkB)
            h.io.emitFromPump(anyFrame())
            runCurrent()

            advanceTimeBy(ApexCommandActor.CHUNK_DEBOUNCE_MS + 100)   // pump goes quiet
            runCurrent()

            val list = result.await()
            assertEquals(2, list?.size)
            assertSame(chunkA, list?.get(0))
            assertSame(chunkB, list?.get(1))
        }
    }

    @Test
    fun `empty history marker completes a chunked read as an empty list, not a timeout`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            val result = async { actor.fetch(GetValue.Value.BolusHistory) }
            runCurrent()

            // The pump's "no entries" answer: a single frame flagged as the empty-history marker.
            val marker = anyFrame()
            h.emptyResultFrames.add(marker)
            h.io.emitFromPump(marker)
            runCurrent()

            val list = result.await()
            assertNotNull(list, "empty history must be a success, not a null timeout")
            assertEquals(0, list?.size)
            assertTrue(h.unsolicited.isEmpty(), "the empty marker must not be processed as a real bolus")
        }
    }

    @Test
    fun `heartbeat mid-fetch fires its side effect without disturbing the read`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            val result = async { actor.fetch(GetValue.Value.BolusHistory) }
            runCurrent()

            val beat = Heartbeat()
            h.deliver(PumpObject.Heartbeat, beat)
            h.io.emitFromPump(anyFrame())
            runCurrent()

            val chunk = mockChunk()
            h.deliver(PumpObject.BolusEntry, chunk)
            h.io.emitFromPump(anyFrame())
            runCurrent()
            advanceTimeBy(ApexCommandActor.CHUNK_DEBOUNCE_MS + 100)
            runCurrent()

            assertTrue(h.unsolicited.contains(beat), "heartbeat side effect must still fire")
            assertEquals(1, result.await()?.size, "the heartbeat must not cancel the pending read")
        }
    }

    @Test
    fun `mismatched object type aborts the read instead of waiting out the timeout`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            val result = async { actor.fetch(GetValue.Value.TDDs) }
            runCurrent()

            // Pump answers something entirely unrelated to the TDD read.
            h.deliver(PumpObject.StatusV1, mockChunk())
            h.io.emitFromPump(anyFrame())
            runCurrent()

            assertNull(result.await())
        }
    }

    @Test
    fun `cancel mid-bolus — send failure fails the request instead of waiting out the timeout`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            h.io.sendFailure = IllegalStateException("GATT write failed")
            val result = async { actor.execute(Bolus(info, dose = 40)) }
            runCurrent()

            assertNull(result.await())
            assertEquals(0, h.io.sentCommands.size)
        }
    }

    @Test
    fun `link down short-circuits without sending`() = runTest {
        val h = Harness(linkUp = false)
        withActor(h) { actor ->
            val result = async { actor.fetch(GetValue.Value.StatusV1) }
            runCurrent()

            assertNull(result.await())
            assertEquals(0, h.io.sentCommands.size)
        }
    }

    @Test
    fun `priority lane — CancelBolus overtakes reads still queued behind it`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            // First read is dequeued immediately and occupies the actor; the rest queue up.
            val reads = (1..3).map { async { actor.fetch(GetValue.Value.TDDs) } }
            runCurrent()
            val cancel = async { actor.execute(CancelBolus(info)) }
            runCurrent()

            advanceTimeBy(ApexCommandActor.COMPLEX_VALUE_RESPONSE_TIMEOUT * 5)
            runCurrent()
            reads.forEach { it.await() }
            cancel.await()

            val cancelIndex = h.io.sentCommands.indexOfFirst { it is CancelBolus }
            val lastReadIndex = h.io.sentCommands.indexOfLast { it is GetValue }
            assertTrue(
                cancelIndex in 1 until lastReadIndex,
                "CancelBolus (index $cancelIndex) must overtake reads still queued behind it (last read at $lastReadIndex)"
            )
        }
    }

    @Test
    fun `link drop fails an in-flight command immediately, not after its timeout`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            h.io.setConnected(true)
            runCurrent()
            val result = async { actor.execute(Bolus(info, dose = 40)) }
            runCurrent()
            assertEquals(1, h.io.sentCommands.size)

            // No virtual time passes here: if this only resolved via the 5s timeout, await() below
            // would still be suspended and the test would hang rather than assert.
            h.io.setConnected(false)
            runCurrent()

            assertNull(result.await())
        }
    }

    @Test
    fun `link drop fails an in-flight chunked read immediately`() = runTest {
        val h = Harness()
        withActor(h) { actor ->
            h.io.setConnected(true)
            runCurrent()
            val result = async { actor.fetch(GetValue.Value.TDDs) }
            runCurrent()

            h.io.setConnected(false)
            runCurrent()

            assertNull(result.await())
        }
    }
}
