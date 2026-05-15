package app.aaps.pump.apex.connectivity.commands.device

import app.aaps.pump.apex.connectivity.ProtocolVersion
import app.aaps.pump.apex.connectivity.commands.pump.AlarmLength
import app.aaps.pump.apex.connectivity.commands.pump.AlarmType
import app.aaps.pump.apex.connectivity.commands.pump.BolusDeliverySpeed
import app.aaps.pump.apex.connectivity.commands.pump.Language
import app.aaps.pump.apex.connectivity.commands.pump.ScreenBrightness
import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import app.aaps.pump.apex.utils.asShortAsByteArray

/**
 * Update system settings (V2, firmware 6.27+ / PROTO_4_11+).
 *
 * Packet size: 55 bytes total (additionalData = 35 bytes).
 *
 * Extends [UpdateSettingsV1] with audio bolus configuration:
 * * [audioBolusEnabled] - Enable audio bolus feature
 * * [audioBolusStep]    - Audio bolus step size (enum)
 *
 * NOTE: valueId (0x34) and bytes 16-34 are inferred from binary analysis of
 * the original Apex Flutter app. Needs verification against actual PROTO_4_11 firmware.
 *
 * @see UpdateSettingsV1
 * @see ProtocolVersion.PROTO_4_11
 */
class UpdateSettingsV2(
    info: ApexDeviceInfo,
    val lockKeys: Boolean,
    val limitTDD: Boolean,
    val language: Language,
    val bolusSpeed: BolusDeliverySpeed,
    val alarmType: AlarmType,
    val alarmLength: AlarmLength,
    val screenBrightness: ScreenBrightness,
    val lowReservoirThreshold: Int,
    val lowReservoirDurationThreshold: Int,
    val enableAdvancedBolus: Boolean,
    val screenDisableDuration: Int,
    val maxTDD: Int,
    val maxBasalRate: Int,
    val maxSingleBolus: Int,
    val enableGlucoseReminder: Boolean = false,
    val enableAutoSuspend: Boolean = false,
    val lockPump: Boolean = false,
    val audioBolusEnabled: Boolean = false,
    val audioBolusStep: Int = 0,
) : BaseValueCommand(info) {
    // TODO: verify valueId against firmware dump once PROTO_4_11 pump is available
    override val valueId = 0x34
    override val isWrite = true

    override val additionalData: ByteArray
        get() {
            var functionFlags = 0
            var bolusFlags = 0

            if (bolusSpeed == BolusDeliverySpeed.Low) functionFlags = functionFlags or FunctionFlags.LowBolusSpeed.raw
            if (language == Language.English) functionFlags = functionFlags or FunctionFlags.EnglishLanguage.raw
            if (limitTDD) functionFlags = functionFlags or FunctionFlags.TDDLimit.raw
            if (lockKeys) functionFlags = functionFlags or FunctionFlags.KeyboardLock.raw
            if (enableAutoSuspend) functionFlags = functionFlags or FunctionFlags.AutoSuspend.raw
            if (lockPump) functionFlags = functionFlags or FunctionFlags.LockPump.raw

            if (enableAdvancedBolus) bolusFlags = bolusFlags or BolusFlags.AdvancedBolus.raw
            if (enableGlucoseReminder) bolusFlags = bolusFlags or BolusFlags.BGReminder.raw

            // Bytes 0-15: same layout as UpdateSettingsV1
            val v1Bytes = byteArrayOf(
                functionFlags.toByte(),
                alarmType.raw,
                screenBrightness.raw,
                1, // unknown constant, same as V1
                lowReservoirThreshold.toByte(),
                lowReservoirDurationThreshold.toByte(),
                bolusFlags.toByte(),
                alarmLength.raw
            ) + screenDisableDuration.asShortAsByteArray() +
                maxTDD.asShortAsByteArray() +
                maxBasalRate.asShortAsByteArray() +
                maxSingleBolus.asShortAsByteArray()

            // Bytes 16-34: new V2 fields (19 bytes)
            // TODO: verify exact layout and positions once PROTO_4_11 pump is available.
            // Currently based on binary analysis of Flutter app:
            //   audioBolusSwitch (boolean) and audioBolusStep observed as new V2 settings.
            val v2Bytes = ByteArray(19).also {
                it[0] = if (audioBolusEnabled) 1 else 0  // audioBolusSwitch
                it[1] = audioBolusStep.toByte()           // audioBolusStep
                // bytes[2-18]: reserved/unknown, left as zeros
            }

            return v1Bytes + v2Bytes
        }

    private enum class FunctionFlags(val raw: Int) {
        LowBolusSpeed(1 shl 0),
        KeyboardLock(1 shl 1),
        AutoSuspend(1 shl 2),
        LockPump(1 shl 4),
        TDDLimit(1 shl 5),
        EnglishLanguage(1 shl 6),
    }

    private enum class BolusFlags(val raw: Int) {
        AdvancedBolus(1 shl 0),
        BGReminder(1 shl 1),
    }

    override fun toString(): String {
        val v1Size = 16
        val v2Start = 16
        val payload = additionalData
        val v1Bytes = payload.take(v1Size).joinToString("") { "%02X".format(it) }
        val v2Bytes = payload.drop(v1Size).take(2).joinToString("") { "%02X".format(it) }
        val v2Rest = payload.drop(v1Size + 2).joinToString("") { "%02X".format(it) }
        return "UpdateSettingsV2(maxTDD=$maxTDD, maxBolus=$maxSingleBolus, maxBasal=$maxBasalRate, audioBolusEnabled=$audioBolusEnabled, audioBolusStep=$audioBolusStep)\n" +
            "  Bytes[0-15]:   $v1Bytes (V1)\n" +
            "  Byte[16]:      ${"%02X".format(payload[16])} (audioBolusSwitch=$audioBolusEnabled)\n" +
            "  Byte[17]:      ${"%02X".format(payload[17])} (audioBolusStep=$audioBolusStep)\n" +
            "  Bytes[18-34]:  $v2Rest (reserved)"
    }
}
