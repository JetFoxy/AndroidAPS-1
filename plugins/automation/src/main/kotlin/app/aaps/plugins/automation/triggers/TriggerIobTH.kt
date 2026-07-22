package app.aaps.plugins.automation.triggers

import androidx.compose.runtime.mutableStateOf
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.keys.IntKey
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import app.aaps.plugins.automation.elements.Comparator
import dagger.android.HasAndroidInjector
import org.json.JSONObject

class TriggerIobTH(injector: HasAndroidInjector) : Trigger(injector) {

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

    override fun dataJSON(): JSONObject =
        JSONObject()
            .put("iobTH_percent", iobTHpercent.value)
            .put("comparator", comparator.value.toString())

    override fun fromJSON(data: String): Trigger {
        val d = JSONObject(data)
        iobTHpercent.value = JsonHelper.safeGetInt(d, "iobTH_percent")
        comparator.setValue(Comparator.Compare.valueOf(JsonHelper.safeGetString(d, "comparator")!!))
        return this
    }

    override fun friendlyName(): Int = R.string.autoisf_iobTH_percent
    override fun friendlyDescription(): String =
        rh.gs(R.string.iobTHpercentcompared, rh.gs(comparator.value.stringRes), iobTHpercent.value)

    override fun duplicate(): Trigger {
        val copy = TriggerIobTH(injector)
        copy.iobTHpercent.value = iobTHpercent.value
        copy.comparator.value = comparator.value
        return copy
    }
}
