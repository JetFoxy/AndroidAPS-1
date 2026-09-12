package app.aaps.pump.lumipod.manager.command

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.pump.lumipod.manager.LumipodOperationalState

class CmdSettingSet(
    settings: ByteArray,
    aapsLogger: AAPSLogger,
    preferences: Preferences,
    equilManager: EquilManager,
    operationalState: LumipodOperationalState
) : LumipodOperationalCmd(System.currentTimeMillis(), aapsLogger, preferences, equilManager, operationalState) {

    private val existingSettings: ByteArray

    init {
        require(settings.size == SETTINGS_SIZE) { "Settings payload must be $SETTINGS_SIZE bytes, was ${settings.size}" }
        existingSettings = settings.copyOf()
    }

    override val wirePort: String = LumipodOperationalCodec.PORT_CONTROL

    // PLAN P.4: this used to have a second constructor that built the 20-byte blob from hardcoded
    // constants (useTime=0, autoCloseTime=0, lowAlarm=1600, fastBolus=0, occlusion=2800, unit=8),
    // wired into setNewBasalProfile() and resendPumpSettings(). Every profile switch and every
    // max-bolus/max-basal change therefore silently rewrote six pump settings, including resetting
    // the user's low-insulin alarm threshold to 10 U -- undoing PLAN P.1/P.2 on the very next
    // profile change. There is now exactly one way to build this command: read-modify-write of a
    // real GET response (see [withBasalAndBolusLimits] and [withLowInsulinThreshold] below). A
    // fallback that silently rewrites six fields is worse than a failed command -- if the read
    // fails, the caller must not construct this command at all.
    override fun buildPayload(): ByteArray =
        byteArrayOf(LumipodOperationalCodec.CMD_SET, LumipodOperationalCodec.SUBTYPE_SETTING) + existingSettings

    override fun getEventType(): EquilHistoryRecord.EventType? = null

    companion object {

        /**
         * Byte offset of the low-insulin alarm threshold inside the 20-byte settings blob, i.e. the
         * payload of `01 05` / `05 05` and exactly what [CmdSettingGet.settings] hands back.
         *
         * **This is byte 8, not byte 4.** [app.aaps.pump.lumipod.keys.LumipodIntKey.LowInsulinThreshold]'s
         * kdoc calls it "LE16[4]" — LE16 *index* 4, which is byte 4 * 2 = **8**. PLAN P.1 records the
         * defect that came from reading that as byte 4: bytes 4-7 are `autoCloseTime` (43200 = 12 h),
         * so the threshold never reached the pump *and* a confirmed-writable timer got clobbered with
         * `units * RATE_SCALE` on every preference change.
         *
         * Proven on hardware 2026-08-30 by the operator changing the threshold four times in the
         * official app (20 -> 35 -> 30 -> 35 U): `[8:10]` was the only field that moved, going
         * 3200 -> 5600 -> 4800 -> 5600, and the pump echoed each value back on the next `02 05`.
         */
        const val LOW_ALARM_OFFSET: Int = 8

        /**
         * The official app refuses any threshold above this, so the pump is never asked for more
         * (J.4.2, K.3.11).
         */
        const val MAX_THRESHOLD_UNITS: Int = 50

        /** Size of the settings blob this command sends and [CmdSettingGet] parses. */
        const val SETTINGS_SIZE: Int = 20

        /**
         * Byte offset of `EXPIRATION_TIME` inside the 20-byte settings blob (LE32).
         *
         * `PumpSetting.java` (the official app's own opcode-index table) names this field, but the
         * official app's *only* call site that builds this blob (`ExtendsKt.toArrays()`) sets it
         * unconditionally to `0` — not derived from any `ModeEntity` field, not gated by any
         * condition, on every single settings write. There is no UI for it anywhere in the app. Both
         * read-modify-write helpers below now match that behaviour instead of echoing back whatever
         * value [CmdSettingGet] happened to read: if the pump ignores this field the way it ignores
         * [OCCLUSION_LIMIT]/[UNIT_AMOUNT] (ignored writes proven in the field per P.0.1), forcing 0
         * is a no-op; if it does not, forcing 0 is exactly what the official app itself always does.
         */
        const val EXPIRATION_TIME_OFFSET: Int = 0

        /**
         * Byte offset of `AUTO_OFF_TIME` inside the 20-byte settings blob (LE32) -- see
         * [BASAL_RATE_LIMIT_OFFSET]'s field table. Unlike [EXPIRATION_TIME_OFFSET], this field is
         * genuinely honoured by the pump: PLAN P.0.1 proved the pump *ignores* writes to
         * `[12:14]`/`[14:16]` (OCCLUSION_LIMIT/UNIT_AMOUNT always echoed back their old value
         * regardless of what was written), while `[4:8]` changed and stuck -- confirmed again by the
         * official app's own settings screen (`PumpSettingFragment.onSingleClick`, `setting_auto_close2`),
         * which sends exactly `hours * 60 * 60` at config index 1.
         *
         * 2026-09-11 field finding: this is the pump's own delivery auto-suspend safety timer
         * (official strings: `pump_alarm_auto_off` = "Auto Suspend Delivery is activated %s hours,
         * Delivery stopped!!!"). A live pump was observed carrying `43200` (12 h) here, and its
         * `ALARM_PUMP_AUTO_OFF`/`WARNING_PUMP_ABOUT_TO_AUTO_OFF` event codes (port 4, type 6) fired
         * on schedule -- this is almost certainly the "pump goes into an error the official app
         * never shows and needs a force-unpair to clear" pattern reported from the field, since
         * nothing in this driver (or, per this same RE, the official app itself) ever resets the
         * timer -- only rewriting the setting changes it. See [withAutoOffTime].
         */
        const val AUTO_OFF_TIME_OFFSET: Int = 4

        /**
         * Official-app UI bounds for [withAutoOffTime]'s `hours` argument were not recovered from
         * the decompile (the picker widget's min/max live in a resource this RE pass didn't chase
         * down) -- these are a conservative placeholder, not a confirmed limit. Tighten or loosen
         * once the real range is known.
         */
        const val MIN_AUTO_OFF_HOURS: Int = 1
        const val MAX_AUTO_OFF_HOURS: Int = 72

        /**
         * Byte offset of `BASAL_RATE_LIMIT` inside the 20-byte settings blob (LE16).
         *
         * The official app's own `PumpSetting.java` names the eight fields of this blob, in order:
         * EXPIRATION_TIME(0, LE32), AUTO_OFF_TIME(1, LE32), RESERVOIR_LOW_LIMIT(2, LE16),
         * QUICK_BOLUS_STEP(3, LE16), OCCLUSION_LIMIT(4, LE16), UNIT_AMOUNT(5, LE16),
         * BASAL_RATE_LIMIT(6, LE16), BOLUS_AMOUNT_LIMIT(7, LE16). The two LE32 fields occupy
         * bytes [0:8]; each LE16 field after that is 2 bytes, so field 6 lands at
         * `8 + (6-2)*2` = 16. See PLAN P.4's field table for the full byte layout.
         */
        const val BASAL_RATE_LIMIT_OFFSET: Int = 16

        /** Byte offset of `BOLUS_AMOUNT_LIMIT` inside the 20-byte settings blob (LE16). See [BASAL_RATE_LIMIT_OFFSET]. */
        const val BOLUS_AMOUNT_LIMIT_OFFSET: Int = 18

        /**
         * Read-modify-write of the basal/bolus delivery limits: returns a copy of [settings] with
         * only [BASAL_RATE_LIMIT_OFFSET]`..+1` and [BOLUS_AMOUNT_LIMIT_OFFSET]`..+1` replaced by
         * `maxBasal`/`maxBolus` scaled by [LumipodOperationalCodec.RATE_SCALE], each as LE16. Every
         * other byte -- including [LOW_ALARM_OFFSET], `AUTO_OFF_TIME`, etc. -- is echoed back
         * untouched.
         *
         * PLAN P.4: this replaces a constructor that synthesised the whole 20-byte blob from
         * hardcoded constants on every profile switch and every max-bolus/max-basal change, which
         * silently reset the user's low-insulin alarm threshold to 10 U and `AUTO_OFF_TIME` to 0 --
         * undoing PLAN P.1/P.2. [settings] must come from a real [CmdSettingGet] response; there is
         * no fallback here on purpose -- if the read failed, do not call this at all.
         */
        fun withBasalAndBolusLimits(settings: ByteArray, maxBolus: Double, maxBasal: Double): ByteArray {
            require(settings.size == SETTINGS_SIZE) { "Settings payload must be $SETTINGS_SIZE bytes, was ${settings.size}" }
            val basalSteps = (maxBasal * LumipodOperationalCodec.RATE_SCALE).toInt()
            val bolusSteps = (maxBolus * LumipodOperationalCodec.RATE_SCALE).toInt()
            return settings.copyOf().also {
                zeroExpirationTime(it)
                it[BASAL_RATE_LIMIT_OFFSET] = basalSteps.toByte()
                it[BASAL_RATE_LIMIT_OFFSET + 1] = (basalSteps shr 8).toByte()
                it[BOLUS_AMOUNT_LIMIT_OFFSET] = bolusSteps.toByte()
                it[BOLUS_AMOUNT_LIMIT_OFFSET + 1] = (bolusSteps shr 8).toByte()
            }
        }

        /**
         * Read-modify-write of the low-insulin alarm threshold: returns a copy of [settings] with
         * only [LOW_ALARM_OFFSET]`..`[LOW_ALARM_OFFSET]`+1` replaced by
         * `thresholdUnits * RATE_SCALE` as LE16. Every other byte is echoed back untouched, which is
         * what J.4.3 requires — we do not know what most of this blob means, so we do not synthesise
         * it.
         *
         * Echoing GET's bytes back is safe even where GET and SET visibly disagree: PLAN P.0.1
         * showed the pump *ignores* writes to `[12:14]` and `[14:16]` (it kept returning 1731 and 8
         * no matter what the official app wrote there), while `[4:8]` is honoured and must therefore
         * survive untouched.
         *
         * [thresholdUnits] is coerced into `0..`[MAX_THRESHOLD_UNITS] rather than trusted: it comes
         * from a persisted preference, and PLAN M.5 is the 30x insulin-rate error that came from
         * feeding a stale persisted value straight onto the wire.
         */
        fun withLowInsulinThreshold(settings: ByteArray, thresholdUnits: Int): ByteArray {
            require(settings.size == SETTINGS_SIZE) { "Settings payload must be $SETTINGS_SIZE bytes, was ${settings.size}" }
            val steps = thresholdUnits.coerceIn(0, MAX_THRESHOLD_UNITS) * LumipodOperationalCodec.RATE_SCALE
            return settings.copyOf().also {
                zeroExpirationTime(it)
                it[LOW_ALARM_OFFSET] = steps.toByte()
                it[LOW_ALARM_OFFSET + 1] = (steps shr 8).toByte()
            }
        }

        /**
         * Read-modify-write of the pump's auto-off delivery-suspend timer: returns a copy of
         * [settings] with only [AUTO_OFF_TIME_OFFSET]`..+3` replaced by `hours * 3600` as LE32.
         * Every other byte -- including [LOW_ALARM_OFFSET] and the basal/bolus limits -- is echoed
         * back untouched, same as [withLowInsulinThreshold] and [withBasalAndBolusLimits].
         *
         * `hours <= 0` writes a literal `0` -- **not** clamped up to [MIN_AUTO_OFF_HOURS] -- because
         * `0` is not an out-of-range duration here, it is the pump's own wire encoding for
         * "disabled" (see [app.aaps.pump.lumipod.keys.LumipodBooleanKey.AutoOffEnabled]'s kdoc: the official app decodes a GET
         * reply's value of `0` as its switch being off). A positive [hours] is still coerced into
         * [MIN_AUTO_OFF_HOURS]`..`[MAX_AUTO_OFF_HOURS] rather than trusted, for the same reason
         * [withLowInsulinThreshold] clamps its argument: this comes from a persisted preference, and
         * a stale or hand-edited value must not reach the wire unclamped.
         */
        fun withAutoOffTime(settings: ByteArray, hours: Int): ByteArray {
            require(settings.size == SETTINGS_SIZE) { "Settings payload must be $SETTINGS_SIZE bytes, was ${settings.size}" }
            val seconds = if (hours <= 0) 0 else hours.coerceIn(MIN_AUTO_OFF_HOURS, MAX_AUTO_OFF_HOURS) * 3600
            return settings.copyOf().also {
                zeroExpirationTime(it)
                it[AUTO_OFF_TIME_OFFSET] = seconds.toByte()
                it[AUTO_OFF_TIME_OFFSET + 1] = (seconds shr 8).toByte()
                it[AUTO_OFF_TIME_OFFSET + 2] = (seconds shr 16).toByte()
                it[AUTO_OFF_TIME_OFFSET + 3] = (seconds shr 24).toByte()
            }
        }

        /** Zeroes [EXPIRATION_TIME_OFFSET]`..+3` in place -- see its kdoc for why. */
        private fun zeroExpirationTime(settings: ByteArray) {
            for (i in EXPIRATION_TIME_OFFSET until EXPIRATION_TIME_OFFSET + 4) settings[i] = 0
        }
    }
}
