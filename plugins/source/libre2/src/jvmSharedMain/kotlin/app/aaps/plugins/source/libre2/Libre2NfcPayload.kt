// Derived from JugglucoNG libre2_imp/processing/nfc_payload.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2PersistentState.readU16
import app.aaps.plugins.source.libre2.Libre2PersistentState.stateCrc

internal enum class Libre2NfcRecordFormat { LIBRE2, LIBRE1 }

internal class Libre2NfcPayload {
    val trend = IntArray(80)
    val history = IntArray(160)
    var factory: Libre2RecoveredComponents.FactoryMetadata? = null
    var framAge = 0
    var footerAge = 0
    var phase = 0
    var trendPointer = 0
    var historyPointer = 0
    var checksumsValid = false
    var pointersValid = false

    val readable: Boolean get() = phase in 2..4
    val finalReadings: Boolean get() = footerAge != 0 && framAge >= footerAge
    val readingAge: Int get() = if (finalReadings) footerAge else framAge
    fun readingTime(now: Long): Long = now - minOf(now, 60L * (framAge - readingAge))
}

internal object Libre2NfcPayloadCodec {
    /** The ring points to the next write slot; the age word can lead it by a minute mid-read. */
    fun processingMinute(framAge: Int, trendPointer: Int): Int =
        framAge - ((framAge - trendPointer) and 15)

    class RawCache {
        val trend = IntArray(80)
        val history = IntArray(160)
    }

    fun rawCache(payload: Libre2NfcPayload): RawCache {
        val out = RawCache()
        val minute = processingMinute(payload.readingAge, payload.trendPointer)
        val nt = minOf(minute, 16)
        val nh = minOf(if (minute < 2) 0 else (minute - 2) / 15, 32)
        val tstart = if (minute < 16) (16 - payload.trendPointer) % 16 else 0
        val hstart = if (minute < 482) (32 - payload.historyPointer) % 32 else 0
        for (i in 0 until nt) for (j in 0 until 5) {
            out.trend[5 * i + j] = payload.trend[5 * ((tstart + i) % 16) + j]
        }
        for (i in 0 until nh) for (j in 0 until 5) {
            out.history[5 * i + j] = payload.history[5 * ((hstart + i) % 32) + j]
        }
        return out
    }

    fun unpackRecord(bytes: ByteArray, thermistorReference: Int, format: Libre2NfcRecordFormat = Libre2NfcRecordFormat.LIBRE2): IntArray {
        require(bytes.size == 6)
        var bits = 0L
        for (i in 0 until 6) bits = bits or ((bytes[i].toLong() and 0xff) shl (8 * i))
        val delta = ((bits ushr 38) and 0x1ff).toInt()
        val denominator = (thermistorReference + (if ((bits ushr 47) and 1L != 0L) -delta else delta)) and 0xffff
        val high = ((bits ushr 14) and 0xc00L).toInt()
        val low = ((bits ushr 14) and 0x3ffL).toInt()
        val legacy = format == Libre2NfcRecordFormat.LIBRE1
        return intArrayOf(
            (bits and 0x3fffL).toInt(),
            ((bits ushr 26) and 0xfffL).toInt(),
            if (legacy) (if (high != 0) high else low) else high,
            denominator,
            if (legacy) (if (high != 0) low and 0x1ff else 0) else low,
        )
    }

    private val STARTS = intArrayOf(0, 24, 320)
    private val ENDS = intArrayOf(24, 320, 344)

    fun decode(fram: ByteArray, format: Libre2NfcRecordFormat = Libre2NfcRecordFormat.LIBRE2): Libre2NfcPayload {
        require(fram.size == 344)
        val out = Libre2NfcPayload()
        val factory = Libre2RecoveredComponents.decodeFactoryMetadata(fram)
        out.factory = factory
        out.framAge = readU16(fram, 316)
        out.footerAge = readU16(fram, 0x146)
        out.phase = fram[4].toInt() and 0xff
        out.trendPointer = fram[26].toInt() and 0xff
        out.historyPointer = fram[27].toInt() and 0xff
        val age = out.readingAge
        val lag = (age - out.trendPointer) and 15
        out.pointersValid = out.trendPointer < 16 && out.historyPointer < 32 && lag <= minOf(age, 5)
        out.checksumsValid = true
        for (i in 0 until 3) {
            val start = STARTS[i]
            val end = ENDS[i]
            val crc = stateCrc(fram, start + 2, end - start - 2)
            if (crc != readU16(fram, start)) out.checksumsValid = false
        }
        if (!out.pointersValid) return out
        unpack(fram, 28, 16, out.trendPointer, factory.references.temperatureReference, format, out.trend)
        unpack(fram, 124, 32, out.historyPointer, factory.references.temperatureReference, format, out.history)
        return out
    }

    private fun unpack(fram: ByteArray, start: Int, count: Int, pointer: Int, reference: Int, format: Libre2NfcRecordFormat, records: IntArray) {
        for (i in 0 until count) {
            val offset = start + 6 * ((pointer + i) % count)
            val record = unpackRecord(fram.copyOfRange(offset, offset + 6), reference, format)
            for (j in 0 until 5) records[5 * i + j] = record[j]
        }
    }
}
