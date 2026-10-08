package app.aaps.pump.apex.reconciliation

import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.shared.tests.TestBase
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

class ApexBasalRoundingModelTest : TestBase() {

    @Mock lateinit var profileFunction: ProfileFunction
    @Mock lateinit var processedTbrEbData: ProcessedTbrEbData
    @Mock lateinit var tempBasals: ProcessedTbrEbData.TempBasalsInRange
    @Mock lateinit var profile: EffectiveProfile

    private lateinit var model: ApexBasalRoundingModel

    // A half-hour boundary in the system default zone, chosen deliberately on a 30-minute mark so
    // the model's own alignment doesn't shift the test's windows — see ApexBasalRoundingModel's own
    // alignToHalfHour doc for why that alignment is in local wall-clock time, not epoch-mod-1800000.
    private val halfHourStart = org.joda.time.DateTime(2026, 10, 7, 20, 0, 0, 0).millis
    private val windowMs = 30 * 60_000L

    private suspend fun stubRate(from: Long, to: Long, rate: Double) {
        whenever(profileFunction.getProfile(any())).thenReturn(profile)
        whenever(processedTbrEbData.getTempBasalsIncludingConvertedExtended(any(), any())).thenReturn(tempBasals)
        whenever(tempBasals.at(any())).thenReturn(null)
        whenever(profile.getBasal(any())).thenReturn(rate)
    }

    @Test
    fun `no windows means no surplus`() = runTest {
        model = ApexBasalRoundingModel(profileFunction, processedTbrEbData)
        stubRate(halfHourStart, halfHourStart, 2.05)

        assertEquals(0.0, model.expectedRoundingSurplus(halfHourStart, halfHourStart), 1e-9)
    }

    @Test
    fun `2point05 units per hour matches the measured plus0point075 per window`() = runTest {
        model = ApexBasalRoundingModel(profileFunction, processedTbrEbData)
        stubRate(halfHourStart, halfHourStart + windowMs, 2.05)

        val surplus = model.expectedRoundingSurplus(halfHourStart, halfHourStart + windowMs)

        assertEquals(0.075, surplus, 1e-3)
    }

    @Test
    fun `three consecutive windows at 2point05 units per hour triple the surplus`() = runTest {
        model = ApexBasalRoundingModel(profileFunction, processedTbrEbData)
        stubRate(halfHourStart, halfHourStart + 3 * windowMs, 2.05)

        val surplus = model.expectedRoundingSurplus(halfHourStart, halfHourStart + 3 * windowMs)

        assertEquals(0.225, surplus, 3e-3)
    }

    @Test
    fun `at or below 1 unit per hour the carry-forward mechanism is exact, no surplus modeled`() = runTest {
        model = ApexBasalRoundingModel(profileFunction, processedTbrEbData)
        stubRate(halfHourStart, halfHourStart + windowMs, 0.325)

        assertEquals(0.0, model.expectedRoundingSurplus(halfHourStart, halfHourStart + windowMs), 1e-9)
    }

    @Test
    fun `between 1 and 2 units per hour is unconfirmed, treated as exact rather than guessed`() = runTest {
        model = ApexBasalRoundingModel(profileFunction, processedTbrEbData)
        stubRate(halfHourStart, halfHourStart + windowMs, 1.5)

        assertEquals(0.0, model.expectedRoundingSurplus(halfHourStart, halfHourStart + windowMs), 1e-9)
    }

    @Test
    fun `zero rate windows contribute no surplus`() = runTest {
        model = ApexBasalRoundingModel(profileFunction, processedTbrEbData)
        stubRate(halfHourStart, halfHourStart + windowMs, 0.0)

        assertEquals(0.0, model.expectedRoundingSurplus(halfHourStart, halfHourStart + windowMs), 1e-9)
    }

    @Test
    fun `a window with no active profile contributes no surplus instead of failing the whole calculation`() = runTest {
        model = ApexBasalRoundingModel(profileFunction, processedTbrEbData)
        whenever(profileFunction.getProfile(any())).thenReturn(null)
        whenever(processedTbrEbData.getTempBasalsIncludingConvertedExtended(any(), any())).thenReturn(tempBasals)

        assertEquals(0.0, model.expectedRoundingSurplus(halfHourStart, halfHourStart + windowMs), 1e-9)
    }

    @Test
    fun `a window straddling two different rates uses the rate at the window start`() = runTest {
        model = ApexBasalRoundingModel(profileFunction, processedTbrEbData)
        whenever(profileFunction.getProfile(any())).thenReturn(profile)
        whenever(processedTbrEbData.getTempBasalsIncludingConvertedExtended(any(), any())).thenReturn(tempBasals)
        whenever(tempBasals.at(any())).thenReturn(null)
        // Two back-to-back windows: first at 2.05 U/h, second at 0.5 U/h (a rate change mid-interval,
        // e.g. a TBR starting exactly on the second window's boundary).
        whenever(profile.getBasal(halfHourStart)).thenReturn(2.05)
        whenever(profile.getBasal(halfHourStart + windowMs)).thenReturn(0.5)

        val surplus = model.expectedRoundingSurplus(halfHourStart, halfHourStart + 2 * windowMs)

        // Only the first window's known >2U/h rounding counts; the second window (0.5 U/h) is exact.
        assertEquals(0.075, surplus, 1e-3)
    }
}
