package app.aaps.plugins.automation.actions

import androidx.compose.runtime.mutableStateOf
import app.aaps.core.interfaces.automation.AutomationStateInterface
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import javax.inject.Inject

class ActionSetAutomationState(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var automationState: AutomationStateInterface

    var inputStateName = mutableStateOf("")
    var inputStateValue = mutableStateOf("")

    val stateNames: List<String>
        get() = automationState.getAllStates().map { it.first }.distinct()

    fun getStateValues(stateName: String): List<String> =
        if (stateName.isNotEmpty()) automationState.getStateValues(stateName) else emptyList()

    override fun friendlyName(): Int = R.string.set_state
    override fun shortDescription(): String = rh.gs(R.string.set_state_description, inputStateName.value, inputStateValue.value)
    override fun isValid(): Boolean = inputStateName.value.isNotEmpty() && inputStateValue.value.isNotEmpty()
    override fun hasDialog(): Boolean = true

    override suspend fun doAction(): PumpEnactResult {
        automationState.setState(inputStateName.value, inputStateValue.value)
        return pumpEnactResultProvider.get().success(true).comment(app.aaps.core.ui.R.string.ok)
    }

    override fun toJSON(): String {
        val data = JSONObject()
            .put("inputStateName", inputStateName.value)
            .put("inputState", inputStateValue.value)
        return JSONObject()
            .put("type", javaClass.simpleName)
            .put("data", data)
            .toString()
    }

    override fun fromJSON(data: String): Action {
        val o = JSONObject(data)
        inputStateName.value = JsonHelper.safeGetString(o, "inputStateName", "")
        inputStateValue.value = JsonHelper.safeGetString(o, "inputState", "")
        return this
    }
}
