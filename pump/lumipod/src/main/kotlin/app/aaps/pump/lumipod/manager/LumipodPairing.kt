package app.aaps.pump.lumipod.manager

/**
 * Lumipod 3-stage pairing state machine.
 *
 * Reverse-engineered from libblecomm-lib.so (ARM64).
 * The pump (not the app) generates the 32-byte deviceId and 32-byte password.
 *
 * Stage 1: App sends empty request on port 0x0D (subcmd 7/8).
 * Stage 2: Pump replies with ≥64 bytes; app validates bytes 0x20..0x3F non-zero,
 *          extracts deviceId (32 bytes at offset 0x20) and password (last 32 bytes).
 * Stage 3: App sends bond request on port 0x0F (subcmd 9).
 *
 * See LUMIPOD_PROTOCOL_COMPARISON.md §19.2 for full byte-level spec.
 */
class LumipodPairing {

    enum class Stage {
        /** Before any BLE traffic. */
        INIT,
        /** Stage-1 request sent; awaiting pump response. */
        AWAITING_STAGE2,
        /** Stage-2 response received; ready to bond. */
        AWAITING_STAGE3,
        /** Bond confirmed; security context active. */
        BONDED
    }

    var currentStage: Stage = Stage.INIT
        private set

    /** 32-byte device identifier negotiated during stage 2. */
    var deviceId: ByteArray? = null
        private set

    /** 32-byte session password negotiated during stage 2. */
    var password: ByteArray? = null
        private set

    /**
     * Build the inner packet bytes for stage 1.
     *
     * The caller (e.g. [CmdPairLumipod]) must wrap these bytes in AES-GCM
     * encryption and BLE 16-byte framing via [EquilPacketCodec].
     *
     * @return 2-byte inner packet: `[port=0x0D, subcmd=0x07]`
     */
    fun buildStage1Request(): ByteArray {
        check(currentStage == Stage.INIT) { "Pairing must start from INIT stage, current=$currentStage" }
        currentStage = Stage.AWAITING_STAGE2
        return byteArrayOf(PORT_PAIR_REQUEST, SUBCMD_PAIR)
    }

    /**
     * Process the decrypted stage-2 response from the pump.
     *
     * @param data decrypted inner payload (plaintext after AES-GCM decryption).
     *             Must be **≥ 64 bytes**.
     * @throws IllegalArgumentException if validation fails (size too small or
     *         bytes 0x20..0x3F are all zero).
     */
    fun handleStage2Response(data: ByteArray) {
        check(currentStage == Stage.AWAITING_STAGE2) {
            "Unexpected stage-2 response in stage $currentStage"
        }
        require(data.size >= MIN_STAGE2_LENGTH) {
            "Stage-2 response must be ≥ $MIN_STAGE2_LENGTH bytes, got ${data.size}"
        }

        // Native check: bytes 0x20..0x3F must contain at least one non-zero byte.
        val challenge = data.copyOfRange(OFFSET_DEVICE_ID, OFFSET_DEVICE_ID + PAIR_DATA_LENGTH)
        require(challenge.any { it != 0x00.toByte() }) {
            "Stage-2 response bytes 0x20..0x3F are all zero — pump rejected pair request"
        }

        deviceId = data.copyOfRange(OFFSET_DEVICE_ID, OFFSET_DEVICE_ID + PAIR_DATA_LENGTH)
        password = data.copyOfRange(data.size - PAIR_DATA_LENGTH, data.size)
        currentStage = Stage.AWAITING_STAGE3
    }

    /**
     * Build the inner packet bytes for stage 3 (bond request).
     *
     * @return 2-byte inner packet: `[port=0x0F, subcmd=0x09]`
     */
    fun buildStage3Request(): ByteArray {
        check(currentStage == Stage.AWAITING_STAGE3) {
            "Bond request requires AWAITING_STAGE3, current=$currentStage"
        }
        currentStage = Stage.BONDED
        return byteArrayOf(PORT_BOND, SUBCMD_BOND)
    }

    /** Returns `true` once all three stages completed successfully. */
    fun isBonded(): Boolean = currentStage == Stage.BONDED

    companion object {
        const val PORT_PAIR_REQUEST: Byte = 0x0D
        const val PORT_PAIR_RESPONSE: Byte = 0x0E
        const val PORT_BOND: Byte = 0x0F
        const val SUBCMD_PAIR: Byte = 0x07
        const val SUBCMD_BOND: Byte = 0x09
        const val PAIR_DATA_LENGTH: Int = 32
        const val OFFSET_DEVICE_ID: Int = 0x20
        const val MIN_STAGE2_LENGTH: Int = 64 // 32 (deviceId) + 32 (password)
    }
}
