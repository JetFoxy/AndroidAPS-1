package app.aaps.plugins.automation.triggers

import androidx.compose.runtime.mutableStateOf
import app.aaps.core.interfaces.periodcalendar.PeriodCalendar
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.sharedPreferences.SP
import app.aaps.plugins.automation.R
import dagger.android.HasAndroidInjector
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONObject
import javax.inject.Inject

class TriggerCyclePhase(injector: HasAndroidInjector) : Trigger(injector) {

    @Inject lateinit var sp: SP

    var phaseLabel = mutableStateOf("ME")

    val phaseLabels: List<String>
        get() {
            val phasesJson = sp.getString("period_calendar_phases", "")
            if (phasesJson.isEmpty()) return listOf("ME", "FO", "FE", "OV", "L1", "L2")
            return try {
                val json = Json { ignoreUnknownKeys = true }
                json.decodeFromString<List<PhaseDto>>(phasesJson).map { it.label }
            } catch (e: Exception) {
                listOf("ME", "FO", "FE", "OV", "L1", "L2")
            }
        }

    override suspend fun shouldRun(): Boolean {
        val periodCalendarPlugin = activePlugin.getSpecificPluginsListByInterface(PeriodCalendar::class.java).firstOrNull()
        if (periodCalendarPlugin == null || !(periodCalendarPlugin as PluginBase).isEnabled()) return false
        val cycleStart = sp.getLong("period_calendar_cycle_start", 0L)
        if (cycleStart == 0L) return false
        val currentDay = getCurrentCycleDay(cycleStart)
        return getPhaseForDay(currentDay) == phaseLabel.value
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

    private fun getCurrentCycleDay(cycleStart: Long): Int {
        val now = System.currentTimeMillis()
        val diffDays = ((now - cycleStart) / (1000L * 60 * 60 * 24)).toInt() + 1
        return diffDays.coerceIn(1, 99)
    }

    private fun getPhaseForDay(day: Int): String {
        val phasesJson = sp.getString("period_calendar_phases", "")
        if (phasesJson.isEmpty()) return ""
        return try {
            val json = Json { ignoreUnknownKeys = true }
            json.decodeFromString<List<PhaseDto>>(phasesJson).firstOrNull { day in it.dayFrom..it.dayTo }?.label ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    @Serializable
    private data class PhaseDto(val dayFrom: Int, val dayTo: Int, val label: String)
}
