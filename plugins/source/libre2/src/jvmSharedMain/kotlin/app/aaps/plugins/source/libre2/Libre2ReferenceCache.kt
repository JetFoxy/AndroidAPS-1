// Derived from JugglucoNG libre2_imp/processing/reference_cache.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2PersistentState.writeU16

internal object Libre2ReferenceCache {
    /**
     * Anchors are the uncorrected factory values for history indices 3, 4, 5 (45, 60, 75 minutes
     * with the usual zero source offset), retained after they leave the window.
     */
    fun refreshReferenceAnchors(
        glucose: FloatArray,
        flags: IntArray,
        preparedFirst: Int,
        sourceOffset: Int,
        saved: FloatArray,
    ): FloatArray {
        val out = saved.copyOf()
        var i = preparedFirst
        while (i < 6) {
            if (i >= 3) {
                val slot = sourceOffset + i - preparedFirst
                if (slot in 0..31) {
                    out[i - 3] = if (flags[slot] != 0) Libre2TemporalComponents.MISSING_FLOAT else glucose[slot]
                }
            }
            i++
        }
        return out
    }

    /** 320 compact factory-glucose samples, indexed in 15-minute slots. 0xff denotes a gap. */
    fun cacheFactoryHistory(configuration: ByteArray, glucose: Int, index: Int, quality: Int = 0) {
        if (index == 0) return
        val previous = Libre2PersistentState.readU16(configuration, 0x32)
        if (index > previous) {
            for (i in previous + 1 until index) configuration[0x40 + (i - 1) % 320] = 0xff.toByte()
            writeU16(configuration, 0x32, index)
        }
        val shifted = (glucose.toShort().toInt() + 128).toShort().toInt()
        configuration[0x40 + (index - 1) % 320] =
            if (quality != 0) 0xff.toByte() else shifted.coerceIn(0, 254).toByte()
    }

    /** Core updates cover new indices only. */
    fun cacheNewFactoryHistory(
        configuration: ByteArray,
        glucose: FloatArray,
        flags: IntArray,
        first: Int,
        last: Int,
    ) {
        val previous = Libre2PersistentState.readU16(configuration, 0x32)
        for (i in 0 until 32) {
            if (first + i > last) break
            if (first + i > previous) {
                val rounded = Libre2TemporalComponents.lround(glucose[i].toDouble()).toInt() and 0xffff
                cacheFactoryHistory(configuration, rounded.toShort().toInt(), first + i, flags[i])
            }
        }
    }
}
