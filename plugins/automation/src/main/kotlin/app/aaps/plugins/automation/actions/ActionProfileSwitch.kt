package app.aaps.plugins.automation.actions

import app.aaps.core.data.model.ICfg
import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ue.ValueWithUnit
import app.aaps.core.interfaces.insulin.Insulin
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.icons.IcProfile
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import app.aaps.plugins.automation.compose.IconTint
import app.aaps.plugins.automation.elements.InputPercent
import app.aaps.plugins.automation.elements.InputProfileName
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import javax.inject.Inject

class ActionProfileSwitch(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var insulin: Insulin
    @Inject lateinit var profileRepository: ProfileRepository
    @Inject lateinit var profileFunction: ProfileFunction
    @Inject lateinit var dateUtil: DateUtil

    var inputProfileName: InputProfileName = InputProfileName("")
    var percentage: InputPercent = InputPercent()
    var preserveCurrentPercentage: Boolean = false
    val iCfg: ICfg
        get() = insulin.iCfg

    override fun friendlyName(): Int = R.string.profilename
    override fun shortDescription(): String = rh.gs(R.string.changengetoprofilename, inputProfileName.value)
    override fun composeIcon() = IcProfile
    override fun composeIconTint() = IconTint.Profile

    override suspend fun doAction(): PumpEnactResult {
        val activeProfileName = profileFunction.getProfileName()
        if (inputProfileName.value == "") {
            aapsLogger.error(LTag.AUTOMATION, "Selected profile not initialized")
            return pumpEnactResultProvider.get().success(false).comment(app.aaps.core.ui.R.string.error_field_must_not_be_empty)
        }
        if (profileFunction.getProfile() == null) {
            aapsLogger.error(LTag.AUTOMATION, "ProfileFunctions not initialized")
            return pumpEnactResultProvider.get().success(false).comment(app.aaps.core.ui.R.string.noprofile)
        }
        if (inputProfileName.value == activeProfileName) {
            aapsLogger.debug(LTag.AUTOMATION, "Profile is already switched")
            return pumpEnactResultProvider.get().success(true).comment(R.string.alreadyset)
        }
        val profileStore = profileRepository.profile.value
            ?: return pumpEnactResultProvider.get().success(false).comment(app.aaps.core.ui.R.string.noprofile)
        if (profileStore.getSpecificProfile(inputProfileName.value) == null) {
            aapsLogger.error(LTag.AUTOMATION, "Selected profile does not exist! - ${inputProfileName.value}")
            return pumpEnactResultProvider.get().success(false).comment(app.aaps.core.ui.R.string.notexists)
        }
        val effectivePercentage = if (preserveCurrentPercentage) {
            profileFunction.getProfile()?.value?.originalPercentage ?: percentage.value.toInt()
        } else {
            percentage.value.toInt()
        }
        val result = profileFunction.createProfileSwitch(
            profileStore = profileStore,
            profileName = inputProfileName.value,
            durationInMinutes = 0,
            percentage = effectivePercentage,
            timeShiftInHours = 0,
            timestamp = dateUtil.now(), action = app.aaps.core.data.ue.Action.PROFILE_SWITCH,
            source = Sources.Automation,
            note = title,
            listValues = listOf(
                ValueWithUnit.SimpleString(inputProfileName.value),
                ValueWithUnit.Percent(effectivePercentage)
            ),
            iCfg = iCfg
        )
        return pumpEnactResultProvider.get().success(result != null).comment(app.aaps.core.ui.R.string.ok)
    }

    override fun hasDialog(): Boolean = true

    override fun toJSON(): String {
        val data = JSONObject()
            .put("profileToSwitchTo", inputProfileName.value)
            .put("percentage", percentage.value)
            .put("preserveCurrentPercentage", preserveCurrentPercentage)
        return JSONObject()
            .put("type", this.javaClass.simpleName)
            .put("data", data)
            .toString()
    }

    override fun fromJSON(data: String): Action {
        val o = JSONObject(data)
        inputProfileName.value = JsonHelper.safeGetString(o, "profileToSwitchTo", "")
        percentage.value = JsonHelper.safeGetDouble(o, "percentage", 100.0)
        preserveCurrentPercentage = o.optBoolean("preserveCurrentPercentage", false)
        return this
    }

    override fun isValid(): Boolean = profileRepository.profile.value?.getSpecificProfile(inputProfileName.value) != null
}