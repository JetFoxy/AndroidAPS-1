package app.aaps.plugins.automation.actions

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.plugins.automation.AutomationStrings
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.kotlin.any
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ActionAutoisfDisableTest : ActionsTestBase() {

    private lateinit var sut: ActionAutoisfDisable

    @BeforeEach fun setUp() {
        whenever(rh.gs(AutomationStrings.disableautoisf)).thenReturn("Disable glucose ISF weights(autoISF)")
        whenever(rh.gs(AutomationStrings.autoisf_disabled)).thenReturn("AutoISF has been disabled")
        whenever(rh.gs(AutomationStrings.autoisf_alreadydisabled)).thenReturn("AutoISF already disabled")

        sut = ActionAutoisfDisable(aapsLogger, rh, { pumpEnactResultProvider() }, uel, preferences)
    }

    @Test fun friendlyNameTest() = runTest {
        assertThat(sut.friendlyName()).isEqualTo(AutomationStrings.disableautoisf)
    }

    @Test fun shortDescriptionTest() = runTest {
        assertThat(sut.shortDescription()).isEqualTo("Disable glucose ISF weights(autoISF)")
    }

    @Test fun doActionDisablesAutoisfTest() = runTest {
        whenever(preferences.get(BooleanKey.ApsUseAutoIsfWeights)).thenReturn(true)

        val result = sut.doAction()

        assertThat(result.success).isTrue()
        assertThat(result.comment).isEqualTo("AutoISF has been disabled")
        verify(preferences, times(1)).put(any<BooleanPreferenceKey>(), anyBoolean())
    }

    @Test fun doActionAlreadyDisabledTest() = runTest {
        whenever(preferences.get(BooleanKey.ApsUseAutoIsfWeights)).thenReturn(false)

        val result = sut.doAction()

        assertThat(result.success).isTrue()
        assertThat(result.comment).isEqualTo("AutoISF already disabled")
    }

    @Test fun hasDialogTest() = runTest {
        assertThat(sut.hasDialog()).isFalse()
    }
}
