package app.aaps.core.keys

import app.aaps.core.keys.interfaces.LongNonPreferenceKey

enum class LongNonKey(
    override val key: String,
    override val defaultValue: Long,
    override val exportable: Boolean = true
) : LongNonPreferenceKey {

    LocalProfileLastChange("local_profile_last_change", 0L),
    BtWatchdogLastBark("bt_watchdog_last", 0L),
    ActivePumpChangeTimestamp("active_pump_change_timestamp", 0L),
    LastCleanupRun("last_cleanup_run", 0L),
    AppStart("app_start_time", 0L),
    FslSmoothLastTimeRaw("fsl_last_time_raw", -1L),
    FslCalibrationStart("fsl_cal_start_time", -1L),
    LastVacuumRun("last_vacuum_run", 0L),
}

