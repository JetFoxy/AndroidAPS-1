package app.aaps.plugins.automation.triggers

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.plugins.automation.asJsonObject
import app.aaps.plugins.automation.elements.Comparator
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.skyscreamer.jsonassert.JSONAssert

class TriggerNoiseSigmaTest : TriggerTestBase() {

    @BeforeEach
    fun prepare() {
        whenever(profileFunction.getUnits()).thenReturn(GlucoseUnit.MGDL)
    }

    private fun reading(noiseSigma: Double?, timestamp: Long = now) = GV(
        timestamp = timestamp,
        value = 120.0,
        raw = 120.0,
        noise = 3.0,
        noiseSigma = noiseSigma,
        trendArrow = TrendArrow.FLAT,
        sourceSensor = SourceSensor.UNKNOWN
    )

    @Test
    fun shouldRunTest() = runTest {
        whenever(autosensDataStore.getBgReadingsDataTableCopy()).thenReturn(listOf(reading(5.0)))

        var t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).setValue(5.0).comparator(Comparator.Compare.IS_EQUAL)
        assertThat(t.shouldRun()).isTrue()

        t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).setValue(6.0).comparator(Comparator.Compare.IS_EQUAL)
        assertThat(t.shouldRun()).isFalse()

        t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).setValue(5.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)
        assertThat(t.shouldRun()).isTrue()

        t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).setValue(6.0).comparator(Comparator.Compare.IS_EQUAL_OR_LESSER)
        assertThat(t.shouldRun()).isTrue()
    }

    @Test
    fun `sigma configured in mmol is compared in mgdl`() = runTest {
        whenever(autosensDataStore.getBgReadingsDataTableCopy()).thenReturn(listOf(reading(5.0)))

        var t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MMOL).setValue(0.3).comparator(Comparator.Compare.IS_LESSER)
        assertThat(t.shouldRun()).isTrue()

        t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MMOL).setValue(0.2).comparator(Comparator.Compare.IS_GREATER)
        assertThat(t.shouldRun()).isTrue()
    }

    @Test
    fun `sigma is unavailable when the source reports none`() = runTest {
        whenever(autosensDataStore.getBgReadingsDataTableCopy()).thenReturn(listOf(reading(null)))

        var t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).setValue(5.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)
        assertThat(t.shouldRun()).isFalse()

        t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).comparator(Comparator.Compare.IS_NOT_AVAILABLE)
        assertThat(t.shouldRun()).isTrue()
    }

    @Test
    fun `sigma is unavailable without readings`() = runTest {
        whenever(autosensDataStore.getBgReadingsDataTableCopy()).thenReturn(emptyList())

        var t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).setValue(5.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)
        assertThat(t.shouldRun()).isFalse()

        t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).comparator(Comparator.Compare.IS_NOT_AVAILABLE)
        assertThat(t.shouldRun()).isTrue()
    }

    @Test
    fun `stale sigma is unavailable`() = runTest {
        whenever(autosensDataStore.getBgReadingsDataTableCopy()).thenReturn(listOf(reading(5.0, now - T.mins(8).msecs())))

        var t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).setValue(5.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)
        assertThat(t.shouldRun()).isFalse()

        t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).comparator(Comparator.Compare.IS_NOT_AVAILABLE)
        assertThat(t.shouldRun()).isTrue()
    }

    @Test
    fun copyConstructorTest() = runTest {
        val t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MMOL).setValue(0.3).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)
        val t1 = t.duplicate() as TriggerNoiseSigma

        assertThat(t1.units).isEqualTo(GlucoseUnit.MMOL)
        assertThat(t1.sigma.value).isWithin(0.01).of(0.3)
        assertThat(t1.comparator.value).isEqualTo(Comparator.Compare.IS_EQUAL_OR_GREATER)
    }

    @Test
    fun toJSONTest() = runTest {
        val t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MGDL).setValue(5.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)

        JSONAssert.assertEquals(
            """{"data":{"comparator":"IS_EQUAL_OR_GREATER","sigma":5.0,"units":"mg/dl"},"type":"TriggerNoiseSigma"}""",
            t.toJSON(),
            true
        )
    }

    @Test
    fun fromJSONTest() = runTest {
        val t = TriggerNoiseSigma(triggerDeps).setUnits(GlucoseUnit.MMOL).setValue(0.3).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)

        val t2 = triggerFactory.instantiate(JSONObject(t.toJSON()).toString().asJsonObject()) as TriggerNoiseSigma

        assertThat(t2.units).isEqualTo(GlucoseUnit.MMOL)
        assertThat(t2.comparator.value).isEqualTo(Comparator.Compare.IS_EQUAL_OR_GREATER)
        assertThat(t2.sigma.value).isWithin(0.01).of(0.3)
    }
}
