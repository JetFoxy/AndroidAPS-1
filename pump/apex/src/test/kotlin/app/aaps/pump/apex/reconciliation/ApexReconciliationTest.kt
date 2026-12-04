package app.aaps.pump.apex.reconciliation

import app.aaps.core.data.model.TDD
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.shared.tests.TestBase
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

class ApexReconciliationTest : TestBase() {

    @Mock lateinit var tddCalculator: TddCalculator
    @Mock lateinit var basalRoundingModel: ApexBasalRoundingModel

    private lateinit var reconciliation: ApexReconciliation

    private suspend fun stubNoRoundingSurplus() {
        whenever(basalRoundingModel.expectedRoundingSurplus(any(), any())).thenReturn(0.0)
    }

    @Test
    fun `reconcile builds the expectation from the TDD's own basal and bolus amounts`() = runTest {
        reconciliation = ApexReconciliation(tddCalculator, basalRoundingModel)
        stubNoRoundingSurplus()
        whenever(tddCalculator.calculateInterval(1000L, 2000L, allowMissingData = false))
            .thenReturn(TDD(timestamp = 1000L, basalAmount = 2.0, bolusAmount = 3.0))

        val result = reconciliation.reconcile(1000L, 2000L, pumpReportedUnits = 5.1, toleranceUnits = 0.2)

        assertEquals(2.0, result?.expected?.basalUnits)
        assertEquals(3.0, result?.expected?.bolusUnits)
        assertEquals(5.1, result?.pumpReportedUnits)
        assertTrue(result?.withinTolerance == true)
    }

    @Test
    fun `reconcile returns null when AAPS's own records don't cover the interval`() = runTest {
        reconciliation = ApexReconciliation(tddCalculator, basalRoundingModel)
        whenever(tddCalculator.calculateInterval(1000L, 2000L, allowMissingData = false)).thenReturn(null)

        val result = reconciliation.reconcile(1000L, 2000L, pumpReportedUnits = 5.1, toleranceUnits = 0.2)

        assertNull(result)
    }

    @Test
    fun `a real disagreement surfaces as not within tolerance`() = runTest {
        reconciliation = ApexReconciliation(tddCalculator, basalRoundingModel)
        stubNoRoundingSurplus()
        whenever(tddCalculator.calculateInterval(1000L, 2000L, allowMissingData = false))
            .thenReturn(TDD(timestamp = 1000L, basalAmount = 2.0, bolusAmount = 3.0))

        // Pump reports 1U more than AAPS's own records expect, well past a 0.2U tolerance.
        val result = reconciliation.reconcile(1000L, 2000L, pumpReportedUnits = 6.0, toleranceUnits = 0.2)

        assertEquals(1.0, result?.differenceUnits)
        assertTrue(result?.withinTolerance == false)
    }

    @Test
    fun `the rounding model's surplus is folded into the expectation, not hidden in basalUnits`() = runTest {
        reconciliation = ApexReconciliation(tddCalculator, basalRoundingModel)
        whenever(tddCalculator.calculateInterval(1000L, 2000L, allowMissingData = false))
            .thenReturn(TDD(timestamp = 1000L, basalAmount = 2.0, bolusAmount = 3.0))
        whenever(basalRoundingModel.expectedRoundingSurplus(1000L, 2000L)).thenReturn(0.075)

        // Pump reports exactly basal + bolus + the known rounding surplus: a real pump running
        // above 2 U/h, with nothing actually wrong.
        val result = reconciliation.reconcile(1000L, 2000L, pumpReportedUnits = 5.075, toleranceUnits = 0.0)

        assertEquals(2.0, result?.expected?.basalUnits)
        assertEquals(0.075, result?.expected?.pumpRoundingSurplusUnits)
        assertEquals(5.075, result?.expected?.totalUnits)
        assertTrue(result?.withinTolerance == true)
    }
}
