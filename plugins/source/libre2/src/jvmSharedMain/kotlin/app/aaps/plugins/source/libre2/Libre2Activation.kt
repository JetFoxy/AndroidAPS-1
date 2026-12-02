// Derived from JugglucoNG libre2_imp/processing/activation.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2EuCrypto.decryptNfcEu
import app.aaps.plugins.source.libre2.Libre2FactoryActivation.deriveFactoryActivation
import app.aaps.plugins.source.libre2.Libre2NfcProcessing.writeProcessingFloat
import app.aaps.plugins.source.libre2.Libre2NfcProcessing.writeProcessingU32
import app.aaps.plugins.source.libre2.Libre2PersistentState.CONFIGURATION_SIZE
import app.aaps.plugins.source.libre2.Libre2PersistentState.PROCESSING_FLAGS_OFFSET
import app.aaps.plugins.source.libre2.Libre2PersistentState.STATE_CHECKSUM_OFFSET
import app.aaps.plugins.source.libre2.Libre2PersistentState.STATE_HEADER_SIZE
import app.aaps.plugins.source.libre2.Libre2PersistentState.STATE_SIZE
import app.aaps.plugins.source.libre2.Libre2PersistentState.readU16
import app.aaps.plugins.source.libre2.Libre2PersistentState.stateCrc
import app.aaps.plugins.source.libre2.Libre2PersistentState.validState
import app.aaps.plugins.source.libre2.Libre2PersistentState.writeU16
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.FactoryMetadata
import app.aaps.plugins.source.libre2.Libre2RecoveredComponents.decodeFactoryMetadata
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.MISSING_FLOAT
import app.aaps.plugins.source.libre2.Libre2TemporalComponents.MISSING_STATUS

internal object Libre2Activation {
    class ActivationOptions(
        val warmupMinutes: Int = 60,
        val low: Int = 70,
        val high: Int = 240,
        val featureBits: Int = 14,
        var wearMinutes: Int = Libre2PatchProfile.LIBRE_WEAR_MINUTES,
    )

    class InitialStateResult(val accepted: Boolean, val state: ByteArray)

    class ActivationCompletion(val accepted: Boolean, val state: ByteArray)

    class EuActivationPlan(
        val accepted: Boolean,
        val command: Int,
        val payload: ByteArray,
        val initialState: ByteArray,
    )

    class EuBootstrapResult(val accepted: Boolean, val state: ByteArray, val start: Long, val end: Long)

    /** Native NFC timestamp conversion; the double order and floor(x + 0.5) are preserved. */
    fun sensorElapsedSecondsEu(minute: Int, clockWord: Int, wearMinutes: Int = Libre2PatchProfile.LIBRE_WEAR_MINUTES): Long {
        if (clockWord == 0) return 0
        var clockDays = 14.5
        when (wearMinutes) {
            10 * Libre2PatchProfile.MINUTES_PER_DAY -> clockDays = 10.36
            Libre2PatchProfile.LIBRE_PLUS_WEAR_MINUTES -> clockDays = 15.54
            21 * Libre2PatchProfile.MINUTES_PER_DAY -> clockDays = 21.75
            30 * Libre2PatchProfile.MINUTES_PER_DAY -> clockDays = 31.07
        }
        var scale = clockDays * 24.0
        scale *= 60.0
        scale /= clockWord.toDouble()
        var elapsed = minute.toDouble() * scale
        elapsed *= 1.0075
        elapsed *= 60.0
        return Math.floor(elapsed + 0.5).toLong()
    }

    /** The footer carries the factory type used by the native clock conversion. */
    fun estimateActivationStartEu(fram: ByteArray, now: Long): Long {
        val wear = Libre2PatchProfile.nominalWearMinutes(fram[0x142].toInt() and 0xff)
        return now - sensorElapsedSecondsEu(readU16(fram, 0x13c), readU16(fram, 0x146), wear)
    }

