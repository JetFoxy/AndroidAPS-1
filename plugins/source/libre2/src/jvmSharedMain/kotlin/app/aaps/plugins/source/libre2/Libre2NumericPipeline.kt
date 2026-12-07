// Derived from JugglucoNG libre2_imp/processing/numeric_pipeline.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2InputWindow.eligibleInputWindow
import app.aaps.plugins.source.libre2.Libre2InputWindow.processingWearMinutes
import app.aaps.plugins.source.libre2.Libre2PersistentState.PersistedHistory
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.ageCorrection
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.calibrateRawRecords
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.earlySignalCorrection
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.lateAgeCorrection
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.scanCurve
import app.aaps.plugins.source.libre2.Libre2ReferenceCache.cacheNewFactoryHistory
import app.aaps.plugins.source.libre2.Libre2ReferenceCache.refreshReferenceAnchors
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.MISSING_FLOAT
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.MISSING_STATUS
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.TemporalSample
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.filterCalibratedHistory
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.referenceGlucose
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.roundReportedGlucose
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.roundUnclippedGlucose
import app.aaps.plugins.source.libre2.Libre2TemporalCurrent.CurrentEstimates
import app.aaps.plugins.source.libre2.Libre2TemporalCurrent.combineCurrentProjections
import app.aaps.plugins.source.libre2.Libre2TemporalCurrent.currentQuality
import app.aaps.plugins.source.libre2.Libre2TemporalCurrent.projectedRangeCategory
import app.aaps.plugins.source.libre2.Libre2TemporalCurrent.trendArrow
import app.aaps.plugins.source.libre2.Libre2TemporalHistory.HistoryReportLimits
import app.aaps.plugins.source.libre2.Libre2TemporalHistory.mergeReportedHistory

internal class Libre2NumericParameters {
    var calibration: Libre2RecoveredComponents.CalibrationParameters? = null
    var age = 0
    var historyFirstIndex = 0
    var historyLastValidIndex = 0
    var newHistoryFirstIndex = 0
    var historySourceOffset = 0
    var currentTrendIndex = 15
    var currentHistoryIndex = 31
    var featureBits = 14
    var isScan = true
    var historyOutputDelayMinutes = 2
    var maximum = 500
    var minimum = 40
    var low = 70
    var high = 240

    /** 0xffffffff keeps the age-based assumption used by the old mature corpus. */
    var elapsedMinutes: Int = -1
    var wearMinutes = 20160
    var warmupMinutes = 60
    var reference = floatArrayOf(MISSING_FLOAT, MISSING_FLOAT, MISSING_FLOAT)
    var blendPreviousCurrent = true

    val elapsed: Int get() = if (elapsedMinutes == -1) age else elapsedMinutes
}

internal class Libre2NumericState {
    var minute = 0
    var filteredGlucose = 0f
    var filteredRate = 0f
    var rateQuality = 0
    var history: List<PersistedHistory> = emptyList()
}

internal class Libre2NumericResult {
    val trendRaw = IntArray(80)
    val historyRaw = IntArray(160)
    val trendTemperature = FloatArray(80)
    val historyTemperature = FloatArray(160)
    val trendGlucose = FloatArray(16)
    val historyGlucose = FloatArray(32)
    val historyCorrection = FloatArray(32)
    val historySourceStatus = IntArray(32)
    var filteredHistory: Array<TemporalSample> = Array(32) { TemporalSample() }
    var reference = FloatArray(3)
    var currentCorrection = 0f
    var current = CurrentEstimates()
    var reportedGlucose = 0f
    var reportedRate = 0f
    var glucose = 0
    var secondaryGlucose = 0
    var historyCount = 0
    var quality = 0
    var rateQuality = 0
    var temperatureTenths = 999
    var inputRejected = false
    var displayRangeValid = false
    var arrow = 0
    var rangeCategory = 0
    var rateHundredths = 0
    var state = Libre2NumericState()
}

