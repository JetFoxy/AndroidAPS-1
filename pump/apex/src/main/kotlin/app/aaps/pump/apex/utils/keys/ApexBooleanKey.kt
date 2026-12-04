package app.aaps.pump.apex.utils.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.apex.R

enum class ApexBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    override val title: TextRef = TextRef.AndroidRes(0),
    override val summary: TextRef? = null,
    override val calculatedDefaultValue: Boolean = false,
    override val engineeringModeOnly: Boolean = false,
    override val defaultedBySM: Boolean = false,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = false,
    override val exportable: Boolean = true
) : BooleanPreferenceKey {
    LogInsulinChange("apex_log_insulin_change", true, title = TextRef.AndroidRes(R.string.apex_log_insulin_change), defaultedBySM = true),
    LogCannulaChange("apex_log_cannula_change", true, title = TextRef.AndroidRes(R.string.apex_log_cannula_change), defaultedBySM = true),
    LogBatteryChange("apex_log_battery_change", true, title = TextRef.AndroidRes(R.string.apex_log_battery_change), defaultedBySM = true),
    CalculateBatteryPercentage("apex_calc_battery_percentage", true, title = TextRef.AndroidRes(R.string.apex_calc_battery_percentage), defaultedBySM = true),
    HideSerial("apex_hide_serial", true, title = TextRef.AndroidRes(R.string.apex_hide_serial), defaultedBySM = true),
    FetchFillHistory(
        "apex_fetch_fill_history", true,
        title = TextRef.AndroidRes(R.string.apex_fetch_fill_history),
        summary = TextRef.AndroidRes(R.string.apex_fetch_fill_history_summary),
        defaultedBySM = true
    ),

    /**
     * Set when the Bluetooth password in settings was generated and written by this driver rather
     * than typed in by the user. Deliberately not on any settings screen — it is bookkeeping, not
     * a choice. It is what lets a rejected password be rolled back automatically: if the pump
     * refuses a password we set ourselves, the write must have been lost, so falling back to the
     * default gets the next connection in. Rolling back a password the *user* typed would instead
     * throw away the one piece of information only they have.
     */
    BluetoothPasswordAutoSet("apex_bt_password_autoset", false),

    /**
     * Set once this driver has already tried [app.aaps.pump.apex.connectivity.PasswordAuth.literalCandidate]
     * as a fallback for the current auto-set password and that was *also* rejected — so the next
     * rejection rolls back to [app.aaps.pump.apex.connectivity.PasswordAuth.DEFAULT_PIN] instead of
     * trying the same fallback again forever. Reset whenever a fresh password is generated or a
     * password is accepted. Bookkeeping only, not on any settings screen.
     */
    BluetoothPasswordAlternateTried("apex_bt_password_alternate_tried", false),

    /**
     * Whether the pump should require a Bluetooth password at all. The driver brings the pump into
     * line with this on connect: switched on, an unclaimed pump gets a generated password; switched
     * off, a pump that has one has it cleared (which also removes the `B/P` entry from the pump's
     * own menu).
     *
     * This is the *only* control that writes `35/A1/35`. The password field itself never does —
     * it says how to get in, not what the pump should be set to, so a typo there cannot change
     * the pump.
     */
    UseBluetoothPassword(
        key = "apex_use_bt_password",
        defaultValue = true,
        title = TextRef.AndroidRes(R.string.apex_use_bt_password),
        summary = TextRef.AndroidRes(R.string.apex_use_bt_password_summary),
        defaultedBySM = true
    ),
}
