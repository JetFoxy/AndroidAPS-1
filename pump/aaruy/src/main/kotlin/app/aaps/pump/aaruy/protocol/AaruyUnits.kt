package app.aaps.pump.aaruy.protocol

import kotlin.math.roundToInt

/**
 * Time base and unit encoding used by the AARUY protocol.
 *
 * The pump counts seconds from 2021-01-01 00:00 UTC and every command carries that value as its first
 * `uint32` field. Insulin amounts and basal rates are transmitted as milli-units (`value * 1000`).
 */
object AaruyUnits {

    /** 2021-01-01 00:00:00 UTC, the pump's time origin. */
    const val TIME_BASE_MS = 1_609_430_400_000L

    const val SCALE = 1000.0

    /** Seconds since the pump's time origin. */
    fun secondsSinceBase(nowMs: Long): Int = ((nowMs - TIME_BASE_MS) / 1000).toInt()

    /** Millisecond timestamp back from a pump second counter. */
    fun millisFromSeconds(seconds: Int): Long = TIME_BASE_MS + seconds.toLong() * 1000

    /** Insulin amount / basal rate as a milli-unit `uint16` (0..65535). */
    fun milliUnits(value: Double): Int = ((value * SCALE).roundToInt() and 0xFFFF)

    /** Milli-unit `uint16` back to a double. */
    fun fromMilliUnits(raw: Int): Double = (raw and 0xFFFF) / SCALE

    /** Blood glucose as transmitted (raw value, `< 36` means mmol/l per app convention). */
    fun fromRawBolusStep(raw: Int): Double = (raw and 0xFFFF) / SCALE
}
