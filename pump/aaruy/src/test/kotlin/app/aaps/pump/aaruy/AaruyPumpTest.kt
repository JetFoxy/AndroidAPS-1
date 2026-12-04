package app.aaps.pump.aaruy

import app.aaps.pump.aaruy.protocol.AaruyCommands
import app.aaps.pump.aaruy.protocol.AaruyFrame
import app.aaps.pump.aaruy.protocol.AaruyPayloads
import app.aaps.pump.aaruy.protocol.AaruyUnits
import app.aaps.shared.tests.AAPSLoggerTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@OptIn(ExperimentalCoroutinesApi::class)
class AaruyPumpTest {

    private val logger = AAPSLoggerTest()
    private val reads = mutableListOf<Int>()
    private val writes = mutableListOf<Pair<Int, ByteArray>>()

    private fun newPump(frames: MutableSharedFlow<AaruyFrame> = MutableSharedFlow(replay = 1), nowMs: Long = 0L): AaruyPump =
        // Unconfined so the frame collector is subscribed before any test frame is emitted.
        AaruyPump(logger, frames, { reads.add(it) }, { op, payload -> writes.add(op to payload) }, CoroutineScope(UnconfinedTestDispatcher()), { nowMs })

    /** A pump whose link replies to every write with [response]. */
    private fun respondingPump(response: AaruyFrame): AaruyPump {
        val frames = MutableSharedFlow<AaruyFrame>(replay = 1)
        return AaruyPump(
            logger, frames, { reads.add(it) },
            { op, payload -> writes.add(op to payload); frames.tryEmit(response) },
            CoroutineScope(UnconfinedTestDispatcher()), { AaruyUnits.TIME_BASE_MS }
        )
    }

    private fun statusFrame() =
        AaruyFrame(AaruyCommands.TYPE_WRITE, AaruyCommands.RESP_CURRENT_STATUS, 0, ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN).putInt(0).putShort(0).put(0).array())

    @Test
    fun `requestStatus asks for the three reads`() = runTest {
        newPump().requestStatus()

        assertEquals(listOf(AaruyCommands.READ_BASIC_PARAM, AaruyCommands.READ_CURRENT_STATUS, AaruyCommands.READ_SERIAL), reads)
    }

    @Test
    fun `syncTime writes seconds since the pump base`() = runTest {
        newPump(nowMs = AaruyUnits.TIME_BASE_MS + 5_000).syncTime()

        assertEquals(AaruyCommands.WRITE_SET_TIME, writes[0].first)
        assertArrayEquals(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(5).array(), writes[0].second)
    }

    @Test
    fun `current status frame updates reservoir, status and time`() = runTest {
        val frames = MutableSharedFlow<AaruyFrame>(replay = 1)
        val p = newPump(frames = frames, nowMs = 12345L)

        val payload = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(1000).putShort(12_500).put(1).put(2).putShort(800).putShort(45).putShort(15)
            .array()
        frames.tryEmit(AaruyFrame(AaruyCommands.TYPE_WRITE, AaruyCommands.RESP_CURRENT_STATUS, 0, payload))

        assertEquals(1, p.runningStatus.value)
        assertEquals(12.5, p.reservoirLevel.value.cU)
        assertEquals(12345L, p.lastDataTime.value)
    }

    @Test
    fun `serial frame updates the serial number`() = runTest {
        val frames = MutableSharedFlow<AaruyFrame>(replay = 1)
        val p = newPump(frames = frames)

        frames.tryEmit(AaruyFrame(AaruyCommands.TYPE_WRITE, AaruyCommands.RESP_SERIAL, 0, ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(4242).array()))

        assertEquals("4242", p.serial.value)
    }

    @Test
    fun `confirm warn is acknowledged`() = runTest {
        val frames = MutableSharedFlow<AaruyFrame>(replay = 1)
        newPump(frames = frames)

        frames.tryEmit(AaruyFrame(AaruyCommands.TYPE_WRITE, AaruyCommands.RESP_CONFIRM_WARN, 0, byteArrayOf(1)))

        assertEquals(AaruyCommands.WRITE_CONFIRM_REPLY, writes[0].first)
    }

    @Test
    fun `bolus writes a bolus frame and succeeds on a status ack`() = runTest {
        val p = respondingPump(statusFrame())

        val result = p.bolus(total = 1.5, immediate = 1.5, delayMinutes = 0)

        assertEquals(AaruyCommandResult.SUCCESS, result)
        assertEquals(AaruyCommands.WRITE_BOLUS, writes[0].first)
        val sent = AaruyPayloads.parseBolus(writes[0].second)
        assertEquals(1500, sent.bolus)
        assertEquals(1500, sent.bolusNow)
    }

    @Test
    fun `extended bolus has no immediate part and carries the duration`() = runTest {
        val p = respondingPump(statusFrame())

        p.extendedBolus(total = 2.0, delayMinutes = 120)

        val sent = AaruyPayloads.parseBolus(writes[0].second)
        assertEquals(2000, sent.bolus)
        assertEquals(0, sent.bolusNow)
        assertEquals(120, sent.bolusDelayTime)
    }

    @Test
    fun `temp basal set and cancel use the temp basal opcode`() = runTest {
        respondingPump(statusFrame()).setTempBasal(rate = 0.8, durationMinutes = 60)
        assertEquals(AaruyCommands.WRITE_TEMP_BASAL, writes[0].first)
        assertEquals(AaruyPayloads.TempBasalSetting(0, 1, 800, 60), AaruyPayloads.parseTempBasal(writes[0].second))

        val p2 = respondingPump(statusFrame())
        p2.cancelTempBasal()
        assertEquals(AaruyPayloads.TempBasalSetting(0, 0, 0, 0), AaruyPayloads.parseTempBasal(writes[1].second))
    }

    @Test
    fun `an error frame rejects the command`() = runTest {
        val p = respondingPump(AaruyFrame(AaruyCommands.TYPE_WRITE, AaruyCommands.RESP_ERROR, 0, byteArrayOf(1, 2)))

        assertEquals(AaruyCommandResult.REJECTED, p.cancelBolus())
    }

    @Test
    fun `a missing ack times out`() = runTest {
        val p = newPump()

        assertEquals(AaruyCommandResult.TIMEOUT, p.command(AaruyCommands.WRITE_BOLUS, byteArrayOf(1, 2, 3), timeoutMs = 1))
    }
}
