package app.aaps.ui.compose.overview.chips

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.compose.AapsSpacing
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import app.aaps.core.ui.R as CoreUiR

/**
 * Robolectric test for [IobCobChipsRow]: the icons give way when the row is too narrow, except
 * while carbs are required, because the blinking COB icon is the cue for that.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class IobCobChipsRowTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var cobLabel: String

    @Before
    fun setUp() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        cobLabel = ctx.getString(CoreUiR.string.cob)
    }

    /** The row is too narrow for the icons: proves that [cobIconStaysWhileCarbsAreRequired] tests a real squeeze. */
    @Test
    fun iconsAreDroppedWhenTheRowIsTooNarrow() {
        setRow(carbsReq = 0)
        assertThat(cobTextOffset().value).isLessThan(AapsSpacing.chipIconSize.value)
    }

    /** Same width, same text, but carbs are required: the icon that blinks must stay. */
    @Test
    fun cobIconStaysWhileCarbsAreRequired() {
        setRow(carbsReq = 16)
        assertThat(cobTextOffset().value).isGreaterThan(AapsSpacing.chipIconSize.value)
    }

    /** Distance from the left edge of the COB chip to its text: more than an icon when the icon is there. */
    private fun cobTextOffset(): Dp =
        placedLeft(hasText(COB_TEXT)) - placedLeft(hasContentDescription(cobLabel))

    /** AutoISF fork: with no carbs on board and none required the COB chip would only say "0 g". */
    @Test
    fun noCobChipWhenThereAreNoCarbsAndNoneRequired() {
        setRow(carbsReq = 0, cobValue = 0.0)

        compose.onAllNodes(hasText(COB_TEXT), useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText(IOB_TEXT, useUnmergedTree = true).assertIsDisplayed()
    }

    /** Carbs required at 0 g of COB still needs the blinking chip and its "16req". */
    @Test
    fun cobChipStaysWhenCarbsAreRequiredEvenAtZeroCob() {
        setRow(carbsReq = 16, cobValue = 0.0)

        compose.onAllNodes(hasText(COB_TEXT), useUnmergedTree = true).assertCountEquals(1)
    }

    /**
     * Left edge of the placed node. When the icons do not fit, the row subcomposes the chips twice
     * (with icons to measure, without to place) and the unused slot leaves a zero-size twin behind.
     */
    private fun placedLeft(matcher: SemanticsMatcher): Dp {
        val node = compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes()
            .single { it.boundsInRoot.width > 0f }
        return with(compose.density) { node.boundsInRoot.left.toDp() }
    }

    private fun setRow(carbsReq: Int, cobValue: Double = 43.0) {
        compose.setContent {
            MaterialTheme {
                // Portrait next to the BG circle: wide enough for the texts, not for the icons as well.
                Box(Modifier.width(NARROW_ROW)) {
                    IobCobChipsRow(
                        iobUiState = IobUiState(text = IOB_TEXT, iobTotal = 2.66),
                        cobUiState = CobUiState(text = COB_TEXT, carbsReq = carbsReq, cobValue = cobValue),
                        onIobChipClick = {}
                    )
                }
            }
        }
    }

    private companion object {

        const val IOB_TEXT = "2.66 U"
        const val COB_TEXT = "43 g(6) 16req"
        val NARROW_ROW = 200.dp
    }
}
