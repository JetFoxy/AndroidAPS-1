package app.aaps.pump.lumipod.manager

import app.aaps.pump.equil.manager.Utils

/**
 * P.T2 of doc/LUMIPOD_TONE_GET_PROBE_PLAN_2026-11-25.md: logic for the read-only sweep that looks
 * for an undocumented pump-side tone/vibration field. No SET is ever built here; a candidate is
 * only a prompt for manual review, never an automatic change to the pod.
 */
object LumipodToneProbe {

    data class Probe(val port: String, val subtype: Byte)

    data class Result(val probe: Probe, val plaintext: ByteArray?, val error: String?)

    private val PORTS = listOf("0000", "0101", "0303", "0404", "0505", "1515")

    /** GET pairs already implemented in the driver or found in the native dispatch table (T.1). */
    private val KNOWN_GET = setOf(
        Probe("0303", 0x07), Probe("0404", 0x05),
        Probe("0000", 0x00), Probe("0404", 0x00), Probe("0404", 0x01), Probe("0404", 0x02),
        Probe("0404", 0x03), Probe("0404", 0x04), Probe("0404", 0x07), Probe("0404", 0x09),
        Probe("0101", 0x0c), Probe("0303", 0x0b), Probe("0303", 0x0e),
        Probe("0303", 0x0f), Probe("0303", 0x10), Probe("1515", 0x02), Probe("1515", 0x17)
    )

    fun grid(): List<Probe> = PORTS.flatMap { port -> (0..31).map { Probe(port, it.toByte()) } }

    fun controls(): List<Probe> = listOf(Probe("0303", 0x07), Probe("0404", 0x05))

    fun formatLogLine(result: Result): String {
        val plaintext = result.plaintext
        return if (plaintext == null) {
            "P.T GET port=${result.probe.port} sub=%02x ${result.error}".format(result.probe.subtype)
        } else {
            "P.T GET port=${result.probe.port} sub=%02x len=${plaintext.size} hex=${Utils.bytesToHex(plaintext)}".format(result.probe.subtype)
        }
    }

    /** Heuristic only: a small 0..3 value on a subtype we have no known GET for. */
    fun soundLikeCandidates(results: List<Result>): List<Probe> = results.mapNotNull { result ->
        val plaintext = result.plaintext ?: return@mapNotNull null
        if (plaintext.size < 7 || plaintext[4] != LumipodOperationalCodec.CMD_DATA || plaintext[5] != result.probe.subtype) return@mapNotNull null
        val value = when (plaintext.size - 6) {
            1    -> plaintext[6].toInt() and 0xff
            4    -> (plaintext[6].toInt() and 0xff) or
                ((plaintext[7].toInt() and 0xff) shl 8) or
                ((plaintext[8].toInt() and 0xff) shl 16) or
                ((plaintext[9].toInt() and 0xff) shl 24)
            else -> return@mapNotNull null
        }
        if (value !in 0..3 || result.probe in KNOWN_GET) null else result.probe
    }.distinct()

    fun shouldStop(results: List<Result>): Boolean {
        // HW run 2026-11-25: a 4-byte all-zero status reply on an unlisted subtype matched the
        // 0..3 heuristic and aborted the sweep after 4 probes. Candidates are collected for manual
        // review instead; only link failures stop the sweep.
        if (results.takeLastWhile { it.error == "BAD_DECRYPT" || it.error == "STALE_FRAME" }.size >= 2) return true
        if (results.takeLastWhile { it.error == "no reply" }.size >= 32) return true
        return false
    }
}
