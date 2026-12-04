package app.aaps.pump.xindana.connectivity.commands.device

import app.aaps.pump.xindana.connectivity.CnPacket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar

class CnTimeSetting(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, seq: Byte = 0) {

	val packet: CnPacket

	init {
		val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
		buf.put(0x02.toByte())              // subtype for time setting
		buf.put((year - 2000).toByte())     // year offset from 2000
		buf.put(month.toByte())
		buf.put(day.toByte())
		buf.put(hour.toByte())
		buf.put(minute.toByte())
		buf.put(second.toByte())
		buf.put(0x00.toByte())              // padding

		packet = CnPacket(
			opcode = 0x35.toByte(),
			seq = seq,
			conEnd = 0,
			payload = buf.array()
		)
	}

	fun encode(): ByteArray = packet.encode()

	companion object {
		fun fromCurrentTime(seq: Byte = 0): CnTimeSetting {
			val cal = Calendar.getInstance()
			return CnTimeSetting(
				cal.get(Calendar.YEAR),
				cal.get(Calendar.MONTH) + 1,
				cal.get(Calendar.DAY_OF_MONTH),
				cal.get(Calendar.HOUR_OF_DAY),
				cal.get(Calendar.MINUTE),
				cal.get(Calendar.SECOND),
				seq
			)
		}
	}

	override fun toString(): String = "CnTimeSetting(seq=${packet.seq})"
}
