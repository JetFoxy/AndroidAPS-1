package app.aaps.pump.xindana.connectivity

import app.aaps.pump.xindana.utils.XindanaCrypto
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class CnPacket(
	val opcode: Byte,
	val seq: Byte,
	val conEnd: Byte = 0,
	val payload: ByteArray = byteArrayOf()
) {

	fun encode(): ByteArray {
		val buf = ByteBuffer.allocate(5 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
		buf.put(0xEF.toByte())   // SOP
		buf.put(opcode)
		buf.put(seq)
		buf.put(conEnd)
		buf.put(payload)

		val dataWithoutCrc = buf.array()
		val crc = XindanaCrypto.crc16(dataWithoutCrc, dataWithoutCrc.size)

		val result = ByteArray(dataWithoutCrc.size + 2)
		System.arraycopy(dataWithoutCrc, 0, result, 0, dataWithoutCrc.size)
		System.arraycopy(crc, 0, result, dataWithoutCrc.size, 2)
		return result
	}

	companion object {
		fun decode(data: ByteArray): CnPacket? {
			if (data.size < 7) return null
			if (data[0] != 0xEF.toByte() && data[0] != 0xED.toByte()) return null

			// Verify CRC
			if (data.size < 2) return null
			val crcReceived = byteArrayOf(data[data.size - 2], data[data.size - 1])
			val crcCalculated = XindanaCrypto.crc16(data, data.size - 2)

			if (!crcReceived.contentEquals(crcCalculated)) return null

			val opcode = data[1]
			val seq = data[2]
			val conEnd = data[3]
			val payload = data.sliceArray(4 until data.size - 2)

			return CnPacket(opcode, seq, conEnd, payload)
		}
	}

	override fun equals(other: Any?): Boolean {
		if (this === other) return true
		if (other !is CnPacket) return false
		if (opcode != other.opcode) return false
		if (seq != other.seq) return false
		if (conEnd != other.conEnd) return false
		if (!payload.contentEquals(other.payload)) return false
		return true
	}

	override fun hashCode(): Int {
		var result = opcode.toInt()
		result = 31 * result + seq.toInt()
		result = 31 * result + conEnd.toInt()
		result = 31 * result + payload.contentHashCode()
		return result
	}
}
