package app.aaps.pump.apex.connectivity.commands.device

import app.aaps.pump.apex.connectivity.ProtocolVersion
import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import app.aaps.pump.apex.utils.decToHexAsDecByte
import org.joda.time.DateTime

/** Update system date and time.
 * Sent after every connection and every N pump heartbeats.
 *
 * Payload format: [YY:1][MM:1][DD:1][HH:1][mm:1][ss:1]
 * where YY = year % 100 (last 2 digits), rest are standard calendar fields.
 *
 * Pre-4.11 firmware encodes these fields the same hex-digits-as-decimal-digits way as
 * BolusEntry/StatusV1 timestamps do on read (see DataUtils.getDateTime/hexAsDecToDec) -
 * e.g. day 29 is sent as the byte 0x29, not decimal 29 (0x1D). Sending plain decimal to a
 * pre-4.11 pump gets misread as that encoding (0x1D -> BCD "23"), corrupting the pump's own
 * clock on every sync instead of fixing it (log 1785343791190: year/day silently drifted to
 * 2020-07-23 on a proto 4.9 pump after repeated connects).
 *
 * TODO: Verify exact format with HCI capture from fw 6.29+ pump.
 * Firmware 1.1 (proto 4.12) returns Invalid - may indicate format mismatch.
 *
 * * [dateTime] - new date and time.
 */
class SyncDateTime(
    info: ApexDeviceInfo,
    val dateTime: DateTime,
) : BaseValueCommand(info) {
    override val valueId = 0x31
    override val isWrite = true

    private val useHexAsDecEncoding = info.version?.atleastProto(ProtocolVersion.PROTO_4_11) != true

    private fun Int.encode(): Byte = if (useHexAsDecEncoding) decToHexAsDecByte() else toByte()

    override val additionalData: ByteArray
        get() = byteArrayOf(
            (dateTime.year % 100).encode(),
            dateTime.monthOfYear.encode(),
            dateTime.dayOfMonth.encode(),
            dateTime.hourOfDay.encode(),
            dateTime.minuteOfHour.encode(),
            dateTime.secondOfMinute.encode()
        )

    override fun toString(): String = "SyncDateTime($dateTime)"
}
