package app.aaps.pump.apex.utils.keys

import app.aaps.core.keys.PreferenceType
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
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
    override val title: TextRef = TextRef.AndroidRes(0),
    override val summary: TextRef? = null,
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
    override val entries: Map<String, TextRef> = emptyMap()
) : StringPreferenceKey {
    SerialNumber("apex_serial_number", "", title = TextRef.AndroidRes(R.string.apex_serial_number)),
    LastConnectedSerialNumber("apex_last_connected_serial_number", "", title = TextRef.AndroidRes(R.string.apex_last_connected_serial)),
    BluetoothAddress("apex_bt_address", "", title = TextRef.AndroidRes(R.string.apex_bluetooth_address)),
    BluetoothPassword(
        key = "apex_bt_password",
        defaultValue = PasswordAuth.DEFAULT_PIN,
        title = TextRef.AndroidRes(R.string.apex_bt_password),
        summary = TextRef.AndroidRes(R.string.apex_bt_password_summary),
        isPassword = true
    ),
    AlarmSignalType(
        key = "apex_alarm_type",
        defaultValue = AlarmType.Sound.name,
        title = TextRef.AndroidRes(R.string.apex_alarm_type),
        preferenceType = PreferenceType.LIST,
        entries = mapOf(
            AlarmType.Sound.name to TextRef.AndroidRes(R.string.apex_alarm_type_sound),
            AlarmType.Vibration.name to TextRef.AndroidRes(R.string.apex_alarm_type_vibration),
            AlarmType.VibrationAndSound.name to TextRef.AndroidRes(R.string.apex_alarm_type_vibration_and_sound)
        )
    ),
    AlarmSoundLength(
        key = "apex_alarm_length",
        defaultValue = AlarmLength.Short.name,
        title = TextRef.AndroidRes(R.string.apex_alarm_sound_length),
        preferenceType = PreferenceType.LIST,
        entries = mapOf(
            AlarmLength.Short.name to TextRef.AndroidRes(R.string.apex_alarm_length_short),
            AlarmLength.Medium.name to TextRef.AndroidRes(R.string.apex_alarm_length_medium),
            AlarmLength.Long.name to TextRef.AndroidRes(R.string.apex_alarm_length_long)
        )
    ),
    BolusSpeed(
        key = "apex_bolus_speed",
        defaultValue = BolusDeliverySpeed.Standard.name,
        title = TextRef.AndroidRes(R.string.apex_bolus_delivery_speed),
        preferenceType = PreferenceType.LIST,
        entries = mapOf(
            BolusDeliverySpeed.Standard.name to TextRef.AndroidRes(R.string.apex_bolus_speed_standard),
            BolusDeliverySpeed.Low.name to TextRef.AndroidRes(R.string.apex_bolus_speed_low)
        )
    ),
    CalcBatteryType("apex_battery_type", BatteryType.Custom.name, title = TextRef.AndroidRes(R.string.apex_calc_battery_type)),
    FirmwareVer(
        key = "apex_fw_ver",
        defaultValue = FirmwareVersion.AUTO.name,
        title = TextRef.AndroidRes(R.string.apex_firmware_ver),
        preferenceType = PreferenceType.LIST,
        entries = mapOf(
            FirmwareVersion.AUTO.name to TextRef.AndroidRes(R.string.apex_fw_auto),
            FirmwareVersion.FW_6_24.name to TextRef.AndroidRes(R.string.apex_fw_6_24),
            FirmwareVersion.FW_6_25.name to TextRef.AndroidRes(R.string.apex_fw_6_25),
            FirmwareVersion.FW_6_27.name to TextRef.AndroidRes(R.string.apex_fw_6_27),
            FirmwareVersion.FW_6_28.name to TextRef.AndroidRes(R.string.apex_fw_6_28),
            FirmwareVersion.FW_1_1.name to TextRef.AndroidRes(R.string.apex_fw_1_1)
        )
    ),
}
