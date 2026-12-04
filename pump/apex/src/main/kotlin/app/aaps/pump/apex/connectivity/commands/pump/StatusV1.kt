package app.aaps.pump.apex.connectivity.commands.pump

import app.aaps.pump.apex.connectivity.commands.device.UpdateSettingsV1
import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import app.aaps.pump.apex.utils.getDateTime
import app.aaps.pump.apex.utils.getUnsignedInt
import app.aaps.pump.apex.utils.getUnsignedShort
import app.aaps.pump.apex.utils.toBoolean
import app.aaps.pump.apex.utils.validateDateTime
import app.aaps.pump.apex.utils.validateInt

class StatusV1(
    val command: PumpCommand,
    val apexDeviceInfo: ApexDeviceInfo
): PumpObjectModel() {
    /** Pump approximate battery level */
    val batteryLevel get() = BatteryLevel.entries.find { it.raw == command.objectData[2] }

    /** Alarm type */
    val alarmType get() = AlarmType.entries.find { it.raw == command.objectData[3] }

    /** Bolus delivery speed */
    val deliverySpeed get() = BolusDeliverySpeed.entries.find { it.raw == command.objectData[4] }

    /** Screen brightness */
    val brightness get() = ScreenBrightness.entries.find { it.raw == command.objectData[5] }

    private val bolusFlags get() = command.objectData[6].toUByte().toInt()

    /** Are dual and extended bolus types enabled? */
    val advancedBolusEnabled get() = (bolusFlags and BolusFlag.AdvancedBolus.raw) != 0

    /** Is BG reminder alarm enabled? */
    val bgReminderEnabled get() = (bolusFlags and BolusFlag.BGReminder.raw) != 0

    /** Keys lock enabled? */
    val keyboardLockEnabled get() = command.objectData[7].toBoolean()

    /** Pump auto-suspend enabled? */
    val autoSuspendEnabled get() = command.objectData[8].toBoolean()

    /** Time for auto-suspend to trigger, in 30 minute steps */
    val autoSuspendDuration get() = command.objectData[9].toUByte().toInt()

    /** Low reservoir alarm threshold in 1U steps */
    val lowReservoirThreshold get() = command.objectData[10].toUByte().toInt()

    /** Low reservoir alarm (triggered by time left) threshold in 30 minute steps */
    val lowReservoirTimeLeftThreshold get() = command.objectData[11].toUByte().toInt()

    /** Is using preset basal pattern? */
    val isDefaultBasal get() = command.objectData[12].toBoolean()

    /**
     * Is pump locked?
     *
     * byte[13] = lockModeSwitch per the ZhiKai protocol RE; byte[12] is refBasalSwitch (the
     * "preset basal pattern in use" flag above). Reading the lock from byte[12] made every
     * closed-loop session - AAPS always drives basal via a preset pattern - report the pump as
     * locked and echo that into UpdateSettingsV1's LockPump write bit (field log 2026-11-07).
     */
    val isLocked get() = command.objectData[13].toBoolean()

    /** Current basal pattern index */
    val currentBasalPattern get() = command.objectData[14].toUByte().toInt()

    /** Is TDD limit enabled? */
    val totalDailyDoseLimitEnabled get() = command.objectData[15].toBoolean()

    /** Screen disable timeout, in 0.1s steps */
    val screenTimeout get() = getUnsignedShort(command.objectData, 16)

    /** Current TDD */
    val totalDailyDose get() = getUnsignedInt(command.objectData, 18)

    /** TDD alarm threshold */
    val maxTDD get() = getUnsignedInt(command.objectData, 22)

    /** Maximum basal rate in 0.025U steps */
    val maxBasal get() = getUnsignedShort(command.objectData, 26)

    /** Maximum bolus in 0.025U steps */
    val maxBolus get() = getUnsignedShort(command.objectData, 28)

    /** Bolus preset: Breakfast A 5:00-7:00 */
    val presetBreakfastA get() = getUnsignedShort(command.objectData, 30)

    /** Bolus preset: Breakfast B 7:00-10:00 */
    val presetBreakfastB get() = getUnsignedShort(command.objectData, 32)

    /** Bolus preset: Dinner A 10:00-12:00 */
    val presetDinnerA get() = getUnsignedShort(command.objectData, 34)

    /** Bolus preset: Dinner B 12:00-15:00 */
    val presetDinnerB get() = getUnsignedShort(command.objectData, 36)

    /** Bolus preset: Supper A 15:00-18:00 */
    val presetSupperA get() = getUnsignedShort(command.objectData, 38)

    /** Bolus preset: Supper B 18:00-22:00 */
    val presetSupperB get() = getUnsignedShort(command.objectData, 40)

    /** Bolus preset: Night A 22:00-0:00 */
    val presetNightA get() = getUnsignedShort(command.objectData, 42)

    /** Bolus preset: Night B 0:00-5:00 */
    val presetNightB get() = getUnsignedShort(command.objectData, 44)

    /** System date and time */
    val dateTime get() = getDateTime(command.objectData, 46, apexDeviceInfo, alwaysNonHex = true)

    /** System language */
    val language get() = Language.entries.find { it.raw == command.objectData[52] }

    /** Is temporary basal active? */
    val isTemporaryBasalActive get() = command.objectData[53].toBoolean()

    /** Reservoir level, last 3 numbers are decimals */
    val reservoir get() = getUnsignedInt(command.objectData, 54)

    /**
     * Current alarms list.
     *
     * The code table in [Alarm] comes from static RE of the official app and is only partly
     * confirmed on hardware. Field logs (Oct 13 2026: reservoir 19.65 U, threshold 20 U, no
     * button involved) show the pump reporting a plain low-reservoir condition as 0x103, which
     * the table calls [Alarm.ButtonError]. Until the table is verified, 0x103 with the reservoir
     * below the low-reservoir threshold is taken as [Alarm.LowReservoir] rather than a button fault.
     */
    val alarms get() = buildList {
        for (i in 0..<9) {
            val raw = getUnsignedShort(command.objectData, 58 + 2 * i)
            if (raw == 0) continue
            val alarm = Alarm.entries.find { it.raw == raw } ?: Alarm.Unknown
            add(if (alarm == Alarm.ButtonError && isReservoirBelowThreshold) Alarm.LowReservoir else alarm)
        }
    }

    /** Reservoir has 3 decimal digits, threshold is in whole units. */
    private val isReservoirBelowThreshold get() = reservoir < lowReservoirThreshold * 1000

    /** Current basal rate in 0.025U steps */
    val currentBasalRate get() = getUnsignedShort(command.objectData, 78)

    /** Current basal rate end time */
    val currentBasalEndHour get() = command.objectData[80].toUByte().toInt()
    /** Current basal rate end time */
    val currentBasalEndMinute get() = command.objectData[81].toUByte().toInt()

    /** TBR if present */
    val temporaryBasalRate get() = getUnsignedShort(command.objectData, 82)

    /** Is TBR absolute? */
    val temporaryBasalRateIsAbsolute get() = command.objectData[84].toBoolean()

    /** TBR duration, in 1 minute steps */
    val temporaryBasalRateDuration get() = getUnsignedShort(command.objectData, 86)

    /** TBR elapsed time, in 1 minute steps */
    val temporaryBasalRateElapsed get() = getUnsignedShort(command.objectData, 88)

    override fun validate(): String? {
        if (batteryLevel == null) return "batteryLevel invalid"
        if (alarmType == null) return "alarmType invalid"
        if (deliverySpeed == null) return "deliverySpeed invalid"
        if (brightness == null) return "brightness invalid"
        if (!validateInt(currentBasalPattern, 0, 7)) return "currentBasalPattern invalid"
        if (!validateDateTime(command.objectData, 46, apexDeviceInfo, alwaysNonHex = true)) return "dateTime invalid"
        if (language == null) return "language invalid"
        return null
    }

    /**
     * Build an UpdateSettingsV1 (0x32) from this status, overriding only the fields AAPS owns.
     * Everything else is echoed back from the pump's own reported state.
     *
     * ponytail: parameters are limited to what the single call site actually passes. The previous
     * version took 11 more nullable overrides (language, brightness, TDD limits, lock flags, …)
     * that no caller ever set — add one back only when something needs to set it.
     */
    fun toUpdateSettingsV1(
        info: ApexDeviceInfo,
        alarmLength: AlarmLength,
        bolusSpeed: BolusDeliverySpeed,
        alarmType: AlarmType,
        enableAdvancedBolus: Boolean,
        maxBasalRate: Int,
        maxSingleBolus: Int,
    ): UpdateSettingsV1 {
        return UpdateSettingsV1(
            info,
            keyboardLockEnabled,
            totalDailyDoseLimitEnabled,
            this.language!!,
            bolusSpeed,
            alarmType,
            alarmLength,
            this.brightness!!,
            this.lowReservoirThreshold,
            this.lowReservoirTimeLeftThreshold,
            enableAdvancedBolus,
            this.screenTimeout,
            this.maxTDD,
            maxBasalRate,
            maxSingleBolus,
            // A DIY loop doesn't need the pump's own glucose-check reminder — always write it off
            // rather than echoing back the pump's current value, same as enableAdvancedBolus above.
            false,
            this.autoSuspendEnabled,
            this.isLocked,
        )
    }
}