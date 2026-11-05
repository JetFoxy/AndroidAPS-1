package app.aaps.core.ui.compose.preference

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

/**
 * A unit-double value is stored in mg/dL, so it must be converted with [ProfileUtil.units] rather
 * than with the magnitude test (`>= 36` means mg/dL). That test is wrong for every key whose range
 * dips below 36 mg/dL: night mode's own offset (0-90) and the overview low mark (25-160).
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UnitDoublePreferenceConversionTest {

    @Mock private lateinit var profileUtil: ProfileUtil
    @Mock private lateinit var preferences: Preferences

    private fun stubUnits(units: GlucoseUnit) {
        whenever(profileUtil.units).thenReturn(units)
        whenever(profileUtil.fromMgdlToUnits(any(), any())).thenAnswer { inv ->
            val mgdl = inv.arguments[0] as Double
            if (units == GlucoseUnit.MGDL) mgdl else mgdl / 18.01559
        }
        whenever(profileUtil.convertToMgdl(any(), any())).thenAnswer { inv ->
            val value = inv.arguments[0] as Double
            val sourceUnits = inv.arguments[1] as GlucoseUnit
            if (sourceUnits == GlucoseUnit.MGDL) value else value * 18.01559
        }
        whenever(profileUtil.valueInCurrentUnitsDetect(any())).thenAnswer { inv ->
            val value = inv.arguments[0] as Double
            val mmol = value < 36.0
            when {
                mmol && units == GlucoseUnit.MGDL -> value * 18.01559
                mmol                            -> value
                units == GlucoseUnit.MGDL      -> value
                else                            -> value / 18.01559
            }
        }
    }

    private fun update(units: GlucoseUnit, key: UnitDoubleKey, entered: String): Double {
        stubUnits(units)
        val state = UnitDoublePreferenceState(
            preferences = preferences,
            profileUtil = profileUtil,
            key = key,
            _displayValue = mutableStateOf(""),
            sharedStates = mutableStateMapOf()
        )
        state.updateDisplayValue(entered)
        val captor = argumentCaptor<Double>()
        verify(preferences).put(eq(key), captor.capture())
        return captor.firstValue
    }

    @Test
    fun `a stored night offset below 36 mgdl is shown in mmol`() {
        stubUnits(GlucoseUnit.MMOL)

        assertEquals("1.0", formatUnitDoubleForDisplay(profileUtil, UnitDoubleKey.NightModeBgOffset, 18.0))
    }

    @Test
    fun `a stored value below 36 is not read as mmol on an mgdl profile`() {
        stubUnits(GlucoseUnit.MGDL)

        assertEquals("18", formatUnitDoubleForDisplay(profileUtil, UnitDoubleKey.NightModeBgOffset, 18.0))
    }

    @Test
    fun `a low mark below 36 mgdl is shown as mmol, not as its mgdl number`() {
        stubUnits(GlucoseUnit.MMOL)

        assertEquals("1.4", formatUnitDoubleForDisplay(profileUtil, UnitDoubleKey.OverviewLowMark, 25.2))
    }

    @Test
    fun `a 3_3 display-unit value below the key's mgdl floor still reads as mmol`() {
        stubUnits(GlucoseUnit.MMOL)

        assertEquals("3.9", formatUnitDoubleForDisplay(profileUtil, UnitDoubleKey.OverviewLowMark, 3.9))
    }

    @Test
    fun `an mmol night offset is stored in mgdl`() {
        assertEquals(18.01559, update(GlucoseUnit.MMOL, UnitDoubleKey.NightModeBgOffset, "1.0"), 0.01)
    }

    @Test
    fun `an mgdl night offset of 18 is stored unchanged`() {
        assertEquals(18.0, update(GlucoseUnit.MGDL, UnitDoubleKey.NightModeBgOffset, "18"), 0.01)
    }

    @Test
    fun `an mgdl low mark below 36 is stored unchanged`() {
        assertEquals(30.0, update(GlucoseUnit.MGDL, UnitDoubleKey.OverviewLowMark, "30"), 0.01)
    }
}
