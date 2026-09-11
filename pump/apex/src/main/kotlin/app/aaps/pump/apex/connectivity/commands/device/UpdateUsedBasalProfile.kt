package app.aaps.pump.apex.connectivity.commands.device

import app.aaps.pump.apex.connectivity.ProtocolVersion
import app.aaps.pump.apex.interfaces.ApexDeviceInfo

/** Set basal profile [index] to be used now.
 *
 * Protocol ≥4.11: valueId=0x34, 16-byte payload [index, 0×15].
 * Protocol  4.10: valueId=0x04, 1-byte payload [index].
 * Verified against fw 4.12 HCI logs — 0x34 is the activate-profile command.
 *
 * * [index] - Basal profile index
 */
class UpdateUsedBasalProfile(
    info: ApexDeviceInfo,
    val index: Int,
    val proto411Plus: Boolean = true,
) : BaseValueCommand(info) {
    override val valueId get() = if (proto411Plus) 0x34 else 0x04
    override val isWrite = true

    override val additionalData: ByteArray
        get() = if (proto411Plus) {
            // 16-byte payload: first byte = profile index, rest zeroed (matches real app)
            ByteArray(16).also { it[0] = index.toByte() }
        } else {
            byteArrayOf(index.toByte())
        }

    override fun toString(): String = "UpdateUsedBasalProfile($index, proto411Plus=$proto411Plus)"
}
