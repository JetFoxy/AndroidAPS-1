package app.aaps.plugins.source.sibionics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.ui.compose.preference.CollapsibleCardSectionContent
import java.util.Locale

/**
 * The two settings that change the emitted values: the algorithm and the sensitivity. They are
 * here and not in the generic preference screen, so a model is described in words and the
 * sensitivity is set with a slider. Both apply at once: the driver starts again with a fresh
 * algorithm state that is rebuilt from the source journal.
 *
 * Each block is closed until the user taps it, and shows its current choice while closed.
 */
@Composable
internal fun SibionicsSettingsBlocks(plugin: SibionicsPlugin, sensorId: String?) {
    var algorithmOpen by rememberSaveable { mutableStateOf(false) }
    var sensitivityOpen by rememberSaveable { mutableStateOf(false) }

    var model by remember(sensorId) { mutableStateOf(plugin.currentModel()) }
    var calibrated by remember(sensorId) { mutableStateOf(plugin.sensorCalibration()) }
    var override by remember(sensorId) { mutableStateOf(plugin.currentSensitivityOverride() != null) }
    val autoSensitivity = remember(sensorId) { plugin.autoSensitivity() }
    var sensitivity by remember(sensorId) {
        mutableStateOf(plugin.currentSensitivityOverride() ?: autoSensitivity ?: DEFAULT_SENSITIVITY)
    }

    CollapsibleCardSectionContent(
        title = TextRef.AndroidRes(R.string.sibionics_algorithm_section),
        summaryItems = listOf(TextRef.AndroidRes(modelLabel(model))),
        expanded = algorithmOpen,
        onToggle = { algorithmOpen = !algorithmOpen },
        icon = Icons.Filled.Settings,
    ) {
        BlockColumn {
            Text(stringResource(R.string.sibionics_algorithm_model_summary), style = MaterialTheme.typography.bodySmall)
            SibionicsCustomAlgorithmModel.entries.forEach { candidate ->
                val pick = {
                    model = candidate
                    plugin.setAlgorithm(candidate, calibrated)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().selectable(selected = model == candidate, onClick = pick),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = model == candidate, onClick = pick)
                    Text(stringResource(modelLabel(candidate)), style = MaterialTheme.typography.bodyMedium)
                }
            }
            SwitchRow(stringResource(R.string.sibionics_sensor_calibration), calibrated) {
                calibrated = it
                plugin.setAlgorithm(model, it)
            }
            Text(stringResource(R.string.sibionics_sensor_calibration_summary), style = MaterialTheme.typography.bodySmall)
        }
    }

    CollapsibleCardSectionContent(
        title = TextRef.AndroidRes(R.string.sibionics_sensitivity_section),
        summaryItems = listOf(TextRef.Literal(formatSensitivity(if (override) sensitivity else autoSensitivity ?: sensitivity))),
        expanded = sensitivityOpen,
        onToggle = { sensitivityOpen = !sensitivityOpen },
        icon = Icons.Filled.Settings,
    ) {
        BlockColumn {
            if (autoSensitivity != null) {
                Text(
                    stringResource(R.string.sibionics_sensitivity_auto, formatSensitivity(autoSensitivity)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            SwitchRow(stringResource(R.string.sibionics_sensitivity_override_title), override) { enabled ->
                override = enabled
                if (enabled) {
                    sensitivity = autoSensitivity ?: sensitivity
                    plugin.setSensitivityOverride(sensitivity)
                } else {
                    plugin.setSensitivityOverride(null)
                }
            }
            if (override) {
                Slider(
                    value = sensitivity,
                    onValueChange = { sensitivity = it },
                    valueRange = 0.8f..2.5f,
                    steps = 33,
                    onValueChangeFinished = { plugin.setSensitivityOverride(sensitivity) },
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(formatSensitivity(sensitivity), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = {
                        override = false
                        plugin.setSensitivityOverride(null)
                    }) { Text(stringResource(R.string.sibionics_sensitivity_use_auto)) }
                }
            }
            Text(stringResource(R.string.sibionics_sensitivity_override_summary), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun modelLabel(model: SibionicsCustomAlgorithmModel): Int = when (model) {
    SibionicsCustomAlgorithmModel.STOCK                -> R.string.sibionics_model_stock
    SibionicsCustomAlgorithmModel.STATE_MODEL          -> R.string.sibionics_model_state
    SibionicsCustomAlgorithmModel.BALANCED_TRACKER     -> R.string.sibionics_model_balanced
    SibionicsCustomAlgorithmModel.RESPONSIVE_ESTIMATOR -> R.string.sibionics_model_responsive
    SibionicsCustomAlgorithmModel.ADAPTIVE_V2          -> R.string.sibionics_model_adaptive_v2
}

private fun formatSensitivity(value: Float): String = String.format(Locale.getDefault(), "%.2f", value)

private const val DEFAULT_SENSITIVITY = 1.6f
