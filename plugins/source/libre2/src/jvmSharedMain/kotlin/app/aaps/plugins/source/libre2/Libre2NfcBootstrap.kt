// NFC provisioning adapted from JugglucoNG AlgNfcV/Gen2 (GPL-3.0-or-later, (C) 2021 Jaap
// Korthals Altes) and from the Libre 2 driver of the customaaps fork. Untested against a sensor.
package app.aaps.plugins.source.libre2

import java.io.IOException

/** What a successful bootstrap leaves behind. */
internal class Libre2Provisioned(
    val uid: ByteArray,
    val patchInfo: ByteArray,
    /** Enable-streaming record for Gen2; empty for the first generation. */
    val auth: ByteArray,
    val generation2: Boolean,
    /** Sensor time at enable-streaming, in seconds since 2010-01-01; first generation unlock only. */
    val enabledAtSeconds: Long,
    /** Sensor start in the algorithm's seconds since 2010-01-01; 0 when unknown. */
    val sensorStartSeconds: Long,
    val address: String,
    val state: ByteArray,
)

/**
 * One-time NFC work for a sensor: read its identity, activate it when asked, read the FRAM once to
 * build the numeric state, then enable BLE streaming and take the login record and address.
 *
 * This is bootstrap only. The driver has no NFC reading path; glucose comes from BLE frames.
 */
internal class Libre2NfcBootstrap(
    private val nfc: Libre2NfcTransceiver,
    private val random: (ByteArray) -> Unit,
) {
    private fun command(request: ByteArray, minimum: Int = 0): ByteArray {
        val response = nfc.transceive(request)
            ?: throw IOException("Libre2 NFC command returned nothing")
        if (response.isEmpty() || response[0].toInt() and 1 != 0) {
            val opcode = if (request.size > 3) " 0x${request[3].toString(16)}" else ""
            throw IOException("Libre2 rejected NFC command$opcode")
        }
        val payload = response.copyOfRange(1, response.size)
        if (payload.size < minimum) throw IOException("Libre2 NFC response was too short")
        return payload
    }

    fun provision(uid: ByteArray, activate: Boolean, nowSeconds: Long): Libre2Provisioned {
        if (uid.size != 8 || (uid[6].toInt() and 0xff) != 7 || (uid[7].toInt() and 0xff) != 0xe0) {
            throw IOException("Not an Abbott ISO 15693 sensor")
        }
        val patchInfo = command(byteArrayOf(2, 0xa1.toByte(), 7), 6).copyOf(6)
        // Generation 0 (US scan-only Libre 1 patches, type 0x03..0x0f) has no Bluetooth at all:
        // the sensor's FRAM carries an inner cipher, but the driver has no NFC reading path.
        val generation2 = when (Libre2PatchProfile.securityGeneration(patchInfo[2].toInt() and 0xff)) {
            2 -> true
            1 -> false
            else -> throw IOException("This Libre sensor has no Bluetooth streaming")
        }
        val gen2 = if (generation2) Libre2Gen2Nfc(nfc, random) else null

        if (activate) {
            if (gen2 != null) {
                if (!gen2.activate(uid)) throw IOException("Libre2 activation failed: ${gen2.lastFailure}")
            } else {
                // Upstream composes `02 <activationCommand> 07` + payload (AlgNfcV.activate).
                val activation = Libre2PatchProfile.patchMetadata(patchInfo)?.activationCommand ?: 0xa1
                command(byteArrayOf(2, activation.toByte(), 7) + Libre2EuCrypto.activationPayloadEu(uid))
            }
        }

        val fram = if (gen2 != null) {
            gen2.readFram(uid, 0, FRAM_BYTES) ?: throw IOException("Libre2 FRAM read failed: ${gen2.lastFailure}")
        } else {
            Libre2EuCrypto.decryptNfcEu(uid, patchInfo, readFramRaw()).takeIf { it.valid }?.bytes
                ?: throw IOException("Libre2 FRAM decryption failed")
        }

        // The state's wear length is the patch's, as in upstream initialize_sensor_eu.
        val options = Libre2Activation.ActivationOptions()
        options.wearMinutes = Libre2PatchProfile.patchMetadata(patchInfo)?.wearMinutes ?: Libre2PatchProfile.LIBRE_WEAR_MINUTES
        // Everything the driver stores is in the algorithm's epoch (seconds since 2010-01-01),
        // the same clock the BLE path uses for its frames. Unix time only comes in here.
        val sensorSeconds = nowSeconds - Libre2Gen1Crypto.EPOCH_OFFSET_SECONDS
        val initial = Libre2Activation.makeInitialStateEu(fram, options)
        if (!initial.accepted) throw IOException("Libre2 FRAM does not hold a readable payload")
        val start = Libre2Activation.estimateActivationStartEu(fram, sensorSeconds)
        val activated = Libre2Activation.activationCompleteEu(
            initial.state, Libre2Activation.activationDayFromStart(start), start,
        )
        if (!activated.accepted) throw IOException("Libre2 sensor state could not be initialized")

        return if (gen2 != null) {
            val grant = gen2.enableStreaming(uid)
                ?: throw IOException("Libre2 enable streaming failed: ${gen2.lastFailure}")
            Libre2Provisioned(
                uid = uid.copyOf(),
                patchInfo = patchInfo,
                auth = grant.provisioning.toBytes(),
                generation2 = true,
                enabledAtSeconds = sensorSeconds,
                sensorStartSeconds = start,
                address = mac(grant.bleAddress),
                state = activated.state,
            )
        } else {
            val payload = Libre2EuCrypto.enableStreamingPayloadEu(uid, patchInfo, sensorSeconds)
            val address = command(byteArrayOf(2, 0xa1.toByte(), 7) + payload, 6)
            Libre2Provisioned(
                uid = uid.copyOf(),
                patchInfo = patchInfo,
                auth = ByteArray(0),
                generation2 = false,
                enabledAtSeconds = sensorSeconds,
                sensorStartSeconds = start,
                address = mac(address),
                state = activated.state,
            )
        }
    }

    /** The first generation keeps the FRAM in clear; the legacy cipher is applied afterwards. */
    private fun readFramRaw(): ByteArray {
        val frame = ByteArray(FRAM_BYTES)
        var block = 0
        while (block < FRAM_BLOCKS) {
            val count = minOf(3, FRAM_BLOCKS - block)
            val data = command(byteArrayOf(2, 35, block.toByte(), (count - 1).toByte()), count * 8)
            data.copyInto(frame, block * 8, 0, count * 8)
            block += count
        }
        return frame
    }

    companion object {
        private const val FRAM_BLOCKS = 43
        private const val FRAM_BYTES = 344

        fun mac(bytes: ByteArray): String {
            require(bytes.size == 6)
            return bytes.reversed().joinToString(":") { "%02X".format(it.toInt() and 0xff) }
        }
    }
}
