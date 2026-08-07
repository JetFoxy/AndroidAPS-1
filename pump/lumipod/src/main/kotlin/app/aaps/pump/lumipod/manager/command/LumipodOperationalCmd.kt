package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.notifyAll
import app.aaps.pump.equil.manager.AESUtil
import app.aaps.pump.equil.manager.EquilCmdModel
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.EquilResponse
import app.aaps.pump.equil.manager.Utils
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import java.nio.ByteBuffer

abstract class LumipodOperationalCmd(
    createTime: Long,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : app.aaps.pump.equil.manager.command.BaseCmd(
    createTime, aapsLogger, preferences, equilManager
) {

    abstract fun buildPayload(): ByteArray

    // Accumulate response frames locally instead of polluting BaseCmd.response.send
    private val rawFrames = mutableListOf<ByteArray>()

    private var attempts = 0

    override fun getEquilResponse(): EquilResponse? {
        config = false
        isEnd = false
        response = EquilResponse(createTime)
        rawFrames.clear()
        attempts = 0
        try {
            val payload = buildPayload()
            aapsLogger.debug(LTag.PUMPCOMM, "OpCmd send: ${payload.joinToString { "%02x".format(it) }}")
            val model = LumipodOperationalState.encrypt(payload)
            return responseCmd(model, DEFAULT_PORT + "0000")
        } catch (e: Exception) {
            aapsLogger.debug(LTag.PUMPCOMM, "OpCmd encrypt error: ${e.message}")
            fail()
        }
        return null
    }

    override fun getNextEquilResponse(): EquilResponse? = getEquilResponse()

    override fun decodeEquilPacket(data: ByteArray): EquilResponse? {
        if (!checkData(data)) return null
        // Filter by port: operational commands use 0x0F, reject residual frames
        if (data.size >= 5) {
            val portByte = data[0].toInt() and 0xff
            if (portByte != 0x00 && portByte != 0x0f) return null
        }
        rawFrames.add(data)
        val flag = isEnd(data[4])
        if (!flag) return null
        try {
            val plaintext = decodeFromLocalFrames()
            rawFrames.clear()
            parseOperationalResponse(plaintext)
            synchronized(this) {
                cmdSuccess = true
                notifyAll()
            }
        } catch (e: Exception) {
            aapsLogger.debug(LTag.PUMPCOMM, "OpCmd decode error #$attempts: ${e.message}")
            rawFrames.clear()
            if (attempts < 5 && e.message?.contains("BAD_DECRYPT") == true) {
                attempts++
                return null  // wait for real response, don't fail yet
            }
            fail()
        }
        return null
    }

    override fun decode(): EquilResponse? = null
    override fun decodeConfirm(): EquilResponse? = null

    private fun decodeFromLocalFrames(): ByteArray {
        val list = mutableListOf<Byte>()
        for ((i, frame) in rawFrames.withIndex()) {
            val bs = frame
            if (i == 0) {
                for (j in bs.size - 4 until bs.size) list.add(bs[j])
            } else {
                for (j in 6 until bs.size) list.add(bs[j])
            }
        }
        val bytes = list.toByteArray()
        val tag = Utils.bytesToHex(bytes.copyOfRange(0, 16)).lowercase()
        val iv = Utils.bytesToHex(bytes.copyOfRange(16, 28)).lowercase()
        val ct = Utils.bytesToHex(bytes.copyOfRange(28, bytes.size)).lowercase()
        val model = EquilCmdModel().apply {
            this.tag = tag
            this.iv = iv
            ciphertext = ct
        }
        aapsLogger.debug(LTag.PUMPCOMM, "OpCmd frames=${rawFrames.size} ctLen=${ct.length}")
        return Utils.hexStringToBytes(AESUtil.decrypt(model, LumipodOperationalState.getKey()))
    }

    open fun parseOperationalResponse(plaintext: ByteArray) {
        // Default: no-op. Subclasses override to parse response data.
    }

    private fun fail() {
        synchronized(this) {
            cmdSuccess = false
            notifyAll()
        }
    }
}
