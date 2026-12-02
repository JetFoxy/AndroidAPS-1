package app.aaps.plugins.source.libre2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Libre2Gen2CryptoTest {

    @Test
    fun `only root slots 1 and 2 are supported`() {
        assertFalse(Libre2Gen2Crypto.isSupportedRootSlot(0))
        assertTrue(Libre2Gen2Crypto.isSupportedRootSlot(1))
        assertTrue(Libre2Gen2Crypto.isSupportedRootSlot(2))
        assertFalse(Libre2Gen2Crypto.isSupportedRootSlot(3))
        assertFalse(Libre2Gen2Crypto.isSupportedRootSlot(0xffff))
    }

    @Test
    fun `key derivation rejects an unsupported slot and a too short uid`() {
        assertNull(Libre2Gen2Crypto.deriveSensorKey(0, ByteArray(8)))
        assertNull(Libre2Gen2Crypto.deriveSensorKey(1, ByteArray(1)))
        assertEquals(16, Libre2Gen2Crypto.deriveSensorKey(1, ByteArray(8))!!.size)
    }

    @Test
    fun `key derivation is deterministic and slot specific`() {
        val uid = ByteArray(8) { it.toByte() }
        val slot1 = Libre2Gen2Crypto.deriveSensorKey(1, uid)!!
        assertEquals(16, slot1.size)
        assertArrayEquals(slot1, Libre2Gen2Crypto.deriveSensorKey(1, uid.copyOf()))
        assertFalse(slot1.contentEquals(Libre2Gen2Crypto.deriveSensorKey(2, uid)!!))
    }

    @Test
    fun `session key needs sixteen context bytes`() {
        assertNull(Libre2Gen2Crypto.deriveSessionKey(1, ByteArray(15)))
        assertNull(Libre2Gen2Crypto.deriveSessionKey(1, ByteArray(17)))
        assertNull(Libre2Gen2Crypto.deriveSessionKey(0, ByteArray(16)))
        assertEquals(16, Libre2Gen2Crypto.deriveSessionKey(2, ByteArray(16))!!.size)
    }

    @Test
    fun `ctr is its own inverse and advances the counter`() {
        val key = ByteArray(16) { (it * 7).toByte() }
        val nonce = ByteArray(8) { (it * 3).toByte() }
        val plain = ByteArray(37) { (it * 11).toByte() }
        val cipher = Libre2Gen2Crypto.cryptCtr(key, nonce, plain)
        assertFalse(cipher.contentEquals(plain))
        assertArrayEquals(plain, Libre2Gen2Crypto.cryptCtr(key, nonce, cipher))
        assertArrayEquals(nonce, ByteArray(8) { (it * 3).toByte() })
    }

    @Test
    fun `block crypto round trips and mixes in the block number`() {
        val key = ByteArray(16) { (it + 1).toByte() }
        val nonce = ByteArray(8)
        val plain = ByteArray(24) { (it * 5).toByte() }
        val first = Libre2Gen2Crypto.cryptBlocks(key, nonce, 3, plain)
        assertArrayEquals(plain, Libre2Gen2Crypto.cryptBlocks(key, nonce, 3, first))
        assertArrayEquals(first, Libre2Gen2Crypto.cryptBlocks(key, nonce, 3, plain))
        val second = Libre2Gen2Crypto.cryptBlocks(key, nonce, 4, plain)
        assertFalse(first.copyOfRange(8, 16).contentEquals(second.copyOfRange(8, 16)))
    }

    @Test
    fun `crc frames accept only the stored value`() {
        val payload = ByteArray(9) { (it * 13 + 1).toByte() }
        val crc = Libre2Gen2Crypto.crc16(payload)
        val frame = payload + byteArrayOf(crc.toByte(), (crc ushr 8).toByte())
        assertTrue(Libre2Gen2Crypto.matchesCrc(frame, 0, payload.size))
        frame[0] = (frame[0] + 1).toByte()
        assertFalse(Libre2Gen2Crypto.matchesCrc(frame, 0, payload.size))
        assertFalse(Libre2Gen2Crypto.matchesCrc(payload, 0, payload.size))
    }
}
