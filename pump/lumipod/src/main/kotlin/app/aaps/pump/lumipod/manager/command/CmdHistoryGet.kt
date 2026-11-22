package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.data.time.T
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.events.EventEquilAlarm
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodAlarmEvent
import app.aaps.pump.lumipod.manager.LumipodAlarmTable
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdHistoryGet(
    var currentIndex: Int,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    private val dateUtil: DateUtil,
    private val rh: ResourceHelper,
    private val rxBus: RxBus,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONFIG

    private var battery = 0
    private var medicine = 0
    private var rate = 0
    private var largeRate = ""
    private var timestamp = 0L
    private var index = 0
    private var recordPort = 0
    private var type = 0
    private var level = 0
    private var parm = 0

    override fun buildPayload(): ByteArray {
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_GET)
        buf.put(LumipodOperationalCodec.SUBTYPE_DEVICE_INFO)
        buf.putShort(currentIndex.toShort())
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun parseOperationalResponse(plaintext: ByteArray) {
        if (plaintext.size < 24 || plaintext[4] != LumipodOperationalCodec.CMD_DATA || plaintext[5] != LumipodOperationalCodec.SUBTYPE_DEVICE_INFO) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdHistoryGet invalid response length=${plaintext.size}")
            return
        }
        val year = plaintext[6].toInt() and 0xff
        val month = plaintext[7].toInt() and 0xff
        val day = plaintext[8].toInt() and 0xff
        val hour = plaintext[9].toInt() and 0xff
        val min = plaintext[10].toInt() and 0xff
        val second = plaintext[11].toInt() and 0xff
        val calendar = Calendar.getInstance()
        calendar.set(Calendar.YEAR, year + 2000)
        calendar.set(Calendar.MONTH, month - 1)
        calendar.set(Calendar.DAY_OF_MONTH, day)
        calendar.set(Calendar.HOUR_OF_DAY, hour)
        calendar.set(Calendar.MINUTE, min)
        calendar.set(Calendar.SECOND, second)
        calendar.set(Calendar.MILLISECOND, 0)
        timestamp = calendar.timeInMillis
        battery = plaintext[12].toInt() and 0xff
        medicine = plaintext[13].toInt() and 0xff
        rate = (plaintext[14].toInt() and 0xff) or ((plaintext[15].toInt() and 0xff) shl 8)
        largeRate = byteArrayOf(plaintext[16], plaintext[17]).joinToString("") { "%02x".format(it) }
        index = (plaintext[18].toInt() and 0xff) or ((plaintext[19].toInt() and 0xff) shl 8)
        recordPort = plaintext[20].toInt() and 0xff
        type = plaintext[21].toInt() and 0xff
        level = plaintext[22].toInt() and 0xff
        parm = plaintext[23].toInt() and 0xff
        // PLAN O.3.1: do NOT call equilManager.setCurrentInsulin(medicine) (or setBattery) here.
        // The history walk lags the live pump by dozens of records (one record fetched per poll),
        // so `medicine`/`battery` from a history record are stale — verified on hardware 2026-08-30
        // where a read of index 1637 (13.08) overwrote the fresh index-1686 advertisement value and
        // showed the operator a two-week-old reservoir. The live reservoir/battery come from the BLE
        // advertisement parsed in EquilManager.decodeData (EquilBLE.kt:517), which is fresh by
        // construction and needs no catching up. This also keeps `medicine == 0` on rewind-phase
        // records (type 7/8, K.3.10) from ever reaching currentInsulin (closes PLAN N.3).
        // CmdHistoryGet's job here is only the event log via decodeHistory below.
        if (currentIndex != 0) {
            equilManager.decodeHistory(plaintext)
            // P.E1 (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md): the last-read pointer advances
            // on a successful decode, by the record's own index — mirroring equil's
            // setStartHistoryIndex(historyGet.currentIndex) — never by the advertisement, which
            // stops while the pod is connected and froze the old single-read poll. Index 0 is no
            // record at all (the pump counts from 1): advancing onto it would send the next walk
            // back to index 1 and re-read the whole log every poll.
            if (index > 0) equilManager.setStartHistoryIndex(index)
        }
        currentIndex = index
        equilManager.setLastDataTime(System.currentTimeMillis())
        // P.E2 (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md): alert-grade pump events
        // (occlusion, motor error, empties, ...) are logged loudly with their official 2.4.2 name,
        // so a delivery-stopping event is findable in the logs even before any notification wiring
        // runs. The WARN gate is the alert gate, not the RECOVER set: rewinding/priming are
        // recoveries of the fill kind, not faults, and a WARN at every reservoir change would train
        // the operator that WARN does not mean a problem. Ordinary records keep the debug toString
        // below.
        val event = LumipodAlarmEvent.eventOf(recordPort, type, level)
        if (LumipodAlarmTable.isUserFacingAlarm(recordPort, type, level)) {
            aapsLogger.warn(
                LTag.PUMPCOMM,
                "Lumipod pump event index=$index ${LumipodAlarmEvent.nameOf(event) ?: "0x" + event.toString(16)} " +
                    "(port=$recordPort type=$type level=$level parm=$parm)"
            )
        }
        // P.E3 completion (doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md): equil's shared alarm
        // table resolves only seven triples, and battery-empty (5,0,2), button-error (5,2,2) (also
        // the reservoir/battery-low warnings, about-to-auto-off) are not among them — decodeHistory
        // raised nothing for those, the subscriber's ALERT gate never saw them, and a pod that had
        // stopped for them stayed silent in AAPS. Raise here, from the Lumipod driver, with the
        // official 2.4.2 text. A triple the shared table does resolve keeps equil's (localized)
        // text and equil's own raise — the empty-check prevents double-raising it.
        if (index > 0 && LumipodAlarmTable.isUserFacingAlarm(recordPort, type, level) && equilManager.getEquilError(recordPort, type, level).isNullOrEmpty()) {
            val tips = LumipodAlarmEvent.textResOf(event)?.let { rh.gs(it) }
                ?: (LumipodAlarmEvent.nameOf(event) ?: "Lumipod event 0x${event.toString(16)}")
            val recent = System.currentTimeMillis() - timestamp < T.mins(EquilManager.ALARM_SOUND_MAX_AGE_MINUTES).msecs()
            rxBus.send(EventEquilAlarm(tips, sound = recent, port = recordPort, type = type, level = level, parm = parm, eventIndex = index))
        }
        aapsLogger.debug(LTag.PUMPCOMM, toString())
    }

    override fun toString(): String =
        "CmdHistoryGet{battery=$battery, medicine=$medicine, rate=$rate, largeRate=$largeRate, date=${dateUtil.dateAndTimeAndSecondsString(timestamp)}, index=$index, port=$recordPort, type=$type, level=$level, parm=$parm}"

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
