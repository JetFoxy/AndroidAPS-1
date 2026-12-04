package app.aaps.pump.aaruy.keys

import app.aaps.core.keys.interfaces.StringNonPreferenceKey

enum class AaruyStringKey(
    override val key: String,
    override val defaultValue: String,
    override val exportable: Boolean = true
) : StringNonPreferenceKey {

    Device("key_aaruy_device", ""),
    Serial("key_aaruy_serial", "", exportable = false),
}
