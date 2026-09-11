package app.aaps.plugins.automation.actions

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ue.ValueWithUnit
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.core.utils.lenientDouble
import app.aaps.plugins.automation.AutomationStrings
import app.aaps.plugins.automation.elements.InputDouble
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class ActionSetIobTH(
    aapsLogger: AAPSLogger,
    rh: TextResolver,
    pumpEnactResultProvider: () -> PumpEnactResult,
    private val uel: UserEntryLogger,
    private val preferences: Preferences
) : Action(aapsLogger, rh, pumpEnactResultProvider) {

    var newIobTH = InputDouble(100.0, 10.0, 100.0, 5.0, NumberFormat.INTEGER)

    override fun friendlyName(): TextRef = AutomationStrings.autoisf_iobTH_percent
    override fun shortDescription(): String = rh.gs(AutomationStrings.automate_set_iobTH_percent, newIobTH.value.toInt())
    override fun composeIcon() = IcAs
    override fun elementType() = ElementType.AUTOMATION

    override suspend fun doAction(): PumpEnactResult {
        val currentIobTH = preferences.get(IntKey.ApsAutoIsfIobThPercent)
        return if (currentIobTH != newIobTH.value.toInt()) {
            uel.log(
                app.aaps.core.data.ue.Action.IOB_TH_SET,
                Sources.Automation,
                title + ": " + rh.gs(AutomationStrings.automate_set_iobTH_percent, newIobTH.value.toInt()),
                ValueWithUnit.Percent(newIobTH.value.toInt())
            )
            preferences.put(IntKey.ApsAutoIsfIobThPercent, newIobTH.value.toInt())
            pumpEnactResultProvider().success(true).comment(AutomationStrings.weight_new)
        } else {
            pumpEnactResultProvider().success(false).comment(AutomationStrings.weight_old)
        }
    }

    override fun hasDialog(): Boolean = true

    override fun toJSON(): String {
        val data = buildJsonObject { put("percentage", newIobTH.value) }
        return buildJsonObject {
            put("type", this@ActionSetIobTH::class.simpleName)
            put("data", data)
        }.toString()
    }

    override fun fromJSON(data: String): Action {
        val o = jsonOf(data)
        newIobTH.setValue(o.lenientDouble("percentage"))
        return this
    }

    override fun isValid(): Boolean = true
}
