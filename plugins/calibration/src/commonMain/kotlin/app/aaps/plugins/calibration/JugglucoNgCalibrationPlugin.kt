package app.aaps.plugins.calibration

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.CAL
import app.aaps.core.data.model.TE
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.calibration.AddEntryResult
import app.aaps.core.interfaces.calibration.Calibration
import app.aaps.core.interfaces.calibration.CalibrationContext
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.observeChanges
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventCalibrationChanged
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.icons.IcCalibration
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.calibration.jugglucong.CalPoint
import app.aaps.plugins.calibration.jugglucong.CalibrationTuning
import app.aaps.plugins.calibration.jugglucong.JugglucoNgSeriesCalibrator
import app.aaps.plugins.calibration.keys.JugglucoNgCalibrationStringKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Calibration with the algorithms of JugglucoNG: five ways to fit the fingerstick
 * entries, two of them not linear (elastic interpolation and the adaptive ensemble).
 *
 * The rules for the sensor session, the warm-up and the entries are the same as in
 * [LinearCalibrationPlugin]. Only the fit is different. Like every calibration
 * plugin it fills [InMemoryGlucoseValue.calibrated] and never changes stored values.
 */
@Inject
@SingleIn(AppScope::class)
// Bound as PluginBase, not implicitly: the class has more than one supertype, so Metro cannot pick
// one. The plugin list wants PluginBase.
@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@IntKey(720)
class JugglucoNgCalibrationPlugin(
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    preferences: Preferences,
    notificationManager: NotificationManager,
    private val dateUtil: DateUtil,
    private val persistenceLayer: PersistenceLayer,
    private val glucoseStatusProvider: GlucoseStatusProvider,
    private val rxBus: RxBus
) : PluginBaseWithPreferences(
    pluginDescription = PluginDescription()
        .mainType(PluginType.CALIBRATION)
        .icon(IcCalibration)
        .pluginName(CalibrationStrings.jugglucong_calibration_name)
        .description(CalibrationStrings.description_jugglucong_calibration),
    ownPreferences = JugglucoNgCalibrationStringKey.entries,
    aapsLogger = aapsLogger,
    rh = rh,
    preferences = preferences,
    notificationManager = notificationManager
), Calibration {

    private var scope: CoroutineScope? = null

    override suspend fun onStart() {
        super.onStart()
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        // A new entry or a new setting changes the fit: ask for the BG data to be recomputed.
        scope?.launch {
            merge(
                persistenceLayer.observeChanges<CAL>(),
                persistenceLayer.databaseClearedFlow,
                preferences.observe(JugglucoNgCalibrationStringKey.Algorithm).drop(1),
                preferences.observe(JugglucoNgCalibrationStringKey.WeightMode).drop(1)
            ).collect {
                rxBus.send(EventCalibrationChanged())
            }
        }
    }

    override suspend fun onStop() {
        scope?.cancel()
        scope = null
        super.onStop()
    }

    override fun getPreferenceScreenContent() = PreferenceSubScreenDef(
        key = "jugglucong_calibration_settings",
        title = CalibrationStrings.jugglucong_calibration_name,
        items = listOf(
            JugglucoNgCalibrationStringKey.Algorithm,
            JugglucoNgCalibrationStringKey.WeightMode
        )
    )

    override suspend fun calibrate(
        data: MutableList<InMemoryGlucoseValue>,
        context: CalibrationContext
    ): MutableList<InMemoryGlucoseValue> {
        if (data.isEmpty()) return data

        val sessionStart = context.sensorSessionStart
            ?: persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.SENSOR_CHANGE)?.timestamp
        // Without a sensor change, entries can belong to more than one sensor: no calibration.
        if (sessionStart == null) return data
        if (dateUtil.now() - sessionStart < WARM_UP_MS) return data

        val points = persistenceLayer.getValidCalibrationEntriesSince(sessionStart).map {
            CalPoint(x = it.sensorMgdlAtPairing, y = it.fingerstickMgdl, timestamp = it.timestamp)
        }
        if (points.isEmpty()) return data

        val tuning = CalibrationTuning.DEFAULT.copy(
            algorithm = preferences.get(JugglucoNgCalibrationStringKey.Algorithm),
            weightMode = preferences.get(JugglucoNgCalibrationStringKey.WeightMode)
        )
        val calibrator = JugglucoNgSeriesCalibrator(points, tuning)
        for (entry in data) {
            if (entry.timestamp < sessionStart) continue
            val calibrated = calibrator.calibrate(entry.value.toFloat(), entry.timestamp)
            if (calibrated != entry.value.toFloat()) entry.calibrated = calibrated.toDouble()
        }
        aapsLogger.debug(LTag.GLUCOSE) {
            "JugglucoNgCalibration: ${tuning.algorithm}/${tuning.weightMode}, ${points.size} entries, " +
                "applied to ${data.count { it.calibrated != null }}/${data.size}"
        }
        return data
    }

    override suspend fun checkPreconditions(): AddEntryResult = checkPreconditionsAt(dateUtil.now())

    private suspend fun checkPreconditionsAt(timestamp: Long): AddEntryResult {
        val sessionStart = persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.SENSOR_CHANGE)?.timestamp
            ?: return AddEntryResult.Rejected.NoSession
        val warmUpEndsAt = sessionStart + WARM_UP_MS
        if (timestamp < warmUpEndsAt) return AddEntryResult.Rejected.InWarmUp(warmUpEndsAt)
        // A fingerstick taken while BG moves fast does not match the sensor value of that moment.
        val delta = glucoseStatusProvider.glucoseStatusData?.shortAvgDelta
        if (delta != null && abs(delta) > DELTA_GATE_MGDL_PER_5MIN)
            return AddEntryResult.Rejected.DeltaTooHigh(delta, DELTA_GATE_MGDL_PER_5MIN)
        sensorValueBefore(timestamp) ?: return AddEntryResult.Rejected.NoSensorPair
        return AddEntryResult.Accepted
    }

    override suspend fun addEntry(bgMgdl: Double, timestamp: Long): AddEntryResult {
        val pre = checkPreconditionsAt(timestamp)
        if (pre is AddEntryResult.Rejected) {
            aapsLogger.warn(LTag.GLUCOSE, "JugglucoNgCalibration.addEntry rejected: $pre")
            return pre
        }
        val sensorMgdl = sensorValueBefore(timestamp) ?: return AddEntryResult.Rejected.NoSensorPair
        persistenceLayer.insertOrUpdateCalibrationEntry(CAL(timestamp = timestamp, fingerstickMgdl = bgMgdl, sensorMgdlAtPairing = sensorMgdl))
        aapsLogger.debug(LTag.GLUCOSE) { "JugglucoNgCalibration.addEntry: fingerstick=$bgMgdl sensorAtPairing=$sensorMgdl" }
        return AddEntryResult.Accepted
    }

    /** The newest stored sensor value in the [PAIR_LOOKBACK_MS] before [timestamp]. */
    private suspend fun sensorValueBefore(timestamp: Long): Double? =
        persistenceLayer.getBgReadingsDataFromTimeToTime(
            start = timestamp - PAIR_LOOKBACK_MS,
            end = timestamp,
            ascending = false
        ).firstOrNull()?.value

    private companion object {

        val WARM_UP_MS = T.hours(2).msecs()

        // GlucoseStatus.shortAvgDelta is mg/dL per 5 min. The value is the one LinearCalibrationPlugin uses.
        const val DELTA_GATE_MGDL_PER_5MIN = 5.0
        const val PAIR_LOOKBACK_MS = 10L * 60L * 1000L
    }
}
