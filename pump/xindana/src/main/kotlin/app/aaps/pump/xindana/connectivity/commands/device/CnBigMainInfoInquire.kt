package app.aaps.pump.xindana.connectivity.commands.device

import app.aaps.pump.xindana.connectivity.CnPacket

class CnBigMainInfoInquire(seq: Byte = 0) {

	val packet: CnPacket = CnPacket(
		opcode = 0x54.toByte(),
		seq = seq,
		conEnd = 0,
		payload = byteArrayOf()
	)

	fun encode(): ByteArray = packet.encode()

	override fun toString(): String = "CnBigMainInfoInquire(seq=${packet.seq})"
}
