package app.aaps.pump.apex.connectivity.commands.pump

import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import app.aaps.pump.apex.utils.getDateTime
import app.aaps.pump.apex.utils.getUnsignedShort
import app.aaps.pump.apex.utils.validateDateTime
import org.joda.time.DateTime

/**
 * Cannula-fill / reservoir-load history entry.
 *
 * Wire layout verified via live BLE capture (2026-08-01, fw 4.12) and re-verified against 304
 * raw frames from two pumps (APEX32310158 fw 6.28, APEX32310339 fw 6.27) in field logs of
 * 2026-08-18..26: objectData =
 * [0]=echo(0x04) [1]=index [2-7]=date [8-9]=amount, LE u16, x0.025U
 * [10]=kind (0=cannula/tubing fill, 1=reservoir load) [11]=reserved, 0 in every observed frame.
 *
 * `kind` is a single byte, per the vendor app's own `FillRCDdata` layout - reading it as a LE
 * u16 across [10-11] happened to work only because [11] is always 0; a non-zero [11] would
 * silently reclassify a reservoir load as a cannula fill.
 *
 * The `amount` field's exact meaning is NOT settled: on 2026-08-26 a record reported 143.175U
 * while StatusV1 read the reservoir at 158.975U 39 min later, and several records that clearly
 * correspond to full set changes carry 0.0-3.5U. It is logged for diagnostics only and no
 * behaviour depends on it - do not treat it as "units loaded" without a fresh capture.
 */
class FillEntry(
    val command: PumpCommand,
    val info: ApexDeviceInfo,
): PumpObjectModel() {
    /** Fill entry index */
    val index get() = command.objectData[1].toUByte().toInt()

    /** Fill date */
    val dateTime: DateTime get() = getDateTime(command.objectData, 2, info)

    /** Amount in units. Diagnostic only - see the class KDoc, the semantics are unverified. */
    val amount get() = getUnsignedShort(command.objectData, 8) * 0.025

    /** true = reservoir was (re)loaded with insulin; false = cannula/tubing was primed */
    val isReservoirLoad get() = command.objectData[10].toUByte().toInt() == 1

    override fun validate(): String? {
        // A short frame would make every accessor below throw on the BLE callback thread.
        if (command.objectData.size < RECORD_SIZE) return "truncated"
        // Unused ring-buffer slot: the pump pads with all-0x00 or all-0xFF. Without this the
        // date check below fails and ApexService raises an URGENT "send log to developers"
        // notification for what is simply an empty slot (BolusEntry has the same guard).
        if (isEmptySlot()) return "empty_slot"
        if (!validateDateTime(command.objectData, 2, info)) return "invalid datetime"
        return null
    }

    private fun isEmptySlot(): Boolean {
        val body = command.objectData.copyOfRange(2, RECORD_SIZE)
        return body.all { it.toInt() == 0x00 } || body.all { it.toUByte().toInt() == 0xFF }
    }

    companion object {

        /** [0]=echo [1]=index [2-7]=date [8-9]=amount [10]=kind [11]=reserved */
        const val RECORD_SIZE = 12
    }
}
