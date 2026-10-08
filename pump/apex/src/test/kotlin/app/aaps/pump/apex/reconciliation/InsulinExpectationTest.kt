package app.aaps.pump.apex.reconciliation

import app.aaps.shared.tests.TestBase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InsulinExpectationTest : TestBase() {

    @Test
    fun `negative expected basal or bolus is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { InsulinExpectation(basalUnits = -1.0, bolusUnits = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { InsulinExpectation(basalUnits = 0.0, bolusUnits = -1.0) }
    }

    @Test
    fun `total expectation is basal plus bolus`() {
        val expectation = InsulinExpectation(basalUnits = 1.2, bolusUnits = 3.0)
        assertEquals(4.2, expectation.totalUnits, 1e-9)
    }

    @Test
    fun `a negative tolerance is rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            ReconciliationResult(InsulinExpectation(0.0, 0.0), pumpReportedUnits = 0.0, toleranceUnits = -0.1)
        }
    }

    @Test
    fun `an exact match is within tolerance even at zero tolerance`() {
        val result = ReconciliationResult(InsulinExpectation(basalUnits = 2.0, bolusUnits = 1.0), pumpReportedUnits = 3.0, toleranceUnits = 0.0)
        assertEquals(0.0, result.differenceUnits, 1e-9)
        assertTrue(result.withinTolerance)
    }

    @Test
    fun `the pump reporting more than expected is a positive difference`() {
        val result = ReconciliationResult(InsulinExpectation(basalUnits = 2.0, bolusUnits = 0.0), pumpReportedUnits = 2.3, toleranceUnits = 0.1)
        assertEquals(0.3, result.differenceUnits, 1e-9)
        assertFalse(result.withinTolerance)
    }

    @Test
    fun `the pump reporting less than expected is a negative difference`() {
        val result = ReconciliationResult(InsulinExpectation(basalUnits = 2.0, bolusUnits = 0.0), pumpReportedUnits = 1.5, toleranceUnits = 0.1)
        assertEquals(-0.5, result.differenceUnits, 1e-9)
        assertFalse(result.withinTolerance)
    }

    @Test
    fun `a small difference within tolerance does not flag`() {
        val result = ReconciliationResult(InsulinExpectation(basalUnits = 2.0, bolusUnits = 0.0), pumpReportedUnits = 2.02, toleranceUnits = 0.025)
        assertTrue(result.withinTolerance)
    }
}
