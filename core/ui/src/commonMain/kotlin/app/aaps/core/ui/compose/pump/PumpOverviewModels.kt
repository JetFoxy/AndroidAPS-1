package app.aaps.core.ui.compose.pump

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import app.aaps.core.ui.compose.StatusLevel

@Immutable
data class PumpOverviewUiState(
    val statusBanner: StatusBanner? = null,
    val infoRows: List<PumpInfoInterface> = emptyList(),
    val primaryActions: List<PumpAction> = emptyList(),
    val managementActions: List<PumpAction> = emptyList(),
    val queueStatus: AnnotatedString? = null
)

@Immutable
data class StatusBanner(
    val text: String,
    val level: StatusLevel = StatusLevel.UNSPECIFIED
)

interface PumpInfoInterface

interface PumpInfoComposable : PumpInfoInterface {
    fun composableContent(): @Composable () -> Unit
    fun hasDividerOnEnd(): Boolean = false
}

@Immutable
data class PumpInfoRow(
    val label: String,
    val value: String,
    val level: StatusLevel = StatusLevel.UNSPECIFIED,
    val visible: Boolean = true
) : PumpInfoInterface

data class PumpInfoGroup(
    var list: MutableList<PumpInfoRow> = mutableListOf()
) : PumpInfoInterface

/**
 * Action category for separating primary operational actions from device management actions.
 */
enum class ActionCategory {
    PRIMARY,
    MANAGEMENT
}

@Immutable
data class PumpAction(
    val label: String,
    val icon: ImageVector? = null,
    val category: ActionCategory = ActionCategory.PRIMARY,
    val enabled: Boolean = true,
    val visible: Boolean = true,
    val onClick: () -> Unit
)
