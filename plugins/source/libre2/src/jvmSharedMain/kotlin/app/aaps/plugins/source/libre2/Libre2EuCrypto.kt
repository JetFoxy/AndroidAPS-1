// Derived from JugglucoNG libre2_imp/processing/eu_crypto.hpp
// (GPL-3.0-or-later, (C) 2021 Jaap Korthals Altes).
// Legacy Libre NFC and BLE cipher; prior public implementations: ivalkou/LibreTools and DiaBLE.
package app.aaps.plugins.source.libre2

import app.aaps.plugins.source.libre2.Libre2PersistentState.readU16
import app.aaps.plugins.source.libre2.Libre2PersistentState.stateCrc
import app.aaps.plugins.source.libre2.Libre2PersistentState.writeU16

internal object Libre2EuCrypto {
    enum class NfcCipher { LIBRE2, LIBRE_US_14DAY }

    class DecryptedFram(val valid: Boolean, val bytes: ByteArray)

    class DecryptedBle(val valid: Boolean, val bytes: ByteArray)

    fun classicBlePatch(info: ByteArray): Boolean =
        info.size == 6 && Libre2PatchProfile.securityGeneration(info[2].toInt() and 0xff) == 1

    private fun shift(v: Int): Int =
        (v ushr 2) xor (if (v and 1 != 0) 0x6860 else 0) xor (if (v and 2 != 0) 0xa0c5 else 0)

    fun round(v: IntArray): IntArray {
        val r = IntArray(8)
        for (i in 0 until 4) {
            r[i] = shift(if (i != 0) r[i - 1] else v[0]) xor v[3 - i]
        }
        r[4] = shift(r[3])
        for (i in 5 until 8) r[i] = shift(r[i - 1] xor r[i - 5])
        return intArrayOf(
            r[3] xor r[7], r[2] xor r[6], r[1] xor r[5], r[0] xor r[4],
        ).map { it and 0xffff }.toIntArray()
    }

    fun seed(uid: ByteArray, x: Int, y: Int): IntArray = intArrayOf(
        (readU16(uid, 4) + x + y) and 0xffff,
        readU16(uid, 2),
        (readU16(uid, 0) + 2 * x) and 0xffff,
        0x241a xor 0x14c6,
    )

    fun seed4(uid: ByteArray, v: IntArray): IntArray = intArrayOf(
        (readU16(uid, 4) + v[0]) and 0xffff,
        (readU16(uid, 2) + v[1]) and 0xffff,
        (readU16(uid, 0) + v[2]) and 0xffff,
        (v[3] + 0x14c6) and 0xffff,
    )

    fun wordBytes(words: IntArray): ByteArray {
        val out = ByteArray(8)
        for (i in 0 until 4) writeU16(out, 2 * i, words[i] and 0xffff)
        return out
    }

    fun commandSignature(uid: ByteArray, command: Int, argument: Int): ByteArray {
        val w = round(seed(uid, command and 0xffff, argument and 0xffff))
        val out = ByteArray(4)
        writeU16(out, 0, (w[0] xor 0x4163) and 0xffff)
        writeU16(out, 2, (w[1] xor 0x4344) and 0xffff)
        return out
    }

    /**
     * The US scan-only sensor uses the same transform with a fixed header and footer key and the
     * unmodified patch word for the measurement blocks.
     */
    fun cryptNfc(uid: ByteArray, info: ByteArray, input: ByteArray, cipher: NfcCipher = NfcCipher.LIBRE2): ByteArray {
        require(uid.size == 8 && info.size == 6 && input.size == 344)
        val out = ByteArray(344)
        val us14day = cipher == NfcCipher.LIBRE_US_14DAY
        val patchWord = readU16(info, 4)
        val bodyArgument = if (us14day) patchWord else patchWord xor 0x44
        for (block in 0 until 43) {
            val argument = if (us14day && (block < 3 || block >= 40)) 0xcadc else bodyArgument
            val key = wordBytes(round(seed(uid, block, argument)))
            for (j in 0 until 8) out[8 * block + j] = (input[8 * block + j].toInt() xor key[j].toInt()).toByte()
        }
        return out
    }