    /** Current EU profile, including Juggluco's disabled non-actionable checks. */
    fun makeInitialStateEu(fram: ByteArray, options: ActivationOptions = ActivationOptions()): InitialStateResult {
        val p = Libre2NfcPayloadCodec.decode(fram)
        if (!p.checksumsValid || !p.pointersValid) return InitialStateResult(false, ByteArray(STATE_SIZE))
        val factory = p.factory ?: decodeFactoryMetadata(fram)
        val state = ByteArray(STATE_SIZE)
        Libre2PersistentState.HEADER.copyInto(state, 0)
        val c = state.copyOfRange(STATE_HEADER_SIZE, STATE_HEADER_SIZE + CONFIGURATION_SIZE)
        fun word(offset: Int, v: Int) = writeU16(c, offset, v)
        writeProcessingU32(c, 8, 10368)
        word(12, factory.factoryDay)
        word(0x12, options.warmupMinutes)
        word(0x14, options.wearMinutes)
        word(0x16, options.low)
        word(0x18, options.high)
        word(0x1a, 1045)
        word(0x1c, 500)
        word(0x1e, 40)
        word(0x26, 500)
        word(0x28, 70)
        word(0x2a, 20)
        word(0x2c, -20)
        c[0x30] = options.featureBits.toByte()
        for (i in 0 until 3) writeProcessingFloat(c, 0x34 + 4 * i, MISSING_FLOAT)
        for (i in 0 until 320) c[0x40 + i] = 0xff.toByte()
        word(0x180, factory.references.upper)
        word(0x182, factory.references.lower)
        word(0x184, readU16(fram, 0x146))
        word(0x186, factory.references.temperatureReference)
        word(0x188, factory.index)
        c[0x190] = factory.correctionCode.toByte()
        c[0x191] = factory.averageDelta.toByte()
        c[0x192] = factory.peakDelta.toByte()
        c[PROCESSING_FLAGS_OFFSET] = Libre2PersistentState.DELAYED_HISTORY.toByte()
        for (i in 0 until 48) word(0x194 + 10 * i + 8, MISSING_STATUS)
        for (i in 0 until 31) {
            word(0x3a4 + 10 * i + 2, 0xffff)
            word(0x3a4 + 10 * i + 4, 15 * (i + 1))
        }
        c.copyInto(state, STATE_HEADER_SIZE)
        val crc = stateCrc(state, STATE_HEADER_SIZE, CONFIGURATION_SIZE - 2)
        writeU16(state, STATE_CHECKSUM_OFFSET, crc)
        return InitialStateResult(true, state)
    }

    /** Native activationComplete's state transition. [day] is days since 2013-01-01. */
    fun activationCompleteEu(initial: ByteArray, day: Int, start: Long): ActivationCompletion {
        if (!validState(initial)) return ActivationCompletion(false, ByteArray(STATE_SIZE))
        val out = ByteArray(STATE_SIZE)
        initial.copyInto(out, 0, 0, STATE_HEADER_SIZE + 0x520)
        if (day != 0 && start != 0L) {
            val c = out.copyOfRange(STATE_HEADER_SIZE, STATE_HEADER_SIZE + CONFIGURATION_SIZE)
            val metadata = FactoryMetadata(
                references = Libre2RecoveredComponents.FactoryFooter(0, 0, 0),
                index = readU16(c, 0x188),
                factoryDay = readU16(c, 12),
                correctionCode = c[0x190].toInt() and 0xff,
                averageDelta = 0,
                peakDelta = 0,
            )
            val unixDaySeconds = (day.toLong() * 86400L + 1356998400L) and 0xffffffffL
            val factory = deriveFactoryActivation(metadata, unixDaySeconds)
            writeProcessingU32(c, 0, start.toInt())
            writeU16(c, 12, factory.storageDays)
            writeProcessingFloat(c, 0x188, factory.coefficients.offset)
            writeProcessingFloat(c, 0x18c, factory.coefficients.divisor)
            c.copyInto(out, STATE_HEADER_SIZE)
        }
        Libre2PersistentState.HEADER.copyInto(out, 0)
        val crc = stateCrc(out, STATE_HEADER_SIZE, CONFIGURATION_SIZE - 2)
        writeU16(out, STATE_CHECKSUM_OFFSET, crc)
        return ActivationCompletion(true, out)
    }

    fun activationDayFromStart(start: Long): Int =
        if (start > 94694400L) ((start - 94694400L) / 86400L).toInt() else 0

    fun prepareActivationEu(
        uid: ByteArray,
        info: ByteArray,
        encrypted: ByteArray,
        options: ActivationOptions = ActivationOptions(),
    ): EuActivationPlan {
        val plain = decryptNfcEu(uid, info, encrypted)
        if (!plain.valid) return EuActivationPlan(false, 0xa1, ByteArray(5), ByteArray(STATE_SIZE))
        options.wearMinutes = Libre2PatchProfile.patchMetadata(info)?.wearMinutes ?: Libre2PatchProfile.LIBRE_WEAR_MINUTES
        val initial = makeInitialStateEu(plain.bytes, options)
        if (!initial.accepted) return EuActivationPlan(false, 0xa1, ByteArray(5), ByteArray(STATE_SIZE))
        return EuActivationPlan(true, 0xa1, Libre2EuCrypto.activationPayloadEu(uid), initial.state)
    }

    fun initializeSensorEu(
        uid: ByteArray,
        info: ByteArray,
        encrypted: ByteArray,
        algorithmTimestamp: Long,
        options: ActivationOptions = ActivationOptions(),
    ): EuBootstrapResult {
        val plain = decryptNfcEu(uid, info, encrypted)
        if (!plain.valid) return EuBootstrapResult(false, ByteArray(STATE_SIZE), 0, 0)
        options.wearMinutes = Libre2PatchProfile.patchMetadata(info)?.wearMinutes ?: Libre2PatchProfile.LIBRE_WEAR_MINUTES
        val initial = makeInitialStateEu(plain.bytes, options)
        if (!initial.accepted) return EuBootstrapResult(false, ByteArray(STATE_SIZE), 0, 0)
        return EuBootstrapResult(
            accepted = true,
            state = initial.state,
            start = estimateActivationStartEu(plain.bytes, algorithmTimestamp),
            end = algorithmTimestamp,
        )
    }
}
