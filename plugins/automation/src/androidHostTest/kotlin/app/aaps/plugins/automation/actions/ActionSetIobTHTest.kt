package app.aaps.plugins.automation.actions

import app.aaps.core.keys.IntKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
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

class ActionSetIobTHTest : ActionsTestBase() {

    private lateinit var sut: ActionSetIobTH

    @BeforeEach fun setUp() {
        doReturn("Set iobTH to 80%").whenever(rh).gs(eq(AutomationStrings.automate_set_iobTH_percent), eq(80))
        whenever(rh.gs(AutomationStrings.weight_new)).thenReturn("new value")
        whenever(rh.gs(AutomationStrings.weight_old)).thenReturn("as before")

        sut = ActionSetIobTH(aapsLogger, rh, { pumpEnactResultProvider() }, uel, preferences)
    }

    @Test fun friendlyNameTest() = runTest {
        assertThat(sut.friendlyName()).isEqualTo(AutomationStrings.autoisf_iobTH_percent)
    }

    @Test fun shortDescriptionTest() = runTest {
        sut.newIobTH.value = 80.0
        assertThat(sut.shortDescription()).isEqualTo("Set iobTH to 80%")
    }

    @Test fun doActionChangesPreferenceTest() = runTest {
        whenever(preferences.get(IntKey.ApsAutoIsfIobThPercent)).thenReturn(70)
        sut.newIobTH.value = 80.0

        val result = sut.doAction()

        assertThat(result.success).isTrue()
        assertThat(result.comment).isEqualTo("new value")
        verify(preferences, times(1)).put(any<IntPreferenceKey>(), any<Int>())
    }

    @Test fun doActionUnchangedTest() = runTest {
        whenever(preferences.get(IntKey.ApsAutoIsfIobThPercent)).thenReturn(80)
        sut.newIobTH.value = 80.0

        val result = sut.doAction()

        assertThat(result.success).isFalse()
        assertThat(result.comment).isEqualTo("as before")
    }

    @Test fun hasDialogTest() = runTest {
        assertThat(sut.hasDialog()).isTrue()
    }

    @Test fun toJSONTest() = runTest {
        sut.newIobTH.value = 80.0
        JSONAssert.assertEquals("""{"data":{"percentage":80},"type":"ActionSetIobTH"}""", sut.toJSON(), true)
    }

    @Test fun fromJSONTest() = runTest {
        sut.fromJSON("""{"percentage":80}""")
        assertThat(sut.newIobTH.value).isWithin(0.001).of(80.0)
    }
}
