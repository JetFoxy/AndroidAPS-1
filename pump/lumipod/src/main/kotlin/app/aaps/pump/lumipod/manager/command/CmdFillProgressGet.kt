package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/**
 * Polls fill/rewind progress after [CmdPrimingSet]. Protocol per LumipodSession.kt's
 * LumipodOperationalCodec kdoc: `02 07 [param_u32]` -> response `05 07 [progress_u32]`.
 * Captured live 2026-08-06 during an active fill: progress `f5010000` (501).
 *
 * NOT YET LIVE-VERIFIED as a standalone request (2026-08-09): the param_u32 sent here is a
 * best-effort guess (zero -- a plain status query, not a target) modeled on the
 * `02 xx` GET requests elsewhere in this codebase, none of which carry a param. The real request
 * format and, more importantly, what progress value means "done" (target 48000 from
 * CmdPrimingSet's own param? a distinct terminal marker?) are both unconfirmed. Do not wire this
 * into an automated poll-until-done loop without a live capture confirming both.
 */
class CmdFillProgressGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    var progress: Int = 0
        private set

    override fun buildPayload(): ByteArray {
        val buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_GET)
        buf.put(LumipodOperationalCodec.SUBTYPE_PRIMING)
        buf.putInt(0)
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun parseOperationalResponse(plaintext: ByteArray) {
        if (plaintext.size < 10 || plaintext[4] != LumipodOperationalCodec.CMD_DATA || plaintext[5] != LumipodOperationalCodec.SUBTYPE_PRIMING) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdFillProgressGet invalid response length=${plaintext.size}")
            return
        }
        val buf = ByteBuffer.wrap(plaintext, 6, plaintext.size - 6).order(ByteOrder.LITTLE_ENDIAN)
        progress = buf.int
        aapsLogger.debug(LTag.PUMPCOMM, "CmdFillProgressGet progress=$progress")
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
