package app.aaps.pump.lumipod.manager

/**
 * Re-decodes the battery/reservoir pair `EquilManager.decodeData` writes into `equilState.battery`
 * and `equilState.currentInsulin` from the live BLE advertisement.
 *
 * ### What was broken
 *
 * `EquilManager.decodeData` is shared with `pump/equil` and reads both fields as flat 8-bit bytes
 * (`data[17] and 0xff`, `data[18] and 0xff`) — never independently verified against a real Lumipod
 * advertisement. Field report 2026-09-03: a physically-full pod showed `battery=215` (impossible,
 * outside 0..100) and `currentInsulin=24` on a pod that should hold far more.
 *
 * Disassembly of the official app's native parser (`PumpHistoryParser::parse` in
 * `libblecomm-lib.so`, via `nm -D` + `objdump` — no live capture needed, same technique as
 * `CmdEventConfirmSet`'s wire format) shows these two bytes are not independent: the reservoir is a
 * **9-bit** field, and its top bit is stolen from the byte our shared code calls "battery":
 *
 * ```
 * w8  = (byte6 & 0x80) >> 7        // byte6 = data[17], the byte decodeData calls "battery"
 * w9  = byte6 & 0x7F               // -> the *actual* battery field, 7 bits, 0..127
 * w10 = byte7 | (w8 << 8)          // byte7 = data[18]; -> the *actual* reservoir field, 9 bits, 0..511
 * ```
 *
 * Verified against two independent data points, both exact:
 * - Today: raw battery=215 (0xD7, top bit set), raw insulin=24. `215 and 0x7F` = 87 (plausible %);
 *   `24 + 256` = 280 U (plausible full-pod capacity).
 * - 2026-08-30 (memory): a 282 U fill read back raw insulin=26. `282 - 256` = 26, so the top bit of
 *   that capture's raw battery byte must also have been set — the same formula, a different sample,
 *   still exact. This was previously (wrongly) attributed to an 8-bit wraparound at 256; it is
 *   actually this driver dropping the 9th bit, not the wire format capping at 255.
 *
 * Deliberately does not touch `pump/equil`: nothing here says Equil's own hardware packs these two
 * fields the same way, and `EquilManager.decodeData` already works for that driver. This is a
 * Lumipod-only re-interpretation of values equil's shared code already wrote, one step downstream —
 * same boundary [LumipodReservoirFilter] draws around `pump/equil`.
 */
object LumipodStatusCodec {

    /** The true battery percentage: the low 7 bits of `equilState.battery`. */
    fun decodeBattery(rawBattery: Int): Int = rawBattery and 0x7F

    /**
     * The true reservoir reading in units: `equilState.currentInsulin`'s 8 bits plus the 9th bit
     * borrowed from `equilState.battery`'s top bit.
     */
    fun decodeReservoir(rawBattery: Int, rawInsulin: Int): Int = rawInsulin + ((rawBattery and 0x80) shl 1)
}
