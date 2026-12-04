package app.aaps.pump.xindana.connectivity.commands.pump

import app.aaps.pump.xindana.connectivity.CnPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CnTbrResponse(packet: CnPacket) {

	val sequenceNumber: Byte = packet.seq
	val result: Int
	val remainingMinutes: Int

	init {
		val buf = ByteBuffer.wrap(packet.payload).order(ByteOrder.LITTLE_ENDIAN)

		result = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 0
		remainingMinutes = if (buf.remaining() >= 2) buf.short.toInt() else 0
	}

	override fun toString(): String = "CnTbrResponse(result=$result, remainingMinutes=$remainingMinutes)"
}
