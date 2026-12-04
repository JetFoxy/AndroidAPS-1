package app.aaps.pump.xindana.utils.keys

import app.aaps.core.keys.interfaces.StringPreferenceKey
import app.aaps.core.keys.interfaces.TextRef

enum class XindanaStringKey(
	override val key: String,
	override val defaultValue: String,
	override val title: TextRef = TextRef.AndroidRes(0),
	override val summary: TextRef? = null,
	override val defaultedBySM: Boolean = false,
	override val showInApsMode: Boolean = true,
	override val showInNsClientMode: Boolean = true,
	override val showInPumpControlMode: Boolean = true,
	override val dependency: app.aaps.core.keys.interfaces.BooleanPreferenceKey? = null,
	override val negativeDependency: app.aaps.core.keys.interfaces.BooleanPreferenceKey? = null,
	override val hideParentScreenIfHidden: Boolean = false,
	override val isPassword: Boolean = false,
	override val isPin: Boolean = false,
	override val exportable: Boolean = true
) : StringPreferenceKey {
	SerialNumber("xindana_serial_number", ""),
	BluetoothAddress("xindana_bluetooth_address", ""),
	LastConnectedSerialNumber("xindana_last_connected_serial", "");
}
