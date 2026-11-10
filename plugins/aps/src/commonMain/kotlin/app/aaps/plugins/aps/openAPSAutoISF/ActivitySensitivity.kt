package app.aaps.plugins.aps.openAPSAutoISF

/**
 * AutoISF fork: how the activity monitor and autosens interact (issue #2, option C).
 * The activity ratio can lower insulin delivery like autosens does, but never raise it above
 * what autosens allows: activity wins over a neutral or resistant autosens, autosens wins when
 * it already says "more sensitive", and everything is capped at autosens max.
 */
internal fun activitySensitivityRatio(autosensRatio: Double, activityRatio: Double, activityDetected: Boolean, autosensMax: Double): Double =
    when {
        activityDetected  -> minOf(autosensRatio, activityRatio)
        autosensRatio < 1 -> autosensRatio
        else              -> minOf(maxOf(autosensRatio, activityRatio), autosensMax)
    }

/** The activity result of one loop run, computed in the plugin and handed down into the calculation. */
data class ActivityState(val ratio: Double = 1.0, val activityDetected: Boolean = false, val inactivityDetected: Boolean = false)

/** The activity ratio the step monitor gives when no automation has set a custom one. */
internal fun defaultActivityRatio(activityScaleFactor: Double): Double = 1 - 0.3 * activityScaleFactor
