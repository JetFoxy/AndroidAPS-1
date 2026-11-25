package app.aaps.pump.lumipod.manager

/**
 * P.T2 of doc/LUMIPOD_TONE_GET_PROBE_PLAN_2026-11-25.md: sequential, read-only execution of the
 * control calls and the sweep grid. Transport is injected so the ordering and stop rules can be
 * tested without a pod; [limit] exists only for those tests.
 */
object LumipodToneProbeRunner {

    suspend fun run(
        send: suspend (LumipodToneProbe.Probe) -> LumipodToneProbe.Result,
        log: (String) -> Unit,
        pause: suspend () -> Unit,
        limit: Int = Int.MAX_VALUE
    ): List<LumipodToneProbe.Result> {
        val results = mutableListOf<LumipodToneProbe.Result>()
        val sequence = (LumipodToneProbe.controls() + LumipodToneProbe.grid()).take(limit)
        for ((index, probe) in sequence.withIndex()) {
            if (LumipodToneProbe.shouldStop(results)) break
            if (index > 0) pause()
            val result = send(probe)
            results.add(result)
            log(LumipodToneProbe.formatLogLine(result))
        }
        return results
    }
}
