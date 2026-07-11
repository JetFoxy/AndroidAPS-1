package app.aaps.plugins.automation.actions

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.plugins.automation.R
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.kotlin.any
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class ActionAutoisfEnableTest : ActionsTestBase() {

    private lateinit var sut: ActionAutoisfEnable

    @BeforeEach fun setUp() {
        whenever(rh.gs(R.string.enableautoisf)).thenReturn("Enable glucose ISF weights(autoISF)")
        whenever(rh.gs(R.string.autoisf_enabled)).thenReturn("AutoISF has been enabled")
        whenever(rh.gs(R.string.autoisf_alreadyenabled)).thenReturn("AutoISF already enabled")

        sut = ActionAutoisfEnable(injector)
    }

    @Test fun friendlyNameTest() = runTest {
        assertThat(sut.friendlyName()).isEqualTo(R.string.enableautoisf)
    }

    @Test fun shortDescriptionTest() = runTest {
        assertThat(sut.shortDescription()).isEqualTo("Enable glucose ISF weights(autoISF)")
    }

    @Test fun doActionEnablesAutoisfTest() = runTest {
        whenever(preferences.get(BooleanKey.ApsUseAutoIsfWeights)).thenReturn(false)

        val result = sut.doAction()

        assertThat(result.success).isTrue()
        assertThat(result.comment).isEqualTo("AutoISF has been enabled")
        verify(preferences, times(1)).put(any<BooleanPreferenceKey>(), anyBoolean())
    }

    @Test fun doActionAlreadyEnabledTest() = runTest {
        whenever(preferences.get(BooleanKey.ApsUseAutoIsfWeights)).thenReturn(true)

        val result = sut.doAction()

        assertThat(result.success).isTrue()
        assertThat(result.comment).isEqualTo("AutoISF already enabled")
    }

    @Test fun hasDialogTest() = runTest {
        assertThat(sut.hasDialog()).isFalse()
    }
}
