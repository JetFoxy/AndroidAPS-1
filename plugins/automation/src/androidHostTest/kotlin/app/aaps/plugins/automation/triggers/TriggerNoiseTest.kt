package app.aaps.plugins.automation.triggers

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.plugins.automation.asJsonObject
import app.aaps.plugins.automation.elements.Comparator
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.skyscreamer.jsonassert.JSONAssert

class TriggerNoiseTest : TriggerTestBase() {

    private fun reading(noise: Double?, timestamp: Long = now) = GV(
        timestamp = timestamp,
        value = 120.0,
        raw = 120.0,
        noise = noise,
        trendArrow = TrendArrow.FLAT,
        sourceSensor = SourceSensor.UNKNOWN
    )

    @Test
    fun shouldRunTest() = runTest {
        whenever(autosensDataStore.getBgReadingsDataTableCopy()).thenReturn(listOf(reading(3.0)))

        var t = TriggerNoise(triggerDeps).setValue(3.0).comparator(Comparator.Compare.IS_EQUAL)
        assertThat(t.shouldRun()).isTrue()

        t = TriggerNoise(triggerDeps).setValue(4.0).comparator(Comparator.Compare.IS_EQUAL)
        assertThat(t.shouldRun()).isFalse()

        t = TriggerNoise(triggerDeps).setValue(3.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)
        assertThat(t.shouldRun()).isTrue()

        t = TriggerNoise(triggerDeps).setValue(4.0).comparator(Comparator.Compare.IS_EQUAL_OR_LESSER)
        assertThat(t.shouldRun()).isTrue()

        t = TriggerNoise(triggerDeps).setValue(2.0).comparator(Comparator.Compare.IS_GREATER)
        assertThat(t.shouldRun()).isTrue()

        t = TriggerNoise(triggerDeps).setValue(4.0).comparator(Comparator.Compare.IS_LESSER)
        assertThat(t.shouldRun()).isTrue()
    }

    @Test
    fun `noise level is unavailable when the source reports none`() = runTest {
        whenever(autosensDataStore.getBgReadingsDataTableCopy()).thenReturn(listOf(reading(null)))

        var t = TriggerNoise(triggerDeps).setValue(3.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)
        assertThat(t.shouldRun()).isFalse()

        t = TriggerNoise(triggerDeps).comparator(Comparator.Compare.IS_NOT_AVAILABLE)
        assertThat(t.shouldRun()).isTrue()
    }

    @Test
    fun `noise level is unavailable without readings`() = runTest {
        whenever(autosensDataStore.getBgReadingsDataTableCopy()).thenReturn(emptyList())

        var t = TriggerNoise(triggerDeps).setValue(3.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)
        assertThat(t.shouldRun()).isFalse()

        t = TriggerNoise(triggerDeps).comparator(Comparator.Compare.IS_NOT_AVAILABLE)
        assertThat(t.shouldRun()).isTrue()
    }

    @Test
    fun `stale noise level is unavailable`() = runTest {
        whenever(autosensDataStore.getBgReadingsDataTableCopy()).thenReturn(listOf(reading(4.0, now - T.mins(8).msecs())))

        var t = TriggerNoise(triggerDeps).setValue(3.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)
        assertThat(t.shouldRun()).isFalse()

        t = TriggerNoise(triggerDeps).comparator(Comparator.Compare.IS_NOT_AVAILABLE)
        assertThat(t.shouldRun()).isTrue()
    }

    @Test
    fun copyConstructorTest() = runTest {
        val t = TriggerNoise(triggerDeps).setValue(3.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)
        val t1 = t.duplicate() as TriggerNoise

        assertThat(t1.noiseLevel.value).isWithin(0.01).of(3.0)
        assertThat(t1.comparator.value).isEqualTo(Comparator.Compare.IS_EQUAL_OR_GREATER)
    }

    @Test
    fun toJSONTest() = runTest {
        val t = TriggerNoise(triggerDeps).setValue(3.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)

        JSONAssert.assertEquals(
            """{"data":{"comparator":"IS_EQUAL_OR_GREATER","level":3.0},"type":"TriggerNoise"}""",
            t.toJSON(),
            true
        )
    }

    @Test
    fun fromJSONTest() = runTest {
        val t = TriggerNoise(triggerDeps).setValue(3.0).comparator(Comparator.Compare.IS_EQUAL_OR_GREATER)

        val t2 = triggerFactory.instantiate(JSONObject(t.toJSON()).toString().asJsonObject()) as TriggerNoise

        assertThat(t2.comparator.value).isEqualTo(Comparator.Compare.IS_EQUAL_OR_GREATER)
        assertThat(t2.noiseLevel.value).isWithin(0.01).of(3.0)
    }
}
