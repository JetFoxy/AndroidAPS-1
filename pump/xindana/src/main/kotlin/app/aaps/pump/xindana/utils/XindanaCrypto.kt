package app.aaps.pump.xindana.utils

object XindanaCrypto {
	fun crc16(data: ByteArray, length: Int = data.size): ByteArray {
		var crc = 0xFFFF
		for (i in 0 until length) {
			val byte = data[i].toInt() and 0xFF
			crc = crc xor byte
			for (j in 0 until 8) {
				if ((crc and 1) != 0) {
					crc = (crc shr 1) xor 0xA001
				} else {
					crc = crc shr 1
				}
			}
		}
		return byteArrayOf((crc and 0xFF).toByte(), (crc shr 8).toByte())
	}
}
