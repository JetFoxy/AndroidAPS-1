package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdPrimingSet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    // REVERTED 2026-08-09 (same day): respondsToRequest=false made this report cmdSuccess=true
    // purely because the BLE write completed, with no confirmation the pump did anything. Live
    // test: AAPS logged "priming result true" but no motor sound was heard (unlike the official
    // app, whose connection is accompanied by an audible pump beep). That is a silent false
    // positive on a command that precedes insulin delivery -- worse than the honest timeout
    // failure this restores. Do not flip this back to false without a real, physically-verified
    // completion signal (see CmdFillProgressGet -- itself still unverified) gating cmdSuccess.
    // See lumipod_priming_false_positive_aug9 memory for full writeup.

    override fun buildPayload(): ByteArray {
        val buf = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(LumipodOperationalCodec.CMD_SET)
        buf.put(LumipodOperationalCodec.SUBTYPE_REWINDING)
        buf.putInt(48000)
        val result = ByteArray(buf.position())
        buf.flip()
        buf.get(result)
        return result
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
