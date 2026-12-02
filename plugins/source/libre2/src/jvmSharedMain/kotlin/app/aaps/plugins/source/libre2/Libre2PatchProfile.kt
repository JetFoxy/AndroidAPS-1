// Derived from JugglucoNG libre2_imp/processing (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

internal object Libre2PatchProfile {
    const val MINUTES_PER_DAY = 24 * 60
    const val LIBRE_WEAR_MINUTES = 14 * MINUTES_PER_DAY
    const val LIBRE_PLUS_WEAR_MINUTES = 15 * MINUTES_PER_DAY

    /** 1 for the first generation, 2 for Gen2, 0 for an unknown patch type. */
    fun securityGeneration(type: Int): Int = when (type ushr 4) {
        3 -> if ((type and 15) < 9) 1 else 2
        7 -> if ((type and 15) < 4) 1 else 2
        else -> 0
    }

    fun encryptedScanOnly(type: Int): Boolean = type in 3..15

    fun classicPayloadCipher(type: Int): Boolean =
        (type in 0x30..0x38) || (type in 0x70..0x78)

    fun nominalWearMinutes(type: Int): Int = when (type) {
        4, 0x31, 0x36, 0x3a, 0x71, 0x7a -> LIBRE_PLUS_WEAR_MINUTES
        6, 0x32, 0x37, 0x3b, 0x72, 0x7b -> 21 * MINUTES_PER_DAY
        0x33 -> 30 * MINUTES_PER_DAY
        5, 0x34, 0x38, 0x3c, 0x74, 0x7c -> 10 * MINUTES_PER_DAY
        else -> LIBRE_WEAR_MINUTES
    }

    class PatchMetadata(
        val family: Int,
        val activationCommand: Int,
        val warmupMinutes: Int,
        val wearMinutes: Int,
    )

    fun patchMetadata(info: ByteArray): PatchMetadata? {
        if (info.size != 6) return null
        val type = info[2].toInt() and 0xff
        val family = type ushr 4
        val signedActivation = encryptedScanOnly(type) || classicPayloadCipher(type)
        return PatchMetadata(
            family = if (family == 3 || family == 7) family else 0,
            activationCommand = if (signedActivation) 0xa1 else 0xa0,
            warmupMinutes = 60,
            wearMinutes = nominalWearMinutes(type),
        )
    }
}
