package app.aaps.core.ui.compose.preference

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.keys.UnitDoubleKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import org.junit.jupiter.api.extension.ExtendWith

/**
 * [unitDoubleDisplayConfig] used to decide "is this mg/dL?" by converting [UnitDoublePreferenceKey
 * .minMgdl] to the current units and checking whether the number changed. That breaks for any key
 * whose `minMgdl` is 0 (night mode's own `NightModeBgOffset`): 0 mg/dL converts to 0 mmol/L too, so
 * the conversion looks like a no-op and the heuristic reports mg/dL even on an mmol/L profile.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AdaptiveUnitDoublePreferenceConfigTest {

    @Mock private lateinit var profileUtil: ProfileUtil

    private fun stubUnits(units: GlucoseUnit) {
        whenever(profileUtil.units).thenReturn(units)
        whenever(profileUtil.fromMgdlToUnits(any(), any())).thenAnswer { inv ->
            val mgdl = inv.arguments[0] as Double
            if (units == GlucoseUnit.MGDL) mgdl else mgdl / 18.0182
        }
    }

    @Test
    fun `a key whose minMgdl is 0 still reports mmol on an mmol profile`() {
        stubUnits(GlucoseUnit.MMOL)

        val config = unitDoubleDisplayConfig(UnitDoubleKey.NightModeBgOffset, profileUtil)

        assertFalse(config.isMgdl)
        assertEquals(0.1, config.step)
        assertEquals(1, config.decimalPlaces)
    }

    @Test
    fun `the same key reports mgdl on an mgdl profile`() {
        stubUnits(GlucoseUnit.MGDL)

        val config = unitDoubleDisplayConfig(UnitDoubleKey.NightModeBgOffset, profileUtil)

        assertTrue(config.isMgdl)
        assertEquals(1.0, config.step)
        assertEquals(0, config.decimalPlaces)
    }

    @Test
    fun `a key with a non-zero minMgdl still reports mmol correctly, as before`() {
        stubUnits(GlucoseUnit.MMOL)

        val config = unitDoubleDisplayConfig(UnitDoubleKey.SmbBgThreshold, profileUtil)

        assertFalse(config.isMgdl)
    }

    @Test
    fun `maxDisplay for a 0-90 mgdl range converts to real mmol, not 0-90`() {
        stubUnits(GlucoseUnit.MMOL)

        val config = unitDoubleDisplayConfig(UnitDoubleKey.NightModeBgOffset, profileUtil)

        assertEquals(0.0, config.minDisplay, 1e-9)
        assertEquals(90.0 / 18.0182, config.maxDisplay, 1e-6)
    }
}
