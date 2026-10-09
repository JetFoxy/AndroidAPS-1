package app.aaps.pump.lumipod.manager

import java.security.MessageDigest

/**
 * The AES-256-GCM key protecting round 1 of the session handshake (see [LumipodSession]).
 *
 * It is not a shared constant: it is `SHA-256` over the pod serial number decoded one hex digit per
 * byte (serial `"D0067D"` -> bytes `0D 00 00 06 07 0D`). Recovered by hooking `mbedtls_gcm_setkey` in
 * the official app. Only one serial has ever been checked against a real pump, so a pod with a
 * different serial format is unverified.
 */
object LumipodStage1Key {

    /** Scan names look like `"Equil - D0067D"`; the user may also type the bare serial. */
    fun serialFromDeviceName(name: String): String = name.trim().substringAfterLast(' ')

    fun forSerial(serial: String): ByteArray {
        val nibbles = serial.uppercase().map { c ->
            requireNotNull(c.digitToIntOrNull(16)) { "Pod serial must be hexadecimal, got '$serial'" }.toByte()
        }.toByteArray()
        require(nibbles.isNotEmpty()) { "Pod serial is empty" }
        return MessageDigest.getInstance("SHA-256").digest(nibbles)
    }

    fun forDeviceName(name: String): ByteArray = forSerial(serialFromDeviceName(name))
}
