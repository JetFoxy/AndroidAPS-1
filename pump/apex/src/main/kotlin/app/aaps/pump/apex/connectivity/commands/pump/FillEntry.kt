package app.aaps.pump.apex.connectivity.commands.pump

import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import app.aaps.pump.apex.utils.getDateTime
import app.aaps.pump.apex.utils.getUnsignedShort
import app.aaps.pump.apex.utils.validateDateTime
import org.joda.time.DateTime

/**
 * Cannula-fill / reservoir-load history entry.
 *
 * Wire layout verified via live BLE capture (2026-08-01, fw 4.12): objectData =
 * [0]=echo(0x04) [1]=index [2-7]=date [8-9]=amount, LE u16, x0.025U
 * [10-11]=kind, LE u16 (0=cannula/tubing fill, 1=reservoir load). Cross-validated against
 * reported real amounts, including an exact 130.225U reservoir load (5209 raw).
 */
class FillEntry(
    val command: PumpCommand,
    val info: ApexDeviceInfo,
): PumpObjectModel() {
    /** Fill entry index */
    val index get() = command.objectData[1].toUByte().toInt()

    /** Fill date */
    val dateTime: DateTime get() = getDateTime(command.objectData, 2, info)

    /** Amount in units */
    val amount get() = getUnsignedShort(command.objectData, 8) * 0.025

    /** true = reservoir was (re)loaded with insulin; false = cannula/tubing was primed */
    val isReservoirLoad get() = getUnsignedShort(command.objectData, 10) == 1

    override fun validate(): String? {
        if (!validateDateTime(command.objectData, 2, info)) return "invalid datetime"
        return null
    }
}
