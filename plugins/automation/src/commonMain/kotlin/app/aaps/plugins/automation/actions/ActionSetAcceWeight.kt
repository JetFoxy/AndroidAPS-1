package app.aaps.plugins.automation.actions

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.core.utils.lenientDouble
import app.aaps.plugins.automation.AutomationStrings
import app.aaps.plugins.automation.elements.InputDouble
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ActionSetAcceWeight(
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    pumpEnactResultProvider: () -> PumpEnactResult,
    private val uel: UserEntryLogger,
    private val preferences: Preferences
) : Action(aapsLogger, rh, pumpEnactResultProvider) {

    var newWeight = InputDouble(0.0, 0.0, 1.0, 0.05, NumberFormat.DECIMAL_2)

    override fun friendlyName(): TextRef = AutomationStrings.autoisf_acce_weight
    override fun shortDescription(): String = rh.gs(AutomationStrings.automate_set_acce_weight, newWeight.value)
    override fun composeIcon() = IcAs
    override fun elementType() = ElementType.AUTOMATION

    override suspend fun doAction(): PumpEnactResult {
        val currentAcceWeight = preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight)
        return if (currentAcceWeight != newWeight.value) {
            uel.log(
                app.aaps.core.data.ue.Action.ACCE_WEIGHT_SET,
                Sources.Automation,
                title + ": " + rh.gs(AutomationStrings.automate_set_acce_weight, newWeight.value)
            )
            preferences.put(DoubleKey.ApsAutoIsfBgAccelWeight, newWeight.value)
            pumpEnactResultProvider().success(true).comment(AutomationStrings.weight_new)
        } else {
            pumpEnactResultProvider().success(false).comment(AutomationStrings.weight_old)
        }
    }

    override fun hasDialog(): Boolean = true

    override fun toJSON(): String {
        val data = buildJsonObject { put("weight", newWeight.value) }
        return buildJsonObject {
            put("type", this@ActionSetAcceWeight::class.simpleName)
            put("data", data)
        }.toString()
    }

    override fun fromJSON(data: String): Action {
        val o = jsonOf(data)
        newWeight.setValue(o.lenientDouble("weight"))
        return this
    }

    override fun isValid(): Boolean = true
}
