package app.aaps.pump.apex.v4.keys

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.apex.v4.R
import app.aaps.pump.apex.v4.trace.ApexTrace

enum class ApexBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    private val titleResId: Int,
    private val summaryResId: Int? = null,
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

    /** Write the machine readable trace, see [app.aaps.pump.apex.v4.trace.ApexTrace]; a diagnostic, off by default. */
    Trace("apex_v4_driver_trace", false, R.string.apex_v4_trace_title, R.string.apex_v4_trace_summary),

    /**
     * Keep the link open between exchanges: setting a link up is the fragile part, and a held link is
     * watched by the pump's heartbeat. On by default; off for a phone that handles a long link badly.
     */
    HoldLink("apex_v4_hold_link", true, R.string.apex_v4_hold_link_title, R.string.apex_v4_hold_link_summary),

    /** Tell AAPS an insulin change when the reservoir grew, see `Reconciliation`. Off by default: the user picks it on the pump screen. */
    RefillEvent("apex_v4_refill_event", false, R.string.apex_v4_refill_event_title),
    ;

    override val title: TextRef = TextRef.AndroidRes(titleResId)
    override val summary: TextRef? = summaryResId?.let { TextRef.AndroidRes(it) }
}
