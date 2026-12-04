package app.aaps.pump.aaruy.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * AARUY frame codec.
 *
 * Wire:
 * ```
 * 0x55 | uint16_le encryptedLen | AES-ECB-PKCS5( plaintext )
 * ```
 * Plaintext:
 * ```
 * uint16_le len (= payload.size + 5) | uint8 type | uint16_le opcode | uint16_le seq | payload
 * ```
 * The AES key is fixed in the vendor library (`Aaruyyiliao12345`); it is required to talk to the pump.
 */
object AaruyFrameCodec {

    const val MAGIC: Byte = 0x55

    private const val TRANSFORMATION = "AES/ECB/PKCS5Padding"
    private val KEY = "Aaruyyiliao12345".toByteArray(Charsets.US_ASCII)

    fun encode(type: Int, opcode: Int, seq: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val plaintext = ByteBuffer.allocate(7 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            .putShort((payload.size + 5).toShort())
            .put(type.toByte())
            .putShort(opcode.toShort())
            .putShort(seq.toShort())
            .put(payload)
            .array()
        val ciphertext = cipher(Cipher.ENCRYPT_MODE).doFinal(plaintext)
        return ByteBuffer.allocate(3 + ciphertext.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(MAGIC)
            .putShort(ciphertext.size.toShort())
            .put(ciphertext)
            .array()
    }

    /** Reads a full notification payload. Returns null if the frame is malformed. */
    fun decode(wire: ByteArray): AaruyFrame? {
        if (wire.size < 3 || wire[0] != MAGIC) return null
        val encryptedLen = (wire[1].toInt() and 0xFF) or ((wire[2].toInt() and 0xFF) shl 8)
        if (wire.size < 3 + encryptedLen) return null
        return try {
            val plaintext = cipher(Cipher.DECRYPT_MODE).doFinal(wire.copyOfRange(3, 3 + encryptedLen))
            if (plaintext.size < 7) return null
            val bb = ByteBuffer.wrap(plaintext).order(ByteOrder.LITTLE_ENDIAN)
            bb.short // len (= payload.size + 5), not needed after decryption
            AaruyFrame(
                type = bb.get().toInt() and 0xFF,
                opcode = bb.short.toInt(),
                seq = bb.short.toInt() and 0xFFFF,
                payload = plaintext.copyOfRange(7, plaintext.size)
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun cipher(mode: Int): Cipher =
        Cipher.getInstance(TRANSFORMATION).apply { init(mode, SecretKeySpec(KEY, "AES")) }
}

data class AaruyFrame(
    val type: Int,
    val opcode: Int,
    val seq: Int,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is AaruyFrame && type == other.type && opcode == other.opcode && seq == other.seq && payload.contentEquals(other.payload))

    override fun hashCode(): Int {
        var result = type
        result = 31 * result + opcode
        result = 31 * result + seq
        result = 31 * result + payload.contentHashCode()
        return result
    }
}
