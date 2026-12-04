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
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import java.nio.ByteBuffer

abstract class LumipodOperationalCmd(
    createTime: Long,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    private val operationalState: LumipodOperationalState
) : app.aaps.pump.equil.manager.command.BaseCmd(
    createTime, aapsLogger, preferences, equilManager
) {

    /** Wire port for this command; unknown commands stay on control until captured. */
    protected open val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    /**
     * False for commands the pump never acknowledges (currently only [CmdFillHeartbeat]).
     * [EquilManager.executeCmd] always blocks the calling thread for up to [timeOut] waiting on
     * this command's own `notifyAll()`, which [getEquilResponse] only fires once a real reply is
     * decoded -- fine for every actuating/reading command, fatal for one that is never answered
     * (the wait runs the full timeout on every call, which stalls the BLE link long enough to
     * disconnect it; see [CmdFillHeartbeat]'s kdoc). A subclass that overrides this to `false`
     * MUST also set `timeOut = 0` in its own init block -- see [Any.waitMillis]'s "0 means don't
     * wait" contract -- otherwise the wait below still blocks for the default 22 s despite the
     * immediate `cmdSuccess` this flag produces.
     *
     * CmdPrimingSet tried an equivalent flag in 2026-08-09 and reverted it the same day: it made a
     * real actuator command report success before the motor's outcome was known. That risk does
     * not apply here -- a heartbeat carries no outcome to confirm -- but this must stay opt-in,
     * defaulting `true`, and never be set `false` on anything that actuates.
     */
    protected open val respondsToRequest: Boolean = true

    abstract fun buildPayload(): ByteArray

    // Accumulate response frames locally instead of polluting BaseCmd.response.send
    private val rawFrames = mutableListOf<ByteArray>()

    private var attempts = 0

    /** Same-payload re-queries issued for the in-flight request so far (PLAN L.1). Read-only
     * outside this class; exposed so tests can verify the retry is bounded without simulating
     * BLE chunk reassembly. */
    var requeryCount: Int = 0
        private set

    /** Set by [parseOperationalResponse] to ask [handleParsedResponse] to re-send [buildPayload]
     * once more on the same connection instead of completing the command. Cleared before every
     * parse so a subclass has to opt in each time. See [CmdRunningModeGet] / PLAN L.1: the pump
     * returns a static 20-byte descriptor on the FIRST `02 00` of a fresh connection and only the
     * real payload on a second query, and every AAPS read is a first query.
     *
     * **READ-ONLY COMMANDS ONLY.** This re-sends the command's own payload verbatim, so setting it
     * from anything that actuates — a bolus, a temp basal, a rewind — delivers that action a second
     * time. This driver has already produced one real double dose from a duplicated delivery
     * (`apex_bolus_lost_ack_special_mode_fix`) and a 2x basal overdose from a scaling error; do not
     * add a second route to the same class of failure. Only `02 xx` getters may opt in. */
    protected var requeryRequested = false

    override fun getEquilResponse(): EquilResponse? {
        config = false
        isEnd = false
        response = EquilResponse(createTime)
        rawFrames.clear()
        attempts = 0
        requeryCount = 0
        try {
            val payload = buildPayload()
            aapsLogger.debug(LTag.PUMPCOMM, "OpCmd send: ${payload.joinToString { "%02x".format(it) }}")
            val model = operationalState.encrypt(payload)
            val equilResponse = responseCmd(model, wirePort + operationalState.runCode)
            if (!respondsToRequest) {
                // No reply is coming -- see this property's kdoc. Report success immediately rather
                // than let EquilManager.executeCmd's wait run out; paired with timeOut = 0 on the
                // subclass so that wait is a no-op regardless of notify timing.
                synchronized(this) {
                    cmdSuccess = true
                    notifyAll()
                }
            }
            return equilResponse
        } catch (e: Exception) {
            aapsLogger.debug(LTag.PUMPCOMM, "OpCmd encrypt error: ${e.message}")
            fail()
        }
        return null
    }

    override fun getNextEquilResponse(): EquilResponse? = getEquilResponse()

    override fun decodeEquilPacket(data: ByteArray): EquilResponse? {
        // A residual frame from the previous exchange can arrive in the window between
        // EquilBLE.writeCmd() switching baseCmd to this instance and getEquilResponse() actually
        // running (which is what sets `response`) -- checkData()'s requireNotNull(response) would
        // otherwise throw uncaught here. Not this command's concern yet; ignore it.
        if (response == null) return null
        if (!checkData(data)) return null
        // Port is encoded in bytes [6..7] of chunk 0; continuation chunks carry ciphertext there.
        val isFirstChunk = data.size >= 4 && data[3].toInt() == 0
        if (isFirstChunk && data.size >= 8) {
            val port = "%02x%02x".format(data[6].toInt() and 0xff, data[7].toInt() and 0xff)
            if (port != wirePort.lowercase()) return null
        }
        rawFrames.add(data)
        val flag = isEnd(data[4])
        if (!flag) return null
        // decodeFromLocalFrames() treats rawFrames[0] positionally as chunk 0 (extracting only its
        // last 4 bytes) regardless of what it actually is. If the real chunk 0 (offset byte 0x00)
        // never arrived -- e.g. lost to a write/notify collision while the outgoing multi-chunk
        // request was still being sent -- rawFrames[0] is really chunk 1+, and reassembly silently
        // produces garbage tag/iv/ciphertext instead of a clean, diagnosable failure.
        if (rawFrames[0].size >= 4 && rawFrames[0][3] != 0.toByte()) {
            aapsLogger.debug(LTag.PUMPCOMM, "OpCmd decode error #$attempts: missing chunk 0 (first frame offset=${rawFrames[0][3]})")
            rawFrames.clear()
            if (attempts < 5) {
                attempts++
                return null  // wait for a complete redelivery, don't fail yet
            }
            fail()
            return null
        }
        try {
            val plaintext = decodeFromLocalFrames()
            rawFrames.clear()
            return handleParsedResponse(plaintext)
        } catch (e: Exception) {
            aapsLogger.debug(LTag.PUMPCOMM, "OpCmd decode error #$attempts: ${e.message}")
            rawFrames.clear()
            val retryable = e.message?.contains("BAD_DECRYPT") == true || e.message?.contains("STALE_FRAME") == true
            if (attempts < 5 && retryable) {
                attempts++
                return null  // wait for real response, don't fail yet
            }
            fail()
        }
        return null
    }

    /**
     * Parse one fully-reassembled response and decide whether the command is done or needs a
     * bounded same-payload re-query (PLAN L.1). Split out from [decodeEquilPacket] so the retry
     * decision is unit-testable without simulating BLE chunk reassembly.
     */
    internal fun handleParsedResponse(plaintext: ByteArray): EquilResponse? {
        requeryRequested = false
        parseOperationalResponse(plaintext)
        if (requeryRequested && requeryCount < MAX_REQUERIES) {
            requeryCount++
            aapsLogger.debug(LTag.PUMPCOMM, "OpCmd requery #$requeryCount on port $wirePort")
            val payload = buildPayload()
            val model = operationalState.encrypt(payload)
            return responseCmd(model, wirePort + operationalState.runCode)
        }
        synchronized(this) {
            cmdSuccess = true
            notifyAll()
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
            code = Utils.bytesToHex(byteArrayOf(rawFrames[0][10], rawFrames[0][11]))
            this.tag = tag
            this.iv = iv
            ciphertext = ct
        }
        // The pump's notification stream reliably redelivers the last physical response ~150-300ms
        // after it first arrives. A fresh command instance has no other way to recognize that
        // redelivery as stale rather than its own real response -- see isStaleResponse kdoc.
        if (operationalState.isStaleResponse(tag, iv)) {
            throw IllegalStateException("STALE_FRAME: residual delivery of a previous command's response (tag=$tag)")
        }
        aapsLogger.debug(LTag.PUMPCOMM, "OpCmd frames=${rawFrames.size} ctLen=${ct.length}")
        val plaintext = Utils.hexStringToBytes(AESUtil.decrypt(model, operationalState.getKey()))
        operationalState.updateRunCode(model.code ?: "0000")
        operationalState.recordResponseFingerprint(tag, iv)
        return plaintext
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

    companion object {
        /** One extra attempt, matching what the official app does (PLAN L.1). */
        private const val MAX_REQUERIES = 1
    }
}
