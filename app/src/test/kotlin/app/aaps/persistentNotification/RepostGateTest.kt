package app.aaps.persistentNotification

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class RepostGateTest {

    private val sut = RepostGate()

    @Test
    fun `the first post always goes through`() {
        assertThat(sut.shouldPost("a", isShown = false)).isTrue()
    }

    @Test
    fun `the same content still on screen is skipped`() {
        sut.posted("a")

        assertThat(sut.shouldPost("a", isShown = true)).isFalse()
    }

    /** Android 14+: the user can swipe a foreground-service notification away. */
    @Test
    fun `the same content is posted again once swiped away`() {
        sut.posted("a")

        assertThat(sut.shouldPost("a", isShown = false)).isTrue()
    }

    @Test
    fun `changed content is posted`() {
        sut.posted("a")

        assertThat(sut.shouldPost("b", isShown = true)).isTrue()
    }

    @Test
    fun `after a reset everything is posted`() {
        sut.posted("a")
        sut.reset()

        assertThat(sut.shouldPost("a", isShown = true)).isTrue()
    }
}
