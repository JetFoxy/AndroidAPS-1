package app.aaps.pump.apexcn.utils.keys

import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.StringKey
import kotlin.properties.Delegates

enum class ApexCnStringKey(override val key: String, override val default: String) : StringKey {
	SerialNumber("apex_cn_serial_number", ""),
	BluetoothAddress("apex_cn_bluetooth_address", ""),
	LastConnectedSerialNumber("apex_cn_last_connected_serial", "");

	companion object : StringKey.Companion {
		private var resourceHelper: ResourceHelper by Delegates.notNull()

		fun setResourceHelper(rh: ResourceHelper) {
			resourceHelper = rh
		}
	}

	override fun getResourceName() = ""
}
