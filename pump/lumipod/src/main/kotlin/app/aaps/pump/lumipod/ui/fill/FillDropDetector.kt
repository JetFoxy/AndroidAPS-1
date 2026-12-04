package app.aaps.pump.lumipod.ui.fill

/**
 * Debounces fill drop detection.
 *
 * [CmdFillAction.progress] flips to non-zero the instant the reservoir contacts the cannula, but
 * a single sample is too twitchy on hardware with bubbles in the reservoir: a bubble makes
 * `progress` go non-zero early and repeatedly, and treating the first non-zero reading as contact
 * forced the operator to re-press the fill button for every action (PLAN L.2).
 *
 * Declares contact only after [requiredConsecutiveReadings] consecutive non-zero samples. Any
 * zero sample resets the streak, so a bubble that clears costs nothing more than a short delay.
 */
class FillDropDetector(private val requiredConsecutiveReadings: Int = DEFAULT_REQUIRED_READINGS) {

    private var consecutiveNonZero = 0

    /** Feed one `progress` sample. Returns true exactly when contact is newly declared. */
    fun onProgressSample(progress: Int): Boolean {
        if (progress == 0) {
            consecutiveNonZero = 0
            return false
        }
        consecutiveNonZero++
        if (consecutiveNonZero >= requiredConsecutiveReadings) {
            consecutiveNonZero = 0
            return true
        }
        return false
    }

    /** Clear the streak, e.g. when a new hold begins. */
    fun reset() {
        consecutiveNonZero = 0
    }

    companion object {
        const val DEFAULT_REQUIRED_READINGS = 3
    }
}
