package app.aaps.plugins.aps.openAPSSMB

import app.aaps.core.data.time.T
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Boost activity classification: fuses phone steps, aggregated DB steps (Wear OS and other sources)
 * and the last 15 minutes of heart rate from the persistence layer into an [ActivityClass].
 */
@SingleIn(AppScope::class)
@Inject
class BoostActivityClassificationProvider(
    private val preferences: Preferences,
    private val persistenceLayer: PersistenceLayer,
    private val dateUtil: DateUtil,
    private val aapsLogger: AAPSLogger
) : ActivityClassificationProvider {

    override suspend fun currentClass(): ActivityClass {
        if (!preferences.get(BooleanKey.ActivityMonitorDetection) || !preferences.get(BooleanKey.ApsAutoIsfUseActivityClassifier)) {
            return ActivityClass.REST
        }
        val windowStart = dateUtil.now() - T.mins(15).msecs()
        val avgHrLast15m = persistenceLayer.getHeartRatesFromTime(windowStart)
            .map { it.beatsPerMinute }.average().takeIf { !it.isNaN() } ?: 0.0
        val watchSteps15m = persistenceLayer.getStepsCountFromTime(windowStart)
            .maxByOrNull { it.timestamp }?.steps15min ?: 0
        val phoneSteps15m = StepService.getRecentStepCount15Min()
        val steps15m = maxOf(phoneSteps15m, watchSteps15m)
        val activityClass = ActivityClassifier.classify(
            steps15m = steps15m,
            avgHrLast15m = avgHrLast15m,
            restingHr = preferences.get(IntKey.ActivityRestingHr)
        )
        aapsLogger.debug(LTag.APS, "ActivityClass: $activityClass steps15m=$steps15m (phone=$phoneSteps15m watch=$watchSteps15m) hr=$avgHrLast15m")
        return activityClass
    }

    override fun isTargetOffsetEnabled(): Boolean =
        preferences.get(BooleanKey.ActivityMonitorDetection) &&
            preferences.get(BooleanKey.ApsAutoIsfUseActivityClassifier) &&
            preferences.get(BooleanKey.ApsAutoIsfUseActivityTargetOffset)
}
