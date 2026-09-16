package app.aaps.pump.xindana.connectivity.commands.device

import app.aaps.pump.xindana.connectivity.CnPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CnBolus(amount: Double, timestamp: Long, seq: Byte = 0) {

	val packet: CnPacket

	init {
		// Bolus amount in 0.01 units (amount * 100)
		val amountInt = (amount * 100).toInt().toShort()
		val buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
		buf.putShort(amountInt)
		buf.putInt((timestamp / 1000).toInt())  // timestamp in seconds

		packet = CnPacket(
			opcode = 0x06.toByte(),
			seq = seq,
			conEnd = 0,
			payload = buf.array()
		)
	}

	fun encode(): ByteArray = packet.encode()

	override fun toString(): String = "CnBolus(seq=${packet.seq})"
}
