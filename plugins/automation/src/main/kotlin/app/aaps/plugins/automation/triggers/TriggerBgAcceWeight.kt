package app.aaps.plugins.automation.triggers

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.keys.DoubleKey
import app.aaps.plugins.automation.R
import app.aaps.plugins.automation.elements.Comparator
import app.aaps.plugins.automation.elements.InputDouble
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.core.utils.JsonHelper.safeGetDouble
import app.aaps.core.utils.JsonHelper.safeGetString
import dagger.android.HasAndroidInjector
import org.json.JSONObject

class TriggerBgAcceWeight(injector: HasAndroidInjector) : Trigger(injector) {

    var acceWeight: InputDouble = InputDouble(0.0, 0.0, 1.0, 0.05, NumberFormat.DECIMAL_2)
    var comparator: Comparator = Comparator(rh)

    private constructor(injector: HasAndroidInjector, triggerBgAcceWeight: TriggerBgAcceWeight) : this(injector) {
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

    override fun dataJSON(): JSONObject =
        JSONObject()
            .put("acce_weight", acceWeight.value)
            .put("comparator", comparator.value.toString())

    override fun fromJSON(data: String): Trigger {
        val d = JSONObject(data)
        acceWeight.setValue(safeGetDouble(d, "acce_weight"))
        comparator.setValue(Comparator.Compare.valueOf(safeGetString(d, "comparator")!!))
        return this
    }

    override fun friendlyName(): Int = R.string.autoisf_acce_weight

    override fun friendlyDescription(): String =
        rh.gs(R.string.acceweightcompared, rh.gs(comparator.value.stringRes), acceWeight.value)

    override fun composeIcon() = IcAs
    override fun elementType() = ElementType.AUTOMATION

    override fun duplicate(): Trigger = TriggerBgAcceWeight(injector, this)
}
