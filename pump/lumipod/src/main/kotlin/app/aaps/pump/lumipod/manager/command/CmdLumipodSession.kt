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
import app.aaps.pump.lumipod.manager.LumipodStage1Key
import app.aaps.pump.lumipod.manager.LumipodSession
import java.nio.ByteBuffer

class CmdLumipodSession(
    private val identity: ByteArray,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    private val operationalState: LumipodOperationalState,
    /** Run the unbind variant of the handshake (see [LumipodSession.buildRound2UnbindRequest]). */
    private val unbind: Boolean = false
) : app.aaps.pump.equil.manager.command.BaseCmd(
    System.currentTimeMillis(), aapsLogger, preferences, equilManager
) {

    override val pairAddress: String? get() = equilManager.equilState?.address

    private val session = LumipodSession()

    // ponytail: single flag prevents residual BLE frames from the session's
    // final round-3 response being consumed as the next operational command's data,
    // which causes BAD_DECRYPT downstream. Root cause: rspIndex=-1 disables frame
    // dedup, so the session command would otherwise consume frames regardless of
    // whether they belong to its own response or the next command's.
    private var completed = false

    private var unbindRequest: ByteArray? = null

    /**
     * True when the pump answered round 1 with an all-zero plaintext: it is bound to a different
     * identity (another app or account) and refuses this one. Not a transport failure.
     */
    @Volatile var rejectedByPump: Boolean = false
        private set

    override fun getEquilResponse(): EquilResponse? {
        response = EquilResponse(createTime)
        try {
            operationalState.clear()
            val inner = session.buildRound1Request(identity)
            val key = LumipodStage1Key.forDeviceName(equilManager.equilState?.serialNumber.orEmpty())
            val model = AESUtil.aesEncrypt(key, inner)
            return responseCmd(model, "0D0D0000")
        } catch (e: Exception) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdLumipodSession round-1 error: ${e.message}")
        }
        return null
    }

    override fun getNextEquilResponse(): EquilResponse? = getEquilResponse()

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
                rspIndex = -1
                next
            } catch (e: Exception) {
                response = EquilResponse(createTime)
                aapsLogger.debug(LTag.PUMPCOMM, "CmdLumipodSession decodeConfirm error: ${e.message}")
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
            rspIndex = -1
            next
        } catch (e: Exception) {
            response = EquilResponse(createTime)
            aapsLogger.debug(LTag.PUMPCOMM, "CmdLumipodSession decode error: ${e.message}")
            null
        }
    }

    override fun decode(): EquilResponse? {
        val model = decodeModel()
        val plaintext = Utils.hexStringToBytes(AESUtil.decrypt(model, session.round1ResponseKey()))
        if (plaintext.all { it == 0.toByte() }) {
            aapsLogger.warn(LTag.PUMPCOMM, "CmdLumipodSession: pump rejected the identity (all-zero round-1 response)")
            rejectedByPump = true
            operationalState.clear()
            completed = true
            synchronized(this) {
                cmdSuccess = false
                notifyAll()
            }
            return null
        }
        session.consumeRound1Response(plaintext)
        val inner = if (unbind) session.buildRound2UnbindRequest().also { unbindRequest = it } else session.buildRound2Request()
        val model2 = AESUtil.aesEncrypt(session.round2Key(), inner)
        runCode = model.code
        return responseCmd(model2, "0E0E" + runCode)
    }

    override fun decodeConfirm(): EquilResponse? =
        when (session.currentStage) {
            LumipodSession.Stage.AWAITING_ROUND2_ECHO -> handleRound2Echo()
            LumipodSession.Stage.AWAITING_ROUND3_RESPONSE -> handleRound3Response()
            else -> {
                aapsLogger.debug(LTag.PUMPCOMM, "CmdLumipodSession unexpected stage=${session.currentStage}")
                operationalState.clear()
                synchronized(this) {
                    cmdSuccess = false
                    notifyAll()
                }
                null
            }
        }

    private fun handleRound2Echo(): EquilResponse? {
        val model = decodeModel()
        val plaintext = Utils.hexStringToBytes(AESUtil.decrypt(model, session.round2Key()))
        if (unbind) {
            // The pump acknowledges the unbind by echoing our zero-nonce round 2. No round 3 follows
            // and no session becomes active -- the caller drops the link.
            val acknowledged = unbindRequest?.contentEquals(plaintext) == true
            aapsLogger.warn(LTag.PUMPCOMM, "CmdLumipodSession unbind acknowledged=$acknowledged")
            operationalState.clear()
            completed = true
            synchronized(this) {
                cmdSuccess = acknowledged
                notifyAll()
            }
            return null
        }
        session.consumeRound2Response(plaintext)
        val inner = session.buildRound3Request()
        val model3 = AESUtil.aesEncrypt(session.round2Key(), inner)
        runCode = model.code
        return responseCmd(model3, "0F0F" + runCode)
    }

    private fun handleRound3Response(): EquilResponse? {
        val model = decodeModel()
        val plaintext = Utils.hexStringToBytes(AESUtil.decrypt(model, session.round2Key()))
        session.consumeRound3Response(plaintext)
        operationalState.activate(session)
        operationalState.updateRunCode(model.code ?: "0000")
        // This exact physical BLE notification reliably gets redelivered ~150-300ms later; without
        // recording its fingerprint, the first LumipodOperationalCmd issued right after activation
        // catches that redelivery and tries to decrypt it with the operational key -- see
        // LumipodOperationalState.isStaleResponse kdoc.
        model.tag?.let { tag -> model.iv?.let { iv -> operationalState.recordResponseFingerprint(tag, iv) } }
        completed = true
        synchronized(this) {
            cmdSuccess = true
            notifyAll()
        }
        return null
    }

    override fun getEventType(): app.aaps.pump.equil.database.EquilHistoryRecord.EventType =
        app.aaps.pump.equil.database.EquilHistoryRecord.EventType.INITIALIZE_EQUIL
}
