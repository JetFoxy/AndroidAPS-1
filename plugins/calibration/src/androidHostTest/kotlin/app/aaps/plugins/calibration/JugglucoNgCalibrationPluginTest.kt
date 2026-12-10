package app.aaps.plugins.calibration

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.CAL
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.calibration.AddEntryResult
import app.aaps.core.interfaces.calibration.CalibrationContext
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.core.interfaces.source.BgSource
import app.aaps.core.interfaces.source.CalibrationMode
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.calibration.jugglucong.CalibrationMath
import app.aaps.plugins.calibration.keys.JugglucoNgCalibrationBooleanKey
import app.aaps.plugins.calibration.keys.JugglucoNgCalibrationStringKey
import app.aaps.shared.tests.TestBase
import app.aaps.shared.tests.generatedTextResolver
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class JugglucoNgCalibrationPluginTest : TestBase() {

    private val rh = generatedTextResolver("calibration" to CalibrationStringsValues::textOf)
    @Mock lateinit var dateUtil: DateUtil
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var notificationManager: NotificationManager
    @Mock lateinit var glucoseStatusProvider: GlucoseStatusProvider
    @Mock lateinit var preferences: Preferences
    @Mock lateinit var config: Config
    @Mock lateinit var activePlugin: ActivePlugin

    private lateinit var plugin: JugglucoNgCalibrationPlugin

    private val now: Long = 1_700_000_000_000L
    private val sessionStart: Long get() = now - T.hours(12).msecs()

    @BeforeEach
    fun setUp() = runTest {
        whenever(dateUtil.now()).thenReturn(now)
        whenever(persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.SENSOR_CHANGE)).thenReturn(sensorChange(sessionStart))
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(emptyList())
        whenever(preferences.get(JugglucoNgCalibrationStringKey.Algorithm)).thenReturn(CalibrationMath.ALG_SANE_WEIGHTED_OLS)
        whenever(preferences.get(JugglucoNgCalibrationStringKey.WeightMode)).thenReturn(CalibrationMath.WEIGHT_FRESH)
        whenever(preferences.get(JugglucoNgCalibrationBooleanKey.LimitCorrection)).thenReturn(true)
        whenever(persistenceLayer.getTherapyEventDataFromToTime(any(), any())).thenReturn(emptyList())
        whenever(dateUtil.timeString(any())).thenReturn("12:00")
        plugin = JugglucoNgCalibrationPlugin(
            aapsLogger, rh, preferences, notificationManager, dateUtil, persistenceLayer, glucoseStatusProvider, rxBus, config, activePlugin
        )
    }

    // ------------ enforcement ------------

    /** The active BG source and its calibration mode. A Mockito mock does not run interface defaults. */
    private fun bgSource(mode: CalibrationMode) {
        val source = mock<BgSource>()
        whenever(source.calibrationMode).thenReturn(mode)
        whenever(activePlugin.activeBgSource).thenReturn(source)
    }

    /** The source, its vendor app or the pump calibrates: a fit on top would correct twice. */
    @Test
    fun isOff_whileTheSourceCalibratesItself() {
        for (mode in listOf(CalibrationMode.SOURCE, CalibrationMode.OWN_APP, CalibrationMode.PUMP)) {
            bgSource(mode)
            assertThat(plugin.enforcedState()).isEqualTo(EnforcedState.Disabled)
        }
    }

    @Test
    fun isTheUsersChoice_withASourceThatDoesNotCalibrate() {
        bgSource(CalibrationMode.AAPS)
        assertThat(plugin.enforcedState()).isNull()
    }

    @Test
    fun calibrate_sourceThatCalibratesItself_returnsIdentity() = runTest {
        bgSource(CalibrationMode.OWN_APP)
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(listOf(entry(sensor = 100.0, fs = 190.0, hoursAgo = 3)))
        val data = series()
        plugin.calibrate(data, CalibrationContext.NONE)
        assertThat(data.all { it.calibrated == null }).isTrue()
    }

    // ------------ limit of the correction ------------

    @Test
    fun limitCorrection_keepsTheCorrectionWithin54MgdlEitherWay() {
        assertThat(JugglucoNgCalibrationPlugin.limitCorrection(100.0, 200.0)).isEqualTo(154.0)
        assertThat(JugglucoNgCalibrationPlugin.limitCorrection(200.0, 100.0)).isEqualTo(146.0)
        assertThat(JugglucoNgCalibrationPlugin.limitCorrection(100.0, 130.0)).isEqualTo(130.0)
    }

    @Test
    fun calibrate_bigCorrection_isLimitedWhenTheSwitchIsOn() = runTest {
        // One entry 90 mg/dL above the sensor: a plain offset of +90.
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(listOf(entry(sensor = 100.0, fs = 190.0, hoursAgo = 3)))
        val data = series()
        plugin.calibrate(data, CalibrationContext.NONE)
        assertThat(data.all { it.calibrated == 150.0 + 54.0 }).isTrue()
    }

    @Test
    fun calibrate_bigCorrection_isNotLimitedWhenTheSwitchIsOff() = runTest {
        whenever(preferences.get(JugglucoNgCalibrationBooleanKey.LimitCorrection)).thenReturn(false)
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(listOf(entry(sensor = 100.0, fs = 190.0, hoursAgo = 3)))
        val data = series()
        plugin.calibrate(data, CalibrationContext.NONE)
        assertThat(data.all { it.calibrated == 150.0 + 90.0 }).isTrue()
    }

    // ------------ curve for the screen ------------

    @Test
    fun curve_noEntries_isEmpty() {
        assertThat(plugin.curve(emptyList(), now)).isEmpty()
    }

    @Test
    fun curve_followsTheCalibrationAndTheLimit() {
        val curve = plugin.curve(listOf(entry(sensor = 100.0, fs = 190.0, hoursAgo = 3)), now)
        assertThat(curve.first().first).isEqualTo(40.0)
        assertThat(curve.last().first).isEqualTo(400.0)
        assertThat(curve.all { (sensor, calibrated) -> calibrated == sensor + 54.0 }).isTrue()
    }

    // ------------ sensor change notice ------------

    @Test
    fun calibrate_gapDetected_postsNotification() = runTest {
        plugin.calibrate(gapData(), CalibrationContext.NONE)
        verify(notificationManager).post(
            eq(NotificationId.SENSOR_CHANGE_DETECTED),
            any<String>(),
            any<NotificationLevel>(),
            any<Int>(),
            anyOrNull(),
            any<List<NotificationAction>>(),
            anyOrNull()
        )
    }

    @Test
    fun calibrate_gapOnClient_postsNoNotification() = runTest {
        whenever(config.AAPSCLIENT).thenReturn(true)
        plugin.calibrate(gapData(), CalibrationContext.NONE)
        verifyNoNotice()
    }

    @Test
    fun calibrate_gapWithNearbySensorChange_postsNoNotification() = runTest {
        whenever(persistenceLayer.getTherapyEventDataFromToTime(any(), any())).thenReturn(listOf(sensorChange(now - T.mins(35).msecs())))
        plugin.calibrate(gapData(), CalibrationContext.NONE)
        verifyNoNotice()
    }

    private fun gapData() = mutableListOf(
        value(now, 150.0),
        value(now - T.mins(60).msecs(), 150.0),
        value(now - T.mins(65).msecs(), 150.0)
    )

    private fun verifyNoNotice() {
        verify(notificationManager, never()).post(
            any<NotificationId>(),
            any<String>(),
            any<NotificationLevel>(),
            any<Int>(),
            anyOrNull(),
            any<List<NotificationAction>>(),
            anyOrNull()
        )
    }

    // ------------ calibrate() ------------

    @Test
    fun calibrate_noSensorChange_leavesValuesAlone() = runTest {
        whenever(persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.SENSOR_CHANGE)).thenReturn(null)
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(entries())
        val data = series()
        plugin.calibrate(data, CalibrationContext.NONE)
        assertThat(data.all { it.calibrated == null }).isTrue()
    }

    @Test
    fun calibrate_inWarmUp_leavesValuesAlone() = runTest {
        whenever(persistenceLayer.getLastTherapyRecordUpToNow(TE.Type.SENSOR_CHANGE)).thenReturn(sensorChange(now - T.hours(1).msecs()))
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(entries())
        val data = series()
        plugin.calibrate(data, CalibrationContext.NONE)
        assertThat(data.all { it.calibrated == null }).isTrue()
    }

    @Test
    fun calibrate_noEntries_leavesValuesAlone() = runTest {
        val data = series()
        plugin.calibrate(data, CalibrationContext.NONE)
        assertThat(data.all { it.calibrated == null }).isTrue()
    }

    @Test
    fun calibrate_withEntries_fillsCalibratedAndKeepsTheSensorValue() = runTest {
        // Both entries read 10 % low: the calibrated value has to be higher than the sensor value.
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(entries())
        val data = series()
        plugin.calibrate(data, CalibrationContext.NONE)
        assertThat(data.all { it.value == 150.0 }).isTrue()
        assertThat(data.all { (it.calibrated ?: 0.0) > 150.0 }).isTrue()
    }

    @Test
    fun calibrate_valueBeforeTheSessionStart_isLeftAlone() = runTest {
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(entries())
        val before = value(sessionStart - T.mins(5).msecs(), 150.0)
        val data = mutableListOf(value(now, 150.0), before)
        plugin.calibrate(data, CalibrationContext.NONE)
        assertThat(before.calibrated).isNull()
    }

    @Test
    fun calibrate_everyAlgorithm_givesAFiniteValue() = runTest {
        whenever(persistenceLayer.getValidCalibrationEntriesSince(any())).thenReturn(entries())
        JugglucoNgCalibrationStringKey.Algorithm.entries.keys.forEach { algorithm ->
            whenever(preferences.get(JugglucoNgCalibrationStringKey.Algorithm)).thenReturn(algorithm)
            val data = series()
            plugin.calibrate(data, CalibrationContext.NONE)
            assertThat(data.all { it.calibrated?.isFinite() == true }).isTrue()
        }
    }

    // ------------ addEntry() ------------

    @Test
    fun addEntry_fastChangingBg_isRejected() = runTest {
        whenever(glucoseStatusProvider.glucoseStatusData).thenReturn(GlucoseStatusSMB(glucose = 150.0, shortAvgDelta = 8.0, date = now))
        val result = plugin.addEntry(160.0, now)
        assertThat(result).isInstanceOf(AddEntryResult.Rejected.DeltaTooHigh::class.java)
        verify(persistenceLayer, never()).insertOrUpdateCalibrationEntry(any())
    }

    @Test
    fun addEntry_noSensorValue_isRejected() = runTest {
        whenever(persistenceLayer.getBgReadingsDataFromTimeToTime(any(), any(), any())).thenReturn(emptyList())
        val result = plugin.addEntry(160.0, now)
        assertThat(result).isEqualTo(AddEntryResult.Rejected.NoSensorPair)
    }

    @Test
    fun addEntry_stableBg_storesThePair() = runTest {
        whenever(persistenceLayer.getBgReadingsDataFromTimeToTime(any(), any(), any())).thenReturn(listOf(bgReading(now - T.mins(2).msecs(), 140.0)))
        val result = plugin.addEntry(160.0, now)
        assertThat(result).isEqualTo(AddEntryResult.Accepted)
        val captor = argumentCaptor<CAL>()
        verify(persistenceLayer).insertOrUpdateCalibrationEntry(captor.capture())
        assertThat(captor.firstValue.fingerstickMgdl).isEqualTo(160.0)
        assertThat(captor.firstValue.sensorMgdlAtPairing).isEqualTo(140.0)
    }

    // ------------ helpers ------------

    private fun entry(sensor: Double, fs: Double, hoursAgo: Long) =
        CAL(id = 0L, timestamp = now - T.hours(hoursAgo).msecs(), fingerstickMgdl = fs, sensorMgdlAtPairing = sensor)

    private fun entries() = listOf(
        CAL(id = 0L, timestamp = now - T.hours(6).msecs(), fingerstickMgdl = 110.0, sensorMgdlAtPairing = 100.0),
        CAL(id = 0L, timestamp = now - T.hours(3).msecs(), fingerstickMgdl = 220.0, sensorMgdlAtPairing = 200.0)
    )

    /** Six values of 150 mg/dL, newest first, 5 minutes apart, all after the last entry. */
    private fun series() = (0 until 6).map { value(now - T.mins(5L * it).msecs(), 150.0) }.toMutableList()

    private fun value(ts: Long, v: Double) = InMemoryGlucoseValue(
        timestamp = ts,
        value = v,
        trendArrow = TrendArrow.NONE,
        sourceSensor = SourceSensor.UNKNOWN
    )

    private fun sensorChange(timestamp: Long): TE =
        TE(timestamp = timestamp, type = TE.Type.SENSOR_CHANGE, glucoseUnit = GlucoseUnit.MGDL)

    private fun bgReading(timestamp: Long, value: Double): GV = GV(
        timestamp = timestamp,
        value = value,
        raw = null,
        noise = null,
        trendArrow = TrendArrow.NONE,
        sourceSensor = SourceSensor.UNKNOWN
    )
}
