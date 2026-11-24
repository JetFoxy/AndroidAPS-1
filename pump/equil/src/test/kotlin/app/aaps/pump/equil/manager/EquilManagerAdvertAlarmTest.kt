package app.aaps.pump.equil.manager

import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.Event
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.ble.EquilBLE
import app.aaps.pump.equil.database.EquilHistoryPumpDao
import app.aaps.pump.equil.database.EquilHistoryRecordDao
import app.aaps.pump.equil.events.EventEquilAlarm
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.Calendar

/**
 * P.R1 of doc/LUMIPOD_REALTIME_WIRING_PLAN_2026-11-24.md: the pump's advertisement already carries
 * the newest event triple at [25..27], so an occlusion must reach the user without waiting for the
 * next history walk after a reconnect. The gate is the ALERT subset transcribed from 2.4.2
 * `ALERT_TYPE` into [PumpEvent.isRealtimeAlert]; deduplication is by the advertisement's history
 * index because the same advertisement is received every scan cycle.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EquilManagerAdvertAlarmTest {

    @Mock lateinit var aapsLogger: AAPSLogger
    @Mock lateinit var rxBus: RxBus
    @Mock lateinit var preferences: Preferences
    @Mock lateinit var rh: ResourceHelper
    @Mock lateinit var pumpSync: PumpSync
    @Mock lateinit var equilBLE: EquilBLE
    @Mock lateinit var equilHistoryRecordDao: EquilHistoryRecordDao
    @Mock lateinit var equilHistoryPumpDao: EquilHistoryPumpDao
    @Mock lateinit var dateUtil: DateUtil
    @Mock lateinit var ch: ConcentrationHelper
    @Mock lateinit var bolusProgressData: BolusProgressData

    private lateinit var sut: EquilManager

    private val now = 1656358822000L
    private val minute = 60_000L

    @BeforeEach
    fun setUp() {
        whenever(dateUtil.now()).thenReturn(now)
        sut = EquilManager(
            aapsLogger, rxBus, preferences, rh, pumpSync, equilBLE, equilHistoryRecordDao,
            equilHistoryPumpDao, { mock<PumpEnactResult>() }, dateUtil,
            ch, bolusProgressData, CoroutineScope(UnconfinedTestDispatcher())
        )
    }

    /**
     * [11..16] pump date, [17] battery, [18] insulin, [23..24] history index LE,
     * [25..27] port/type/level of the newest event.
     */
    private fun advertBytes(port: Int, type: Int, level: Int, index: Int, pumpTime: Long = dateUtil.now()): ByteArray =
        ByteArray(28).also {
            val pumpDate = Calendar.getInstance().apply { timeInMillis = pumpTime }
            it[11] = (pumpDate.get(Calendar.YEAR) - 2000).toByte()
            it[12] = (pumpDate.get(Calendar.MONTH) + 1).toByte()
            it[13] = pumpDate.get(Calendar.DAY_OF_MONTH).toByte()
            it[14] = pumpDate.get(Calendar.HOUR_OF_DAY).toByte()
            it[15] = pumpDate.get(Calendar.MINUTE).toByte()
            it[16] = pumpDate.get(Calendar.SECOND).toByte()
            it[17] = 90.toByte()
            it[18] = 150.toByte()
            it[23] = (index and 0xff).toByte()
            it[24] = ((index shr 8) and 0xff).toByte()
            it[25] = port.toByte()
            it[26] = type.toByte()
            it[27] = level.toByte()
        }

    private fun sentAlarms(): List<EventEquilAlarm> {
        val captor = argumentCaptor<Event>()
        verify(rxBus, atLeastOnce()).send(captor.capture())
        return captor.allValues.filterIsInstance<EventEquilAlarm>()
    }

    @Test
    fun `an occlusion in the advertisement raises an alarm carrying the advertised index`() {
        sut.decodeData(advertBytes(port = 4, type = 2, level = 2, index = 1700))

        val alarms = sentAlarms()
        assertThat(alarms).hasSize(1)
        with(alarms.single()) {
            assertThat(port).isEqualTo(4)
            assertThat(type).isEqualTo(2)
            assertThat(level).isEqualTo(2)
            assertThat(eventIndex).isEqualTo(1700)
        }
    }

    @Test
    fun `the same advertised index repeated on the next scan raises no second alarm`() {
        sut.decodeData(advertBytes(port = 4, type = 2, level = 2, index = 1700))
        sut.decodeData(advertBytes(port = 4, type = 2, level = 2, index = 1700))

        assertThat(sentAlarms()).hasSize(1)
    }

    @Test
    fun `a new advertised index raises a new alarm`() {
        sut.decodeData(advertBytes(port = 4, type = 2, level = 2, index = 1700))
        sut.decodeData(advertBytes(port = 4, type = 2, level = 2, index = 1701))

        val alarms = sentAlarms()
        assertThat(alarms).hasSize(2)
        assertThat(alarms[1].eventIndex).isEqualTo(1701)
    }

    @Test
    fun `a rewind triple in the advertisement raises no alarm`() {
        sut.decodeData(advertBytes(port = 4, type = 8, level = 0, index = 1702))

        assertThat(sentAlarms()).isEmpty()
    }

    @Test
    fun `an advertisement with no history yet raises no alarm`() {
        sut.decodeData(advertBytes(port = 4, type = 2, level = 2, index = 0))

        assertThat(sentAlarms()).isEmpty()
    }

    @Test
    fun `a fresh advertised date makes the alarm sound`() {
        sut.decodeData(advertBytes(port = 4, type = 2, level = 2, index = 1700, pumpTime = dateUtil.now() - minute))

        assertThat(sentAlarms().single().sound).isTrue()
    }

    @Test
    fun `an advertised date two hours old makes the alarm silent`() {
        sut.decodeData(advertBytes(port = 4, type = 2, level = 2, index = 1700, pumpTime = dateUtil.now() - 120 * minute))

        assertThat(sentAlarms().single().sound).isFalse()
    }
}
