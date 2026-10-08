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
import org.mockito.kotlin.whenever

class ApexReconciliationTest : TestBase() {

    @Mock lateinit var tddCalculator: TddCalculator

    private lateinit var reconciliation: ApexReconciliation

    @Test
    fun `reconcile builds the expectation from the TDD's own basal and bolus amounts`() = runTest {
        reconciliation = ApexReconciliation(tddCalculator)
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
        reconciliation = ApexReconciliation(tddCalculator)
        whenever(tddCalculator.calculateInterval(1000L, 2000L, allowMissingData = false)).thenReturn(null)

        val result = reconciliation.reconcile(1000L, 2000L, pumpReportedUnits = 5.1, toleranceUnits = 0.2)

        assertNull(result)
    }

    @Test
    fun `a real disagreement surfaces as not within tolerance`() = runTest {
        reconciliation = ApexReconciliation(tddCalculator)
        whenever(tddCalculator.calculateInterval(1000L, 2000L, allowMissingData = false))
            .thenReturn(TDD(timestamp = 1000L, basalAmount = 2.0, bolusAmount = 3.0))

        // Pump reports 1U more than AAPS's own records expect, well past a 0.2U tolerance.
        val result = reconciliation.reconcile(1000L, 2000L, pumpReportedUnits = 6.0, toleranceUnits = 0.2)

        assertEquals(1.0, result?.differenceUnits)
        assertTrue(result?.withinTolerance == false)
    }
}
