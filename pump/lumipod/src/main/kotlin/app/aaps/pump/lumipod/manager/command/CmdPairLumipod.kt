package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.notifyAll
import app.aaps.pump.equil.manager.AESUtil
import app.aaps.pump.equil.manager.EquilCmdModel
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.EquilPacketCodec
import app.aaps.pump.equil.manager.EquilResponse
import app.aaps.pump.equil.manager.Utils
import app.aaps.pump.lumipod.manager.LumipodPairing
import java.nio.ByteBuffer

/**
 * Lumipod BLE pairing command integrating the 3-stage state machine
 * with the Equil AES-GCM + packet-framing transport layer.
 *
 * Flow (reuses Equil [EquilPacketCodec] and [AESUtil]):
 * 1. App sends stage-1 inner packet `[0x0D, 0x07]` encrypted with initial key.
 * 2. Pump replies with ≥64-byte payload; deviceId at offset 0x20, password last 32 bytes.
 * 3. App sends stage-3 bond packet `[0x0F, 0x09]` encrypted with negotiated password.
 *
 * @param name Device display name (e.g. "Lumipod - AB12")
 * @param address BLE MAC address
 * @param password User-supplied initial password for AES key derivation
 */
class CmdPairLumipod(
    name: String,
    var address: String,
    private var password: String,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager
) : app.aaps.pump.equil.manager.command.BaseCmd(
    System.currentTimeMillis(), aapsLogger, preferences, equilManager
) {

    private val pairing = LumipodPairing()
    private var initialKey: ByteArray? = null

    var sn: String? = name.replace("Lumipod - ", "").trim { it <= ' ' }

    init {
        port = LumipodPairing.PORT_PAIR_RESPONSE.toString(16).padStart(2, '0').repeat(2)
        sn = convertString(sn!!)
    }

    /** Stage 1 request — encrypted with the initial password-derived key. */
    override fun getEquilResponse(): EquilResponse? {
        response = EquilResponse(createTime)
        try {
            initialKey = AESUtil.getEquilPassWord(password)
            val inner = pairing.buildStage1Request()
            val equilCmdModel = AESUtil.aesEncrypt(initialKey, inner)
            return responseCmd(equilCmdModel, "0D0D0000")
        } catch (e: Exception) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod stage-1 error: ${e.message}")
        }
        return null
    }

    override fun getNextEquilResponse(): EquilResponse? = getEquilResponse()

    /** Dispatch stage-2 decryption or stage-3 confirmation. */
    override fun decodeEquilPacket(data: ByteArray): EquilResponse? {
        if (!checkData(data)) return null
        val code = data[4]
        val intValue = getIndex(code)
        if (config) {
            if (rspIndex == intValue) return null
            val flag = isEnd(code)
            val buffer = ByteBuffer.wrap(data)
            response!!.add(buffer)
            if (!flag) return null
            return try {
                decodeConfirm()
                isEnd = true
                response = EquilResponse(createTime)
                rspIndex = intValue
                null
            } catch (e: Exception) {
                response = EquilResponse(createTime)
                aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod decodeConfirm error: ${e.message}")
                null
            }
        }
        val flag = isEnd(code)
        val buffer = ByteBuffer.wrap(data)
        response!!.add(buffer)
        if (!flag) return null
        return try {
            val next = decode()
            response = EquilResponse(createTime)
            config = true
            rspIndex = intValue
            next
        } catch (e: Exception) {
            response = EquilResponse(createTime)
            aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod decode error: ${e.message}")
            null
        }
    }

    /**
     * Decrypt stage-2 response, extract deviceId + password,
     * build and return stage-3 bond request encrypted with negotiated password.
     */
    override fun decode(): EquilResponse? {
        val equilCmdModel = decodeModel()
        val key = initialKey ?: return null
        val decrypted = AESUtil.decrypt(equilCmdModel, key)

        // Convert hex string back to bytes for LumipodPairing
        val payload = Utils.hexStringToBytes(decrypted)
        pairing.handleStage2Response(payload)

        // Persist extracted credentials (Phase 3 will use Lumipod-specific keys)
        val deviceIdHex = Utils.bytesToHex(pairing.deviceId!!)
        val passwordHex = Utils.bytesToHex(pairing.password!!)
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod paired deviceId=$deviceIdHex")

        // Stage 3: bond request encrypted with negotiated password
        val bondInner = pairing.buildStage3Request()
        val bondKey = Utils.hexStringToBytes(passwordHex)
        val bondCmd = AESUtil.aesEncrypt(bondKey, bondInner)
        runPwd = passwordHex
        runCode = equilCmdModel.code
        return responseCmd(bondCmd, port + runCode)
    }

    override fun decodeConfirm(): EquilResponse? {
        synchronized(this) {
            cmdSuccess = true
            notifyAll()
        }
        return null
    }

    override fun getEventType(): app.aaps.pump.equil.database.EquilHistoryRecord.EventType =
        app.aaps.pump.equil.database.EquilHistoryRecord.EventType.INITIALIZE_EQUIL

    companion object {
        /** 64-char hex string of all zeros — signals pump rejection. */
        const val ERROR_PWD: String = "0000000000000000000000000000000000000000000000000000000000000000"
    }
}
