package app.aaps.plugins.automation.actions

import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.icons.IcAs
import app.aaps.plugins.automation.R
import dagger.android.HasAndroidInjector
import javax.inject.Inject

class ActionAutoisfDisable(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var uel: UserEntryLogger
    @Inject lateinit var preferences: Preferences

    override fun friendlyName(): Int = R.string.disableautoisf
    override fun shortDescription(): String = rh.gs(R.string.disableautoisf)
    override fun composeIcon() = IcAs
    override fun elementType() = ElementType.AUTOMATION

    override suspend fun doAction(): PumpEnactResult {
        val currentlyEnabled = preferences.get(BooleanKey.ApsUseAutoIsfWeights)
        return if (currentlyEnabled) {
            uel.log(app.aaps.core.data.ue.Action.AUTOISF_DISABLED, Sources.Automation, title)
            preferences.put(BooleanKey.ApsUseAutoIsfWeights, false)
            pumpEnactResultProvider.get().success(true).comment(R.string.autoisf_disabled)
        } else {
            pumpEnactResultProvider.get().success(true).comment(R.string.autoisf_alreadydisabled)
        }
    }

    override fun isValid(): Boolean = true

    override fun hasDialog(): Boolean = false
}
