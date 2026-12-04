package app.aaps.pump.lumipod.manager

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.security.MessageDigest

/**
 * The derivation (SHA-256 over the serial decoded one hex digit per byte) was reproduced against the
 * key seen on the wire for one real pod; that vector is deliberately not kept here, because a key
 * derived from a six-digit serial gives the serial away. These tests use a made-up serial and pin the
 * rule, the parsing and the failure modes.
 */
class LumipodStage1KeyTest {

    private val serial = "A0123F"
    private val expected = MessageDigest.getInstance("SHA-256")
        .digest(byteArrayOf(0x0A, 0x00, 0x01, 0x02, 0x03, 0x0F))

    @Test
    fun `key is sha256 over the serial decoded one hex digit per byte`() {
        assertArrayEquals(expected, LumipodStage1Key.forSerial(serial))
    }

    @Test
    fun `scan name and bare serial give the same key and case does not matter`() {
        assertArrayEquals(expected, LumipodStage1Key.forDeviceName("Equil - $serial"))
        assertArrayEquals(expected, LumipodStage1Key.forDeviceName(" ${serial.lowercase()} "))
    }

    @Test
    fun `serial is taken after the last space of the device name`() {
        assertEquals("ABC123", LumipodStage1Key.serialFromDeviceName("Equil - ABC123"))
        assertEquals("ABC123", LumipodStage1Key.serialFromDeviceName("ABC123"))
    }

    @Test
    fun `different serials give different keys`() {
        assertFalse(LumipodStage1Key.forSerial("A0123F").contentEquals(LumipodStage1Key.forSerial("A0123E")))
    }

    @Test
    fun `non hexadecimal or empty serial is rejected instead of hashing garbage`() {
        assertThrows(IllegalArgumentException::class.java) { LumipodStage1Key.forDeviceName("Equil - ZZZZ") }
        assertThrows(IllegalArgumentException::class.java) { LumipodStage1Key.forSerial("") }
    }
}
