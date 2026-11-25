package app.aaps.pump.lumipod.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.IntentPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.lumipod.R

enum class LumipodIntentKey(
    override val key: String,
    override val title: TextRef = TextRef.AndroidRes(0),
    override val summary: TextRef? = null,
    override val defaultedBySM: Boolean = false,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = false,
    override val exportable: Boolean = false
) : IntentPreferenceKey {

    /**
     * PLAN P.7: plain action button, not a stored setting -- a user tap is the only thing that
     * may trigger [app.aaps.pump.lumipod.LumipodPumpPlugin]'s `clearPumpAlarm()`. See that
     * function's kdoc for why this must never fire on its own.
     */
    ClearPumpAlarm(
        key = "lumipod_clear_pump_alarm",
        title = TextRef.AndroidRes(R.string.lumipod_clear_pump_alarm),
        summary = TextRef.AndroidRes(R.string.lumipod_clear_pump_alarm_summary)
    ),

    /**
     * P.T2 diagnostic action, not a setting. Read-only GET sweep; tap is the only trigger.
     */
    ToneProbe(
        key = "lumipod_tone_probe",
        title = TextRef.AndroidRes(R.string.lumipod_tone_probe),
        summary = TextRef.AndroidRes(R.string.lumipod_tone_probe_summary)
    )
}
