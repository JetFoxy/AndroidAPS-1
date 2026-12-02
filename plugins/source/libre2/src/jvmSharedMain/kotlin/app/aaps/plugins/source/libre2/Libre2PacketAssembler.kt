// Derived from JugglucoNG drivers/libre2 (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
package app.aaps.plugins.source.libre2

/**
 * Assembles encrypted CompositeRawData notifications. Both generations use 20 + 18 + 8 bytes.
 * Call [reset] whenever a GATT session ends. Supply elapsedRealtime, not wall time.
 */
internal class Libre2PacketAssembler(private val timeoutMs: Long = 5_000L) {
    init { require(timeoutMs > 0) }

    private var packet = ByteArray(46)
    private var nextLength = 20
    private var startedAt = 0L

    @Synchronized
    fun reset() {
        packet.fill(0)
        nextLength = 20
        startedAt = 0L
    }

    @Synchronized
    fun accept(fragment: ByteArray, elapsedMs: Long): ByteArray? {
        if (elapsedMs < 0) {
            reset()
            return null
        }
        if (nextLength != 20 && (elapsedMs < startedAt || elapsedMs - startedAt > timeoutMs)) reset()
        // A new first fragment always starts a new packet.
        if (fragment.size == 20) {
            reset()
            fragment.copyInto(packet)
            startedAt = elapsedMs
            nextLength = 18
            return null
        }
        if (fragment.size != nextLength || nextLength == 20) {
            reset()
            return null
        }
        if (nextLength == 18) {
            fragment.copyInto(packet, 20)
            nextLength = 8
            return null
        }
        fragment.copyInto(packet, 38)
        val complete = packet.copyOf()
        reset()
        return complete
    }
}
