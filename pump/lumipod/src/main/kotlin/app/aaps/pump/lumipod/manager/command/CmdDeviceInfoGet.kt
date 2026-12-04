package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.AESUtil
import app.aaps.pump.equil.manager.EquilCmdModel
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.EquilResponse
import app.aaps.pump.equil.manager.Utils
import app.aaps.pump.lumipod.keys.LumipodStringKey
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CmdDeviceInfoGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : app.aaps.pump.equil.manager.command.BaseCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager) {

    var deviceInfo: LumipodDeviceInfo? = null
        private set

    override fun getEquilResponse(): EquilResponse? {
        config = false
        isEnd = false
        response = EquilResponse(createTime)
        return try {
            val key = Utils.hexStringToBytes(preferences.get(LumipodStringKey.Password))
            val inner = byteArrayOf(PORT_DEVICE_INFO, OPCODE_GET_DEVICE_INFO)
            val model = AESUtil.aesEncrypt(key, inner)
            responseCmd(model, "0000")
        } catch (e: Exception) {
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod CmdDeviceInfoGet request error: ${e.message}")
            synchronized(this) {
                cmdSuccess = false
            }
            null
        }
    }

    override fun getNextEquilResponse(): EquilResponse? = getEquilResponse()

    override fun decodeEquilPacket(data: ByteArray): EquilResponse? {
        if (!checkData(data)) return null
        val code = data[4]
        val intValue = getIndex(code)
        if (rspIndex == intValue) return null
        val flag = isEnd(code)
        val buffer = ByteBuffer.wrap(data)
        response!!.add(buffer)
        if (!flag) return null
        return try {
            decode()
            isEnd = true
            response = EquilResponse(createTime)
            rspIndex = intValue
            null
        } catch (e: Exception) {
            response = EquilResponse(createTime)
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod CmdDeviceInfoGet decode error: ${e.message}")
            null
        }
    }

    override fun decode(): EquilResponse? {
        val model = decodeModel()
        val key = Utils.hexStringToBytes(preferences.get(LumipodStringKey.Password))
        val plaintext = Utils.hexStringToBytes(AESUtil.decrypt(model, key))
        require(plaintext.size > MIN_DEVICE_INFO_LEN) {
            "device info response too short: ${plaintext.size}"
        }
        val capacity = ByteBuffer.wrap(plaintext, OFFSET_CAPACITY, 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .int
        val edition = parseSsoString(plaintext, OFFSET_EDITION)
        deviceInfo = LumipodDeviceInfo(capacity = capacity, edition = edition)
        equilManager.setFirmwareVersion(edition)
        synchronized(this) {
            cmdSuccess = true
            (this as Object).notifyAll()
        }
        return null
    }

    override fun decodeConfirm(): EquilResponse? = null

    override fun getEventType(): EquilHistoryRecord.EventType? = null

    private fun parseSsoString(data: ByteArray, baseOffset: Int): String {
        if (baseOffset >= data.size) return ""
        val inlineLength = data.getOrNull(baseOffset + 1)?.toInt()?.and(0xff) ?: 0
        val inlineStart = baseOffset + 1
        if ((data[baseOffset].toInt() and 0x01) == 0 && inlineLength > 0 && inlineStart + inlineLength <= data.size) {
            return String(data, inlineStart, inlineLength, Charsets.UTF_8).trimEnd('\u0000')
        }
        val maxEnd = minOf(data.size, baseOffset + 17)
        val zeroTerminator = (inlineStart until maxEnd).firstOrNull { data[it] == 0.toByte() } ?: maxEnd
        return String(data, inlineStart, zeroTerminator - inlineStart, Charsets.UTF_8).trimEnd('\u0000')
    }

    private companion object {

        const val PORT_DEVICE_INFO: Byte = 0x00
        const val OPCODE_GET_DEVICE_INFO: Byte = 0x02
        const val MIN_DEVICE_INFO_LEN = 0x13
        const val OFFSET_CAPACITY = 0x1c
        const val OFFSET_EDITION = 0x20
    }
}

data class LumipodDeviceInfo(
    val capacity: Int,
    val edition: String
)
