package app.aaps.pump.xindana.connectivity.commands.pump

import app.aaps.pump.xindana.connectivity.CnPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CnBolusResponse(packet: CnPacket) {

	val sequenceNumber: Byte = packet.seq
	val result: Int
	val otp: Long

	init {
		val buf = ByteBuffer.wrap(packet.payload).order(ByteOrder.LITTLE_ENDIAN)

		result = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 0
		otp = if (buf.remaining() >= 4) buf.int.toLong() and 0xFFFFFFFFL else 0L
	}

	override fun toString(): String = "CnBolusResponse(result=$result, otp=$otp)"
}
