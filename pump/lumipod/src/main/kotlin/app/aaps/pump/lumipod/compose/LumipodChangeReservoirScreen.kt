package app.aaps.pump.lumipod.compose

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import app.aaps.core.ui.compose.banner.ErrorBanner
import app.aaps.core.ui.compose.pump.WizardButton
import app.aaps.core.ui.compose.pump.WizardStepLayout
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage

/** Ported from Equil's ChangeInsulin/Assemble/Fill/Attach/Confirm steps - see
 *  [LumipodChangeReservoirViewModel] kdoc for what maps to what and why. */
@Composable
fun LumipodChangeReservoirScreen(
    viewModel: LumipodChangeReservoirViewModel,
    onCancel: () -> Unit
) {
    val step by viewModel.step.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val errorMessage by viewModel.errorMessage.collectAsStateWithLifecycle()

    when (step) {
        LumipodChangeReservoirStep.DETACH   ->
            DetachStepContent(
                isLoading = isLoading,
                errorMessage = errorMessage,
                onNext = { viewModel.startDetach() },
                onCancel = onCancel
            )

        LumipodChangeReservoirStep.ASSEMBLE ->
            AssembleStepContent(
                onNext = { viewModel.onAssembleNext() },
                onCancel = onCancel
            )

        LumipodChangeReservoirStep.FILL     ->
            // No content of its own: the overview screen launches LumipodFillActivity as soon as
            // this step is entered (LumipodChangeReservoirEvent.LaunchFill) and feeds the result
            // back into onFillResult(), which advances or steps back to ASSEMBLE.
            Unit

        LumipodChangeReservoirStep.ATTACH   ->
            AttachStepContent(
                onNext = { viewModel.onAttachNext() },
                onCancel = onCancel
            )

        LumipodChangeReservoirStep.CONFIRM  ->
            ConfirmStepContent(
                isLoading = isLoading,
                onConfirm = { viewModel.confirmChange() },
                onCancel = onCancel
            )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun DetachStepContent(
    isLoading: Boolean,
    errorMessage: String?,
    onNext: () -> Unit,
    onCancel: () -> Unit
) {
    WizardStepLayout(
        primaryButton = WizardButton(
            text = stringResource(app.aaps.core.ui.R.string.next),
            onClick = onNext,
            loading = isLoading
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
        if (errorMessage != null) {
            ErrorBanner(message = errorMessage)
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun AssembleStepContent(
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
            text = stringResource(app.aaps.pump.equil.R.string.equil_title_dressing),
            style = MaterialTheme.typography.titleMedium
        )
        Text(
            text = stringResource(app.aaps.pump.equil.R.string.equil_assemble),
            style = MaterialTheme.typography.bodyLarge
        )
        GlideImage(
            model = app.aaps.pump.equil.R.drawable.equil_animation_wizard_assemble,
            contentDescription = null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp),
            alignment = Alignment.Center,
            contentScale = ContentScale.Fit
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun AttachStepContent(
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
            text = stringResource(app.aaps.pump.equil.R.string.equil_attach),
            style = MaterialTheme.typography.titleMedium
        )
        GlideImage(
            model = app.aaps.pump.equil.R.drawable.equil_animation_wizard_attach,
            contentDescription = null,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp),
            alignment = Alignment.Center,
            contentScale = ContentScale.Fit
        )
    }
}

@Composable
private fun ConfirmStepContent(
    isLoading: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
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
            text = stringResource(app.aaps.pump.equil.R.string.equil_install),
            style = MaterialTheme.typography.bodyLarge
        )
    }
}
