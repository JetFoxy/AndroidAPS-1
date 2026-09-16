package app.aaps.pump.xindana.connectivity.commands.pump

import app.aaps.pump.xindana.connectivity.CnPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CnBigMainInfoResponse(packet: CnPacket) {

	val sequenceNumber: Byte = packet.seq
	val reservoirInsulin: Double
	val batteryPercentage: Int
	val year: Int
	val month: Int
	val day: Int
	val hour: Int
	val minute: Int
	val second: Int

	init {
		val buf = ByteBuffer.wrap(packet.payload).order(ByteOrder.LITTLE_ENDIAN)

		// Parse payload structure (adjust based on actual pump response)
		reservoirInsulin = if (buf.remaining() > 0) buf.short.toDouble() / 100 else 0.0
		batteryPercentage = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 0

		year = if (buf.remaining() > 0) (buf.get().toInt() and 0xFF) + 2000 else 2000
		month = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 1
		day = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 1
		hour = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 0
		minute = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 0
		second = if (buf.remaining() > 0) buf.get().toInt() and 0xFF else 0
	}

	override fun toString(): String =
		"CnBigMainInfoResponse(insulin=$reservoirInsulin, battery=$batteryPercentage%, time=$year-$month-$day $hour:$minute:$second)"
}
