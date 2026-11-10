package app.aaps.plugins.automation.triggers

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.core.utils.lenientDouble
import app.aaps.core.utils.lenientStringOrNull
import app.aaps.plugins.automation.AutomationStrings
import app.aaps.plugins.automation.elements.Comparator
import app.aaps.plugins.automation.elements.InputDouble
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class TriggerBgAcceWeight(deps: TriggerDeps) : Trigger(deps) {

    var acceWeight: InputDouble = InputDouble(0.0, 0.0, 1.0, 0.05, NumberFormat.DECIMAL_2)
    var comparator: Comparator = Comparator(rh)

    private constructor(deps: TriggerDeps, triggerBgAcceWeight: TriggerBgAcceWeight) : this(deps) {
        acceWeight = InputDouble(triggerBgAcceWeight.acceWeight)
        comparator = Comparator(rh, triggerBgAcceWeight.comparator.value)
    }

    override suspend fun shouldRun(): Boolean {
        val actualWeight = preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight)
        if (comparator.value.check(actualWeight, acceWeight.value)) {
            aapsLogger.debug(LTag.AUTOMATION, "Ready for execution: " + friendlyDescription())
            return true
        }
        aapsLogger.debug(LTag.AUTOMATION, "NOT ready for execution: " + friendlyDescription())
        return false
    }

    override fun dataJSON(): JsonObject =
        buildJsonObject {
            put("acce_weight", acceWeight.value)
            put("comparator", comparator.value.toString())
        }

    override fun fromJSON(data: String): Trigger {
        val d = jsonOf(data)
        acceWeight.setValue(d.lenientDouble("acce_weight"))
        // A broken comparator in an imported event keeps the default instead of crashing
        d.lenientStringOrNull("comparator")?.let { name ->
            Comparator.Compare.entries.firstOrNull { it.name == name }?.let { comparator.setValue(it) }
        }
        return this
    }

    override fun friendlyName(): TextRef = AutomationStrings.autoisf_acce_weight

    override fun friendlyDescription(): String =
        rh.gs(AutomationStrings.acceweightcompared, rh.gs(comparator.value.stringRes), acceWeight.value)

    override fun composeIcon() = IcAs
    override fun elementType() = ElementType.AUTOMATION

    override fun duplicate(): Trigger = TriggerBgAcceWeight(deps, this)
}
