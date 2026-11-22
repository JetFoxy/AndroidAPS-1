package app.aaps.pump.equil.manager

import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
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
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

/**
 * P.E2 of doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md: a pump alarm raised from a history
 * record must carry its full `(port, type, level, parm)` wire triple and the record's event index
 * on [EventEquilAlarm], so Lumipod can classify it (`LumipodAlarmTable`) and acknowledge the real
 * event — the old event carried only the resolved message string, which is what left occlusion
 * during basal unclassifiable and unlogged.
 *
 * The record layout is the one `decodeHistory` reads (verified identical for equil and Lumipod
 * parses): `[6..11]` pump date, `[12]` battery, `[13]` insulin, `[14..15]` rate, `[16..17]`
 * largeRate, `[18..19]` index LE, `[20]` port, `[21]` type, `[22]` level, `[23]` parm.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EquilManagerAlarmTripleTest {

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

    @BeforeEach
    fun setUp() {
        sut = EquilManager(
            aapsLogger, rxBus, preferences, rh, pumpSync, equilBLE, equilHistoryRecordDao,
            equilHistoryPumpDao, { mock<PumpEnactResult>() }, dateUtil,
            ch, bolusProgressData, CoroutineScope(UnconfinedTestDispatcher())
        )
    }

    private fun historyRecordBytes(port: Int, type: Int, level: Int, parm: Int, index: Int): ByteArray =
        ByteArray(4) + byteArrayOf(
            0x11, 0x20,                       // [4][5] CMD_DATA/SUBTYPE (values irrelevant here)
            26, 11, 22, 10, 0, 0,             // [6..11] pump date 2026-11-22 10:00:00
            90, 150.toByte(),                 // [12][13] battery, insulin
            0, 0,                             // [14][15] rate
            0, 0,                             // [16][17] largeRate
            (index and 0xff).toByte(), ((index shr 8) and 0xff).toByte(), // [18][19] index LE
            port.toByte(), type.toByte(), level.toByte(), parm.toByte()   // [20..23]
        )

    private fun sentAlarms(): List<EventEquilAlarm> {
        val captor = argumentCaptor<app.aaps.core.interfaces.rx.events.Event>()
        verify(rxBus, atLeastOnce()).send(captor.capture())
        return captor.allValues.filterIsInstance<EventEquilAlarm>()
    }

    @Test
    fun `an occlusion history record raises an alarm carrying the full wire triple`() {
        whenever(rh.gs(eq(app.aaps.pump.equil.R.string.equil_history_item3))).thenReturn("Detected infusion blockage")

        sut.decodeHistory(historyRecordBytes(port = 4, type = 2, level = 2, parm = 2, index = 1700))

        val alarms = sentAlarms()
        assertThat(alarms).hasSize(1)
        with(alarms.single()) {
            assertThat(tips).isEqualTo("Detected infusion blockage")
            assertThat(port).isEqualTo(4)
            assertThat(type).isEqualTo(2)
            assertThat(level).isEqualTo(2)
            assertThat(parm).isEqualTo(2)
            assertThat(eventIndex).isEqualTo(1700)
        }
    }

    @Test
    fun `a record equil's table does not resolve sends no alarm`() {
        whenever(rh.gs(any<Int>())).thenReturn("")

        sut.decodeHistory(historyRecordBytes(port = 4, type = 0, level = 0, parm = 0, index = 1701))

        val captor = argumentCaptor<app.aaps.core.interfaces.rx.events.Event>()
        verify(rxBus, atLeastOnce()).send(captor.capture())
        assertThat(captor.allValues.filterIsInstance<EventEquilAlarm>()).isEmpty()
    }

    @Test
    fun `alarm-less records still never raise an alarm with a stale triple`() {
        whenever(rh.gs(any<Int>())).thenReturn("")

        sut.decodeHistory(historyRecordBytes(port = 4, type = 12, level = 0, parm = 0, index = 1702))

        verify(rxBus, never()).send(org.mockito.kotlin.any<EventEquilAlarm>())
    }
}
