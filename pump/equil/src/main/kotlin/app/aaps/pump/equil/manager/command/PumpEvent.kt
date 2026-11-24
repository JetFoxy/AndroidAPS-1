package app.aaps.pump.equil.manager.command

import androidx.annotation.StringRes
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.pump.equil.R

object PumpEvent {

    /** Resource-based lookup — use from Compose via stringResource() */
    private val eventResMap: Map<Triple<Int, Int, Int>, Int> = mapOf(
        Triple(4, 1, 1) to R.string.equil_history_item1,
        Triple(4, 1, 2) to R.string.equil_history_item2,
        Triple(4, 2, 2) to R.string.equil_history_item3,
        Triple(4, 3, 0) to R.string.equil_history_item4,
        Triple(4, 3, 2) to R.string.equil_history_item5,
        Triple(4, 5, 0) to R.string.equil_history_item6,
        Triple(4, 5, 1) to R.string.equil_history_item7,
        Triple(4, 6, 1) to R.string.equil_history_item8,
        Triple(4, 6, 2) to R.string.equil_history_item9,
        Triple(4, 7, 0) to R.string.equil_history_item10,
        Triple(4, 8, 0) to R.string.equil_history_item11,
        Triple(4, 9, 0) to R.string.equil_history_item12,
        Triple(4, 10, 0) to R.string.equil_history_item13,
        Triple(4, 11, 0) to R.string.equil_history_item14,
        Triple(5, 0, 1) to R.string.equil_history_item15,
        Triple(5, 0, 2) to R.string.equil_history_item16,
        Triple(5, 1, 0) to R.string.equil_history_item17,
        Triple(5, 1, 2) to R.string.equil_history_item18,
    )

    @StringRes
    fun getEventStringRes(port: Int, type: Int, level: Int): Int? =
        eventResMap[Triple(port, type, level)]

    /**
     * Alarm error lookup — subset of events that trigger notifications.
     * (4, 8, 0) is not here: it is "Pump rewind", which happens at every reservoir change. It used to be
     * listed as "auto off" and raised false alarms (#5077).
     */
    private val errorResMap: Map<Triple<Int, Int, Int>, Int> = mapOf(
        Triple(4, 1, 2) to R.string.equil_history_item2,
        Triple(4, 2, 2) to R.string.equil_history_item3,
        Triple(4, 3, 0) to R.string.equil_history_item4,
        Triple(4, 3, 2) to R.string.equil_history_item5,
        Triple(4, 6, 1) to R.string.equil_shutdown_be,
        Triple(4, 6, 2) to R.string.equil_shutdown,
        Triple(5, 1, 2) to R.string.equil_history_item18,
    )

    /**
     * "Battery empty!" (5, 0, 2), "Reservoir empty" (4, 1, 2), "Abnormal infusion stopped" (5, 1, 2),
     * "Occlusion detected" (4, 2, 2), "Pump error" (motor, 4, 3, 2) and "Auto off" (4, 6, 2): the pump
     * stops all delivery, basal too, at this moment. After the empties and the blockage it rewinds the
     * piston at once and needs a reservoir change. A bolus that was too fast for the pump ended like
     * that (#5142). The last three joined by P.S1 of doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md
     * (user decision 2026-11-24): they stop delivery just as hard — they were previously left out, so
     * AAPS kept counting basal that an occluded pump never gave. All six are real alarms on both
     * transports built on this manager (equil's own table, audited for Lumipod 2026-09-03).
     */
    fun stopsDelivery(port: Int, type: Int, level: Int): Boolean =
        (port == 5 && type == 0 && level == 2) || (port == 4 && type == 1 && level == 2) || (port == 5 && type == 1 && level == 2) ||
            (port == 4 && type == 2 && level == 2) || (port == 4 && type == 3 && level == 2) || (port == 4 && type == 6 && level == 2)

    fun getErrorString(rh: ResourceHelper, port: Int, type: Int, level: Int): String =
        errorResMap[Triple(port, type, level)]?.let { rh.gs(it) } ?: ""

    /** P.R1: ALERT subset transcribed from 2.4.2 `ALERT_TYPE`; see [isRealtimeAlert]. */
    private val realtimeAlerts: Set<Triple<Int, Int, Int>> = setOf(
        Triple(4, 2, 2), // occlusion
        Triple(4, 3, 2), // pump motor error
        Triple(4, 1, 2), // reservoir empty
        Triple(5, 0, 2), // battery empty
        Triple(5, 1, 2), // abnormal delivery stop
        Triple(4, 6, 2), // auto off
        Triple(4, 1, 1), // reservoir low
        Triple(5, 0, 1)  // battery low
    )

    /**
     * P.R1 of doc/LUMIPOD_REALTIME_WIRING_PLAN_2026-11-24.md: the user-facing subset of the
     * official 2.4.2 `ALERT_TYPE` table (doc/LUMIPOD_REALTIME_RUNMODE_FINDINGS_2026-11-24.md),
     * transcribed here so equil never has to depend on `pump.lumipod`'s `LumipodAlarmTable`.
     * Used only to gate the advertisement alarm; the history path ([errorResMap]) and equil's own
     * subscriber are untouched, and Lumipod's subscriber applies its stricter gate again.
     */
    fun isRealtimeAlert(port: Int, type: Int, level: Int): Boolean =
        Triple(port, type, level) in realtimeAlerts
}
