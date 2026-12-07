package app.aaps.plugins.source.libre2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Bootstrap against a scripted first-generation sensor: the frame is the module's synthetic
 * fixture (invented values, no capture) and the sensor simply re-encrypts it with the legacy cipher.
 */
class Libre2NfcBootstrapTest {

    private val uid = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 0xe0.toByte())
    private val patchInfo = byteArrayOf(0, 0, 0x35, 1, 0x44, 0x02)
    private val address = byteArrayOf(6, 5, 4, 3, 2, 1)

    private fun fram(): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("fram-synthetic-1.hex")!!
            .bufferedReader().readText().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private class ScriptedSensor(
        private val patchInfo: ByteArray,
        private val encryptedFram: ByteArray,
        private val address: ByteArray,
    ) : Libre2NfcTransceiver {
        val commands = mutableListOf<String>()

        override fun transceive(command: ByteArray): ByteArray? {
            commands += command.joinToString(",") { "%02x".format(it.toInt() and 0xff) }
            return when {
                command.size == 3 && command[1].toInt() and 0xff == 0xa1 -> ok(patchInfo)
                command.size == 8 && command[0].toInt() == 2 && (command[1].toInt() and 0xff) == 0xa1 &&
                    command[3].toInt() == 0x1b -> ok(ByteArray(0))
                command.size == 4 && command[0].toInt() == 2 && command[1].toInt() == 35 -> {
                    val block = command[2].toInt() and 0xff
                    val count = (command[3].toInt() and 0xff) + 1
                    ok(encryptedFram.copyOfRange(block * 8, (block + count) * 8))
                }
                command.size == 12 -> ok(address)
                else -> throw IOException("unexpected command ${commands.last()}")
            }
        }

        private fun ok(payload: ByteArray) = byteArrayOf(0) + payload
    }

    @Test
    fun `first generation sensor is provisioned and its state is valid`() {
        val plain = fram()
        val encrypted = Libre2EuCrypto.cryptNfc(uid, patchInfo, plain)
        val sensor = ScriptedSensor(patchInfo, encrypted, address)

        val result = Libre2NfcBootstrap(sensor, { it.fill(7) })
            .provision(uid, activate = true, nowSeconds = 1_800_000_000L)

        assertFalse(result.generation2)
        assertEquals("01:02:03:04:05:06", result.address)
        assertEquals(0, result.auth.size)
        assertTrue(Libre2PersistentState.validState(result.state))
        // The state's start time is in the algorithm epoch, not Unix seconds, or BLE frames
        // would look past the end of wear.
        assertTrue(
            "sensor start must be algorithm seconds",
            Libre2PersistentState.readU32(result.state, Libre2PersistentState.STATE_HEADER_SIZE) < 1_000_000_000,
        )
        assertTrue(sensor.commands.first().startsWith("02,a1,07"))
        assertTrue("activation must be sent", sensor.commands.any { it.startsWith("02,a1,07,1b,") })
    }

    @Test
    fun `a foreign tag is refused before any command`() {
        val sensor = ScriptedSensor(patchInfo, ByteArray(344), address)
        val notAbbott = byteArrayOf(1, 2, 3, 4, 5, 6, 8, 0xe0.toByte())
        val error = runCatching {
            Libre2NfcBootstrap(sensor, { it.fill(7) })
                .provision(notAbbott, activate = false, nowSeconds = 1_800_000_000L)
        }.exceptionOrNull()
        assertTrue(error is IOException)
        assertTrue(sensor.commands.isEmpty())
    }

    @Test
    fun `mac formatting reverses the sensor bytes`() {
        assertEquals("01:02:03:04:05:06", Libre2NfcBootstrap.mac(address))
    }
}
