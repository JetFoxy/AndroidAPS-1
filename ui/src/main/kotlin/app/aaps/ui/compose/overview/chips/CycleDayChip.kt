package app.aaps.ui.compose.overview.chips

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import app.aaps.core.ui.compose.AapsSpacing

@Composable
fun CycleDayChip(
    text: String,
    modifier: Modifier = Modifier
) {
    val color = MaterialTheme.colorScheme.secondary
    Surface(
        shape = RoundedCornerShape(AapsSpacing.chipCornerRadius),
        color = color.copy(alpha = 0.2f),
        modifier = modifier.height(AapsSpacing.chipHeight)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = AapsSpacing.medium)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = color
            )
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun CycleDayChipPreview() {
    MaterialTheme { CycleDayChip(text = "14ME") }
}
