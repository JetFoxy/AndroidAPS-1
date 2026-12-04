package app.aaps.pump.lumipod.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.lumipod.R

enum class LumipodBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    private val titleResId: Int,
) : BooleanPreferenceKey {

    /**
     * Enables the pump's own delivery auto-suspend safety timer (see
     * [app.aaps.pump.lumipod.keys.LumipodIntKey.AutoOffTimeHours] for the paired duration and the
     * full RE trail). The official app's own switch (`PumpSettingFragment`'s
     * `settingAutoClose.aSwitch`) and this setting's wire field are the *same* thing, not a
     * separate flag byte: `PumpSettingFragment` decodes a GET reply's auto-off value as
     * `DEFAULT_AUTO_STOP = (value != 0)`, and writes `0` when the switch is turned off (falling
     * back to a UI-only default of 12 h the *next* time it is turned on if the stored value was
     * already 0). [app.aaps.pump.lumipod.manager.command.CmdSettingSet.withAutoOffTime] mirrors
     * this: `hours = 0` is how "disabled" is spelled on the wire, there is no separate opcode.
     *
     * Defaults to **false** (disabled) rather than mirroring whatever a given pump happens to
     * carry: this preference was added *because* a live pod was found with the timer active (12 h)
     * and nothing -- not this driver, not the official app either, once pairing is done -- ever
     * resets it, a field-reported pattern of the pump auto-suspending delivery on an unexplained
     * cycle with an error the official app never surfaces. An opt-in default means nobody's pump
     * silently starts (or keeps) auto-suspending because they merely opened this preference screen.
     */
    AutoOffEnabled("key_lumipod_auto_off_enabled", false, titleResId = R.string.lumipod_settings_auto_off_enabled),
    ;

    override val title: TextRef = TextRef.AndroidRes(titleResId)
}
