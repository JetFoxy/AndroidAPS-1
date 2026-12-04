package app.aaps.pump.apex.connectivity

import app.aaps.pump.apex.connectivity.commands.device.Bolus
import app.aaps.pump.apex.connectivity.commands.pump.CommandResponse
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpObject
import app.aaps.pump.apex.connectivity.commands.pump.Version
import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import app.aaps.shared.tests.TestBase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Proves out [FakeApexBluetoothIO] against the six scenarios doc/APEX_CONCURRENCY_REWRITE_PLAN.md's
 * Test strategy section requires before Phase 2 (the command actor) can start: bolus accept, bolus
 * timeout, lost ACK, chunked history, reconnect mid-command, cancel mid-bolus. There is no actor to
 * drive yet — these tests exercise the fake's own contract in isolation, so Phase 2 can later point
 * the same scenarios at the real actor without re-deriving the harness.
 */
class FakeApexBluetoothIOTest : TestBase() {

    private val info = object : ApexDeviceInfo {
        override var serialNumber = "12345678"
        override val version: Version? = null
    }

    private fun pumpCommand(vararg bytes: UByte) = PumpCommand(bytes.toUByteArray().toByteArray())

    @Test
    fun `bolus accept round-trips through send and incoming`() = runTest {
        val io = FakeApexBluetoothIO()
        io.send(Bolus(info, dose = 40))
        assertEquals(1, io.sentCommands.size)
        assertTrue(io.sentCommands[0] is Bolus)

        val response = pumpCommand(0xaau, 0x0au, 0x00u, 0xa1u, 0xa0u, 0xaau, 0x0cu, 0x00u, 0xdau, 0xf5u)
        io.emitFromPump(response)
        val received = io.incoming.first()
        val decoded = CommandResponse(received)
        assertEquals(CommandResponse.Code.StandardBolusProgress, decoded.code)
    }

    @Test
    fun `bolus timeout — no response ever arrives`() = runTest {
        val io = FakeApexBluetoothIO()
        io.send(Bolus(info, dose = 40))

        // Virtual time: this "waits" 30s instantly under runTest, nothing is ever emitted.
        val result = withTimeoutOrNull(30_000) { io.incoming.first() }
        assertNull(result)
    }

    @Test
    fun `lost ACK — send succeeds but pump never confirms`() = runTest {
        val io = FakeApexBluetoothIO()
        io.send(Bolus(info, dose = 40))
        assertEquals(1, io.sentCommands.size)

        // Distinguishing case from the bolus-timeout test: the write itself was recorded (the
        // pump physically received the command) but no CommandResponse ever follows — this is
        // the "flag stuck non-null" shape bug_apex_inprogressbolus_stuck / the 2026-07-30
        // lost-ACK bug are about, per Phase 3's design notes.
        val result = withTimeoutOrNull(122_000) { io.incoming.first() }
        assertNull(result)
    }

    @Test
    fun `chunked history — trailing frames arrive as separate incoming emissions, in order`() = runTest {
        val io = FakeApexBluetoothIO()
        val first = pumpCommand(0xaau, 0x0au, 0x00u, 0xa1u, 0xa0u, 0xaau, 0x0cu, 0x00u, 0xdau, 0xf5u)
        val second = pumpCommand(0xaau, 0x0au, 0x00u, 0xa1u, 0xa0u, 0xaau, 0x0cu, 0x01u, 0xdbu, 0xf5u)
        io.emitFromPump(first)
        io.emitFromPump(second)

        val received = io.incoming.take(2).toList()
        assertSame(first, received[0])
        assertSame(second, received[1])
    }

    @Test
    fun `reconnect mid-command — connected flow reflects the drop`() = runTest {
        val io = FakeApexBluetoothIO()
        io.send(Bolus(info, dose = 40))
        io.setConnected(false)
        assertEquals(false, io.connected.first())
    }

    @Test
    fun `cancel mid-bolus — send failure propagates instead of being swallowed`() = runTest {
        val io = FakeApexBluetoothIO()
        val boom = IllegalStateException("GATT write failed")
        io.sendFailure = boom

        val thrown = runCatching { io.send(Bolus(info, dose = 40)) }.exceptionOrNull()
        assertSame(boom, thrown)
        assertEquals(0, io.sentCommands.size)

        // Failure is consumed once — the retry that follows a cancel should succeed normally.
        io.send(Bolus(info, dose = 40))
        assertEquals(1, io.sentCommands.size)
    }
}
