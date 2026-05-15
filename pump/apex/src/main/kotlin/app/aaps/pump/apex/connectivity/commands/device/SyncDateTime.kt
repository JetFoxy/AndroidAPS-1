package app.aaps.pump.apex.connectivity.commands.device

import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import org.joda.time.DateTime

/** Update system date and time.
 * Sent after every connection and every N pump heartbeats.
 *
 * Payload format: [YY:1][MM:1][DD:1][HH:1][mm:1][ss:1]
 * where YY = year % 100 (last 2 digits), rest are standard calendar fields.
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

    override val additionalData: ByteArray
        get() = byteArrayOf(
            (dateTime.year % 100).toByte(),
            dateTime.monthOfYear.toByte(),
            dateTime.dayOfMonth.toByte(),
            dateTime.hourOfDay.toByte(),
            dateTime.minuteOfHour.toByte(),
            dateTime.secondOfMinute.toByte()
        )

    override fun toString(): String = "SyncDateTime($dateTime)"
}
