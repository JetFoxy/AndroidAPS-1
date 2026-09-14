package app.aaps.plugins.automation.actions

import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.DoublePreferenceKey
import app.aaps.plugins.automation.AutomationStrings
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.skyscreamer.jsonassert.JSONAssert

class ActionSetAcceWeightTest : ActionsTestBase() {

    private lateinit var sut: ActionSetAcceWeight

    @BeforeEach fun setUp() {
        doReturn("Set bgAccel_ISF_weight to 0.50").whenever(rh).gs(eq(AutomationStrings.automate_set_acce_weight), eq(0.5))
        whenever(rh.gs(AutomationStrings.weight_new)).thenReturn("new value")
        whenever(rh.gs(AutomationStrings.weight_old)).thenReturn("as before")

        sut = ActionSetAcceWeight(aapsLogger, rh, { pumpEnactResultProvider() }, uel, preferences)
    }

    @Test fun friendlyNameTest() = runTest {
        assertThat(sut.friendlyName()).isEqualTo(AutomationStrings.autoisf_acce_weight)
    }

    @Test fun shortDescriptionTest() = runTest {
        sut.newWeight.value = 0.5
        assertThat(sut.shortDescription()).isEqualTo("Set bgAccel_ISF_weight to 0.50")
    }

    @Test fun doActionChangesPreferenceTest() = runTest {
        whenever(preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight)).thenReturn(0.25)
        sut.newWeight.value = 0.5

        val result = sut.doAction()

        assertThat(result.success).isTrue()
        assertThat(result.comment).isEqualTo("new value")
        verify(preferences, times(1)).put(any<DoublePreferenceKey>(), any<Double>())
    }

    @Test fun doActionUnchangedTest() = runTest {
        whenever(preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight)).thenReturn(0.5)
        sut.newWeight.value = 0.5

        val result = sut.doAction()

        assertThat(result.success).isFalse()
        assertThat(result.comment).isEqualTo("as before")
    }

    @Test fun hasDialogTest() = runTest {
        assertThat(sut.hasDialog()).isTrue()
    }

    @Test fun toJSONTest() = runTest {
        sut.newWeight.value = 0.5
        JSONAssert.assertEquals("""{"data":{"weight":0.5},"type":"ActionSetAcceWeight"}""", sut.toJSON(), true)
    }

    @Test fun fromJSONTest() = runTest {
        sut.fromJSON("""{"weight":0.5}""")
        assertThat(sut.newWeight.value).isWithin(0.001).of(0.5)
    }
}
