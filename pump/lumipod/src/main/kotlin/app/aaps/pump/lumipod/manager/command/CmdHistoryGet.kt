package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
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
        if (currentIndex != 0) equilManager.decodeHistory(plaintext)
        currentIndex = index
        equilManager.setLastDataTime(System.currentTimeMillis())
        aapsLogger.debug(LTag.PUMPCOMM, toString())
    }

    override fun toString(): String =
        "CmdHistoryGet{battery=$battery, medicine=$medicine, rate=$rate, largeRate=$largeRate, date=${dateUtil.dateAndTimeAndSecondsString(timestamp)}, index=$index, type=$type, level=$level, parm=$parm}"

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
