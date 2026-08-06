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

class CmdHistoryGet(
    var currentIndex: Int,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    private val dateUtil: DateUtil,
    equilManager: EquilManager
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager) {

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
        buf.put(LumipodOperationalCodec.SUBTYPE_TIME)  // 0x01 in GET mode = GET_DEVICE_INFO
        buf.putShort(currentIndex.toShort())
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun parseOperationalResponse(plaintext: ByteArray) {
        val year = plaintext[2].toInt() and 0xff
        val month = plaintext[3].toInt() and 0xff
        val day = plaintext[4].toInt() and 0xff
        val hour = plaintext[5].toInt() and 0xff
        val min = plaintext[6].toInt() and 0xff
        val second = plaintext[7].toInt() and 0xff
        val calendar = Calendar.getInstance()
        calendar.set(Calendar.YEAR, year + 2000)
        calendar.set(Calendar.MONTH, month - 1)
        calendar.set(Calendar.DAY_OF_MONTH, day)
        calendar.set(Calendar.HOUR_OF_DAY, hour)
        calendar.set(Calendar.MINUTE, min)
        calendar.set(Calendar.SECOND, second)
        calendar.set(Calendar.MILLISECOND, 0)
        timestamp = calendar.timeInMillis
        battery = plaintext[8].toInt() and 0xff
        medicine = plaintext[9].toInt() and 0xff
        rate = (plaintext[10].toInt() and 0xff) or ((plaintext[11].toInt() and 0xff) shl 8)
        largeRate = byteArrayOf(plaintext[12], plaintext[13]).joinToString("") { "%02x".format(it) }
        index = (plaintext[14].toInt() and 0xff) or ((plaintext[15].toInt() and 0xff) shl 8)
        type = plaintext[17].toInt() and 0xff
        level = plaintext[18].toInt() and 0xff
        parm = plaintext[19].toInt() and 0xff
        if (currentIndex != 0) equilManager.decodeHistory(plaintext)
        currentIndex = index
        equilManager.setLastDataTime(System.currentTimeMillis())
        aapsLogger.debug(LTag.PUMPCOMM, toString())
    }

    override fun toString(): String =
        "CmdHistoryGet{battery=$battery, medicine=$medicine, rate=$rate, largeRate=$largeRate, date=${dateUtil.dateAndTimeAndSecondsString(timestamp)}, index=$index, type=$type, level=$level, parm=$parm}"

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
