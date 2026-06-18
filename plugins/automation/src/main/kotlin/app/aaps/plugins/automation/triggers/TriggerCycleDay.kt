package app.aaps.plugins.automation.triggers

import androidx.compose.runtime.mutableStateOf
import app.aaps.core.interfaces.periodcalendar.PeriodCalendar
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.plugins.automation.R
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import javax.inject.Inject

class TriggerCycleDay(injector: HasAndroidInjector) : Trigger(injector) {

    @Inject lateinit var sp: SP

    var day = mutableStateOf(1)

    override suspend fun shouldRun(): Boolean {
        val periodCalendarPlugin = activePlugin.getSpecificPluginsListByInterface(PeriodCalendar::class.java).firstOrNull()
        if (periodCalendarPlugin == null || !(periodCalendarPlugin as PluginBase).isEnabled()) return false
        val cycleStart = sp.getLong("period_calendar_cycle_start", 0L)
        if (cycleStart == 0L) return false
        return getCurrentCycleDay(cycleStart) == day.value
    }

    override fun dataJSON(): JSONObject = JSONObject().put("day", day.value)

    override fun fromJSON(data: String): Trigger {
        day.value = JSONObject(data).optInt("day", 1)
        return this
    }

    override fun friendlyName(): Int = R.string.cycle_day_trigger
    override fun friendlyDescription(): String = rh.gs(R.string.cycle_day_trigger_desc, day.value)

    override fun duplicate(): Trigger {
        val copy = TriggerCycleDay(injector)
        copy.day.value = day.value
        return copy
    }

    private fun getCurrentCycleDay(cycleStart: Long): Int {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = cycleStart
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val startMidnight = cal.timeInMillis
        cal.timeInMillis = System.currentTimeMillis()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val nowMidnight = cal.timeInMillis
        return ((nowMidnight - startMidnight) / (1000L * 60 * 60 * 24)).toInt() + 1
            .coerceIn(1, 99)
    }
}
