package app.aaps.ui.compose.overview.chips

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import app.aaps.core.interfaces.resources.TextRefIdRegistry
import app.aaps.ui.UiStringIds
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The AutoISF chip had a "AutoISF" title that took the room of the last pinned value, so it was
 * removed; the name and the version now sit in the line under the open values.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w480dp-h900dp")
class AutoIsfChipTest {

    @get:Rule
    val compose = createComposeRule()

    @Before
    fun registerStrings() = TextRefIdRegistry.register("ui") { name -> UiStringIds.idOf(name) }

    private val values = listOf(
        AutoIsfValue(AutoIsfValue.ACCE, "1.08", AutoIsfTone.STRONGER, "acISF"),
        AutoIsfValue(AutoIsfValue.BG, "0.97", AutoIsfTone.WEAKER, "bgISF"),
        AutoIsfValue(AutoIsfValue.PP, "1.02", AutoIsfTone.STRONGER, "ppISF"),
        AutoIsfValue(AutoIsfValue.DURA, "0.94", AutoIsfTone.WEAKER, "duISF")
    )

    @Test
    fun closedChipShowsEveryPinnedValueWithoutTheTitle() {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(400.dp)) {
                    AutoIsfChip(
                        state = AutoIsfFactorsUiState(
                            visible = true,
                            values = values,
                            pinned = values.map { it.key },
                            expanded = false,
                            version = "3.2.1"
                        ),
                        onNavigate = {},
                        onExpandedChange = {},
                        onTogglePin = {}
                    )
                }
            }
        }

        for (item in values) {
            compose.onNodeWithText("${item.label} ${item.value}").assertIsDisplayed()
        }
        compose.onAllNodesWithText("AutoISF").assertCountEquals(0)
        // Without the title the icon is the only thing that can name the chip for a screen reader.
        compose.onNodeWithContentDescription("AutoISF").assertIsDisplayed()
    }

    @Test
    fun openChipNamesTheVersionAndThePinCountUnderTheValues() {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(400.dp)) {
                    AutoIsfChip(
                        state = AutoIsfFactorsUiState(
                            visible = true,
                            values = values,
                            pinned = emptyList(),
                            expanded = true,
                            version = "3.2.1"
                        ),
                        onNavigate = {},
                        onExpandedChange = {},
                        onTogglePin = {}
                    )
                }
            }
        }

        compose.onNodeWithText("AutoISF v3.2.1 · Pinned 0 of 4").assertIsDisplayed()
    }

    @Test
    fun openChipFallsBackToThePinCountWithoutAVersion() {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(400.dp)) {
                    AutoIsfChip(
                        state = AutoIsfFactorsUiState(
                            visible = true,
                            values = values,
                            pinned = listOf(AutoIsfValue.ACCE),
                            expanded = true
                        ),
                        onNavigate = {},
                        onExpandedChange = {},
                        onTogglePin = {}
                    )
                }
            }
        }

        compose.onNodeWithText("Pinned 1 of 4").assertIsDisplayed()
    }
}
