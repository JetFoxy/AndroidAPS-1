package app.aaps.pump.aaruy.ble

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.aaruy.protocol.AaruyCommands
import app.aaps.pump.aaruy.protocol.AaruyFrame
import app.aaps.pump.aaruy.protocol.AaruyFrameCodec
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/**
 * Protocol session over a connected BLE link.
 *
 * - serializes outbound frames (Android allows one outstanding GATT write, so the next frame is sent
 *   only after [onWritten]);
 * - reassembles inbound notification chunks into whole frames (a frame may be split over MTU-sized
 *   notifications) and emits them on [frames];
 * - owns the per-link sequence counter.
 *
 * It holds no transport specifics: the caller wires [write] to the GATT write characteristic and
 * feeds [onBytes]/[onWritten] from the [app.aaps.core.interfaces.pump.ble.BleTransportListener], which
 * keeps this class unit-testable without Android.
 */
class AaruySession(
    private val aapsLogger: AAPSLogger,
    private val write: (ByteArray) -> Unit
) {

    private val _frames = MutableSharedFlow<AaruyFrame>(extraBufferCapacity = 64)
    /** Decrypted frames received from the pump. */
    val frames: SharedFlow<AaruyFrame> = _frames

    private var seq = 0
    private val pending = ArrayDeque<ByteArray>()
    private var writing = false
    private var buffer = ByteArray(0)

    @Synchronized fun read(opcode: Int) =
        enqueue(AaruyFrameCodec.encode(AaruyCommands.TYPE_READ, opcode, nextSeq()))

    @Synchronized fun write(opcode: Int, payload: ByteArray) =
        enqueue(AaruyFrameCodec.encode(AaruyCommands.TYPE_WRITE, opcode, nextSeq(), payload))

    /** Feed one notification chunk from the transport. Partial/merged frames and leading garbage are handled. */
    @Synchronized
    fun onBytes(data: ByteArray) {
        if (data.isEmpty()) return
        buffer += data
        while (buffer.size >= 3) {
            if (buffer[0] != AaruyFrameCodec.MAGIC) {
                val magic = findMagic()
                if (magic < 0) {
                    buffer = ByteArray(0)
                    return
                }
                buffer = buffer.copyOfRange(magic, buffer.size)
                continue
            }
            val len = (buffer[1].toInt() and 0xFF) or ((buffer[2].toInt() and 0xFF) shl 8)
            if (len <= 0 || buffer.size < 3 + len) return
            val frame = AaruyFrameCodec.decode(buffer.copyOfRange(0, 3 + len))
            if (frame == null) {
                aapsLogger.debug(LTag.PUMPBTCOMM, "Aaruy: undecodable frame, resyncing")
                buffer = buffer.copyOfRange(1, buffer.size)
                continue
            }
            buffer = buffer.copyOfRange(3 + len, buffer.size)
            _frames.tryEmit(frame)
        }
    }

    /** Called from the transport after a write completes; releases the next queued frame. */
    @Synchronized
    fun onWritten() {
        writing = false
        flush()
    }

    /** Link dropped or re-established: discard partial data, the in-flight flag and the sequence counter. */
    @Synchronized
    fun reset() {
        buffer = ByteArray(0)
        pending.clear()
        writing = false
        seq = 0
    }

    @Synchronized
    private fun enqueue(frame: ByteArray) {
        pending.add(frame)
        flush()
    }

    private fun flush() {
        if (writing) return
        val frame = pending.removeFirstOrNull() ?: return
        writing = true
        aapsLogger.debug(LTag.PUMPBTCOMM, "Aaruy tx ${frame.size} B")
        write(frame)
    }

    private fun findMagic(): Int {
        var i = 1
        while (i < buffer.size && buffer[i] != AaruyFrameCodec.MAGIC) i++
        return if (i < buffer.size) i else -1
    }

    private fun nextSeq(): Int = seq.also { seq = (seq + 1) and 0xFFFF }
}
