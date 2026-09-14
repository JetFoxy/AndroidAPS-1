package app.aaps.plugins.automation.triggers

import app.aaps.core.keys.DoubleKey
import app.aaps.plugins.automation.asJsonObject
import app.aaps.plugins.automation.elements.Comparator
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.skyscreamer.jsonassert.JSONAssert

class TriggerBgAcceWeightTest : TriggerTestBase() {

    @Test fun shouldRunTest() = runTest {
        whenever(preferences.get(DoubleKey.ApsAutoIsfBgAccelWeight)).thenReturn(0.4)

        var t = TriggerBgAcceWeight(triggerDeps)
        t.acceWeight.value = 0.4
        t.comparator.value = Comparator.Compare.IS_EQUAL
        assertThat(t.shouldRun()).isTrue()

        t = TriggerBgAcceWeight(triggerDeps)
        t.acceWeight.value = 0.5
        t.comparator.value = Comparator.Compare.IS_EQUAL
        assertThat(t.shouldRun()).isFalse()

        t = TriggerBgAcceWeight(triggerDeps)
        t.acceWeight.value = 0.3
        t.comparator.value = Comparator.Compare.IS_EQUAL_OR_GREATER
        assertThat(t.shouldRun()).isTrue()

        t = TriggerBgAcceWeight(triggerDeps)
        t.acceWeight.value = 0.5
        t.comparator.value = Comparator.Compare.IS_EQUAL_OR_LESSER
        assertThat(t.shouldRun()).isTrue()
    }

    @Test fun copyConstructorTest() = runTest {
        val t = TriggerBgAcceWeight(triggerDeps)
        t.acceWeight.value = 0.65
        t.comparator.value = Comparator.Compare.IS_EQUAL_OR_LESSER

        val t1 = t.duplicate() as TriggerBgAcceWeight

        assertThat(t1.acceWeight.value).isWithin(0.01).of(0.65)
        assertThat(t1.comparator.value).isEqualTo(Comparator.Compare.IS_EQUAL_OR_LESSER)
    }

    @Test fun toJSONTest() = runTest {
        val t = TriggerBgAcceWeight(triggerDeps)
        t.acceWeight.value = 0.75
        t.comparator.value = Comparator.Compare.IS_EQUAL

        JSONAssert.assertEquals(
            """{"data":{"acce_weight":0.75,"comparator":"IS_EQUAL"},"type":"TriggerBgAcceWeight"}""",
            t.toJSON(),
            true
        )
    }

    @Test fun fromJSONTest() = runTest {
        val t = TriggerBgAcceWeight(triggerDeps)
        t.acceWeight.value = 0.75
        t.comparator.value = Comparator.Compare.IS_EQUAL

        val t2 = triggerFactory.instantiate(JSONObject(t.toJSON()).toString().asJsonObject()) as TriggerBgAcceWeight

        assertThat(t2.comparator.value).isEqualTo(Comparator.Compare.IS_EQUAL)
        assertThat(t2.acceWeight.value).isWithin(0.01).of(0.75)
    }
}
