package app.aaps.plugins.source.libre2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Second-generation bootstrap against a scripted sensor.
 *
 * The sensor side speaks the same protocol with the production primitives, so this proves the
 * driver's command sequence, the root slot and provisioning handling and the FRAM path — not the
 * cipher itself, which only a physical sensor can confirm.
 */
class Libre2Gen2BootstrapTest {

    private val uid = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 0xe0.toByte())
    private val patchInfo = byteArrayOf(0, 0, 0x39, 1, 0x44, 0x02)
    private val address = byteArrayOf(9, 8, 7, 6, 5, 4)

    private fun fram(): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("fram-synthetic-1.hex")!!
            .bufferedReader().readText().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private inner class ScriptedGen2Sensor(private val fram: ByteArray) : Libre2NfcTransceiver {
        private val sensorRandom = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77)
        private val salt = byteArrayOf(0x21, 0x43, 0x65)
        private val streamPrefix = byteArrayOf(0x91.toByte(), 0x82.toByte(), 0x73, 0x64)
        private val epoch = byteArrayOf(0x0a, 0x0b)
        private val counter = 0x1234
        private var hostRandom: ByteArray? = null
        private var sessionKey: ByteArray? = null
        var commands = mutableListOf<String>()
            private set

        private val sensorKey = Libre2Gen2Crypto.deriveSensorKey(1, uid)!!

        override fun transceive(command: ByteArray): ByteArray? {
            commands += command.joinToString(",") { "%02x".format(it.toInt() and 0xff) }
            return when {
                command.size == 3 -> ok(patchInfo)
                command.size == 4 && command[3].toInt() == 0x22 -> ok(byteArrayOf(0, 0, 1, 0))
                command.size == 4 && command[3].toInt() == 0x20 -> ok(challenge())
                command.size == 6 && command[3].toInt() == 0x21 -> ok(readBlocks(command))
                command.size == 19 -> ok(requestReply(command))
                else -> throw IOException("unexpected command ${commands.last()}")
            }
        }

        private fun challenge(): ByteArray {
            val out = ByteArray(Libre2Gen2Protocol.NFC_CHALLENGE_BYTES)
            sensorRandom.copyInto(out, 0)
            Libre2Gen2Crypto.store32(out, 7, counter)
            salt.copyInto(out, 14)
            streamPrefix.copyInto(out, 17)
            epoch.copyInto(out, 21)
            val crc = Libre2Gen2Crypto.crc16(out, 0, 23)
            out[23] = crc.toByte()
            out[24] = (crc ushr 8).toByte()
            return out
        }

        private fun requestReply(command: ByteArray): ByteArray {
            val nonce = Libre2Gen2Protocol.authNonce(salt, counter, ble = false, step = 0)
            val plain = Libre2Gen2Crypto.cryptCtr(sensorKey, nonce, command, 4, 15)
            hostRandom = plain.copyOfRange(0, 7)
            if ((plain[7].toInt() and 0xff) != (command[3].toInt().inv() and 0xff)) throw IOException("bad command echo")
            if (!plain.copyOfRange(8, 15).contentEquals(sensorRandom)) throw IOException("bad sensor random echo")

            val operation = command[3].toInt() and 0xff
            val reply = ByteArray(8)
            val body = if (operation == Libre2Gen2Protocol.CMD_AUTHENTICATE) {
                val context = ByteArray(16) { (it * 7 + 3).toByte() }
                sessionKey = Libre2Gen2Crypto.deriveSessionKey(1, context)
                hostRandom!! + context
            } else {
                val payloadSize = if (operation == Libre2Gen2Protocol.CMD_ENABLE_STREAMING) 9 else 5
                val payload = ByteArray(payloadSize)
                if (payloadSize == 9) {
                    address.copyInto(payload, 0)
                    payload[6] = 1; payload[7] = 2; payload[8] = 3
                }
                sensorRandom + payload + hostRandom!!
            }
            val encrypted = Libre2Gen2Crypto.cryptCtr(sensorKey, Libre2Gen2Protocol.authNonce(salt, counter, false, 1), body)
            val crc = Libre2Gen2Crypto.crc16(encrypted)
            return reply + encrypted + byteArrayOf(crc.toByte(), (crc ushr 8).toByte())
        }

        private fun readBlocks(command: ByteArray): ByteArray {
            val key = sessionKey ?: throw IOException("blocks read before authentication")
            val first = command[4].toInt() and 0xff
            val count = (command[5].toInt() and 0xff) + 1
            val plain = fram.copyOfRange(first * 8, (first + count) * 8)
            val nonce = ByteArray(8)
            streamPrefix.copyInto(nonce, 2)
            nonce[5] = (nonce[5].toInt() and 0x7f).toByte()
            epoch.copyInto(nonce, 6)
            return ByteArray(8) + Libre2Gen2Crypto.cryptBlocks(key, nonce, first, plain)
        }

        private fun ok(payload: ByteArray) = byteArrayOf(0) + payload
    }

    @Test
    fun `second generation sensor is provisioned and its state is valid`() {
        val sensor = ScriptedGen2Sensor(fram())
        val result = Libre2NfcBootstrap(sensor, { it.fill(0x5a) })
            .provision(uid, activate = true, nowSeconds = 1_800_000_000L)

        assertTrue(result.generation2)
        assertEquals("04:05:06:07:08:09", result.address)
        assertEquals(Libre2Gen2Provisioning.BYTES, result.auth.size)
        val provisioning = Libre2Gen2Provisioning.parse(result.auth)!!
        assertEquals(1, provisioning.rootSlot)
        assertEquals(1, provisioning.extra[0].toInt())
        assertTrue(Libre2PersistentState.validState(result.state))
        assertTrue("activation must be sent", sensor.commands.any { it.startsWith("02,a1,07,1b") })
        assertTrue("frames must be read", sensor.commands.any { it.startsWith("02,a1,07,21") })
        assertTrue("streaming must be enabled", sensor.commands.any { it.startsWith("02,a1,07,1e") })
    }
}
