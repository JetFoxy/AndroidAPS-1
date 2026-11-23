package app.aaps.ui.keys

import app.aaps.core.keys.PreferenceType
import app.aaps.core.keys.interfaces.IntentPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.ui.UiStrings

enum class UiIntentKey(
    override val key: String,
    override val title: TextRef,
    override val summary: TextRef? = null,
    override val preferenceType: PreferenceType = PreferenceType.CLICK,
    override val exportable: Boolean = false
) : IntentPreferenceKey {

    AlarmSounds(
        key = "ui_alarm_sounds",
        title = UiStrings.alarm_sounds_title,
        summary = UiStrings.alarm_sounds_summary
    )
}