    fun decryptNfcEu(uid: ByteArray, info: ByteArray, input: ByteArray): DecryptedFram {
        if (!Libre2PatchProfile.classicPayloadCipher(info[2].toInt() and 0xff)) return DecryptedFram(false, ByteArray(344))
        val bytes = cryptNfc(uid, info, input)
        val p = Libre2NfcPayloadCodec.decode(bytes)
        return DecryptedFram(p.checksumsValid && p.pointersValid, bytes)
    }

    fun activationPayloadEu(uid: ByteArray): ByteArray {
        val signature = commandSignature(uid, 0x1b, 0x1b6a)
        return byteArrayOf(0x1b) + signature
    }

    fun enableStreamingPayloadEu(uid: ByteArray, info: ByteArray, unlockCode: Long): ByteArray {
        val out = ByteArray(9)
        out[0] = 0x1e
        writeU16(out, 1, (unlockCode and 0xffff).toInt())
        writeU16(out, 3, ((unlockCode ushr 16) and 0xffff).toInt())
        val signature = commandSignature(uid, 0x1e, (unlockCode and 0xffff).toInt() xor readU16(info, 4))
        signature.copyInto(out, 5)
        return out
    }

    fun streamingUnlockPayloadEu(uid: ByteArray, info: ByteArray, unlockCode: Long, unlockCount: Long): ByteArray {
        val activation = commandSignature(uid, 0x1b, 0x1b6a)
        val enable = commandSignature(uid, 0x1e, (unlockCode and 0xffff).toInt() xor readU16(info, 4))
        val out = ByteArray(12)
        // Native 0x1a7f84 narrows the connection counter to uint16 first.
        val time = unlockCode + (unlockCount and 0xffff)
        writeU16(out, 0, (time and 0xffff).toInt())
        writeU16(out, 2, ((time ushr 16) and 0xffff).toInt())
        val intermediate = wordBytes(
            round(
                seed4(
                    uid,
                    intArrayOf(
                        readU16(enable, 0) xor ((time ushr 16) and 0xffff).toInt(),
                        readU16(activation, 0),
                        readU16(enable, 2) xor (time and 0xffff).toInt(),
                        readU16(activation, 2),
                    ),
                )
            )
        )
        val a = byteArrayOf(
            0xc1.toByte(), 0xc4.toByte(), 0xc3.toByte(), 0xc0.toByte(), 0xd4.toByte(), 0xe1.toByte(), 0xe7.toByte(), 0xba.toByte(),
            intermediate[0], intermediate[1],
        )
        val b = byteArrayOf(activation[0], activation[1], activation[2], activation[3], enable[0], enable[1])
        val c = byteArrayOf(enable[2], enable[3], out[0], out[1], out[2], out[3])
        val checksums = intArrayOf(stateCrc(a), stateCrc(intermediate, 2, 6), stateCrc(b), stateCrc(c))
        val response = wordBytes(round(seed4(uid, checksums)))
        response.copyInto(out, 4)
        return out
    }

    fun bleKey(uid: ByteArray, nonce: Int): ByteArray {
        val signature = commandSignature(uid, 0x1b, 0x1b6a)
        val x = (readU16(signature, 0) xor readU16(signature, 2)) or 0x63
        var words = round(seed(uid, x, nonce xor 0x63))
        val out = ByteArray(64)
        for (block in 0 until 8) {
            wordBytes(words).copyInto(out, 8 * block)
            words = round(words)
        }
        return out
    }

    fun decryptBleEu(uid: ByteArray, packet: ByteArray): DecryptedBle {
        require(packet.size == 46)
        val key = bleKey(uid, readU16(packet, 0))
        val out = ByteArray(44)
        for (i in 0 until 44) out[i] = (packet[i + 2].toInt() xor key[i].toInt()).toByte()
        return DecryptedBle(stateCrc(out, 0, 42) == readU16(out, 42), out)
    }

    fun encryptBleEu(uid: ByteArray, plain: ByteArray, nonce: Int): ByteArray {
        require(plain.size == 44)
        val out = ByteArray(46)
        writeU16(out, 0, nonce)
        val key = bleKey(uid, nonce)
        for (i in 0 until 44) out[i + 2] = (plain[i].toInt() xor key[i].toInt()).toByte()
        return out
    }
}
