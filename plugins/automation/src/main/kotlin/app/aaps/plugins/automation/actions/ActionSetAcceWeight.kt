package app.aaps.plugins.automation.actions

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import app.aaps.plugins.automation.elements.InputDouble
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import javax.inject.Inject

class ActionSetAcceWeight(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var uel: UserEntryLogger
    @Inject lateinit var preferences: Preferences

    var newWeight = InputDouble(0.0, 0.0, 1.0, 0.05, NumberFormat.DECIMAL_2)

    override fun friendlyName(): Int = R.string.autoisf_acce_weight
    override fun shortDescription(): String = rh.gs(R.string.automate_set_acce_weight, newWeight.value)
    override fun composeIcon() = IcAs
    override fun elementType() = ElementType.AUTOMATION

    override suspend fun doAction(): PumpEnactResult {
        val currentAcceWeight = preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight)
        return if (currentAcceWeight != newWeight.value) {
            uel.log(
                app.aaps.core.data.ue.Action.ACCE_WEIGHT_SET,
                Sources.Automation,
                title + ": " + rh.gs(R.string.automate_set_acce_weight, newWeight.value)
            )
            preferences.put(DoubleKey.ApsAutoIsfBgAccelWeight, newWeight.value)
            pumpEnactResultProvider.get().success(true).comment(R.string.weight_new)
        } else {
            pumpEnactResultProvider.get().success(false).comment(R.string.weight_old)
        }
    }

    override fun hasDialog(): Boolean = true

    override fun toJSON(): String {
        val data = JSONObject().put("weight", newWeight.value)
        return JSONObject()
            .put("type", this.javaClass.simpleName)
            .put("data", data)
            .toString()
    }

    override fun fromJSON(data: String): Action {
        val o = JSONObject(data)
        newWeight.setValue(JsonHelper.safeGetDouble(o, "weight"))
        return this
    }

    override fun isValid(): Boolean = true
}
