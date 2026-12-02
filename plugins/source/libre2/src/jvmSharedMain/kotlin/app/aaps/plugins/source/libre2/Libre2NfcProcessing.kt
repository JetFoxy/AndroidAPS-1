// Derived from JugglucoNG libre2_imp/processing/nfc_processing.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2DecodedInputsCodec.prepareDecodedInputs
import app.aaps.plugins.source.libre2.Libre2InputWindow.completedHistoryIndex
import app.aaps.plugins.source.libre2.Libre2NumericPipeline.evaluateNumeric
import app.aaps.plugins.source.libre2.Libre2PersistentState.CONFIGURATION_RESULT_OFFSET
import app.aaps.plugins.source.libre2.Libre2PersistentState.CONFIGURATION_SIZE
import app.aaps.plugins.source.libre2.Libre2PersistentState.PERSISTED_RESULT_SIZE
import app.aaps.plugins.source.libre2.Libre2PersistentState.STATE_HEADER_SIZE
import app.aaps.plugins.source.libre2.Libre2PersistentState.STATE_SIZE
import app.aaps.plugins.source.libre2.Libre2PersistentState.readU16
import app.aaps.plugins.source.libre2.Libre2PersistentState.replaceConfiguration
import app.aaps.plugins.source.libre2.Libre2PersistentState.updateConfigurationChecksum
import app.aaps.plugins.source.libre2.Libre2PersistentState.validState
import app.aaps.plugins.source.libre2.Libre2PersistentState.writeU16
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.calculateFactoryCoefficients
import app.aaps.plugins.source.libre2.Libre2ReferenceCache.cacheNewFactoryHistory

internal class Libre2ProcessingResult {
    var accepted = false

    /** JugglucoNG: a BLE frame refused because the sensor is past its wear and the grace. */
    var pastWear = false
    var numeric: Libre2NumericResult? = null
    var state: ByteArray = ByteArray(STATE_SIZE)
}

internal object Libre2NfcProcessing {
    /** A scan carrying the sensor's final readings keeps the old 24-hour recovery window. */
    const val FINAL_SCAN_GRACE_MINUTES = 24 * 60
    fun writeProcessingU32(p: ByteArray, offset: Int, value: Int) {
        writeU16(p, offset, value and 0xffff)
        writeU16(p, offset + 2, (value ushr 16) and 0xffff)
    }

    fun writeProcessingFloat(p: ByteArray, offset: Int, value: Float) {
        writeProcessingU32(p, offset, value.toRawBits())
    }

    fun configurationFromState(state: ByteArray): ByteArray =
        state.copyOfRange(STATE_HEADER_SIZE, STATE_HEADER_SIZE + CONFIGURATION_SIZE)

    fun applyNfcPayload(c: ByteArray, payload: Libre2NfcPayload, algorithmTimestamp: Int): ByteArray {
        val minute = Libre2NfcPayloadCodec.processingMinute(payload.readingAge, payload.trendPointer)
        val raw = Libre2NfcPayloadCodec.rawCache(payload)
        val factory = payload.factory ?: Libre2RecoveredComponents.decodeFactoryMetadata(ByteArray(344))
        writeProcessingU32(c, 4, algorithmTimestamp)
        writeU16(c, 0xe, payload.framAge)
        writeU16(c, 0x10, minute)
        writeU16(c, 0x180, factory.references.upper and 0xffff)
        writeU16(c, 0x182, factory.references.lower and 0xffff)
        val coefficients = calculateFactoryCoefficients(factory.index, readU16(c, 12), factory.correctionCode)
        writeProcessingFloat(c, 0x188, coefficients.offset)
        writeProcessingFloat(c, 0x18c, coefficients.divisor)
        c[0x190] = factory.correctionCode.toByte()
        c[0x191] = factory.averageDelta.toByte()
        c[0x192] = factory.peakDelta.toByte()
        for (i in 0 until 80) writeU16(c, 0x194 + 2 * i, raw.trend[i])
        for (i in 0 until 160) writeU16(c, 0x234 + 2 * i, raw.history[i])
        return c
    }

