package app.aaps.pump.xindana.connectivity.commands.device

import app.aaps.pump.xindana.connectivity.CnPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CnTempBasal(ratePercent: Double, durationMinutes: Int, seq: Byte = 0) {

	val packet: CnPacket

	init {
		val buf = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
		buf.put(0x0A.toByte())              // subtype for TBR
		buf.put(1.toByte())                 // status (1 = active)
		buf.putShort(durationMinutes.toShort())
		buf.put((ratePercent.toInt()).toByte())

		packet = CnPacket(
			opcode = 0x35.toByte(),
			seq = seq,
			conEnd = 0,
			payload = buf.array()
		)
	}

	fun encode(): ByteArray = packet.encode()

	override fun toString(): String = "CnTempBasal(seq=${packet.seq})"
}
