package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CmdSettingGet(
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL
    var settings: ByteArray? = null
        private set

    override fun buildPayload(): ByteArray = byteArrayOf(LumipodOperationalCodec.CMD_GET, LumipodOperationalCodec.SUBTYPE_SETTING)

    override fun parseOperationalResponse(plaintext: ByteArray) {
        if (plaintext.size < 26 || plaintext[4] != LumipodOperationalCodec.CMD_DATA || plaintext[5] != LumipodOperationalCodec.SUBTYPE_SETTING) {
            aapsLogger.debug(LTag.PUMPCOMM, "CmdSettingGet invalid response length=${plaintext.size}")
            return
        }
        val blob = plaintext.copyOfRange(6, 26)
        settings = blob
        // The two AAPS-unmanaged LE32 fields (see CmdSettingSet's field-offset table) are echoed
        // back untouched by every read-modify-write call site -- nobody has ever logged what they
        // actually hold. AUTO_OFF_TIME in particular is safety-relevant (an unknown nonzero value
        // would auto-suspend the pump on a timer AAPS does not know about); this is a plain read of
        // an existing GET response, not a new command, so it is safe to log on every connection.
        val buf = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        val expirationTime = buf.getInt(0)
        val autoOffTime = buf.getInt(4)
        val reservoirLowLimit = buf.getShort(8).toInt() and 0xFFFF
        val quickBolusStep = buf.getShort(10).toInt() and 0xFFFF
        val occlusionLimit = buf.getShort(12).toInt() and 0xFFFF
        val unitAmount = buf.getShort(14).toInt() and 0xFFFF
        val basalRateLimit = buf.getShort(16).toInt() and 0xFFFF
        val bolusAmountLimit = buf.getShort(18).toInt() and 0xFFFF
        aapsLogger.debug(
            LTag.PUMPCOMM,
            "CmdSettingGet blob: expirationTime=$expirationTime autoOffTime=$autoOffTime " +
                "reservoirLowLimit=$reservoirLowLimit quickBolusStep=$quickBolusStep occlusionLimit=$occlusionLimit " +
                "unitAmount=$unitAmount basalRateLimit=$basalRateLimit bolusAmountLimit=$bolusAmountLimit " +
                "raw=${blob.joinToString(" ") { "%02x".format(it) }}"
        )
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null
}
