package app.aaps.plugins.calibration

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.CAL
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TE
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.time.T
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ue.ValueWithUnit
import app.aaps.core.interfaces.calibration.AddEntryResult
import app.aaps.core.interfaces.calibration.Calibration
import app.aaps.core.interfaces.calibration.CalibrationContext
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.observeChanges
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventCalibrationChanged
import app.aaps.core.interfaces.source.CalibrationMode
import app.aaps.core.interfaces.source.activeBgSourceOrNull
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcCalibration
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.plugins.calibration.compose.CalibrationComposeContent
import app.aaps.plugins.calibration.jugglucong.CalPoint
import app.aaps.plugins.calibration.jugglucong.CalibrationTuning
import app.aaps.plugins.calibration.jugglucong.JugglucoNgSeriesCalibrator
import app.aaps.plugins.calibration.keys.JugglucoNgCalibrationBooleanKey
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
import kotlinx.coroutines.runBlocking
import kotlin.math.abs

/**
 * Calibration with the algorithms of JugglucoNG: five ways to fit the fingerstick
 * entries, two of them not linear (elastic interpolation and the adaptive ensemble).
 *
 * The rules for the sensor session, the warm-up, the entries and the sensor change notice
 * are the same as in [LinearCalibrationPlugin]. Only the fit is different. Like every
 * calibration plugin it fills [InMemoryGlucoseValue.calibrated] and never changes stored values.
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
    private val rxBus: RxBus,
    private val config: Config,
    activePlugin: ActivePlugin
) : PluginBaseWithPreferences(
    pluginDescription = PluginDescription()
        .mainType(PluginType.CALIBRATION)
        .icon(IcCalibration)
        .pluginName(CalibrationStrings.jugglucong_calibration_name)
        .description(CalibrationStrings.description_jugglucong_calibration)
        .composeContent { CalibrationComposeContent() }
        // The same rule as in LinearCalibrationPlugin: off unless the BG source leaves calibration to AAPS,
        // so values that are calibrated already are not corrected twice.
        .enforce(EnforcedState.Disabled) { (activePlugin.activeBgSourceOrNull()?.calibrationMode ?: CalibrationMode.AAPS) != CalibrationMode.AAPS },
    ownPreferences = JugglucoNgCalibrationStringKey.entries + JugglucoNgCalibrationBooleanKey.entries,
    aapsLogger = aapsLogger,
    rh = rh,
    preferences = preferences,
    notificationManager = notificationManager
), Calibration {

    private var scope: CoroutineScope? = null

    override suspend fun onStart() {
        super.onStart()
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        // A new entry or a new setting changes the result: ask for the BG data to be recomputed.
        scope?.launch {
            merge(
                persistenceLayer.observeChanges<CAL>(),
                persistenceLayer.databaseClearedFlow,
                preferences.observe(JugglucoNgCalibrationStringKey.Algorithm).drop(1),
                preferences.observe(JugglucoNgCalibrationStringKey.WeightMode).drop(1),
                preferences.observe(JugglucoNgCalibrationBooleanKey.LimitCorrection).drop(1)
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
            JugglucoNgCalibrationStringKey.WeightMode,
            JugglucoNgCalibrationBooleanKey.LimitCorrection
        )
    )

    /** The name of the algorithm in use, for the calibration screen. */
    val algorithmName: TextRef?
        get() = JugglucoNgCalibrationStringKey.Algorithm.entries[preferences.get(JugglucoNgCalibrationStringKey.Algorithm)]

    override suspend fun calibrate(
        data: MutableList<InMemoryGlucoseValue>,
        context: CalibrationContext
    ): MutableList<InMemoryGlucoseValue> {
        if (data.isEmpty()) return data
        // Some sources learn their calibration mode only after the plugins are elected: checked here too.
        if (enforcedState() == EnforcedState.Disabled) {
            aapsLogger.debug(LTag.GLUCOSE) { "JugglucoNgCalibration: the BG source calibrates its sensor itself, identity" }
            return data
        }

        val sessionStart = context.sensorSessionStart
            ?: persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.SENSOR_CHANGE)?.timestamp
        detectAndNotifyGap(data, sessionStart)
        // Without a sensor change, entries can belong to more than one sensor: no calibration.
        if (sessionStart == null) return data
        if (dateUtil.now() - sessionStart < WARM_UP_MS) return data

        val entries = persistenceLayer.getValidCalibrationEntriesSince(sessionStart)
        if (entries.isEmpty()) return data

        val calibrator = calibrator(entries)
        val limit = preferences.get(JugglucoNgCalibrationBooleanKey.LimitCorrection)
        for (entry in data) {
            if (entry.timestamp < sessionStart) continue
            val calibrated = calibrateOne(calibrator, entry.value, entry.timestamp, limit)
            if (calibrated != entry.value) entry.calibrated = calibrated
        }
        aapsLogger.debug(LTag.GLUCOSE) {
            "JugglucoNgCalibration: ${preferences.get(JugglucoNgCalibrationStringKey.Algorithm)}, ${entries.size} entries, " +
                "limit=$limit, applied to ${data.count { it.calibrated != null }}/${data.size}"
        }
        return data
    }

    /**
     * What a sensor value turns into at [timestamp], for each sensor value on a 5 mg/dL grid
     * from 40 to 400 mg/dL. The calibration screen draws this as the curve. Empty without entries.
     */
    fun curve(entries: List<CAL>, timestamp: Long): List<Pair<Double, Double>> {
        if (entries.isEmpty()) return emptyList()
        val calibrator = calibrator(entries)
        val limit = preferences.get(JugglucoNgCalibrationBooleanKey.LimitCorrection)
        return (CURVE_FROM_MGDL..CURVE_TO_MGDL step CURVE_STEP_MGDL).map { sensor ->
            sensor.toDouble() to calibrateOne(calibrator, sensor.toDouble(), timestamp, limit)
        }
    }

    private fun calibrator(entries: List<CAL>): JugglucoNgSeriesCalibrator {
        val points = entries.map { CalPoint(x = it.sensorMgdlAtPairing, y = it.fingerstickMgdl, timestamp = it.timestamp) }
        val tuning = CalibrationTuning.DEFAULT.copy(
            algorithm = preferences.get(JugglucoNgCalibrationStringKey.Algorithm),
            weightMode = preferences.get(JugglucoNgCalibrationStringKey.WeightMode)
        )
        return JugglucoNgSeriesCalibrator(points, tuning)
    }

    private fun calibrateOne(calibrator: JugglucoNgSeriesCalibrator, value: Double, timestamp: Long, limit: Boolean): Double {
        val calibrated = calibrator.calibrate(value.toFloat(), timestamp).toDouble()
        if (calibrated == value.toFloat().toDouble()) return value
        return if (limit) limitCorrection(value, calibrated) else calibrated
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

    /**
     * A gap of more than [GAP_THRESHOLD_MIN] minutes in the data with no sensor change near it is
     * likely a new sensor. Ask the user to mark it, as [LinearCalibrationPlugin] does: without a
     * sensor change there is no calibration at all.
     */
    private suspend fun detectAndNotifyGap(data: List<InMemoryGlucoseValue>, sessionStart: Long?) {
        // Only the master asks. Its button writes a sensor change, and on a client that would stay on the client.
        if (config.AAPSCLIENT) return
        val gapThresholdMs = T.mins(GAP_THRESHOLD_MIN).msecs()
        var gapTime: Long? = null
        for (i in 0 until data.size - 1) {
            val newer = data[i].timestamp
            val older = data[i + 1].timestamp
            if (sessionStart != null && newer <= sessionStart) break
            if (newer - older > gapThresholdMs) {
                gapTime = older + (newer - older) / 2
                break
            }
        }
        val detectedAt = gapTime ?: return

        val nearby = persistenceLayer.getTherapyEventDataFromToTime(
            from = detectedAt - SENSOR_CHANGE_PROXIMITY_MS,
            to = detectedAt + SENSOR_CHANGE_PROXIMITY_MS
        ).any { it.type == TE.Type.SENSOR_CHANGE }
        if (nearby) return

        notificationManager.post(
            id = NotificationId.SENSOR_CHANGE_DETECTED,
            text = rh.gs(CalibrationStrings.sensor_change_detected_text, dateUtil.timeString(detectedAt)),
            actions = listOf(
                NotificationAction(CalibrationStrings.sensor_change_detected_action) {
                    runBlocking { insertSensorChange(detectedAt) }
                }
            )
        )
    }

    private suspend fun insertSensorChange(timestamp: Long) {
        persistenceLayer.insertPumpTherapyEventIfNewByTimestamp(
            therapyEvent = TE(
                timestamp = timestamp,
                type = TE.Type.SENSOR_CHANGE,
                glucoseUnit = GlucoseUnit.MGDL
            ),
            action = Action.CAREPORTAL,
            source = Sources.SensorInsert,
            note = null,
            listValues = listOf(
                ValueWithUnit.Timestamp(timestamp),
                ValueWithUnit.TEType(TE.Type.SENSOR_CHANGE)
            )
        )
    }

    internal companion object {

        /** 3 mmol/L: the largest correction the limit lets through, either way. */
        const val MAX_CORRECTION_MGDL = 54.0

        /** [calibrated] moved to at most [MAX_CORRECTION_MGDL] away from the sensor [value]. */
        fun limitCorrection(value: Double, calibrated: Double): Double =
            value + (calibrated - value).coerceIn(-MAX_CORRECTION_MGDL, MAX_CORRECTION_MGDL)

        private val WARM_UP_MS = T.hours(2).msecs()

        // GlucoseStatus.shortAvgDelta is mg/dL per 5 min. The value is the one LinearCalibrationPlugin uses.
        private const val DELTA_GATE_MGDL_PER_5MIN = 5.0
        private const val PAIR_LOOKBACK_MS = 10L * 60L * 1000L
        private const val GAP_THRESHOLD_MIN = 30L
        private const val SENSOR_CHANGE_PROXIMITY_MS = 60L * 60L * 1000L
        private const val CURVE_FROM_MGDL = 40
        private const val CURVE_TO_MGDL = 400
        private const val CURVE_STEP_MGDL = 5
    }
}
