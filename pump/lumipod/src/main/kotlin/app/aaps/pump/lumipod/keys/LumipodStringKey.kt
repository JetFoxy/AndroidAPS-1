package app.aaps.pump.lumipod.keys

import app.aaps.core.keys.interfaces.StringNonPreferenceKey

enum class LumipodStringKey(
    override val key: String,
    override val defaultValue: String,
    override val exportable: Boolean = true
) : StringNonPreferenceKey {

    Device("key_lumipod_devices", ""),
    Password("key_lumipod_password", ""),
    Identity("key_lumipod_identity", "")
}
