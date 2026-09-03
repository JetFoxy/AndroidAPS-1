package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/**
 * Pushes the bolus delivery rate to the pump's own `01 0a` setting, so the official app shows the
 * same value AAPS is using.
 *
 * PLAN M.3: the rate is one of three real U/min values (1.5, 3, 15), not a 1..5 speed index.
 * [rateTenthsUPerMin] is [app.aaps.pump.lumipod.keys.LumipodIntKey.BolusSpeed]'s stored value (U/min
 * x 10: 15 / 30 / 150).
 */
class CmdBolusRatioSet(
    private val rateTenthsUPerMin: Int,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    override fun buildPayload(): ByteArray {
        val (field1, field2) = fieldsFor(rateTenthsUPerMin)
        return byteArrayOf(
            LumipodOperationalCodec.CMD_SET,
            LumipodOperationalCodec.SUBTYPE_BOLUS_RATIO,
            field1.toByte(),
            0x00,
            field2.toByte(),
            0x00
        )
    }

    override fun getEventType(): EquilHistoryRecord.EventType? = null

    companion object {

        /**
         * (field1, field2) pairs captured on hardware / in the official app (PLAN M.3):
         * `rate U/min = 3 * field2 / field1`. Only three rates are ever offered
         * ([app.aaps.pump.lumipod.keys.LumipodIntKey.BolusSpeed]), so this is a direct lookup
         * rather than a general fraction solver. Unrecognised input falls back to the 3 U/min pair,
         * matching the pump's own default.
         */
        fun fieldsFor(rateTenthsUPerMin: Int): Pair<Int, Int> = when (rateTenthsUPerMin) {
            15  -> 2 to 1   // 1.5 U/min = 3*1/2 -- DERIVED, not independently timed on hardware
            150 -> 1 to 5   // 15  U/min = 3*5/1 -- measured
            else -> 1 to 1  // 3   U/min = 3*1/1 -- measured; also the fallback default
        }
    }
}
