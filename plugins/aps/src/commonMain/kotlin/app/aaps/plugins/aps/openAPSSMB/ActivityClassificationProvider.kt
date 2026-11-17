package app.aaps.plugins.aps.openAPSSMB

/**
 * Single integration point between the APS loop and physical-activity detection.
 *
 * APS plugins ask for the current [ActivityClass]; all gating, sensor fusion and source aggregation
 * live behind this interface, so activity logic can evolve (phone-only steps today, DB-backed and
 * external sources later) without growing the call sites inside the APS loop plugins.
 */
interface ActivityClassificationProvider {

    /** Current classification; [ActivityClass.REST] when detection is disabled or data is missing. */
    suspend fun currentClass(): ActivityClass

    /** Whether the caller may apply the activity-driven target BG offset. */
    fun isTargetOffsetEnabled(): Boolean
}
