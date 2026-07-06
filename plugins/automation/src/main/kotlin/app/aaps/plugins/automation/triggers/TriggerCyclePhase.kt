package app.aaps.plugins.automation.triggers

import androidx.compose.runtime.mutableStateOf
import app.aaps.core.interfaces.periodcalendar.PeriodCalendar
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.plugins.automation.R
import dagger.android.HasAndroidInjector
import org.json.JSONObject

class TriggerCyclePhase(injector: HasAndroidInjector) : Trigger(injector) {

    var phaseLabel = mutableStateOf("ME")

    val phaseLabels: List<String>
        get() {
            val periodCalendarPlugin = periodCalendarPlugin()
            return periodCalendarPlugin?.getPhaseLabels()?.takeIf { it.isNotEmpty() } ?: listOf("ME", "FO", "FE", "OV", "L1", "L2")
        }

    override suspend fun shouldRun(): Boolean {
        val periodCalendarPlugin = periodCalendarPlugin() ?: return false
        return periodCalendarPlugin.getCurrentPhaseLabel() == phaseLabel.value
    }

    override fun dataJSON(): JSONObject = JSONObject().put("phaseLabel", phaseLabel.value)

    override fun fromJSON(data: String): Trigger {
        phaseLabel.value = JSONObject(data).optString("phaseLabel", "ME")
        return this
    }

    override fun friendlyName(): Int = R.string.cycle_phase_trigger
    override fun friendlyDescription(): String = rh.gs(R.string.cycle_phase_trigger_desc, phaseLabel.value)

    override fun duplicate(): Trigger {
        val copy = TriggerCyclePhase(injector)
        copy.phaseLabel.value = phaseLabel.value
        return copy
    }

    private fun periodCalendarPlugin(): PeriodCalendar? {
        val plugin = activePlugin.getSpecificPluginsListByInterface(PeriodCalendar::class.java).firstOrNull() ?: return null
        if (plugin !is PluginBase || !plugin.isEnabled()) return null
        return plugin as? PeriodCalendar
    }
}
