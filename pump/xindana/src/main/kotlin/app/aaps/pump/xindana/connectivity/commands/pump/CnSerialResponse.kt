package app.aaps.pump.xindana.connectivity.commands.pump

import app.aaps.pump.xindana.connectivity.CnPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CnSerialResponse(packet: CnPacket) {

	val sequenceNumber: Byte = packet.seq
	val serialNumber: String
	val fwVersion: String

	init {
		val buf = ByteBuffer.wrap(packet.payload).order(ByteOrder.LITTLE_ENDIAN)

		// Serial number is typically first bytes as ASCII string
		val serialBytes = ByteArray(minOf(10, buf.remaining()))
		buf.get(serialBytes)
		serialNumber = serialBytes.takeWhile { it.toInt() != 0 }.toByteArray().decodeToString()

		// FW version from remaining bytes
		fwVersion = if (buf.remaining() > 0) {
			val verBytes = ByteArray(minOf(4, buf.remaining()))
			buf.get(verBytes)
			"${verBytes[0]}.${verBytes[1]}.${verBytes[2]}"
		} else "0.0.0"
	}

	override fun toString(): String = "CnSerialResponse(serial=$serialNumber, fw=$fwVersion)"
}
