// Derived from JugglucoNG libre2_imp/processing (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

internal object Libre2InputWindow {
    /** BLE frames are read for 12 hours past the nominal wear; a final scan gets 24. */
    const val WEAR_GRACE_MINUTES = 12 * 60

    fun processingWearMinutes(nominal: Int, grace: Int = WEAR_GRACE_MINUTES): Int =
        minOf(nominal + grace, 0xffff)

    /** Calibration starts at elapsed minute 10; the configured display warm-up is separate. */
    const val SETTLE_MINUTES = 10

    class Window(val first: Int, val last: Int) {
        fun contains(index: Int): Boolean = first <= last && index >= first && index <= last
    }

    fun eligibleInputWindow(
        history: Boolean,
        latestIndex: Int,
        sensorMinute: Int,
        elapsedMinute: Int,
        wearMinutes: Int,
    ): Window {
        val index = latestIndex.toLong()
        val first: Long
        val last: Long
        if (history) {
            val aligned = elapsedMinute.toLong() - ((sensorMinute + 13) % 15).toLong()
            fun floor15(n: Long): Long = if (n >= 0) n / 15 else -((-n + 14) / 15)
            first = maxOf(0L, index - floor15(aligned - SETTLE_MINUTES))
            val excess = aligned - wearMinutes
            last = index - maxOf(0L, if (excess > 0) (excess + 14) / 15 else 0L)
        } else {
            first = maxOf(0L, index + SETTLE_MINUTES - elapsedMinute)
            last = minOf(index, index + wearMinutes - elapsedMinute)
        }
        if (first > index || last < 0 || first > last) return Window(latestIndex + 1, 0)
        return Window(first.toInt(), last.toInt())
    }

    /**
     * Records are five words each; the fifth is the status. Outside the eligible interval the
     * status is replaced with 0x8000, not OR-ed.
     */
    fun qualifyInputWindow(
        history: Boolean,
        latestIndex: Int,
        maximumIndex: Int,
        records: IntArray,
        sensorMinute: Int,
        elapsedMinute: Int,
        wearMinutes: Int,
    ) {
        val window = eligibleInputWindow(history, latestIndex, sensorMinute, elapsedMinute, wearMinutes)
        for (i in 0..maximumIndex) {
            val status = i * 5 + 4
            if (i > latestIndex || !window.contains(i)) records[status] = 0x8000
        }
    }

    fun completedHistoryIndex(minute: Int): Int = if (minute < 2) 0 else (minute - 2) / 15

    /** Unsigned 32-bit difference, as the native code computes it. */
    fun configurationElapsedMinutes(configuration: ByteArray): Int =
        ((Libre2PersistentState.readU32(configuration, 4) - Libre2PersistentState.readU32(configuration, 0)).toUInt() / 60u).toInt()
}
