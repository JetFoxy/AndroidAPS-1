package app.aaps.pump.apex.connectivity

import app.aaps.shared.tests.TestBase
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PasswordNoticeGateTest : TestBase() {

    @Test
    fun `first rejection posts the notice`() {
        assertTrue(PasswordNoticeGate().tryPost(1_000L))
    }

    @Test
    fun `rejections within the cooldown stay silent`() {
        val gate = PasswordNoticeGate()
        assertTrue(gate.tryPost(1_000L))
        assertFalse(gate.tryPost(2_000L))
        assertFalse(gate.tryPost(30L * 60_000L - 1L))
    }

    @Test
    fun `the notice re-arms after the cooldown`() {
        val gate = PasswordNoticeGate()
        assertTrue(gate.tryPost(0L))
        assertFalse(gate.tryPost(30L * 60_000L - 1L))
        assertTrue(gate.tryPost(30L * 60_000L))
    }
}
