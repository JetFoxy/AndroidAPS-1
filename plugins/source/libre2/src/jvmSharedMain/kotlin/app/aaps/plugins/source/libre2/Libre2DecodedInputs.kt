// Derived from JugglucoNG libre2_imp/processing/decoded_inputs.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2InputWindow.completedHistoryIndex
import app.aaps.plugins.source.libre2.Libre2InputWindow.configurationElapsedMinutes
import app.aaps.plugins.source.libre2.Libre2InputWindow.processingWearMinutes
import app.aaps.plugins.source.libre2.Libre2InputWindow.qualifyInputWindow
import app.aaps.plugins.source.libre2.Libre2PersistentState.PROCESSING_FLAGS_OFFSET
import app.aaps.plugins.source.libre2.Libre2PersistentState.PersistedHistory
import app.aaps.plugins.source.libre2.Libre2PersistentState.readFloat
import app.aaps.plugins.source.libre2.Libre2PersistentState.readU16
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.CalibrationParameters
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.FactoryCoefficients
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.MISSING_STATUS

internal class Libre2DecodedInputs {
    var parameters = Libre2NumericParameters()
    var previous = Libre2NumericState()
    val trend = IntArray(80)
    val history = IntArray(160)
    var previousHistoryIndex = 0
    var newHistoryCount = 0
}

internal object Libre2DecodedInputsCodec {
    /** Native 0x22fb58 before the numeric core, for chronological processing of an initialized EU configuration. */
    fun prepareDecodedInputs(c: ByteArray, isScan: Boolean, wearGrace: Int = Libre2InputWindow.WEAR_GRACE_MINUTES): Libre2DecodedInputs {
        val out = Libre2DecodedInputs()
        val p = out.parameters
        fun word(offset: Int) = readU16(c, offset)
        p.age = word(0x10)
        p.elapsedMinutes = configurationElapsedMinutes(c)
        p.warmupMinutes = word(0x12)
        p.wearMinutes = processingWearMinutes(word(0x14), wearGrace)
        p.calibration = CalibrationParameters(
            adcUpper = word(0x180).toShort().toInt(),
            adcLower = word(0x182).toShort().toInt(),
            temperatureCoefficientMilli = word(0x1a),
            glucose = FactoryCoefficients(readFloat(c, 0x18c), readFloat(c, 0x188)),
            signalAverageDelta = c[0x191].toInt() and 0xff,
            signalPeakDelta = c[0x192].toInt() and 0xff,
        )
        p.isScan = isScan
        p.featureBits = c[0x30].toInt() and 0xff
        p.low = word(0x16)
        p.high = word(0x18)
        p.maximum = word(0x1c)
        p.minimum = word(0x1e)
        p.blendPreviousCurrent = (c[PROCESSING_FLAGS_OFFSET].toInt() and Libre2PersistentState.SKIP_CURRENT_BLEND) == 0
        p.historyOutputDelayMinutes = if (c[PROCESSING_FLAGS_OFFSET].toInt() and Libre2PersistentState.DELAYED_HISTORY != 0) 2 else 0
        for (i in 0 until 3) p.reference[i] = readFloat(c, 0x34 + 4 * i)
        out.previous.minute = word(0x374)
        out.previous.filteredGlucose = readFloat(c, 0x384)
        out.previous.filteredRate = readFloat(c, 0x388)
        out.previous.rateQuality = word(0x382)
        out.previous.history = (0 until 31).map { i ->
            val h = 0x3a4 + 10 * i
            PersistedHistory(word(h), word(h + 2), word(h + 4), readFloat(c, h + 6))
        }
        p.historyLastValidIndex = completedHistoryIndex(p.age)
        p.historyFirstIndex = maxOf(1, p.age / 15 - 31)
        out.previousHistoryIndex = completedHistoryIndex(out.previous.minute)
        p.newHistoryFirstIndex = maxOf(p.historyFirstIndex, out.previousHistoryIndex + 1)
        p.historySourceOffset = p.newHistoryFirstIndex - p.historyFirstIndex
        out.newHistoryCount = p.historyLastValidIndex - p.newHistoryFirstIndex + 1
        p.currentTrendIndex = minOf(15, if (p.age != 0) p.age - 1 else 0)
        p.currentHistoryIndex = (p.age / 15 - p.historyFirstIndex).coerceIn(0, 31)
        for (i in 0 until 80) out.trend[i] = word(0x194 + 2 * i)
        val sourceFirst = maxOf(1, p.historyLastValidIndex - 31)
        val shift = p.historyFirstIndex - sourceFirst
        for (i in 0 until 32) {
            for (j in 0 until 5) {
                out.history[5 * i + j] = if (i + shift < 32) word(0x234 + 10 * (i + shift) + 2 * j) else 0
            }
            if (i + shift >= 32) out.history[5 * i + 4] = MISSING_STATUS
        }
        val latest = maxOf(0, p.historyLastValidIndex - p.historyFirstIndex)
        if (p.currentHistoryIndex > latest) {
            val offset = 5 * p.currentHistoryIndex
            for (j in 0 until 5) out.history[offset + j] = 0
            out.history[offset + 4] = MISSING_STATUS
        }
        qualifyInputWindow(false, p.currentTrendIndex, 15, out.trend, p.age, p.elapsed, p.wearMinutes)
        qualifyInputWindow(true, latest, 31, out.history, p.age, p.elapsed, p.wearMinutes)
        return out
    }
}
