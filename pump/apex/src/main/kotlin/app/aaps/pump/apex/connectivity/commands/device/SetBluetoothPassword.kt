package app.aaps.pump.apex.connectivity.commands.device

import app.aaps.pump.apex.connectivity.PasswordAuth
import app.aaps.pump.apex.interfaces.ApexDeviceInfo

/**
 * Replace the pump's Bluetooth password (`35/A1/35`).
 *
 * The six-byte payload spells out the new password **plus 65536**, one decimal digit per byte —
 * see [PasswordAuth.encodeNewPasswordPayload], which is where that arithmetic and its range check
 * live. After the pump accepts this, it displays the new password as `B/P` on its own status
 * screen, and every subsequent connection must authorise with it.
 *
 * **Handle with care.** [valueId] sits in a dense neighbourhood of control opcodes, and its
 * neighbour `0x32` ([UpdateSettingsV1]) rewrites the entire settings block — including the maximum
 * bolus and the maximum basal rate. `0x34` writes the active basal profile. An off-by-one here is
 * not a failed command, it is a silently changed pump. The value below is fixed by
 * `PROTOCOL.md`'s two captured password changes and must not be "tidied".
 */
class SetBluetoothPassword private constructor(
    info: ApexDeviceInfo,
    private val newPin: String?,
) : BaseValueCommand(info) {

    companion object {

        /** Set [newPin] as the pump's password. Must be [PasswordAuth.isSettablePin]. */
        fun set(info: ApexDeviceInfo, newPin: String) = SetBluetoothPassword(info, newPin)

        /**
         * Switch the pump's authorisation off entirely — see [PasswordAuth.encodeDisablePayload].
         * A named factory rather than a nullable argument, so no call site can disable the pump's
         * password by accidentally passing null.
         */
        fun disable(info: ApexDeviceInfo) = SetBluetoothPassword(info, null)
    }

    override val valueId = 0x35
    override val isWrite = true

    override val additionalData: ByteArray
        get() = newPin?.let { PasswordAuth.encodeNewPasswordPayload(it) }
            ?: PasswordAuth.encodeDisablePayload()

    // Deliberately does not print the PIN: this string reaches the log on every send.
    override fun toString(): String =
        if (newPin == null) "SetBluetoothPassword(disable)" else "SetBluetoothPassword(newPin = ******)"
}
