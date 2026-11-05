package app.aaps.implementation.sharedPreferences

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.sharedPreferences.KeyValueStore
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.implementation.profile.ProfileUtilImpl
import app.aaps.implementation.utils.DecimalFormatterImpl
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * A unit-double value is stored in mg/dL and read through [ProfileUtil.units]. The old magnitude
 * test (`>= 36` means mg/dL) mistook the night offset (0-90 mg/dL) and a low overview mark below
 * 36 mg/dL for mmol/L, multiplying them by 18 again.
 */
class PreferencesImplUnitDoubleTest {

    private val sp = mock<KeyValueStore>()
    private val unitsPreferences = mock<Preferences>()
    private val config = mock<Config>()

    private fun sut(units: GlucoseUnit, key: UnitDoubleKey, storedMgdl: Double): PreferencesImpl {
        whenever(unitsPreferences.get(StringKey.GeneralUnits)).thenReturn(units.asText)
        whenever(sp.getDouble(key.key, key.defaultValue)).thenReturn(storedMgdl)
        val profileUtil = ProfileUtilImpl(unitsPreferences, DecimalFormatterImpl(mock<ResourceHelper>()), mock<ResourceHelper>())
        return PreferencesImpl(
            sp = sp,
            profileUtil = { profileUtil },
            profileFunction = { mock<ProfileFunction>() },
            hardLimits = { mock<HardLimits>() },
            persistenceLayer = mock<PersistenceLayer>(),
            config = config,
            dateUtil = mock<DateUtil>()
        )
    }

    @Test
    fun `a stored mgdl value reads as mmol on an mmol profile`() {
        val preferences = sut(GlucoseUnit.MMOL, UnitDoubleKey.NightModeBgOffset, 18.0)

        assertThat(preferences.get(UnitDoubleKey.NightModeBgOffset)).isWithin(0.01).of(1.0)
    }

    @Test
    fun `a stored mgdl value below 36 reads unchanged on an mgdl profile`() {
        val preferences = sut(GlucoseUnit.MGDL, UnitDoubleKey.NightModeBgOffset, 18.0)

        assertThat(preferences.get(UnitDoubleKey.NightModeBgOffset)).isEqualTo(18.0)
    }

    @Test
    fun `a low mark below 36 mgdl is not multiplied by 18`() {
        val preferences = sut(GlucoseUnit.MGDL, UnitDoubleKey.OverviewLowMark, 30.0)

        assertThat(preferences.get(UnitDoubleKey.OverviewLowMark)).isEqualTo(30.0)
        assertThat(preferences.getRaw(UnitDoubleKey.OverviewLowMark)).isEqualTo(30.0)
    }

    /**
     * A value below the key's own mg/dL floor is the 3.3-era display-unit form, which the magnitude
     * test was there to read. The fix for the 36-magnitude bug must not drop that compatibility.
     */
    @Test
    fun `a display-unit value below the key's mgdl floor is still read as mmol`() {
        val preferences = sut(GlucoseUnit.MMOL, UnitDoubleKey.OverviewLowMark, 3.9)

        assertThat(preferences.get(UnitDoubleKey.OverviewLowMark)).isWithin(0.01).of(3.9)
    }
}
