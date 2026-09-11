package app.aaps.core.ui.compose.icons

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp

/**
 * Icon for Candy (wrapped bonbon).
 * Represents fast-absorbing carbohydrates.
 */
val IcCandy: ImageVector by lazy {
    ImageVector.Builder(
        name = "IcCandy",
        defaultWidth = 48.dp,
        defaultHeight = 48.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.0f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            // Oval candy body
            moveTo(7.5f, 12f)
            quadTo(7.5f, 9f, 12f, 9f)
            quadTo(16.5f, 9f, 16.5f, 12f)
            quadTo(16.5f, 15f, 12f, 15f)
            quadTo(7.5f, 15f, 7.5f, 12f)
            close()
            // Highlight on body
            moveTo(9.5f, 10.5f)
            quadTo(11f, 10f, 13f, 10.5f)
            // Left wrapper twist — upper line
            moveTo(7.5f, 10.5f)
            lineTo(4.5f, 8.5f)
            // Left wrapper twist — lower line
            moveTo(7.5f, 13.5f)
            lineTo(4.5f, 15.5f)
            // Right wrapper twist — upper line
            moveTo(16.5f, 10.5f)
            lineTo(19.5f, 8.5f)
            // Right wrapper twist — lower line
            moveTo(16.5f, 13.5f)
            lineTo(19.5f, 15.5f)
        }
    }.build()
}

@Preview(showBackground = true)
@Composable
private fun IcCandyIconPreview() {
    Icon(
        imageVector = IcCandy,
        contentDescription = null,
        modifier = Modifier
            .padding(0.dp)
            .size(48.dp),
        tint = Color.Unspecified
    )
}
