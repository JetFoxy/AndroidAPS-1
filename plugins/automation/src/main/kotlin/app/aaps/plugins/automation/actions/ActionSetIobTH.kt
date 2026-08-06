package app.aaps.plugins.automation.actions

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ue.ValueWithUnit
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import app.aaps.plugins.automation.elements.InputDouble
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import javax.inject.Inject

class ActionSetIobTH(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var uel: UserEntryLogger
    @Inject lateinit var preferences: Preferences

    var newIobTH = InputDouble(100.0, 10.0, 100.0, 5.0, NumberFormat.INTEGER)

    override fun friendlyName(): Int = R.string.autoisf_iobTH_percent
    override fun shortDescription(): String = rh.gs(R.string.automate_set_iobTH_percent, newIobTH.value.toInt())
    override fun composeIcon() = IcAs
    override fun elementType() = ElementType.AUTOMATION

    override suspend fun doAction(): PumpEnactResult {
        val currentIobTH = preferences.get(IntKey.ApsAutoIsfIobThPercent)
        return if (currentIobTH != newIobTH.value.toInt()) {
            uel.log(
                app.aaps.core.data.ue.Action.IOB_TH_SET,
                Sources.Automation,
                title + ": " + rh.gs(R.string.automate_set_iobTH_percent, newIobTH.value.toInt()),
                ValueWithUnit.Percent(newIobTH.value.toInt())
            )
            preferences.put(IntKey.ApsAutoIsfIobThPercent, newIobTH.value.toInt())
            pumpEnactResultProvider.get().success(true).comment(R.string.weight_new)
        } else {
            pumpEnactResultProvider.get().success(false).comment(R.string.weight_old)
        }
    }

    override fun hasDialog(): Boolean = true

    override fun toJSON(): String {
        val data = JSONObject().put("percentage", newIobTH.value)
        return JSONObject()
            .put("type", this.javaClass.simpleName)
            .put("data", data)
            .toString()
    }

    override fun fromJSON(data: String): Action {
        val o = JSONObject(data)
        newIobTH.setValue(JsonHelper.safeGetDouble(o, "percentage"))
        return this
    }

    override fun isValid(): Boolean = true
}
