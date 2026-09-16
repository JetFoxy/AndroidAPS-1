package app.aaps.pump.xindana.connectivity.commands.device

import app.aaps.pump.xindana.connectivity.CnPacket

class CnTimeInquire(seq: Byte = 0) {

	val packet: CnPacket = CnPacket(
		opcode = 0x4F.toByte(),
		seq = seq,
		conEnd = 0,
		payload = byteArrayOf()
	)

	fun encode(): ByteArray = packet.encode()

	override fun toString(): String = "CnTimeInquire(seq=${packet.seq})"
}
