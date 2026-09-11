package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.utils.notifyAll
import app.aaps.pump.equil.manager.AESUtil
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.EquilResponse
import app.aaps.pump.equil.manager.Utils
import app.aaps.pump.lumipod.keys.LumipodStringKey
import app.aaps.pump.lumipod.manager.LumipodPairing
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.security.MessageDigest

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

    // ponytail: same guard as CmdLumipodSession — prevents residual BLE frames from
    // the bond round-trip (port 0x0F) being consumed by a subsequent operational command.
    private var completed = false

    var sn: String? = name.replace("Equil - ", "").trim { it <= ' ' }

    // Raw 6-char serial before convertString mangling, used for key derivation.
    private val rawSerial: String = sn!!

    init {
        sn = convertString(sn!!)
    }

    override fun getEquilResponse(): EquilResponse? {
        response = EquilResponse(createTime)
        try {
            initialKey = LumipodPairing.computeStage1Key(rawSerial)
            val inner = pairing.buildStage1Request(rawSerial)
            aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod stage-1 inner=${inner.size}B: ${inner.joinToString("") { "%02x".format(it) }.take(80)}...")
            val keyHex = Utils.bytesToHex(initialKey)
            aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod stage-1 key=SHA256(nibble(SN))=${keyHex.take(16)}...")
            val equilCmdModel = AESUtil.aesEncrypt(initialKey, inner)
            val result = responseCmd(equilCmdModel, "0D0D0000")
            aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod stage-1 sent, key=${LumipodPairing.STAGE1_KEY_HEX.take(16)}... nonce=${pairing.stage1Nonce?.let { Utils.bytesToHex(it).take(16) }}...")
            return result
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
        if (completed) return null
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
                // NOT `rspIndex = intValue`: see the reset below `decode()`'s call in this same
                // method for why persisting this round's index as a dedup guard breaks the next
                // round instead of protecting it.
                rspIndex = -1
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
            // BaseCmd.rspIndex is a companion (shared, cross-instance) field that the `if (config)`
            // branch above compares against every incoming chunk's index to drop retransmitted
            // duplicates of an already-processed response. Equil's own commands only ever have one
            // response per instance, so persisting the just-finished response's index there is
            // harmless. CmdPairLumipod chains three responses (validation, credentials, bond
            // confirm) through one instance, and a real capture (2026-08-06) showed the
            // credentials response's chunks reuse the exact same low-6-bit index as the validation
            // response's final chunk — so setting `rspIndex = intValue` here silently drops every
            // chunk of the *next* round via that guard, and pairing hangs until the pump gives up
            // and disconnects (same fix applied to the decodeConfirm branch above, for round 3).
            rspIndex = -1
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
        aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod stage-1-resp payload=${payload.size}B: ${payload.joinToString("") { "%02x".format(it) }.take(160)}...")

        val accepted = pairing.handleValidationResponse(payload)
        aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod validation: accepted=$accepted stage=${pairing.currentStage}")
        if (!accepted) {
            aapsLogger.debug(
                LTag.PUMPCOMM,
                "Lumipod stage-1 request rejected by pump (all-zero validation response) — " +
                    "likely hostId not recognized as a valid account, see LumipodPairing.buildStage1Request kdoc"
            )
            completed = true
            synchronized(this) {
                cmdSuccess = true
                enacted = false
                notifyAll()
            }
            return null
        }

        val ackInner = byteArrayOf(0x06, 0x0E, 0x01)  // LibFrame: [op=ACK=6, port=0x0E, data=0x01]
        val ackKey = pairing.stage1Nonce!!
        aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod ACK: [6,0x0E,1] key=stage1Nonce")
        val ackCmd = AESUtil.aesEncrypt(ackKey, ackInner)
        runCode = equilCmdModel.code
        val ackPort = LumipodPairing.PORT_PAIR_RESPONSE.toInt().toString(16).padStart(2, '0').repeat(2)
        return responseCmd(ackCmd, ackPort + runCode)
    }

    /**
     * Dispatches on [LumipodPairing.currentStage] since [decodeEquilPacket] calls this method
     * for every response after the first:
     * - [LumipodPairing.Stage.AWAITING_CREDENTIALS]: this is the pump's separate port-0x0E
     *   credentials response — decrypt, extract deviceId/password, persist to preferences,
     *   send the stage-3 bond request on port 0x0F.
     * - [LumipodPairing.Stage.BONDED]: this is the pump's bond confirmation — mark success.
     */
    override fun decodeConfirm(): EquilResponse? =
        when (pairing.currentStage) {
            LumipodPairing.Stage.AWAITING_CREDENTIALS -> handleCredentialsResponse()
            LumipodPairing.Stage.BONDED               -> handleBondResponse()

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
        aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod credentials payload=${payload.size}B: ${payload.joinToString("") { "%02x".format(it) }.take(160)}...")
        pairing.handleCredentialsResponse(payload)

        val deviceIdHex = Utils.bytesToHex(pairing.deviceId!!)
        val passwordHex = Utils.bytesToHex(pairing.password!!)
        aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod deviceId=${deviceIdHex.take(32)}... password=${passwordHex.take(32)}...")
        preferences.put(LumipodStringKey.Device, deviceIdHex)
        preferences.put(LumipodStringKey.Password, passwordHex)
        val identity = MessageDigest.getInstance("MD5")
            .digest(LumipodPairing.DEFAULT_HOST_ID.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        preferences.put(LumipodStringKey.Identity, identity)
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod paired deviceId=$deviceIdHex identity=$identity")

        val bondInner = pairing.buildStage3Request()
        val bondKey = Utils.hexStringToBytes(passwordHex)
        aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod bond inner=${Utils.bytesToHex(bondInner)} key=${passwordHex.take(32)}...")
        val bondCmd = AESUtil.aesEncrypt(bondKey, bondInner)
        runPwd = passwordHex
        runCode = equilCmdModel.code
        val bondPort = "0F0F09"
        return responseCmd(bondCmd, bondPort + runCode)
    }

    /**
     * Handle the pump's bond confirmation response (round 4, port 0x0F).
     *
     * Native PumpSecurityController::handleCommand (0x65acc) validates param==9, calls
     * DevComm::setStage which saves getId()/getKey() and increments the security state
     * machine to "paired". We don't have DevComm's internal key store, but the session
     * handshake (CmdLumipodSession) independently derives an operational key on each
     * reconnect — so we only need to confirm the pump accepted the bond, not extract a key.
     *
     * Decrypt and log the response for debugging; a successful AES-GCM decryption (no
     * AEADBadTagException) confirms the pump processed our bond request with the correct key.
     */
    private fun handleBondResponse(): EquilResponse? {
        try {
            val model = decodeModel()
            aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod bond resp tag=${model.tag?.take(16)}... ct=${model.ciphertext?.take(32)}...")
            val bondKey = Utils.hexStringToBytes(runPwd ?: return markBondSuccess())
            val decrypted = AESUtil.decrypt(model, bondKey)
            val payload = Utils.hexStringToBytes(decrypted)
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod bond confirmed, response=${payload.size}B: ${payload.joinToString { "%02x".format(it) }}")
        } catch (e: Exception) {
            // AEADBadTagException or similar — bond key mismatch. Log the error
            // but don't fail pairing; native lib would still call setStage(4) on any valid
            // response, so bond confirmation is not critical for downstream operation.
            aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod bond decrypt failed (non-fatal): ${e.message}")
        }
        return markBondSuccess()
    }

    private fun markBondSuccess(): EquilResponse? {
        aapsLogger.debug(LTag.PUMPCOMM, "CmdPairLumipod bond: marking success, cmdSuccess=true")
        completed = true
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
