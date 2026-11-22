package app.aaps.database.persistence.converters

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

internal class GlucoseValueExtensionTest {

    private fun gv(noiseSigma: Double?) = GV(
        timestamp = 1656358822000L,
        raw = 120.0,
        value = 120.0,
        trendArrow = TrendArrow.FLAT,
        noise = 3.0,
        noiseSigma = noiseSigma,
        sourceSensor = SourceSensor.UNKNOWN
    )

    @Test
    fun noiseSigmaSurvivesRoundTrip() {
        val back = gv(5.5).toDb().fromDb()

        assertEquals(3.0, back.noise)
        assertEquals(5.5, back.noiseSigma)
    }

    @Test
    fun missingNoiseSigmaStaysNull() {
        val back = gv(null).toDb().fromDb()

        assertEquals(3.0, back.noise)
        assertNull(back.noiseSigma)
    }
}
