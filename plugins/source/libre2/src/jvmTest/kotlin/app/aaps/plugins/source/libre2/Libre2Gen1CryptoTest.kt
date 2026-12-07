package app.aaps.plugins.source.libre2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Libre2Gen1CryptoTest {

    private val uid = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 0xe0.toByte())
    private val patchInfo = byteArrayOf(0, 0, 0x35, 1, 0x44, 0x02)

    @Test
    fun `a clear BLE frame round-trips through the legacy cipher`() {
        val plain = ByteArray(44) { (it * 3 + 1).toByte() }
        val crc = Libre2Gen2Crypto.crc16(plain, 0, 42)
        plain[42] = crc.toByte()
        plain[43] = (crc ushr 8).toByte()
        val encrypted = Libre2EuCrypto.encryptBleEu(uid, plain, 0x1234)
        val decrypted = Libre2EuCrypto.decryptBleEu(uid, encrypted)
        assertTrue(decrypted.valid)
        assertArrayEquals(plain, decrypted.bytes)
        // A flipped byte breaks the checksum.
        encrypted[5] = (encrypted[5].toInt() xor 1).toByte()
        assertFalse(Libre2EuCrypto.decryptBleEu(uid, encrypted).valid)
    }

    @Test
    fun `payloads are deterministic and sized`() {
        assertEquals(5, Libre2Gen1Crypto.activationPayload(uid)!!.size)
        assertEquals(9, Libre2Gen1Crypto.enableStreamingPayload(uid, patchInfo, 1000)!!.size)
        assertEquals(12, Libre2Gen1Crypto.streamingUnlockPayload(uid, patchInfo, 1000, 3)!!.size)
        assertArrayEquals(
            Libre2Gen1Crypto.streamingUnlockPayload(uid, patchInfo, 1000, 3),
            Libre2Gen1Crypto.streamingUnlockPayload(uid, patchInfo, 1000, 3),
        )
    }

    @Test
    fun `a short uid or patch info is refused`() {
        assertNull(Libre2Gen1Crypto.activationPayload(ByteArray(5)))
        assertNull(Libre2Gen1Crypto.enableStreamingPayload(uid, ByteArray(5), 0))
    }

    @Test
    fun `legacy login records map to the default root slot`() {
        val legacy = Libre2Gen2Provisioning.parse(ByteArray(10) { it.toByte() })
        assertNotNull(legacy)
        assertNull(legacy!!.storedRootSlot)
        assertEquals(1, legacy.rootSlot)
        val stored = Libre2Gen2Provisioning.parse(ByteArray(12).also {
            it[10] = 2
        })
        assertEquals(2, stored!!.rootSlot)
        val unsupported = Libre2Gen2Provisioning.parse(ByteArray(12).also {
            it[10] = 5
        })
        assertEquals(null, unsupported!!.rootSlot)
        assertNull(Libre2Gen2Provisioning.parse(ByteArray(11)))
    }

    @Test
    fun `the unlock counter is narrowed to 16 bits before it is added`() {
        assertArrayEquals(
            Libre2Gen1Crypto.streamingUnlockPayload(uid, patchInfo, 1000, 5),
            Libre2Gen1Crypto.streamingUnlockPayload(uid, patchInfo, 1000, 0x10005),
        )
    }
}
