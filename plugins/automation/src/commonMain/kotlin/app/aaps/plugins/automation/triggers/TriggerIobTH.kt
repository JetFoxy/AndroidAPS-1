package app.aaps.plugins.automation.triggers

import androidx.compose.runtime.mutableStateOf
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.core.utils.lenientInt
import app.aaps.core.utils.lenientStringOrNull
import app.aaps.plugins.automation.AutomationStrings
import app.aaps.plugins.automation.elements.Comparator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class TriggerIobTH(deps: TriggerDeps) : Trigger(deps) {

    var iobTHpercent = mutableStateOf(100)
    var comparator = Comparator(rh)

    override fun composeIcon() = IcAs
    override fun elementType() = ElementType.AUTOMATION

    override suspend fun shouldRun(): Boolean {
        val actual = preferences.get(IntKey.ApsAutoIsfIobThPercent)
        return if (comparator.value.check(actual.toDouble(), iobTHpercent.value.toDouble())) {
            aapsLogger.debug(LTag.AUTOMATION, "Ready for execution: ${friendlyDescription()}")
            true
        } else {
            aapsLogger.debug(LTag.AUTOMATION, "NOT ready for execution: ${friendlyDescription()}")
            false
        }
    }

    override fun dataJSON(): JsonObject =
        buildJsonObject {
            put("iobTH_percent", iobTHpercent.value)
            put("comparator", comparator.value.toString())
        }

    override fun fromJSON(data: String): Trigger {
        val d = jsonOf(data)
        iobTHpercent.value = d.lenientInt("iobTH_percent")
        // A broken comparator in an imported event keeps the default instead of crashing
        d.lenientStringOrNull("comparator")?.let { name ->
            Comparator.Compare.entries.firstOrNull { it.name == name }?.let { comparator.setValue(it) }
        }
        return this
    }

    override fun friendlyName(): TextRef = AutomationStrings.autoisf_iobTH_percent
    override fun friendlyDescription(): String =
        rh.gs(AutomationStrings.iobTHpercentcompared, rh.gs(comparator.value.stringRes), iobTHpercent.value)

    override fun duplicate(): Trigger {
        val copy = TriggerIobTH(deps)
        copy.iobTHpercent.value = iobTHpercent.value
        copy.comparator.value = comparator.value
        return copy
    }
}
