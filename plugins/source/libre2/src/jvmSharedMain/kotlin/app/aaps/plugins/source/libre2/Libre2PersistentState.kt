// Derived from JugglucoNG libre2_imp/processing (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

/**
 * The saved sensor state: a 12-byte envelope around a [CONFIGURATION_SIZE] configuration block
 * whose last two bytes are a CRC. All offsets are part of the on-disk format and must not move.
 */
internal object Libre2PersistentState {
    const val STATE_SIZE = 13664
    const val STATE_HEADER_SIZE = 12
    const val CONFIGURATION_SIZE = 0x4e0
    const val STATE_CHECKSUM_OFFSET = 0x4ea
    const val PERSISTED_RESULT_OFFSET = 0x380
    const val PERSISTED_RESULT_SIZE = 0x168
    const val CONFIGURATION_RESULT_OFFSET = PERSISTED_RESULT_OFFSET - STATE_HEADER_SIZE
    const val PROCESSING_FLAGS_OFFSET = 0x193

    const val SKIP_CURRENT_BLEND: Int = 1
    const val PACKET_SAMPLES_ONLY: Int = 2
    const val DELAYED_HISTORY: Int = 4

    val HEADER = byteArrayOf(0x38, 0x78, 0x22, 0x14, 1, 0, 12, 0, 1, 0, 0x20, 5)

    fun readU16(p: ByteArray, offset: Int): Int =
        (p[offset].toInt() and 0xff) or ((p[offset + 1].toInt() and 0xff) shl 8)

    fun readU32(p: ByteArray, offset: Int): Int =
        readU16(p, offset) or (readU16(p, offset + 2) shl 16)

    fun readFloat(p: ByteArray, offset: Int): Float = Float.fromBits(readU32(p, offset))

    fun writeU16(p: ByteArray, offset: Int, value: Int) {
        p[offset] = value.toByte()
        p[offset + 1] = (value ushr 8).toByte()
    }

    /** Reflected 0x8408 CRC, initial 0xffff, followed by bit reversal; no final xor. */
    fun stateCrc(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size): Int {
        var crc = 0xffff
        for (i in 0 until length) {
            crc = crc xor (bytes[offset + i].toInt() and 0xff)
            repeat(8) { crc = (crc ushr 1) xor (if (crc and 1 != 0) 0x8408 else 0) }
        }
        var reflected = 0
        repeat(16) {
            reflected = ((reflected shl 1) or (crc and 1)) and 0xffff
            crc = crc ushr 1
        }
        return reflected
    }

    fun validConfiguration(configuration: ByteArray): Boolean {
        if (configuration.size != CONFIGURATION_SIZE) return false
        return stateCrc(configuration, 0, CONFIGURATION_SIZE - 2) == readU16(configuration, CONFIGURATION_SIZE - 2)
    }

    fun hasStateHeader(state: ByteArray): Boolean {
        if (state.size != STATE_SIZE) return false
        for (i in HEADER.indices) if (state[i] != HEADER[i]) return false
        return true
    }

    fun validState(state: ByteArray): Boolean =
        hasStateHeader(state) &&
            validConfiguration(state.copyOfRange(STATE_HEADER_SIZE, STATE_HEADER_SIZE + CONFIGURATION_SIZE))

    fun updateConfigurationChecksum(configuration: ByteArray) {
        val crc = stateCrc(configuration, 0, CONFIGURATION_SIZE - 2)
        writeU16(configuration, CONFIGURATION_SIZE - 2, crc)
    }

    class PersistedHistory(
        var glucose: Int,
        var quality: Int,
        var minute: Int,
        var filteredGlucose: Float,
    )

    class PersistedResult(
        val minute: Int,
        val glucose: Int,
        val quality: Int,
        val secondaryGlucose: Int,
        val rateHundredths: Int,
        val historyCount: Int,
        val filteredGlucose: Float,
        val filteredSlope: Float,
        val rateQuality: Int,
        val trend: Int,
        val rangeCategory: Int,
        val temperatureTenths: Int,
        val history: List<PersistedHistory>,
    )

    fun readPersistedResult(configuration: ByteArray): PersistedResult {
        val p = configuration
        val base = CONFIGURATION_RESULT_OFFSET
        return PersistedResult(
            minute = readU16(p, base),
            glucose = readU16(p, base + 2),
            quality = readU16(p, base + 4),
            secondaryGlucose = readU16(p, base + 6),
            rateHundredths = readU16(p, base + 8).toShort().toInt(),
            historyCount = readU16(p, base + 10),
            rateQuality = readU16(p, base + 14),
            filteredGlucose = readFloat(p, base + 16),
            filteredSlope = readFloat(p, base + 20),
            trend = readU32(p, base + 32),
            rangeCategory = readU32(p, base + 36),
            temperatureTenths = readU16(p, base + 46),
            history = (0 until 31).map { i ->
                val h = base + 48 + 10 * i
                PersistedHistory(readU16(p, h), readU16(p, h + 2), readU16(p, h + 4), readFloat(p, h + 6))
            },
        )
    }

    fun readPersistedResultFromState(state: ByteArray): PersistedResult =
        readPersistedResult(state.copyOfRange(STATE_HEADER_SIZE, STATE_HEADER_SIZE + CONFIGURATION_SIZE))

    /** Insert the finalized configuration into the existing envelope. */
    fun replaceConfiguration(previous: ByteArray, configuration: ByteArray): ByteArray {
        val out = previous.copyOf()
        configuration.copyInto(out, STATE_HEADER_SIZE)
        return out
    }
}
