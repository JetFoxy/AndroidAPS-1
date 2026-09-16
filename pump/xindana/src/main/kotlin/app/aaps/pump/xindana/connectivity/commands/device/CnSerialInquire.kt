package app.aaps.pump.xindana.connectivity.commands.device

import app.aaps.pump.xindana.connectivity.CnPacket

class CnSerialInquire(seq: Byte = 0) {

	val packet: CnPacket = CnPacket(
		opcode = 0x35.toByte(),
		seq = seq,
		conEnd = 0,
		payload = byteArrayOf(0x00.toByte())  // subtype
	)

	fun encode(): ByteArray = packet.encode()

	override fun toString(): String = "CnSerialInquire(seq=${packet.seq})"
}
