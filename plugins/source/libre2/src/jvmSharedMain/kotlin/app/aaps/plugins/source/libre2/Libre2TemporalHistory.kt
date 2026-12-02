// Derived from JugglucoNG libre2_imp/processing/temporal_history.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2PersistentState.PersistedHistory
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.scanCurve
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.MISSING_STATUS
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.TemporalSample
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.projectHistory
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.roundReportedGlucose

internal object Libre2TemporalHistory {
    private val WEIGHTS = floatArrayOf(94f, 94f, 92f)

    /** Three historical projections plus the filtered measurement, then the correction and scan curve. */
    fun projectReportedHistory(history: Array<TemporalSample>, correction: FloatArray): Array<TemporalSample> {
        val values = FloatArray(40)
        val flags = IntArray(40) { MISSING_STATUS }
        for (i in 0 until 32) {
            values[i + 2] = history[i].glucose
            flags[i + 2] = history[i].status
        }
        val out = Array(31) { TemporalSample() }
        for (i in 0 until 31) {
            var sum = 0f
            var weight = 0f
            for (m in 0 until 3) {
                val p = projectHistory(values, flags, i + 2, m)
                if (p.status == 0) {
                    sum += p.glucose * WEIGHTS[m]
                    weight += WEIGHTS[m]
                }
            }
            if (history[i].status == 0) {
                sum += history[i].glucose * 75f
                weight += 75f
            }
            if (weight > 0f) {
                out[i].glucose = scanCurve(sum / weight + correction[i])
                if (out[i].glucose < 0f) out[i].glucose = 0f
                out[i].status = 0
            } else {
                out[i].status = history[i].status or MISSING_STATUS
            }
        }
        return out
    }

    /**
     * Cached entries are reused by timestamp, including nonzero quality codes. 0xffff is missing:
     * scans may fill every slot, streams only the newest.
     */
    class HistoryReportLimits(
        val enabled: Boolean = false,
        val firstElapsed: Long = 0,
        val warmup: Int = 0,
        val wear: Int = 65535,
        val plausibleUntil: Int = 0,
    )

    fun mergeReportedHistory(
        previous: List<PersistedHistory>,
        history: Array<TemporalSample>,
        correction: FloatArray,
        rawFirstIndex: Int,
        outputFirstIndex: Int,
        maximum: Int = 500,
        minimum: Int = 40,
        isScan: Boolean = true,
        outputCount: Int = 31,
        limits: HistoryReportLimits = HistoryReportLimits(),
    ): Array<PersistedHistory> {
        val projected = projectReportedHistory(history, correction)
        val out = Array(31) { i -> PersistedHistory(0, 0xffff, 15 * (outputFirstIndex + i), 0f) }
        for (i in 0 until 31) {
            if (i >= outputCount) continue
            val minute = 15 * (outputFirstIndex + i)
            var reused = false
            for (p in previous) {
                if (p.minute == minute && (p.quality != 0xffff || (!isScan && i + 1 < outputCount))) {
                    out[i] = PersistedHistory(p.glucose, p.quality, p.minute, p.filteredGlucose)
                    reused = true
                    break
                }
            }
            if (reused) continue
            if (!isScan && i + 1 < outputCount) continue
            // A point takes the sample of its own quarter hour; the oldest one may have left the window.
            val index = outputFirstIndex + i
            if (index < rawFirstIndex || index - rawFirstIndex >= projected.size) continue
            val r = projected[index - rawFirstIndex]
            val elapsed = limits.firstElapsed + 15L * i
            if (limits.enabled && (elapsed < limits.warmup || elapsed > limits.wear)) {
                out[i].quality = r.status or MISSING_STATUS
                continue
            }
            // A negative result is raised to 0 upstream, which would store a clipped low; it is no reading.
            if (r.status == 0 && !(r.glucose > 0f)) {
                out[i].quality = MISSING_STATUS
                continue
            }
            if (limits.enabled && elapsed < limits.plausibleUntil && r.status == 0 &&
                (r.glucose < minimum.toFloat() || r.glucose > maximum.toFloat())
            ) {
                out[i].quality = MISSING_STATUS
                continue
            }
            out[i].quality = r.status
            out[i].filteredGlucose = r.glucose
            if (r.status == 0) out[i].glucose = roundReportedGlucose(r.glucose, maximum, minimum)
        }
        return out
    }
}
