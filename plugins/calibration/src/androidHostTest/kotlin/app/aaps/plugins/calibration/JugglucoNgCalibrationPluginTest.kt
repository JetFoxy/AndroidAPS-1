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
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.calibration.jugglucong.CalibrationMath
import app.aaps.plugins.calibration.keys.JugglucoNgCalibrationStringKey
import app.aaps.shared.tests.TestBase
import app.aaps.shared.tests.generatedTextResolver
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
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
        plugin = JugglucoNgCalibrationPlugin(
            aapsLogger, rh, preferences, notificationManager, dateUtil, persistenceLayer, glucoseStatusProvider, rxBus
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
