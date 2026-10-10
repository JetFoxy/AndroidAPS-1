package app.aaps.wear.complications

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

// JUnit 4: the wear module's tests run on JUnit 4 (see WatchFacePushHelperTest), not Jupiter.
@OptIn(ExperimentalCoroutinesApi::class)
internal class RefreshCoalescerTest {

    private val refreshes = mutableListOf<String>()

    private fun TestScope.coalescer() =
        RefreshCoalescer(backgroundScope, now = { testScheduler.currentTime }) { refreshes += it }.also { runCurrent() }

    @Test
    fun `a burst gives one refresh once it has been quiet`() = runTest {
        val sut = coalescer()

        repeat(5) { sut.request("data", 5_000); advanceTimeBy(1_000) }
        assertThat(refreshes).isEmpty()

        advanceTimeBy(5_001)
        assertThat(refreshes).containsExactly("data")
    }

    @Test
    fun `the shorter wait wins`() = runTest {
        val sut = coalescer()

        sut.request("data", 5_000)
        sut.request("preference", 1_000)
        advanceTimeBy(1_001)

        assertThat(refreshes).containsExactly("preference")
    }

    @Test
    fun `nothing requested, nothing runs`() = runTest {
        coalescer()

        advanceTimeBy(60_000)

        assertThat(refreshes).isEmpty()
    }

    @Test
    fun `a request after a refresh is served again`() = runTest {
        val sut = coalescer()
        sut.request("one", 1_000)
        advanceTimeBy(1_001)

        sut.request("two", 1_000)
        advanceTimeBy(1_001)

        assertThat(refreshes).containsExactly("one", "two").inOrder()
    }
}
