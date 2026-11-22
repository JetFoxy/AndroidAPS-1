package app.aaps.plugins.source

import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class XdripSourcePluginTest : TestBaseWithProfile() {

    private lateinit var xdripSourcePlugin: XdripSourcePlugin

    @BeforeEach
    fun setup() {
        xdripSourcePlugin = XdripSourcePlugin(rh, aapsLogger, preferences, config, mock())
    }

    @Test
    fun `plugin is created`() {
        assertThat(xdripSourcePlugin).isNotNull()
    }

    @Test
    fun `preference screen content is provided`() {
        // exercises AbstractBgSourceWithSensorInsertLogPlugin.getPreferenceScreenContent
        assertThat(xdripSourcePlugin.getPreferenceScreenContent()).isInstanceOf(PreferenceSubScreenDef::class.java)
    }

    @Test
    fun `xDrip noise level within the 0 to 4 scale is taken as is`() {
        assertThat(xdripNoiseLevel("0")).isEqualTo(0.0)
        assertThat(xdripNoiseLevel("3")).isEqualTo(3.0)
        assertThat(xdripNoiseLevel("4")).isEqualTo(4.0)
        assertThat(xdripNoiseLevel(" 2 ")).isEqualTo(2.0)
    }

    @Test
    fun `xDrip noise level outside the 0 to 4 scale is unknown`() {
        assertThat(xdripNoiseLevel("5")).isNull()
        assertThat(xdripNoiseLevel("-1")).isNull()
    }

    @Test
    fun `missing or malformed xDrip noise level is unknown`() {
        assertThat(xdripNoiseLevel(null)).isNull()
        assertThat(xdripNoiseLevel("")).isNull()
        assertThat(xdripNoiseLevel("null")).isNull()
        assertThat(xdripNoiseLevel("abc")).isNull()
        assertThat(xdripNoiseLevel("NaN")).isNull()
    }

    @Test
    fun `xDrip sigma is taken from the sigma extra`() {
        assertThat(xdripNoiseSigma(5.0, 100.0)).isEqualTo(5.0)
    }

    @Test
    fun `xDrip sigma falls back to the square root of the variance`() {
        assertThat(xdripNoiseSigma(Double.NaN, 100.0)).isEqualTo(10.0)
    }

    @Test
    fun `xDrip sigma ignores absent, sentinel and zero values`() {
        assertThat(xdripNoiseSigma(Double.NaN, Double.NaN)).isNull()
        assertThat(xdripNoiseSigma(Double.NaN, -9999.0)).isNull()
        assertThat(xdripNoiseSigma(0.0, 0.0)).isNull()
    }
}
