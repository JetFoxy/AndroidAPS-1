package app.aaps.pump.apex.utils.keys

import app.aaps.core.keys.PreferenceType
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.pump.apex.R
import app.aaps.pump.apex.connectivity.FirmwareVersion
import app.aaps.pump.apex.connectivity.PasswordAuth
import app.aaps.pump.apex.connectivity.commands.pump.AlarmLength
import app.aaps.pump.apex.connectivity.commands.pump.AlarmType
import app.aaps.pump.apex.connectivity.commands.pump.BolusDeliverySpeed
import app.aaps.pump.apex.misc.BatteryType

enum class ApexStringKey(
    override val key: String,
    override val defaultValue: String,
    override val titleResId: Int = 0,
    override val summaryResId: Int? = null,
    override val defaultedBySM: Boolean = false,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = false,
    override val isPassword: Boolean = false,
    override val isPin: Boolean = false,
    override val exportable: Boolean = true,
    override val preferenceType: PreferenceType = PreferenceType.TEXT_FIELD,
    override val entries: Map<String, Int> = emptyMap()
) : StringPreferenceKey {
    SerialNumber("apex_serial_number", "", titleResId = R.string.apex_serial_number),
    LastConnectedSerialNumber("apex_last_connected_serial_number", "", titleResId = R.string.apex_last_connected_serial),
    BluetoothAddress("apex_bt_address", "", titleResId = R.string.apex_bluetooth_address),
    BluetoothPassword(
        key = "apex_bt_password",
        defaultValue = PasswordAuth.DEFAULT_PIN,
        titleResId = R.string.apex_bt_password,
        summaryResId = R.string.apex_bt_password_summary,
        isPassword = true
    ),
    AlarmSignalType(
        key = "apex_alarm_type",
        defaultValue = AlarmType.Sound.name,
        titleResId = R.string.apex_alarm_type,
        preferenceType = PreferenceType.LIST,
        entries = mapOf(
            AlarmType.Sound.name to R.string.apex_alarm_type_sound,
            AlarmType.Vibration.name to R.string.apex_alarm_type_vibration,
            AlarmType.VibrationAndSound.name to R.string.apex_alarm_type_vibration_and_sound
        )
    ),
    AlarmSoundLength(
        key = "apex_alarm_length",
        defaultValue = AlarmLength.Short.name,
        titleResId = R.string.apex_alarm_sound_length,
        preferenceType = PreferenceType.LIST,
        entries = mapOf(
            AlarmLength.Short.name to R.string.apex_alarm_length_short,
            AlarmLength.Medium.name to R.string.apex_alarm_length_medium,
            AlarmLength.Long.name to R.string.apex_alarm_length_long
        )
    ),
    BolusSpeed(
        key = "apex_bolus_speed",
        defaultValue = BolusDeliverySpeed.Standard.name,
        titleResId = R.string.apex_bolus_delivery_speed,
        preferenceType = PreferenceType.LIST,
        entries = mapOf(
            BolusDeliverySpeed.Standard.name to R.string.apex_bolus_speed_standard,
            BolusDeliverySpeed.Low.name to R.string.apex_bolus_speed_low
        )
    ),
    CalcBatteryType("apex_battery_type", BatteryType.Custom.name, titleResId = R.string.apex_calc_battery_type),
    FirmwareVer(
        key = "apex_fw_ver",
        defaultValue = FirmwareVersion.AUTO.name,
        titleResId = R.string.apex_firmware_ver,
        preferenceType = PreferenceType.LIST,
        entries = mapOf(
            FirmwareVersion.AUTO.name to R.string.apex_fw_auto,
            FirmwareVersion.FW_6_24.name to R.string.apex_fw_6_24,
            FirmwareVersion.FW_6_25.name to R.string.apex_fw_6_25,
            FirmwareVersion.FW_6_27.name to R.string.apex_fw_6_27,
            FirmwareVersion.FW_6_28.name to R.string.apex_fw_6_28,
            FirmwareVersion.FW_1_1.name to R.string.apex_fw_1_1
        )
    ),
}
