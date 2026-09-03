package app.aaps.pump.lumipod.ui.fill

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * PLAN L.2: a bubble in the reservoir made `progress` go non-zero early and repeatedly, and the
 * wizard used to treat the first non-zero sample as contact, forcing a re-press for every action.
 * These tests verify the debounce: contact is declared only on the 3rd consecutive non-zero
 * sample, and any zero sample resets the streak.
 */
class FillDropDetectorTest {

    @Test
    fun `declares contact only on the 3rd consecutive non-zero reading`() {
        val detector = FillDropDetector()

        assertFalse(detector.onProgressSample(5), "1st non-zero reading must not declare contact")
        assertFalse(detector.onProgressSample(7), "2nd non-zero reading must not declare contact")
        assertTrue(detector.onProgressSample(9), "3rd consecutive non-zero reading must declare contact")
    }

    @Test
    fun `resets the streak on any zero reading`() {
        val detector = FillDropDetector()

        assertFalse(detector.onProgressSample(5))
        assertFalse(detector.onProgressSample(7))
        assertFalse(detector.onProgressSample(0), "a zero reading (bubble clearing) must reset the streak")
        assertFalse(detector.onProgressSample(5), "streak restarts at 1 after the reset")
        assertFalse(detector.onProgressSample(7))
        assertTrue(detector.onProgressSample(9), "needs a fresh 3 consecutive non-zero readings after the reset")
    }

    @Test
    fun `a single bubble sample surrounded by zeros never declares contact`() {
        val detector = FillDropDetector()

        assertFalse(detector.onProgressSample(0))
        assertFalse(detector.onProgressSample(501))
        assertFalse(detector.onProgressSample(0))
        assertFalse(detector.onProgressSample(501))
        assertFalse(detector.onProgressSample(0))
    }

    @Test
    fun `reset() clears an in-progress streak`() {
        val detector = FillDropDetector()

        assertFalse(detector.onProgressSample(5))
        assertFalse(detector.onProgressSample(7))
        detector.reset()

        assertFalse(detector.onProgressSample(9), "streak restarts at 1 after an explicit reset")
        assertFalse(detector.onProgressSample(9))
        assertTrue(detector.onProgressSample(9))
    }

    @Test
    fun `custom threshold is honoured`() {
        val detector = FillDropDetector(requiredConsecutiveReadings = 1)

        assertTrue(detector.onProgressSample(5), "threshold of 1 declares contact on the first reading")
    }
}
