package app.aaps.pump.aaruy.ble

import app.aaps.pump.aaruy.protocol.AaruyCommands
import app.aaps.pump.aaruy.protocol.AaruyFrame
import app.aaps.pump.aaruy.protocol.AaruyFrameCodec
import app.aaps.pump.aaruy.protocol.AaruyPayloads
import app.aaps.shared.tests.AAPSLoggerTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AaruySessionTest {

    private val logger = AAPSLoggerTest()

    @Test
    fun `writes are serialized until onWritten`() {
        val written = mutableListOf<ByteArray>()
        val session = AaruySession(logger) { written.add(it) }

        session.read(AaruyCommands.READ_CURRENT_STATUS)
        session.read(AaruyCommands.READ_BASIC_PARAM)
        assertEquals(1, written.size, "second frame must wait for onWritten")

        val first = AaruyFrameCodec.decode(written[0])!!
        assertEquals(0, first.seq)

        session.onWritten()
        assertEquals(2, written.size)
        assertEquals(1, AaruyFrameCodec.decode(written[1])!!.seq)
    }

    @Test
    fun `write frame carries payload and next seq`() {
        val written = mutableListOf<ByteArray>()
        val session = AaruySession(logger) { written.add(it) }
        val payload = AaruyPayloads.buildSingleByte(1)

        session.read(0)
        session.write(AaruyCommands.WRITE_TEMP_BASAL, payload)

        assertEquals(1, written.size)
        session.onWritten()
        val frame = AaruyFrameCodec.decode(written[1])!!
        assertEquals(AaruyCommands.TYPE_WRITE, frame.type)
        assertEquals(AaruyCommands.WRITE_TEMP_BASAL, frame.opcode)
        assertEquals(1, frame.seq)
        assertArrayEquals(payload, frame.payload)
    }

    @Test
    fun `inbound frame split over chunks is reassembled`() = runTest {
        val session = AaruySession(logger) {}
        val frames = collect(session)
        val wire = AaruyFrameCodec.encode(AaruyCommands.TYPE_WRITE, 6, seq = 42, payload = ByteArray(20) { it.toByte() })

        session.onBytes(wire.copyOfRange(0, 5))
        assertEquals(0, frames.size, "partial frame must not be emitted")
        session.onBytes(wire.copyOfRange(5, wire.size))

        assertEquals(1, frames.size)
        assertEquals(6, frames[0].opcode)
        assertEquals(42, frames[0].seq)
        assertEquals(20, frames[0].payload.size)
    }

    @Test
    fun `multiple frames in one chunk are split`() = runTest {
        val session = AaruySession(logger) {}
        val frames = collect(session)
        val a = AaruyFrameCodec.encode(AaruyCommands.TYPE_WRITE, 12, seq = 1, payload = byteArrayOf(1, 2))
        val b = AaruyFrameCodec.encode(AaruyCommands.TYPE_WRITE, 15, seq = 2, payload = byteArrayOf(3))

        session.onBytes(a + b)

        assertEquals(2, frames.size)
        assertEquals(12, frames[0].opcode)
        assertEquals(15, frames[1].opcode)
    }

    @Test
    fun `leading garbage is skipped`() = runTest {
        val session = AaruySession(logger) {}
        val frames = collect(session)
        val wire = AaruyFrameCodec.encode(AaruyCommands.TYPE_READ, 6, seq = 7)

        session.onBytes(byteArrayOf(0x00, 0x11, 0x22) + wire)

        assertEquals(1, frames.size)
        assertEquals(6, frames[0].opcode)
        assertEquals(7, frames[0].seq)
    }

    @Test
    fun `reset drops partial data and restarts seq`() = runTest {
        val written = mutableListOf<ByteArray>()
        val session = AaruySession(logger) { written.add(it) }
        val frames = collect(session)
        val wire = AaruyFrameCodec.encode(AaruyCommands.TYPE_READ, 6, seq = 9)

        session.onBytes(wire.copyOfRange(0, 4))
        session.reset()
        session.onBytes(wire)
        assertEquals(1, frames.size)

        session.read(0)
        assertEquals(0, AaruyFrameCodec.decode(written[0])!!.seq)
    }

    private fun TestScope.collect(session: AaruySession): MutableList<AaruyFrame> {
        val frames = mutableListOf<AaruyFrame>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { session.frames.collect { frames.add(it) } }
        return frames
    }
}
