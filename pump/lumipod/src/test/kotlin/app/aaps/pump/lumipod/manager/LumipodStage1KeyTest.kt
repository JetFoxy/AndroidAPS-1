package app.aaps.pump.lumipod.manager

import app.aaps.pump.equil.manager.Utils
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class LumipodStage1KeyTest {

    // The one real pair of (serial, round-1 key) ever observed: key recovered by hooking
    // mbedtls_gcm_setkey in the official app while it talked to the pod with this serial.
    private val observedSerial = "D0067D"
    private val observedKey = Utils.hexStringToBytes("90f706fcdc8d4c1f343c15a96eab58462f6990d076441634b2f54f533c7f23d2")

    @Test
    fun `key for the observed serial matches the key seen on the wire`() {
        assertArrayEquals(observedKey, LumipodStage1Key.forSerial(observedSerial))
    }

    @Test
    fun `scan name and bare serial give the same key and case does not matter`() {
        assertArrayEquals(LumipodStage1Key.forSerial(observedSerial), LumipodStage1Key.forDeviceName("Equil - $observedSerial"))
        assertArrayEquals(LumipodStage1Key.forSerial(observedSerial), LumipodStage1Key.forDeviceName(" ${observedSerial.lowercase()} "))
    }

    @Test
    fun `serial is taken after the last space of the device name`() {
        assertEquals("ABC123", LumipodStage1Key.serialFromDeviceName("Equil - ABC123"))
        assertEquals("ABC123", LumipodStage1Key.serialFromDeviceName("ABC123"))
    }

    @Test
    fun `different serials give different keys`() {
        val a = LumipodStage1Key.forSerial("D0067D")
        val b = LumipodStage1Key.forSerial("D0067E")
        assertEquals(false, a.contentEquals(b))
    }

    @Test
    fun `non hexadecimal or empty serial is rejected instead of hashing garbage`() {
        assertThrows(IllegalArgumentException::class.java) { LumipodStage1Key.forDeviceName("Equil - ZZZZ") }
        assertThrows(IllegalArgumentException::class.java) { LumipodStage1Key.forSerial("") }
    }
}
