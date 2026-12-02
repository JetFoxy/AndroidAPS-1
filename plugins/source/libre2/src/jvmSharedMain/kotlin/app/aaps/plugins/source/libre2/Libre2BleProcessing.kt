// Derived from JugglucoNG libre2_imp/processing/ble_processing.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2DecodedInputsCodec.prepareDecodedInputs
import app.aaps.plugins.source.libre2.Libre2InputWindow.completedHistoryIndex
import app.aaps.plugins.source.libre2.Libre2NfcProcessing.configurationFromState
import app.aaps.plugins.source.libre2.Libre2NfcProcessing.writeNumericConfiguration
import app.aaps.plugins.source.libre2.Libre2NfcProcessing.writeProcessingU32
import app.aaps.plugins.source.libre2.Libre2NumericPipeline.evaluateNumeric
import app.aaps.plugins.source.libre2.Libre2PersistentState.PROCESSING_FLAGS_OFFSET
import app.aaps.plugins.source.libre2.Libre2PersistentState.STATE_SIZE
import app.aaps.plugins.source.libre2.Libre2PersistentState.hasStateHeader
import app.aaps.plugins.source.libre2.Libre2PersistentState.readU16
import app.aaps.plugins.source.libre2.Libre2PersistentState.readU32
import app.aaps.plugins.source.libre2.Libre2PersistentState.replaceConfiguration
import app.aaps.plugins.source.libre2.Libre2PersistentState.stateCrc
import app.aaps.plugins.source.libre2.Libre2PersistentState.validConfiguration
import app.aaps.plugins.source.libre2.Libre2PersistentState.writeU16
import app.aaps.plugins.source.libre2.Libre2PatchProfile.classicPayloadCipher

internal object Libre2BleProcessing {
    fun unpackBleRecord(bits: Int, thermistor: Int): IntArray {
        val adc = bits and 0x3fff
        val temperature = (bits ushr 14) and 0xfff
        // A minute without ADC keeps 0x8000 next to the sensor's code.
        if (adc == 0) return intArrayOf(0, 0, 0, 0, 0x8000 or temperature)
        val delta = (bits ushr 26) and 31
        return intArrayOf(
            adc, temperature, 0,
            (thermistor + if ((bits ushr 31) and 1 != 0) -delta else delta) and 0xffff, 0,
        )
    }

    /**
     * Merge the seven sparse trend and three historical BLE records by sensor minute. The prior
     * cache's unused tail is preserved, including its initial 0x8000 records.
     */
    fun applyBlePayload(c: ByteArray, plain: ByteArray, algorithmTimestamp: Int): ByteArray {
        val minute = readU16(plain, 40)
        val oldMinute = readU16(c, 0x10)
        val nt = minOf(minute, 16)
        val tf = if (minute < 16) 1 else minute - 15
        val oldTf = if (oldMinute < 16) 1 else oldMinute - 15
        val last = completedHistoryIndex(minute)
        val oldLast = completedHistoryIndex(oldMinute)
        val nh = minOf(last, 32)
        val hf = maxOf(1, last - 31)
        val oldHf = maxOf(1, oldLast - 31)
        val trend = IntArray(80)
        val history = IntArray(160)
        val reuseCache = (c[PROCESSING_FLAGS_OFFSET].toInt() and Libre2PersistentState.PACKET_SAMPLES_ONLY) == 0

        fun merge(out: IntArray, n: Int, oldN: Int, first: Int, oldFirst: Int, offset: Int) {
            for (i in 0 until n) {
                val source = first + i - oldFirst
                if (reuseCache && source >= 0 && source < oldN) {
                    for (j in 0 until 5) out[5 * i + j] = readU16(c, offset + 10 * source + 2 * j)
                } else {
                    out[5 * i + 4] = Libre2TemporalComponents.MISSING_STATUS
                }
            }
        }
        merge(trend, 16, 16, tf, oldTf, 0x194)
        merge(history, 32, 32, hf, oldHf, 0x234)

        val lags = intArrayOf(0, 2, 4, 6, 7, 12, 15)
        val thermistor = readU16(c, 0x186)
        for (i in 0 until 10) {
            val record = unpackBleRecord(readU32(plain, 4 * i), thermistor)
            val index = if (i < 7) minute - lags[i] - tf else last - (i - 7) - hf
            if (index >= 0 && index < (if (i < 7) nt else nh)) {
                val out = if (i < 7) trend else history
                for (j in 0 until 5) out[5 * index + j] = record[j]
            }
        }
        writeProcessingU32(c, 4, algorithmTimestamp)
        writeU16(c, 0xe, minute)
        writeU16(c, 0x10, minute)
        for (i in 0 until 80) writeU16(c, 0x194 + 2 * i, trend[i])
        for (i in 0 until 160) writeU16(c, 0x234 + 2 * i, history[i])
        return c
    }

