package app.aaps.plugins.automation.actions

import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ue.ValueWithUnit
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileRepository
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.objects.profile.ProfileSealed
import app.aaps.core.ui.compose.icons.IcProfile
import app.aaps.core.utils.JsonHelper
import app.aaps.plugins.automation.R
import app.aaps.plugins.automation.elements.InputPercent
import app.aaps.plugins.automation.elements.InputProfileName
import dagger.android.HasAndroidInjector
import org.json.JSONObject
import javax.inject.Inject

class ActionProfileSwitch(injector: HasAndroidInjector) : Action(injector) {

    @Inject lateinit var profileRepository: ProfileRepository
    @Inject lateinit var profileFunction: ProfileFunction
    @Inject lateinit var dateUtil: DateUtil

    var inputProfileName: InputProfileName = InputProfileName("")
    var percentage: InputPercent = InputPercent()

    override fun friendlyName(): Int = R.string.profilename
    override fun shortDescription(): String =
        rh.gs(R.string.change_to_profile_with_percentage, inputProfileName.value, percentage.value.toInt())
    override fun composeIcon() = IcProfile
    override fun elementType() = ElementType.PROFILE_MANAGEMENT

    override suspend fun doAction(): PumpEnactResult {
        if (inputProfileName.value == "") {
            aapsLogger.error(LTag.AUTOMATION, "Selected profile not initialized")
            return pumpEnactResultProvider.get().success(false).comment(app.aaps.core.ui.R.string.error_field_must_not_be_empty)
        }
        val activeProfile = profileFunction.getProfile()
        if (activeProfile == null) {
            aapsLogger.error(LTag.AUTOMATION, "ProfileFunctions not initialized")
            return pumpEnactResultProvider.get().success(false).comment(app.aaps.core.ui.R.string.noprofile)
        }
        val activeProfileName: String
        val activePercentage: Int
        val hasActiveTimeshift: Boolean
        if (activeProfile is ProfileSealed.EPS) {
            activeProfileName = activeProfile.value.originalProfileName
            activePercentage = activeProfile.value.originalPercentage
            hasActiveTimeshift = activeProfile.value.originalTimeshift != 0L
        } else {
            activeProfileName = profileFunction.getOriginalProfileName()
            activePercentage = activeProfile.percentage
            hasActiveTimeshift = activeProfile.timeshift != 0
        }
        val requestedPercentage = percentage.value.toInt()
        if (inputProfileName.value == activeProfileName && requestedPercentage == activePercentage && !hasActiveTimeshift) {
            aapsLogger.debug(LTag.AUTOMATION, "Profile is already switched")
            return pumpEnactResultProvider.get().success(true).comment(R.string.alreadyset)
        }
        // Keep whatever insulin is in force — automation must not change it. The guard above already refuses when
        // no profile is running, so this is belt-and-braces: the two checks could drift, and substituting a
        // catalogue entry would silently re-scale every later IOB calculation.
        val iCfg = profileFunction.getRunningOrRequestedICfg()
            ?: return pumpEnactResultProvider.get().success(false).comment(app.aaps.core.ui.R.string.profile_switch_no_insulin)
        val profileStore = profileRepository.profile.value
            ?: return pumpEnactResultProvider.get().success(false).comment(app.aaps.core.ui.R.string.noprofile)
        if (profileStore.getSpecificProfile(inputProfileName.value) == null) {
            aapsLogger.error(LTag.AUTOMATION, "Selected profile does not exist! - ${inputProfileName.value}")
            return pumpEnactResultProvider.get().success(false).comment(app.aaps.core.ui.R.string.notexists)
        }
        val result = profileFunction.createProfileSwitch(
            profileStore = profileStore,
            profileName = inputProfileName.value,
            durationInMinutes = 0,
            percentage = requestedPercentage,
            timeShiftInHours = 0,
            timestamp = dateUtil.now(), action = app.aaps.core.data.ue.Action.PROFILE_SWITCH,
            source = Sources.Automation,
            note = title,
            listValues = listOf(
                ValueWithUnit.SimpleString(inputProfileName.value),
                ValueWithUnit.Percent(requestedPercentage)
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
        return JSONObject()
            .put("type", this.javaClass.simpleName)
            .put("data", data)
            .toString()
    }

    override fun fromJSON(data: String): Action {
        val o = JSONObject(data)
        inputProfileName.value = JsonHelper.safeGetString(o, "profileToSwitchTo", "")
        percentage.value = JsonHelper.safeGetDouble(o, "percentage", 100.0)
        return this
    }

    override fun isValid(): Boolean =
        percentage.value in InputPercent.MIN..InputPercent.MAX &&
            profileRepository.profile.value?.getSpecificProfile(inputProfileName.value) != null
}
