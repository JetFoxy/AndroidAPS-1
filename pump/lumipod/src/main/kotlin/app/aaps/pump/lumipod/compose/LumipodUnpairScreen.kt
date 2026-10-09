package app.aaps.pump.lumipod.compose

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.ui.compose.AapsSpacing
import app.aaps.core.ui.compose.banner.ErrorBanner
import app.aaps.core.ui.compose.pump.WizardButton
import app.aaps.core.ui.compose.pump.WizardStepLayout
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage

/**
 * Ported from Equil's UnpairDetachStep / UnpairConfirmStep. The detach step here has no
 * BLE command behind "Next" - see [LumipodUnpairViewModel] kdoc for why.
 */
@Composable
fun LumipodUnpairScreen(
    viewModel: LumipodUnpairViewModel,
    onCancel: () -> Unit
) {
    val step by viewModel.step.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()
    val unpairResult by viewModel.unpairResultMessage.collectAsStateWithLifecycle()
    val serialNumber by viewModel.serialNumberDisplay.collectAsStateWithLifecycle()

    when (step) {
        LumipodUnpairStep.DETACH  ->
            UnpairDetachStepContent(
                onNext = { viewModel.startDetach() },
                onCancel = onCancel
            )

        LumipodUnpairStep.CONFIRM ->
            UnpairConfirmStepContent(
                isLoading = isLoading,
                errorMessage = errorMessage,
                unpairResult = unpairResult,
                serialNumber = serialNumber,
                onConfirm = { viewModel.confirmUnpair() },
                onDismissResult = { viewModel.dismissUnpairResult() },
                onCancel = onCancel
            )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun UnpairDetachStepContent(
    onNext: () -> Unit,
    onCancel: () -> Unit
) {
    WizardStepLayout(
        primaryButton = WizardButton(
            text = stringResource(app.aaps.core.ui.R.string.next),
            onClick = onNext
        ),
        secondaryButton = WizardButton(
            text = stringResource(app.aaps.core.ui.R.string.cancel),
            onClick = onCancel
        )
    ) {
        Text(
            text = stringResource(app.aaps.pump.equil.R.string.equil_change_content),
            style = MaterialTheme.typography.bodyLarge
        )
        GlideImage(
            model = app.aaps.pump.equil.R.drawable.equil_animation_wizard_detach,
            contentDescription = null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp),
            alignment = Alignment.Center,
            contentScale = ContentScale.Fit
        )
        Text(
            text = stringResource(app.aaps.pump.equil.R.string.equil_hint_dressing),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
private fun UnpairConfirmStepContent(
    isLoading: Boolean,
    errorMessage: String?,
    unpairResult: String?,
    serialNumber: String,
    onConfirm: () -> Unit,
    onDismissResult: () -> Unit,
    onCancel: () -> Unit
) {
    if (unpairResult != null) {
        WizardStepLayout(
            primaryButton = WizardButton(
                text = stringResource(app.aaps.core.ui.R.string.finish),
                onClick = onDismissResult
            )
        ) {
            Text(
                text = unpairResult,
                style = MaterialTheme.typography.bodyLarge
            )
        }
    } else {
        WizardStepLayout(
            primaryButton = WizardButton(
                text = stringResource(app.aaps.core.ui.R.string.finish),
                onClick = onConfirm,
                loading = isLoading
            ),
            secondaryButton = WizardButton(
                text = stringResource(app.aaps.core.ui.R.string.cancel),
                onClick = onCancel
            )
        ) {
            Text(
                text = stringResource(app.aaps.pump.equil.R.string.equil_unpair_alert, serialNumber),
                style = MaterialTheme.typography.bodyLarge
            )
            Spacer(Modifier.height(AapsSpacing.medium))
            Text(
                text = stringResource(app.aaps.pump.equil.R.string.equil_unbind_content),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(AapsSpacing.medium))
            Text(
                text = stringResource(app.aaps.pump.lumipod.R.string.lumipod_unpair_binding_warning),
                style = MaterialTheme.typography.bodyMedium
            )
            if (errorMessage != null) {
                Spacer(Modifier.height(AapsSpacing.medium))
                ErrorBanner(message = errorMessage)
            }
        }
    }
}