internal object Libre2NumericPipeline {
    /**
     * @param trend 80 words: 16 records of five words.
     * @param history 160 words: 32 records of five words.
     */
    fun evaluateNumeric(trend: IntArray, history: IntArray, p: Libre2NumericParameters, previous: Libre2NumericState): Libre2NumericResult {
        val calibration = p.calibration ?: error("parameter calibration is required")
        val r = Libre2NumericResult()
        r.reference = p.reference.copyOf()
        trend.copyInto(r.trendRaw)
        // The newest record keeps its own flags, and its ADC must clear the baseline on its own.
        var currentRecordStatus = trend[5 * p.currentTrendIndex + 4]
        if (!(trend[5 * p.currentTrendIndex].toShort().toFloat() > calibration.adcLower.toFloat())) {
            currentRecordStatus = currentRecordStatus or MISSING_STATUS
        }
        r.historyCount = minOf(31, if (p.historyLastValidIndex > 1) p.historyLastValidIndex - 1 else 0)
        history.copyInto(r.historyRaw)
        calibrateRawRecords(16, 3, r.trendTemperature, r.trendRaw, r.trendGlucose, calibration)
        calibrateRawRecords(32, 1, r.historyTemperature, r.historyRaw, r.historyGlucose, calibration)
        val tq = IntArray(16)
        val hq = IntArray(32)
        for (i in 0 until 16) tq[i] = r.trendRaw[5 * i + 4]
        for (i in 0 until 32) {
            hq[i] = r.historyRaw[5 * i + 4]
            r.historySourceStatus[i] = hq[i]
        }
        val latest = if (p.historyLastValidIndex >= p.historyFirstIndex) p.historyLastValidIndex - p.historyFirstIndex else 0
        // The native code rejected the whole result when history moved more than 10 mg/dL/min;
        // JugglucoNG keeps it, so reject_history_changes is not called.
        val newFirst = if (p.newHistoryFirstIndex != 0) p.newHistoryFirstIndex else p.historyFirstIndex
        r.reference = refreshReferenceAnchors(r.historyGlucose, hq, newFirst, p.historySourceOffset, r.reference)
        val reference = referenceGlucose(r.reference)
        val early = (p.featureBits and 4) != 0
        val late = (p.featureBits and 8) != 0
        var i = 0
        while (i < 32 && p.historyFirstIndex + i <= p.historyLastValidIndex) {
            val index = p.historyFirstIndex + i
            val age = 15 * index
            var correction = if (hq[i] != 0) 0f else earlySignalCorrection(index, reference, r.historyGlucose[i], early)
            correction = ageCorrection(age, early) + correction
            r.historyCorrection[i] = lateAgeCorrection(age, late) + correction
            i++
        }
        var correction = 0f
        if (latest < 32 && hq[latest] == 0) {
            correction = earlySignalCorrection(p.historyLastValidIndex, reference, r.historyGlucose[latest], early)
        }
        correction = ageCorrection(p.age, early) + correction
        r.currentCorrection = lateAgeCorrection(p.age, late) + correction
        r.filteredHistory = filterCalibratedHistory(r.historyGlucose, hq)
        for (j in p.currentHistoryIndex + 1 until 32) {
            r.filteredHistory[j].glucose = 0f
            r.filteredHistory[j].status = MISSING_STATUS
        }
        // A successful historical fit consumes the temporary raw-record error.
        for (j in 0..p.currentHistoryIndex) {
            if (j >= 32) break
            if (r.filteredHistory[j].status == 0) {
                r.historyRaw[5 * j + 4] = 0
            } else {
                r.historyRaw[5 * j + 4] = r.historyRaw[5 * j + 4] or r.filteredHistory[j].status
            }
        }
        val gap = if (previous.minute != 0) ((p.age - previous.minute) and 0xffff) else 0xffff
        r.current = combineCurrentProjections(
            r.trendGlucose, tq, r.filteredHistory,
            p.age, p.currentTrendIndex, p.currentHistoryIndex,
            if (p.blendPreviousCurrent) previous.filteredGlucose else 0f,
            previous.filteredRate, gap, r.currentCorrection, previous.rateQuality,
        )
        val eligible = eligibleInputWindow(true, p.currentHistoryIndex, p.age, p.elapsed, p.wearMinutes)
        val quality = currentQuality(
            r.trendGlucose, tq, r.filteredHistory,
            p.age, p.currentTrendIndex, p.currentHistoryIndex, eligible.last > eligible.first,
        )
        r.quality = 0
        if (!(r.current.filteredGlucose > 0f)) r.quality = r.quality or MISSING_STATUS
        r.quality = r.quality or tq[p.currentTrendIndex] or currentRecordStatus
        if (r.quality == 0 && !(scanCurve(r.current.filteredGlucose) > 0f)) r.quality = r.quality or MISSING_STATUS
        r.rateQuality = quality.rateDisagreement
        for (j in 0 until 3) {
            if (quality.rateStatus[j] != MISSING_STATUS) r.rateQuality = r.rateQuality or quality.rateStatus[j]
        }
        if (eligible.last > eligible.first) r.rateQuality = r.rateQuality or quality.rateStatus[3]
        if (r.quality != 0 || quality.contextStatus != 0) r.rateQuality = MISSING_STATUS
        if (r.rateQuality != 0) {
            r.current.filteredRate = 0f
            r.current.reportedRate = 0f
        }
        if (r.quality != 0) r.current.filteredGlucose = 0f
        r.reportedGlucose = if (r.quality != 0) 0f else scanCurve(r.current.filteredGlucose)
        r.trendRaw[5 * p.currentTrendIndex + 4] = r.trendRaw[5 * p.currentTrendIndex + 4] or r.quality
        r.glucose = if (r.quality != 0) 0 else roundReportedGlucose(r.reportedGlucose, p.maximum, p.minimum)
        r.secondaryGlucose = if (r.quality != 0) 0 else roundUnclippedGlucose(r.reportedGlucose)
        r.reportedRate = r.current.reportedRate
        r.displayRangeValid = r.glucose >= p.minimum && r.glucose <= p.maximum
        if (!r.displayRangeValid) {
            r.reportedRate = 0f
            r.current.reportedRate = 0f
            r.current.filteredRate = 0f
            r.rateQuality = r.rateQuality or MISSING_STATUS
        }
        r.arrow = if (r.displayRangeValid) trendArrow(r.reportedRate) else 0
        r.rangeCategory = if (r.quality != 0) {
            0
        } else {
            projectedRangeCategory(r.reportedGlucose, r.reportedRate, r.glucose, quality.rateDisagreement, p.low, p.high)
        }
        val temperature = r.trendTemperature[p.currentTrendIndex * 5 + 1]
        if (r.quality == 0 && temperature > 0f && temperature < 50f) {
            r.temperatureTenths = Libre2TemporalComponents.lround((temperature * 10f).toDouble()).toInt()
        }
        r.rateHundredths = Libre2TemporalComponents.lround((r.reportedRate * 100f).toDouble()).toInt().toShort().toInt()
        // Nothing before the sensor settles; during the rest of the warm-up only a reading inside the
        // display range, before clipping, counts as glucose.
        val warm = p.elapsed
        val implausibleWarmup = warm < p.warmupMinutes &&
            (r.reportedGlucose < p.minimum.toFloat() || r.reportedGlucose > p.maximum.toFloat())
        if (warm < Libre2InputWindow.SETTLE_MINUTES || implausibleWarmup) {
            r.quality = r.quality or MISSING_STATUS
            r.rateQuality = MISSING_STATUS
            r.glucose = 0
            r.secondaryGlucose = 0
            r.rateHundredths = 0
            r.arrow = 0
            r.rangeCategory = 0
            r.temperatureTenths = 999
            r.displayRangeValid = false
            r.current.filteredGlucose = 0f
            r.current.filteredRate = 0f
        }
        r.state.minute = p.age
        r.state.filteredGlucose = r.current.filteredGlucose
        r.state.filteredRate = r.current.filteredRate
        r.state.rateQuality = r.rateQuality
        val reportedIndex = if (p.historyOutputDelayMinutes == 2) {
            p.historyLastValidIndex
        } else {
            if (p.age < p.historyOutputDelayMinutes) 0 else (p.age - p.historyOutputDelayMinutes) / 15
        }
        val first = if (reportedIndex > 31) reportedIndex - 31 else 1
        val clock = p.elapsed
        val limits = HistoryReportLimits(
            enabled = true,
            firstElapsed = clock.toLong() - p.age + 15L * first,
            warmup = Libre2InputWindow.SETTLE_MINUTES,
            wear = p.wearMinutes,
            plausibleUntil = p.warmupMinutes,
        )
        if (r.historyCount != 0) {
            r.state.history = mergeReportedHistory(
                previous.history, r.filteredHistory, r.historyCorrection,
                p.historyFirstIndex, first, p.maximum, p.minimum, p.isScan, r.historyCount, limits,
            ).toList()
        }
        return r
    }
}
