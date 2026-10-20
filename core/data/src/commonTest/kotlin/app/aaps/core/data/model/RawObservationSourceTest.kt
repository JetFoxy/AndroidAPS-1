package app.aaps.core.data.model

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RawObservationSourceTest {

    @Test
    fun `one-minute sources take the raw observation path`() {
        listOf("GS1Sb", "GS3", "SI App", "GlucoRx Aidex", "AidexX", "Libre2", "Libre2 Native", "Syai Tag", "Ottai")
            .forEach { assertTrue(SourceSensor.fromString(it).rawObservationEstimatorSupported(), it) }
    }

    @Test
    fun `five-minute and unknown sources stay on the grid`() {
        listOf("Dexcom G6", "Dexcom G7", "Libre1", "Libre3", "Medtrum", "Medtronic", "Unknown")
            .forEach { assertFalse(SourceSensor.fromString(it).rawObservationEstimatorSupported(), it) }
    }
}
