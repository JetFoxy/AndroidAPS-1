/*
 * Adaptive Unit Double Preference for Jetpack Compose
 */

package app.aaps.core.ui.compose.preference

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.format.NumberFormatPlatform
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.UnitDoublePreferenceKey
import app.aaps.core.keys.interfaces.VisibilityContext
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.stringResource
import app.aaps.core.ui.compose.stringResourceOrNull

/** Everything [AdaptiveUnitDoublePreferenceItem] needs to render, computed from [ProfileUtil] alone. */
internal data class UnitDoubleDisplayConfig(
    val minDisplay: Double,
    val maxDisplay: Double,
    val isMgdl: Boolean,
    val step: Double,
    val decimalPlaces: Int,
)

/**
 * Pulled out of the composable so the unit-detection logic is unit-testable without Compose.
 *
 * Used to detect mg/dL by checking whether converting [UnitDoublePreferenceKey.minMgdl] to the
 * current units changed the number. That silently breaks for any key whose `minMgdl` is 0 (e.g.
 * night mode's own offset): 0 mg/dL converts to 0 mmol/L too, so the "did it change" check always
 * said mg/dL, regardless of the profile's real units. Read [ProfileUtil.units] directly instead.
 */
internal fun unitDoubleDisplayConfig(unitKey: UnitDoublePreferenceKey, profileUtil: ProfileUtil): UnitDoubleDisplayConfig {
    val isMgdl = profileUtil.units == GlucoseUnit.MGDL
    return UnitDoubleDisplayConfig(
        minDisplay = profileUtil.fromMgdlToUnits(unitKey.minMgdl.toDouble()),
        maxDisplay = profileUtil.fromMgdlToUnits(unitKey.maxMgdl.toDouble()),
        isMgdl = isMgdl,
        step = if (isMgdl) 1.0 else 0.1,
        decimalPlaces = if (isMgdl) 0 else 1,
    )
}

/**
 * Composable unit double preference for use inside card sections.
 * Handles glucose unit conversion (mg/dL <-> mmol/L).
 *
 * @param title Optional title override. If null, uses unitKey.title
 * @param visibilityContext Optional context for evaluating runtime visibility/enabled conditions
 */
@Composable
fun AdaptiveUnitDoublePreferenceItem(
    unitKey: UnitDoublePreferenceKey,
    title: TextRef? = null,
    visibilityContext: VisibilityContext? = null
) {
    val preferences = LocalPreferences.current
    val profileUtil = LocalProfileUtil.current
    val effectiveTitle = title ?: unitKey.title

    val visibility = calculatePreferenceVisibility(
        preferenceKey = unitKey,
        visibilityContext = visibilityContext
    )

    if (!visibility.visible || (preferences.simpleMode && unitKey.defaultedBySM)) return

    val state = rememberUnitDoublePreferenceState(unitKey)
    val theme = LocalPreferenceTheme.current

    val config = unitDoubleDisplayConfig(unitKey, profileUtil)
    val minDisplay = config.minDisplay
    val maxDisplay = config.maxDisplay
    val isMgdl = config.isMgdl
    val step = config.step
    val decimalPlaces = config.decimalPlaces
    val valueFormat = if (isMgdl) NumberFormat.INTEGER else NumberFormat.DECIMAL_1

    // Get unit label from resources - short form for slider
    val unitLabel = if (isMgdl) CoreUiStrings.mgdl else CoreUiStrings.mmol

    // Get summary if available
    val summary = stringResourceOrNull(unitKey.summary)

    // Parse current display value to Double
    val currentValue = state.displayValue.toDoubleOrNull() ?: minDisplay

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(theme.padding)
    ) {
        TextWithSyncBadge(
            text = stringResource(effectiveTitle),
            key = unitKey,
            style = theme.titleTextStyle,
            // Mirror Preference's disabled styling (the switch row greys the same way) since this
            // slider branch builds its own row instead of going through Preference.
            color = theme.titleColor.let { if (visibility.enabled) it else it.copy(alpha = theme.disabledOpacity) }
        )
        if (summary != null) {
            Text(
                text = summary,
                style = theme.summaryTextStyle,
                color = theme.summaryColor.let { if (visibility.enabled) it else it.copy(alpha = theme.disabledOpacity) }
            )
        }
        PreferenceSliderWithButtons(
            value = currentValue,
            onValueChange = { newValue ->
                if (visibility.enabled) {
                    // Format with appropriate precision and update state
                    val formatted = NumberFormat.withDecimalsHalfUp(decimalPlaces).format(newValue, NumberFormatPlatform.SEPARATOR_DOT)
                    state.updateDisplayValue(formatted)
                }
            },
            valueRange = minDisplay..maxDisplay,
            step = step,
            showValue = true,
            valueFormat = valueFormat,
            unitLabel = unitLabel,
            dialogLabel = stringResource(effectiveTitle),
            dialogSummary = summary,
            enabled = visibility.enabled
        )
    }
}
