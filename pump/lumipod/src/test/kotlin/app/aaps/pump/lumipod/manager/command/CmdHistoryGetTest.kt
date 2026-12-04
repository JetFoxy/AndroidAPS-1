package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/**
 * PLAN O.3.1: `CmdHistoryGet` must never write live pump state. The history walk lags the live pump
 * by dozens of records (one fetched per poll), so a history record's `medicine`/`battery` byte is
 * stale by construction -- verified on hardware 2026-08-30, where a read of index 1637 (dated 13.08)
 * overwrote the fresh index-1686 value that `EquilManager.decodeData` derives from the BLE
 * advertisement (`EquilBLE.kt:517`) moments earlier. The live reservoir/battery must come from that
 * advertisement parse only; `CmdHistoryGet`'s job is the event log via `decodeHistory`.
 *
 * This also closes PLAN N.3: `medicine` reads 0 on rewind-phase records (`type` 7/8, K.3.10), which
 * used to get written straight into `currentInsulin` and made `deliverBolus` reject with "not enough
 * insulin" for 25-70 s after every fill. With the write gone entirely, that path is not merely
 * unlikely -- it no longer exists.
 */
class CmdHistoryGetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()
    private val bus = mock<RxBus>()

    /**
     * `[seq][marker x3]` header (contents irrelevant) followed by a 20-byte history record body:
     * `[CMD_DATA][SUBTYPE_DEVICE_INFO][YY][MM][DD][HH][MM][SS][battery][medicine][rate lo][rate hi]
     * [largeRate lo][largeRate hi][index lo][index hi][port][type][level][parm]`.
     */
    private fun historyPlaintext(battery: Int, medicine: Int, type: Int, index: Int, port: Int = 0, level: Int = 0, parm: Int = 0): ByteArray =
        ByteArray(4) + byteArrayOf(
            LumipodOperationalCodec.CMD_DATA, LumipodOperationalCodec.SUBTYPE_DEVICE_INFO,
            26, 8, 30, 12, 0, 0,               // date: 2026-08-30 12:00:00
            battery.toByte(), medicine.toByte(),
            0, 0,                               // rate
            0, 0,                               // largeRate
            (index and 0xff).toByte(), ((index shr 8) and 0xff).toByte(),
            port.toByte(),                      // [20] port — the byte toString used to swallow (P.7 confusion)
            type.toByte(),
            level.toByte(),
            parm.toByte()
        )

    @Test
    fun `parseOperationalResponse never writes live reservoir or battery, even for a fresh record`() {
        val cmd = CmdHistoryGet(1637, aapsLogger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(historyPlaintext(battery = 40, medicine = 145, type = 0, index = 1638))

        verify(equilManager, never()).setCurrentInsulin(any())
        verify(equilManager, never()).setBattery(any())
    }

    @Test
    fun `a rewind-phase record with medicine zero still never reaches setCurrentInsulin`() {
        // K.3.10: type 7/8 records carry medicine = 0 for 25-70 s after every fill. PLAN N.3's
        // "not enough insulin" defect only existed because that zero used to be written through.
        val cmd = CmdHistoryGet(1637, aapsLogger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(historyPlaintext(battery = 40, medicine = 0, type = 8, index = 1638))

        verify(equilManager, never()).setCurrentInsulin(any())
        verify(equilManager, never()).setBattery(any())
    }

    @Test
    fun `history is still decoded for event sync when currentIndex is nonzero`() {
        val cmd = CmdHistoryGet(1637, aapsLogger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(historyPlaintext(battery = 40, medicine = 145, type = 0, index = 1638))

        verify(equilManager).decodeHistory(any())
    }

    @Test
    fun `history decode is skipped when currentIndex is zero`() {
        val cmd = CmdHistoryGet(0, aapsLogger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(historyPlaintext(battery = 40, medicine = 145, type = 0, index = 1))

        verify(equilManager, never()).decodeHistory(any())
    }

    // --- P.E2 (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md): the record's port byte must be
    // visible in toString (its omission is what made the P.7 record layout look uncomposable), and
    // alert/recover-grade events must be logged loudly with their official 2.4.2 name. ---

    @Test
    fun `toString reports the record's port byte`() {
        val cmd = CmdHistoryGet(1637, aapsLogger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(
            historyPlaintext(battery = 40, medicine = 145, type = 2, index = 1638, port = 4, level = 2, parm = 2)
        )

        org.junit.jupiter.api.Assertions.assertTrue(cmd.toString().contains("port=4"), cmd.toString())
    }

    @Test
    fun `an alert-grade event record is logged at warn with its official name`() {
        val logger = org.mockito.kotlin.mock<app.aaps.core.interfaces.logging.AAPSLogger>()
        val cmd = CmdHistoryGet(1637, logger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(
            historyPlaintext(battery = 40, medicine = 145, type = 2, index = 1638, port = 4, level = 2, parm = 2)
        )

        val msg = org.mockito.kotlin.argumentCaptor<String>()
        verify(logger).warn(
            org.mockito.kotlin.eq(app.aaps.core.interfaces.logging.LTag.PUMPCOMM),
            msg.capture()
        )
        org.junit.jupiter.api.Assertions.assertTrue(msg.firstValue.contains("ALARM_PUMP_OCCLUSION"), msg.firstValue)
    }

    @Test
    fun `an ordinary record is not logged at warn`() {
        val logger = org.mockito.kotlin.mock<app.aaps.core.interfaces.logging.AAPSLogger>()
        val cmd = CmdHistoryGet(1637, logger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(
            historyPlaintext(battery = 40, medicine = 145, type = 0, index = 1638, port = 4, level = 0, parm = 0)
        )

        verify(logger, never()).warn(
            org.mockito.kotlin.eq(app.aaps.core.interfaces.logging.LTag.PUMPCOMM),
            org.mockito.kotlin.any()
        )
    }

    @Test
    fun `a routine fill rewind is not logged at warn either`() {
        // (4,8,0) rewinding is a RECOVER-event but not a fault: it happens at every reservoir change,
        // and a WARN every fill trains the operator that WARN does not mean a problem. Faults are all
        // in the ALERT set, so the WARN gate is the alert gate; fill-kind recoveries stay at DEBUG.
        val logger = org.mockito.kotlin.mock<app.aaps.core.interfaces.logging.AAPSLogger>()
        val cmd = CmdHistoryGet(1637, logger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(
            historyPlaintext(battery = 40, medicine = 0, type = 8, index = 1703, port = 4, level = 0, parm = 0)
        )

        verify(logger, never()).warn(
            org.mockito.kotlin.eq(app.aaps.core.interfaces.logging.LTag.PUMPCOMM),
            org.mockito.kotlin.any()
        )
    }

    // --- P.E3 completion (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md): equil's shared alarm
    // table resolves only seven triples — battery-empty (5,0,2) and button-error (5,2,2) (and the
    // reservoir/battery-low warnings) are not among them, so those alarms never reached
    // EventEquilAlarm and a pod that stopped for them stayed silent in AAPS. The Lumipod driver
    // raises them itself, with the official 2.4.2 text. ---

    @Test
    fun `a battery-empty record raises the alarm the shared equil table cannot`() {
        whenever(equilManager.getEquilError(5, 0, 2)).thenReturn("")
        whenever(rh.gs(app.aaps.pump.lumipod.R.string.lumipod_alert_battery_empty)).thenReturn("Out of battery - delivery stopped!")
        val cmd = CmdHistoryGet(1637, aapsLogger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(
            historyPlaintext(battery = 5, medicine = 145, type = 0, index = 1700, port = 5, level = 2, parm = 2)
        )

        val captor = org.mockito.kotlin.argumentCaptor<app.aaps.core.interfaces.rx.events.Event>()
        verify(bus).send(captor.capture())
        val alarm = captor.firstValue as app.aaps.pump.equil.events.EventEquilAlarm
        org.junit.jupiter.api.Assertions.assertEquals("Out of battery - delivery stopped!", alarm.tips)
        org.junit.jupiter.api.Assertions.assertEquals(5, alarm.port)
        org.junit.jupiter.api.Assertions.assertEquals(0, alarm.type)
        org.junit.jupiter.api.Assertions.assertEquals(2, alarm.level)
        org.junit.jupiter.api.Assertions.assertEquals(2, alarm.parm)
        org.junit.jupiter.api.Assertions.assertEquals(1700, alarm.eventIndex)
        // the plaintext helper's record date (2026-08-30) is always in the past: a walked-backlog
        // replay must arrive silent, exactly like equil's own late-alarm handling
        org.junit.jupiter.api.Assertions.assertFalse(alarm.sound)
    }

    @Test
    fun `a record the shared equil table resolves is not raised twice`() {
        whenever(equilManager.getEquilError(4, 2, 2)).thenReturn("Detected infusion blockage")
        val cmd = CmdHistoryGet(1637, aapsLogger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(
            historyPlaintext(battery = 40, medicine = 145, type = 2, index = 1701, port = 4, level = 2, parm = 2)
        )

        verify(bus, never()).send(org.mockito.kotlin.any())
    }

    @Test
    fun `a button-error record raises with its official text`() {
        whenever(equilManager.getEquilError(5, 2, 2)).thenReturn("")
        whenever(rh.gs(app.aaps.pump.lumipod.R.string.lumipod_alert_button_error)).thenReturn("Pump button malfunction!")
        val cmd = CmdHistoryGet(1637, aapsLogger, preferences, dateUtil, rh, bus, equilManager, operationalState)

        cmd.parseOperationalResponse(
            historyPlaintext(battery = 90, medicine = 100, type = 2, index = 1702, port = 5, level = 2, parm = 0)
        )

        val captor = org.mockito.kotlin.argumentCaptor<app.aaps.core.interfaces.rx.events.Event>()
        verify(bus).send(captor.capture())
        org.junit.jupiter.api.Assertions.assertEquals(
            "Pump button malfunction!",
            (captor.firstValue as app.aaps.pump.equil.events.EventEquilAlarm).tips
        )
    }
}
