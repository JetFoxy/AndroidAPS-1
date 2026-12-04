package app.aaps.pump.xindana.connectivity.commands.pump

import app.aaps.pump.xindana.connectivity.CnPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CnTimeResponse(packet: CnPacket) {

	val sequenceNumber: Byte = packet.seq
	val year: Int
	val month: Int
	val day: Int
	val hour: Int
	val minute: Int
	val second: Int

	init {
		val buf = ByteBuffer.wrap(packet.payload).order(ByteOrder.LITTLE_ENDIAN)

		year = if (buf.remaining() > 0) (buf.get().toInt() and 0xFF) + 2000 else 2000
		month = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 1
		day = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 1
		hour = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 0
		minute = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 0
		second = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 0
	}

	override fun toString(): String = "CnTimeResponse($year-$month-$day $hour:$minute:$second)"
}
