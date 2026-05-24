package app.aaps.plugins.automation.triggers

import androidx.compose.runtime.mutableStateOf
import app.aaps.core.interfaces.automation.AutomationStateInterface
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import javax.inject.Inject

class TriggerAutomationState(injector: HasAndroidInjector) : Trigger(injector) {

    @Inject lateinit var automationState: AutomationStateInterface

    var inputStateName = mutableStateOf("")
    var inputStateValue = mutableStateOf("")

    val stateNames: List<String>
        get() = automationState.getAllStates().map { it.first }.distinct()

    fun getStateValues(stateName: String): List<String> =
        if (stateName.isNotEmpty()) automationState.getStateValues(stateName) else emptyList()

    override suspend fun shouldRun(): Boolean {
        val result = automationState.inState(inputStateName.value, inputStateValue.value)
        if (result) aapsLogger.debug(LTag.AUTOMATION, "Ready for execution: ${friendlyDescription()}")
        else aapsLogger.debug(LTag.AUTOMATION, "NOT ready for execution: ${friendlyDescription()}")
        return result
    }

    override fun dataJSON(): JSONObject =
        JSONObject()
            .put("stateName", inputStateName.value)
            .put("stateValue", inputStateValue.value)

    override fun fromJSON(data: String): Trigger {
        val d = JSONObject(data)
        inputStateName.value = JsonHelper.safeGetString(d, "stateName", "")
        inputStateValue.value = JsonHelper.safeGetString(d, "stateValue", "")
        return this
    }

    override fun friendlyName(): Int = R.string.check_state_name

    override fun friendlyDescription(): String =
        rh.gs(R.string.check_state_description, inputStateName.value, inputStateValue.value)

    override fun duplicate(): Trigger {
        val copy = TriggerAutomationState(injector)
        copy.inputStateName.value = inputStateName.value
        copy.inputStateValue.value = inputStateValue.value
        return copy
    }
}
