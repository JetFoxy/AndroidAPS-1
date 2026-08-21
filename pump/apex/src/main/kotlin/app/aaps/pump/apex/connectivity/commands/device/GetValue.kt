package app.aaps.pump.apex.connectivity.commands.device

import app.aaps.pump.apex.interfaces.ApexDeviceInfo

/** Get pump value.
 *
 * [value] - Value to get
 */
class GetValue(
    info: ApexDeviceInfo,
    val value: Value,
) : BaseValueCommand(info) {
    override val type = value.type
    override val valueId = value.valueId
    override val isWrite = false

    override val paddingValue: Int
        get() = when (value) {
            Value.LatestBoluses, Value.LatestTemporaryBasals -> 0x01
            else -> 0xAA
        }

    enum class Value(val valueId: Int, val type: Int = 0x35) {
        /** Pump status and settings, proto <=4.10 */
        StatusV1(0x00),

        /** Bolus history for month? It had returned A LOT of bolus entries */
        BolusHistory(0x01, 0x55),

        /** Cannula fill / reservoir load history */
        Fill(0x04, 0x55),

        /** Pump alarms, returns latest 20 ones */
        Alarms(0x03, 0x55),

        /** Latest TDDs */
        TDDs(0x06, 0x55),

        /** Pump bolus wizard status */
        WizardStatus(0x07),

        /** Pump basal profiles.
         * type=0x35 traces back only to an unverified static Dart decompile of Blueberry
         * (Blutter object-pool dump) — Blueberry's own live BLE traffic never exercised this
         * GetValue, so it was never confirmed. A cross-compatible vendor app (Zhikai,
         * `com.insulin.phone.app` — see AAPS memory apex_zhikai_app_protocol_match_aug21.md)
         * implements the equivalent basal-profile-pattern readback under type=0x55 instead. Kept
         * as the primary attempt since it matches the pre-existing assumption; [BasalProfilesAlt]
         * is the 0x55 fallback tried by [app.aaps.pump.apex.ApexService.getBasalProfiles] if this
         * one times out. Collapse back to one entry once real hardware confirms which is right. */
        BasalProfiles(0x08),

        /** See [BasalProfiles] — same valueId, alternate type, fallback-only. */
        BasalProfilesAlt(0x08, 0x55),

        /** Pump status and settings, proto >=4.11 */
        StatusV2(0x0c),

        /** Latest boluses */
        LatestBoluses(0x21),

        /** Latest temporary basals, proto >=4.11.
         * Verified against fw 4.12/6.28 live BLE captures (2026-08-01) — the pump answers
         * 0x26, not 0x27. 0x27 is a real, different object (full basal-rate-change history,
         * not this ring buffer) — do not "restore" it here without also giving it its own
         * GetValue.Value entry and parser. */
        LatestTemporaryBasals(0x26),

        /** Firmware version, proto >=4.10 */
        Version(0x31),
    }

    override fun toString(): String = "GetValue(${value.name})"
}