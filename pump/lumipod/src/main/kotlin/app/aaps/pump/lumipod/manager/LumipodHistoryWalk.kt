package app.aaps.pump.lumipod.manager

/**
 * P.E1 of doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md: the equil driver walks its history
 * (`EquilManager.loadEquilHistory()`) from the last-read index to the advertised newest, up to
 * 20 records per call. The Lumipod port never did — it read exactly ONE record per status poll
 * at the pod-state index, which freezes while the pod is connected (adverts stop when connected,
 * and `historyIndex` is only written by `decodeData`), so every event recorded after the connect
 * harvest was systematically missed. This is why an occlusion — delivery stopped, orange LED —
 * never reached `decodeHistory`.
 *
 * The walk is a pure planner so the index arithmetic can be unit-tested (`LumipodHistoryWalkTest`);
 * the plugin feeds each returned index through one `CmdHistoryGet` (fire-and-forget, the queue
 * worker's deadlock guard forbids awaiting them from `getPumpStatus`) and the pointer advances on
 * each successful decode, in [app.aaps.pump.lumipod.manager.command.CmdHistoryGet] — by the record's
 * own index, never by the advertisement, mirroring equil's `setStartHistoryIndex(currentIndex)`.
 */
object LumipodHistoryWalk {

    /** equil's per-call bound (`allCount < 20`), so a long backlog cannot monopolise the queue. */
    const val MAX_PER_POLL = 20

    /** The pump's history counter wraps to 1 after 2000, exactly like equil's walk. */
    const val MAX_INDEX = 2000

    /**
     * The indices to read this poll, oldest first, inclusive of [newest].
     *
     * @param lastRead the last successfully decoded record index (`startHistoryIndex`). Null
     * happens only when the pod state itself is absent — unpaired, where `getPumpStatus` has
     * already returned; through the wired path the reachable "nothing read yet" value is 0, which
     * walks from 1 (the pump counts from 1), and pairing usually seeds the pointer with the
     * advert's newest (`LumipodPairFragment`). The null branch stays as a defensive seed: read
     * just the newest record, so a fresh pod never replays its whole log.
     * @param newest the advertised newest history index (`historyIndex`); null or non-positive
     * means no advertisement with a usable counter has been seen (index 0 is no log at all, the
     * pump counts from 1 — same rule as `decodeData`), so nothing can be walked yet.
     */
    fun indicesToRead(lastRead: Int?, newest: Int?, limit: Int = MAX_PER_POLL): List<Int> {
        val newestIndex = newest ?: return emptyList()
        if (newestIndex <= 0) return emptyList()
        val lastReadIndex = lastRead ?: return listOf(newestIndex)
        val result = mutableListOf<Int>()
        var next = lastReadIndex
        while (next != newestIndex && result.size < limit) {
            next = if (next >= MAX_INDEX) 1 else next + 1
            result += next
        }
        return result
    }
}
