package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.notifyAll
import app.aaps.pump.equil.manager.AESUtil
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.EquilResponse
import app.aaps.pump.equil.manager.Utils
import app.aaps.pump.lumipod.manager.LumipodPairing
import java.nio.ByteBuffer

/**
 * Lumipod BLE pairing command integrating the 4-round-trip state machine
 * with the Equil AES-GCM + packet-framing transport layer.
 *
 * Flow (reuses Equil packet framing via the inherited `BaseCmd.responseCmd()`/`decodeModel()`
 * and [AESUtil]; see [LumipodPairing] class kdoc for the native RE this is based on):
 * 1. App sends stage-1 64-byte inner packet (ASCII-hex MD5(hostId) + random nonce) encrypted
 *    with the hardcoded stage-1 key ([LumipodPairing.STAGE1_KEY_HEX]) — handled by
 *    [getEquilResponse].
 * 2. Pump replies on port 0x0D with a validation response. If accepted (non-zero bytes
 *    0x20..0x3F), app ACKs on port 0x0E — handled by [decode]. If rejected (all-zero, a real
 *    pump-side outcome, not a decode bug — see [LumipodPairing.isRejected]), the command
 *    completes without sending anything further.
 * 3. Pump replies on port 0x0E with the real deviceId/password. App sends the stage-3 bond
 *    request on port 0x0F — handled by [decodeConfirm] (first invocation).
 * 4. Pump confirms the bond — handled by [decodeConfirm] (second invocation, dispatches on
 *    [LumipodPairing.currentStage]).
 *
 * @param name Device display name (e.g. "Equil - AB12" — the pod advertises under its OEM
 *             Equil branding, not "Lumipod")
 * @param address BLE MAC address
 * @param password User-entered pairing PIN, stored to preferences by the UI; not used for
 *                 stage-1 key derivation (see [getEquilResponse]) since the native handshake
 *                 is pump-generates-key.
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

    override val pairAddress: String? get() = address

    private val pairing = LumipodPairing()
    private var initialKey: ByteArray? = null

    var sn: String? = name.replace("Equil - ", "").trim { it <= ' ' }

    init {
        sn = convertString(sn!!)
    }

    /**
     * Stage 1 request — encrypted with the hardcoded stage-1 key confirmed via live Frida
     * capture on 2026-07-10 (see [LumipodPairing.STAGE1_KEY_HEX]). Both earlier guesses —
     * `AESUtil.getEquilPassWord(password)` and `SHA256(serialNumber)` — were tested against
     * real hardware and disproven with the identical failure signature (pump accepts the
     * connection and the write, then gives zero response and force-disconnects with GATT
     * status 19 ~9s later, consistent with discarding an undecryptable packet). Native RE +
     * a live capture confirmed the app never derives this key from password or serial at all
     * — it's a constant baked into `libblecomm-lib.so`.
     */
    override fun getEquilResponse(): EquilResponse? {
        response = EquilResponse(createTime)
        try {
            initialKey = Utils.hexStringToBytes(LumipodPairing.STAGE1_KEY_HEX)
            val inner = pairing.buildStage1Request()
            val equilCmdModel = AESUtil.aesEncrypt(initialKey, inner)
            return responseCmd(equilCmdModel, "0D0D0000")
        } catch (e: Exception) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod stage-1 error: ${e.message}")
        }
        return null
    }

    override fun getNextEquilResponse(): EquilResponse? = getEquilResponse()

    /**
     * Dispatch to [decode] for the first response after each outgoing message, [decodeConfirm]
     * for every one after that. Unlike the 2-stage `CmdPair.kt` template this was originally
     * adapted from, the `config` branch here propagates [decodeConfirm]'s return value instead
     * of discarding it — required so [decodeConfirm] can itself send the stage-3 bond request
     * as a genuine 3rd/4th round trip, matching the pattern already proven in
     * `LumipodBaseSetting.decodeEquilPacket()` for the delivery commands.
     */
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
                val next = decodeConfirm()
                isEnd = true
                response = EquilResponse(createTime)
                rspIndex = intValue
                next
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
     * Handle the pump's port-0x0D validation response (first response after stage 1).
     *
     * If the pump rejects the request (all-zero — see [LumipodPairing.handleValidationResponse]
     * kdoc for the real-hardware evidence behind this being a normal outcome, not a bug), marks
     * the command as completed-but-not-enacted (mirroring `CmdPair.ERROR_PWD` handling) and
     * sends nothing further — the pump does not expect an ACK for a rejected request.
     *
     * If accepted, sends a 1-byte ACK on port 0x0E to unlock the pump's separate
     * credentials-bearing port-0x0E message (see [decodeConfirm]).
     */
    override fun decode(): EquilResponse? {
        val equilCmdModel = decodeModel()
        val key = pairing.stage1Nonce ?: return null
        val decrypted = AESUtil.decrypt(equilCmdModel, key)
        val payload = Utils.hexStringToBytes(decrypted)

        val accepted = pairing.handleValidationResponse(payload)
        if (!accepted) {
            aapsLogger.debug(
                LTag.PUMPCOMM,
                "Lumipod stage-1 request rejected by pump (all-zero validation response) — " +
                    "likely hostId not recognized as a valid account, see LumipodPairing.buildStage1Request kdoc"
            )
            synchronized(this) {
                cmdSuccess = true
                enacted = false
                notifyAll()
            }
            return null
        }

        val ackInner = pairing.buildValidationAck()
        val ackKey = pairing.stage1Nonce!!
        val ackCmd = AESUtil.aesEncrypt(ackKey, ackInner)
        runCode = equilCmdModel.code
        val ackPort = LumipodPairing.PORT_PAIR_RESPONSE.toInt().toString(16).padStart(2, '0').repeat(2)
        return responseCmd(ackCmd, ackPort + runCode)
    }

    /**
     * Dispatches on [LumipodPairing.currentStage] since [decodeEquilPacket] calls this method
     * for every response after the first:
     * - [LumipodPairing.Stage.AWAITING_CREDENTIALS]: this is the pump's separate port-0x0E
     *   credentials response — decrypt, extract deviceId/password, send the stage-3 bond
     *   request on port 0x0F.
     * - [LumipodPairing.Stage.BONDED]: this is the pump's bond confirmation — mark success.
     */
    override fun decodeConfirm(): EquilResponse? =
        when (pairing.currentStage) {
            LumipodPairing.Stage.AWAITING_CREDENTIALS -> handleCredentialsResponse()
            LumipodPairing.Stage.BONDED               -> {
                synchronized(this) {
                    cmdSuccess = true
                    notifyAll()
                }
                null
            }

            else                                      -> {
                aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod decodeConfirm unexpected stage=${pairing.currentStage}")
                null
            }
        }

    private fun handleCredentialsResponse(): EquilResponse? {
        val equilCmdModel = decodeModel()
        val key = pairing.stage1Nonce ?: return null
        val decrypted = AESUtil.decrypt(equilCmdModel, key)
        val payload = Utils.hexStringToBytes(decrypted)
        pairing.handleCredentialsResponse(payload)

        val deviceIdHex = Utils.bytesToHex(pairing.deviceId!!)
        val passwordHex = Utils.bytesToHex(pairing.password!!)
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod paired deviceId=$deviceIdHex")

        val bondInner = pairing.buildStage3Request()
        val bondKey = Utils.hexStringToBytes(passwordHex)
        val bondCmd = AESUtil.aesEncrypt(bondKey, bondInner)
        runPwd = passwordHex
        runCode = equilCmdModel.code
        val bondPort = LumipodPairing.PORT_BOND.toInt().toString(16).padStart(2, '0').repeat(2)
        return responseCmd(bondCmd, bondPort + runCode)
    }

    override fun getEventType(): app.aaps.pump.equil.database.EquilHistoryRecord.EventType =
        app.aaps.pump.equil.database.EquilHistoryRecord.EventType.INITIALIZE_EQUIL

    companion object {
        /** 64-char hex string of all zeros — signals pump rejection. */
        const val ERROR_PWD: String = "0000000000000000000000000000000000000000000000000000000000000000"
    }
}