    fun writeNumericConfiguration(configuration: ByteArray, parameters: Libre2NumericParameters, numeric: Libre2NumericResult) {
        for (i in 0 until 3) writeProcessingFloat(configuration, 0x34 + 4 * i, numeric.reference[i])
        if (!numeric.inputRejected) {
            cacheNewFactoryHistory(
                configuration, numeric.historyGlucose, numeric.historySourceStatus,
                parameters.historyFirstIndex, parameters.historyLastValidIndex,
            )
        }
        val result = CONFIGURATION_RESULT_OFFSET
        configuration.fill(0, result, result + PERSISTED_RESULT_SIZE)
        fun word(offset: Int, value: Int) = writeU16(configuration, result + offset, value and 0xffff)
        word(0, parameters.age)
        word(2, numeric.glucose)
        word(4, numeric.quality)
        word(6, numeric.secondaryGlucose)
        word(8, numeric.rateHundredths)
        word(10, numeric.historyCount)
        if (parameters.isScan) {
            val footerAge = readU16(configuration, 0x184)
            val framAge = readU16(configuration, 0xe)
            if (footerAge != 0 && framAge > footerAge) word(12, framAge - footerAge)
        }
        word(14, numeric.rateQuality)
        writeProcessingFloat(configuration, result + 16, numeric.current.filteredGlucose)
        writeProcessingFloat(configuration, result + 20, numeric.current.filteredRate)
        writeProcessingU32(configuration, result + 24, if (numeric.inputRejected) 1 else 0)
        writeProcessingU32(configuration, result + 32, numeric.arrow)
        writeProcessingU32(configuration, result + 36, numeric.rangeCategory)
        writeProcessingU32(configuration, result + 40, 1)
        word(46, numeric.temperatureTenths)
        val history = numeric.state.history
        for (i in 0 until 31) {
            val entry = if (i < history.size) history[i] else Libre2PersistentState.PersistedHistory(0, 0, 0, 0f)
            val offset = 48 + 10 * i
            word(offset, entry.glucose)
            word(offset + 2, entry.quality)
            word(offset + 4, entry.minute)
            writeProcessingFloat(configuration, result + offset + 6, entry.filteredGlucose)
        }
        updateConfigurationChecksum(configuration)
    }

    /**
     * Active EU decrypted NFC path with an initialized state for this same sensor.
     * [algorithmTimestamp] is the native algorithm's seconds since 2010-01-01.
     */
    fun processActiveNfc(
        fram: ByteArray,
        previous: ByteArray,
        algorithmTimestamp: Int,
        format: Libre2NfcRecordFormat = Libre2NfcRecordFormat.LIBRE2,
    ): Libre2ProcessingResult {
        val out = Libre2ProcessingResult()
        val payload = Libre2NfcPayloadCodec.decode(fram, format)
        if (!validState(previous) || !payload.checksumsValid || !payload.pointersValid || !payload.readable) return out
        var c = configurationFromState(previous)
        c = applyNfcPayload(c, payload, algorithmTimestamp)
        // Final NFC records get the old last-day recovery window; BLE keeps the 12-hour grace.
        val grace = if (payload.finalReadings) FINAL_SCAN_GRACE_MINUTES else Libre2InputWindow.WEAR_GRACE_MINUTES
        val inputs = prepareDecodedInputs(c, true, grace)
        if (inputs.parameters.age < inputs.previous.minute ||
            inputs.parameters.elapsed > inputs.parameters.wearMinutes
        ) {
            return out
        }
        val numeric = evaluateNumeric(inputs.trend, inputs.history, inputs.parameters, inputs.previous)
        out.numeric = numeric
        writeNumericConfiguration(c, inputs.parameters, numeric)
        out.state = replaceConfiguration(previous, c)
        out.accepted = true
        return out
    }
}
