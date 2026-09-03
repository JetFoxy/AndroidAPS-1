package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/** Read-only heartbeat used to keep the pump link alive during long fills. */
class CmdFillHeartbeat(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_KEEPALIVE

    // The pump never replies to 06 00 -- confirmed in the official-app capture, where the next
    // decrypted response after a heartbeat arrives 34 s and even 2 min later (and the 2026-08-05
    // protocol map already noted "0x06 heartbeat/ping - often no reply captured").
    //
    // Waiting for a reply that never comes is not merely slow, it is fatal: executeCmd() blocks on
    // BaseCmd's timeout (~10 s) while the fill loop is held off by heartbeatPending, so the link
    // goes completely silent and the pump drops it -- the heartbeat causes the exact idle
    // disconnect it exists to prevent. Observed 2026-08-11 09:43:36.965: heartbeat sent mid-fill,
    // no response, DISCONNECTED 9.5 s later.
    //
    // This is the same respondsToRequest mechanism that caused the 2026-08-09 false positive, but
    // the reasoning that made it wrong there does not apply here: CmdPrimingSet drives the motor
    // and its success had to be proven, whereas a heartbeat carries no outcome to confirm.
    override val respondsToRequest: Boolean = false

    init {
        // See [LumipodOperationalCmd.respondsToRequest] kdoc -- this is required, not optional,
        // for the flag above to actually skip EquilManager.executeCmd's blocking wait.
        timeOut = 0
    }

    override fun buildPayload(): ByteArray = byteArrayOf(0x06, 0x00)

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
