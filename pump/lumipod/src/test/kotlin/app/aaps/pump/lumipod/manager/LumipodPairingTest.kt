package app.aaps.pump.lumipod.manager

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LumipodPairingTest {

    @Test
    fun `initial stage should be INIT`() {
        val pairing = LumipodPairing()
        assertEquals(LumipodPairing.Stage.INIT, pairing.currentStage)
    }

    @Test
    fun `buildStage1Request should return correct bytes`() {
        val pairing = LumipodPairing()
        val request = pairing.buildStage1Request()
        assertArrayEquals(byteArrayOf(0x0D, 0x07), request)
    }

    @Test
    fun `buildStage1Request should transition to AWAITING_STAGE2`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        assertEquals(LumipodPairing.Stage.AWAITING_STAGE2, pairing.currentStage)
    }

    @Test
    fun `buildStage1Request should throw when not in INIT`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        org.junit.jupiter.api.assertThrows<IllegalStateException> {
            pairing.buildStage1Request()
        }
    }

    @Test
    fun `handleStage2Response should reject data shorter than 64 bytes`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            pairing.handleStage2Response(ByteArray(63) { 0x01 })
        }
    }

    @Test
    fun `handleStage2Response should reject all-zero deviceId bytes`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        // Bytes 0x20..0x3F all zero → pump rejected
        val data = ByteArray(64) { 0x00 }
        org.junit.jupiter.api.assertThrows<IllegalArgumentException> {
            pairing.handleStage2Response(data)
        }
    }

    @Test
    fun `handleStage2Response should accept valid 64-byte response`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()

        val data = ByteArray(64) { idx ->
            when (idx) {
                in 0x20..0x3F -> (idx and 0xFF).toByte()  // non-zero deviceId
                else -> 0x00
            }
        }
        // Append 32-byte password at the end
        val full = data + ByteArray(32) { (it + 1).toByte() }

        pairing.handleStage2Response(full)
        assertEquals(LumipodPairing.Stage.AWAITING_STAGE3, pairing.currentStage)
        assertNotNull(pairing.deviceId)
        assertEquals(32, pairing.deviceId!!.size)
        assertNotNull(pairing.password)
        assertEquals(32, pairing.password!!.size)
    }

    @Test
    fun `handleStage2Response should extract deviceId at offset 0x20`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()

        val deviceId = ByteArray(32) { (it + 0xAA).toByte() }
        val password = ByteArray(32) { (it + 0xBB).toByte() }
        val data = ByteArray(0x20) + deviceId + password

        pairing.handleStage2Response(data)
        assertArrayEquals(deviceId, pairing.deviceId)
    }

    @Test
    fun `handleStage2Response should extract password from last 32 bytes`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()

        val deviceId = ByteArray(32) { 0x01 }
        val password = ByteArray(32) { 0x02 }
        val data = ByteArray(0x20) + deviceId + password

        pairing.handleStage2Response(data)
        assertArrayEquals(password, pairing.password)
    }

    @Test
    fun `buildStage3Request should return correct bytes`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        val deviceId = ByteArray(32) { 0x01 }
        val password = ByteArray(32) { 0x02 }
        pairing.handleStage2Response(ByteArray(0x20) + deviceId + password)

        val request = pairing.buildStage3Request()
        assertArrayEquals(byteArrayOf(0x0F, 0x09), request)
    }

    @Test
    fun `buildStage3Request should transition to BONDED`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        val deviceId = ByteArray(32) { 0x01 }
        val password = ByteArray(32) { 0x02 }
        pairing.handleStage2Response(ByteArray(0x20) + deviceId + password)
        pairing.buildStage3Request()
        assertEquals(LumipodPairing.Stage.BONDED, pairing.currentStage)
    }

    @Test
    fun `buildStage3Request should throw when not in AWAITING_STAGE3`() {
        val pairing = LumipodPairing()
        org.junit.jupiter.api.assertThrows<IllegalStateException> {
            pairing.buildStage3Request()
        }
    }

    @Test
    fun `isBonded should be false initially`() {
        val pairing = LumipodPairing()
        assertFalse(pairing.isBonded())
    }

    @Test
    fun `isBonded should be true after complete flow`() {
        val pairing = LumipodPairing()
        pairing.buildStage1Request()
        val deviceId = ByteArray(32) { 0x01 }
        val password = ByteArray(32) { 0x02 }
        pairing.handleStage2Response(ByteArray(0x20) + deviceId + password)
        pairing.buildStage3Request()
        assertTrue(pairing.isBonded())
    }

    @Test
    fun `deviceId and password should be null initially`() {
        val pairing = LumipodPairing()
        assertNull(pairing.deviceId)
        assertNull(pairing.password)
    }

    @Test
    fun `complete flow should match §19 spec offsets`() {
        val pairing = LumipodPairing()

        // Stage 1
        val s1 = pairing.buildStage1Request()
        assertEquals(0x0D.toByte(), s1[0]) // PORT_PAIR_REQUEST
        assertEquals(0x07.toByte(), s1[1]) // SUBCMD_PAIR

        // Stage 2 response with known values at exact offsets
        val stage2 = ByteArray(64)
        // deviceId at offset 0x20
        for (i in 0 until 32) stage2[0x20 + i] = (0xA0 + i).toByte()
        // password at offset 0x40 (last 32 bytes)
        for (i in 0 until 32) stage2[0x40 + i] = (0xB0 + i).toByte()

        pairing.handleStage2Response(stage2)
        assertEquals(LumipodPairing.Stage.AWAITING_STAGE3, pairing.currentStage)

        // Verify exact extraction
        val expectedDeviceId = ByteArray(32) { (0xA0 + it).toByte() }
        val expectedPassword = ByteArray(32) { (0xB0 + it).toByte() }
        assertArrayEquals(expectedDeviceId, pairing.deviceId)
        assertArrayEquals(expectedPassword, pairing.password)

        // Stage 3
        val s3 = pairing.buildStage3Request()
        assertEquals(0x0F.toByte(), s3[0]) // PORT_BOND
        assertEquals(0x09.toByte(), s3[1]) // SUBCMD_BOND

        assertTrue(pairing.isBonded())
    }
}