    /**
     * Advance the portable calibration block. Invalid input leaves it unchanged.
     * @param pastWear receives true when the sensor's own counter also says past the wear.
     */
    fun calibrateBlePayload(
        configuration: ByteArray,
        plain: ByteArray,
        algorithmTimestamp: Int,
        numericOut: (Libre2NumericResult) -> Unit,
        pastWearOut: ((Boolean) -> Unit)? = null,
    ): Boolean {
        if (!validConfiguration(configuration) || stateCrc(plain, 0, 42) != readU16(plain, 42)) return false
        val next = applyBlePayload(configuration, plain, algorithmTimestamp)
        next[PROCESSING_FLAGS_OFFSET] = (next[PROCESSING_FLAGS_OFFSET].toInt() or Libre2PersistentState.DELAYED_HISTORY).toByte()
        val inputs = prepareDecodedInputs(next, false)
        if (inputs.parameters.age < inputs.previous.minute) return false
        if (inputs.parameters.elapsed > inputs.parameters.wearMinutes) {
            // Elapsed is the phone's clock, which can be wrong; the sensor's own counter must agree.
            pastWearOut?.invoke(inputs.parameters.age > readU16(configuration, 0x14))
            return false
        }
        val numeric = evaluateNumeric(inputs.trend, inputs.history, inputs.parameters, inputs.previous)
        numericOut(numeric)
        writeNumericConfiguration(next, inputs.parameters, numeric)
        next.copyInto(configuration)
        return true
    }

    fun processActiveBlePayload(
        plain: ByteArray,
        previous: ByteArray,
        algorithmTimestamp: Int,
    ): Libre2ProcessingResult {
        val out = Libre2ProcessingResult()
        if (!hasStateHeader(previous)) return out
        val configuration = configurationFromState(previous)
        if (!calibrateBlePayload(configuration, plain, algorithmTimestamp, { out.numeric = it }, { out.pastWear = it })) return out
        out.state = replaceConfiguration(previous, configuration)
        out.accepted = true
        return out
    }

    fun processActiveBlePlain(packet: ByteArray, previous: ByteArray, algorithmTimestamp: Int): Libre2ProcessingResult =
        processActiveBlePayload(packet.copyOfRange(2, 46), previous, algorithmTimestamp)

    fun processActiveBleEu(
        uid: ByteArray,
        info: ByteArray,
        packet: ByteArray,
        previous: ByteArray,
        algorithmTimestamp: Int,
    ): Libre2ProcessingResult {
        if (!classicPayloadCipher(info[2].toInt() and 0xff)) return Libre2ProcessingResult()
        val plain = Libre2EuCrypto.decryptBleEu(uid, packet)
        if (!plain.valid) return Libre2ProcessingResult()
        return processActiveBlePayload(plain.bytes, previous, algorithmTimestamp)
    }

    fun processEncryptedNfcEu(
        uid: ByteArray,
        info: ByteArray,
        encrypted: ByteArray,
        previous: ByteArray,
        algorithmTimestamp: Int,
    ): Libre2ProcessingResult {
        val plain = Libre2EuCrypto.decryptNfcEu(uid, info, encrypted)
        if (!plain.valid) return Libre2ProcessingResult()
        return Libre2NfcProcessing.processActiveNfc(plain.bytes, previous, algorithmTimestamp)
    }

    /** Exposed so the driver can build an empty state array of the right size. */
    val emptyState: ByteArray get() = ByteArray(STATE_SIZE)
}
