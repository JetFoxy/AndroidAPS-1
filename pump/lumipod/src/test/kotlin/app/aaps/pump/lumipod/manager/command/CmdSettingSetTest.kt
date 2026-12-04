package app.aaps.pump.lumipod.manager.command

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Guards the low-insulin threshold field offset against the real wire bytes (PLAN P.1).
 *
 * Every vector here is a literal frame from `captures/frida_alarm2_260830_050354.log`, a live Frida
 * capture of the **official app** in which the operator changed the threshold four times
 * (20 -> 35 -> 30 -> 35 U). `[8:10]` was the only field that moved, and the pump echoed each value
 * back on the next `02 05`. Before P.1 the driver wrote bytes 4-5 instead, which is the low half of
 * `autoCloseTime` — so the threshold never reached the pump and a 12 h timer got clobbered.
 */
class CmdSettingSetTest {

    private fun hex(s: String): ByteArray =
        ByteArray(s.length / 2) { ((s[it * 2].digitToInt(16) shl 4) or s[it * 2 + 1].digitToInt(16)).toByte() }

    private fun le16(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xff) or ((b[offset + 1].toInt() and 0xff) shl 8)

    private fun le32(b: ByteArray, offset: Int): Long =
        (b[offset].toLong() and 0xff) or ((b[offset + 1].toLong() and 0xff) shl 8) or
            ((b[offset + 2].toLong() and 0xff) shl 16) or ((b[offset + 3].toLong() and 0xff) shl 24)

    /** `05 05` response captured at 02:06:41 UTC, threshold standing at 20 U. */
    private val capturedGet20U = hex("00000000c0a80000800c1000c306080010034006")

    @Test
    fun `threshold lands at byte 8, matching the captured official-app write`() {
        // 02:10:17 UTC: operator moved 20 U -> 35 U. Only [8:10] changed, 800c -> e015.
        val updated = CmdSettingSet.withLowInsulinThreshold(capturedGet20U, 35)

        assertArrayEquals(hex("00000000c0a80000e0151000c306080010034006"), updated)
        assertEquals(35 * 160, le16(updated, 8))
    }

    @Test
    fun `every byte outside the threshold field is echoed back untouched`() {
        val updated = CmdSettingSet.withLowInsulinThreshold(capturedGet20U, 30)

        // autoCloseTime [4:8] is the field the pre-P.1 code was corrupting, and P.0.1 proved the
        // pump honours writes to it -- it must survive byte for byte.
        assertArrayEquals(capturedGet20U.copyOfRange(0, 8), updated.copyOfRange(0, 8))
        assertEquals(43200, le16(updated, 4) or (le16(updated, 6) shl 16))
        // [12:14] and [14:16] are ignored by the pump on write (P.0.1), so echoing 1731/8 is fine --
        // but they must still be echoed, not synthesised.
        assertArrayEquals(capturedGet20U.copyOfRange(10, 20), updated.copyOfRange(10, 20))
    }

    @Test
    fun `all four captured threshold changes encode to the captured field values`() {
        // The full operator sequence, with the LE16 the official app actually put on the wire.
        val expected = mapOf(20 to 3200, 35 to 5600, 30 to 4800)
        expected.forEach { (units, steps) ->
            val updated = CmdSettingSet.withLowInsulinThreshold(capturedGet20U, units)
            assertEquals(steps, le16(updated, 8), "threshold $units U should encode to $steps")
        }
    }

    @Test
    fun `threshold is clamped to 50 U, never trusted raw from the preference`() {
        // PLAN M.5: a stale persisted value must not reach the wire. The official app refuses
        // anything above 50 U (J.4.2 / K.3.11), so neither do we.
        assertEquals(50 * 160, le16(CmdSettingSet.withLowInsulinThreshold(capturedGet20U, 500), 8))
        assertEquals(0, le16(CmdSettingSet.withLowInsulinThreshold(capturedGet20U, -5), 8))
    }

    @Test
    fun `the input array is not mutated`() {
        val original = capturedGet20U.copyOf()
        CmdSettingSet.withLowInsulinThreshold(capturedGet20U, 35)

        assertArrayEquals(original, capturedGet20U)
    }

    @Test
    fun `a blob of the wrong size is rejected rather than written past`() {
        assertThrows<IllegalArgumentException> {
            CmdSettingSet.withLowInsulinThreshold(ByteArray(19), 35)
        }
    }

    /**
     * PLAN P.4: `CmdSettingSet` used to have a second constructor that synthesised the whole
     * 20-byte blob from hardcoded constants, wired into `setNewBasalProfile()` and
     * `resendPumpSettings()`. Every profile switch and every max-bolus/max-basal change therefore
     * silently rewrote six pump settings -- including resetting the low-insulin alarm threshold to
     * 10 U -- undoing PLAN P.1/P.2 on the very next profile change. [CmdSettingSet.withBasalAndBolusLimits]
     * is the replacement: it must touch only [CmdSettingSet.BASAL_RATE_LIMIT_OFFSET] and
     * [CmdSettingSet.BOLUS_AMOUNT_LIMIT_OFFSET] and echo every other byte back untouched.
     */
    @Test
    fun `withBasalAndBolusLimits changes only the basal and bolus limit fields, preserving the low-insulin threshold byte for byte`() {
        val updated = CmdSettingSet.withBasalAndBolusLimits(capturedGet20U, maxBolus = 5.0, maxBasal = 2.0)

        // Everything before BASAL_RATE_LIMIT (offset 16) -- including the [8:10] threshold field
        // this whole regression is about -- must be byte-identical to the GET response.
        assertArrayEquals(capturedGet20U.copyOfRange(0, 16), updated.copyOfRange(0, 16))
        assertEquals(le16(capturedGet20U, 8), le16(updated, 8), "low-insulin threshold must survive a basal/bolus-limit write untouched")

        // The two fields this function exists to change did change, scaled by RATE_SCALE (160).
        assertEquals(2.0 * 160, le16(updated, 16).toDouble())
        assertEquals(5.0 * 160, le16(updated, 18).toDouble())
    }

    @Test
    fun `withBasalAndBolusLimits does not mutate its input array`() {
        val original = capturedGet20U.copyOf()
        CmdSettingSet.withBasalAndBolusLimits(capturedGet20U, maxBolus = 5.0, maxBasal = 2.0)

        assertArrayEquals(original, capturedGet20U)
    }

    @Test
    fun `withBasalAndBolusLimits rejects a blob of the wrong size rather than writing past it`() {
        assertThrows<IllegalArgumentException> {
            CmdSettingSet.withBasalAndBolusLimits(ByteArray(19), maxBolus = 5.0, maxBasal = 2.0)
        }
    }

    /**
     * The regression scenario from PLAN P.4's own description: an operator raises the low-insulin
     * threshold to 35 U (as [updateLowInsulinThreshold] would do, landing in the pump's next GET
     * response), and then a profile switch fires -- which must now read-modify-write only the
     * basal/bolus limit fields, not silently reset the threshold back to its old value.
     */
    /**
     * `EXPIRATION_TIME` (bytes [0:4]) has no UI anywhere in the official app; its one call site,
     * `ExtendsKt.toArrays()`, sets it unconditionally to 0 on every settings write, not derived from
     * any stored field. Every real capture happens to already read 0 there (the official app got to
     * it first), which is why the tests above can't tell "forced to 0" apart from "echoed and it was
     * already 0". This forges a non-zero value to prove the read-modify-write helpers now force it
     * down rather than echo it, matching what the official app itself always does.
     */
    @Test
    fun `expiration time is forced to zero even when the read blob has it non-zero`() {
        val withStaleExpiration = capturedGet20U.copyOf().also {
            it[0] = 0x01; it[1] = 0x02; it[2] = 0x03; it[3] = 0x04
        }

        val viaThreshold = CmdSettingSet.withLowInsulinThreshold(withStaleExpiration, 35)
        val viaLimits = CmdSettingSet.withBasalAndBolusLimits(withStaleExpiration, maxBolus = 5.0, maxBasal = 2.0)

        assertEquals(0, le16(viaThreshold, 0) or (le16(viaThreshold, 2) shl 16))
        assertEquals(0, le16(viaLimits, 0) or (le16(viaLimits, 2) shl 16))
    }

    /**
     * 2026-09-11 field finding: `capturedGet20U`'s [4:8] already carries the live 12 h value this
     * whole feature is about (43200 s), confirmed above in
     * `every byte outside the threshold field is echoed back untouched`. [CmdSettingSet.withAutoOffTime]
     * is the write side -- exercised here the same way [withLowInsulinThreshold] is above.
     */
    @Test
    fun `withAutoOffTime encodes hours as seconds at byte 4`() {
        val updated = CmdSettingSet.withAutoOffTime(capturedGet20U, 8)

        assertEquals(8 * 3600L, le32(updated, 4))
    }

    @Test
    fun `withAutoOffTime changes only the auto-off field, preserving the low-insulin threshold byte for byte`() {
        val updated = CmdSettingSet.withAutoOffTime(capturedGet20U, 8)

        assertEquals(le16(capturedGet20U, 8), le16(updated, 8), "low-insulin threshold must survive an auto-off write untouched")
        assertArrayEquals(capturedGet20U.copyOfRange(8, 20), updated.copyOfRange(8, 20))
    }

    @Test
    fun `withAutoOffTime clamps an out-of-range positive value, never trusting it raw from the preference`() {
        assertEquals(CmdSettingSet.MAX_AUTO_OFF_HOURS * 3600L, le32(CmdSettingSet.withAutoOffTime(capturedGet20U, 999), 4))
    }

    /**
     * `0` is not an out-of-range duration to be clamped up to [CmdSettingSet.MIN_AUTO_OFF_HOURS] --
     * it is the pump's own wire encoding for "the switch is off" (LumipodBooleanKey.AutoOffEnabled's
     * kdoc). Any non-positive input must produce a literal 0, the same as an explicit disable.
     */
    @Test
    fun `withAutoOffTime writes a literal zero for zero or negative hours, matching the pump's own disabled encoding`() {
        assertEquals(0L, le32(CmdSettingSet.withAutoOffTime(capturedGet20U, 0), 4))
        assertEquals(0L, le32(CmdSettingSet.withAutoOffTime(capturedGet20U, -5), 4))
    }

    @Test
    fun `withAutoOffTime does not mutate its input array`() {
        val original = capturedGet20U.copyOf()
        CmdSettingSet.withAutoOffTime(capturedGet20U, 8)

        assertArrayEquals(original, capturedGet20U)
    }

    @Test
    fun `withAutoOffTime rejects a blob of the wrong size rather than writing past it`() {
        assertThrows<IllegalArgumentException> {
            CmdSettingSet.withAutoOffTime(ByteArray(19), 8)
        }
    }

    @Test
    fun `auto-off change survives a simulated profile switch, and vice versa`() {
        val afterAutoOffChange = CmdSettingSet.withAutoOffTime(capturedGet20U, 8)
        assertEquals(8 * 3600L, le32(afterAutoOffChange, 4))

        val afterProfileSwitch = CmdSettingSet.withBasalAndBolusLimits(afterAutoOffChange, maxBolus = 8.0, maxBasal = 1.5)
        assertEquals(8 * 3600L, le32(afterProfileSwitch, 4), "profile switch must not revert the auto-off timer the user just set")
    }

    @Test
    fun `threshold survives a simulated profile switch`() {
        val afterThresholdChange = CmdSettingSet.withLowInsulinThreshold(capturedGet20U, 35)
        assertEquals(35 * 160, le16(afterThresholdChange, 8))

        // The pump's next GET would echo 35 U back; a subsequent profile switch reads *that* blob.
        val afterProfileSwitch = CmdSettingSet.withBasalAndBolusLimits(afterThresholdChange, maxBolus = 8.0, maxBasal = 1.5)

        assertEquals(35 * 160, le16(afterProfileSwitch, 8), "profile switch must not revert the threshold the user just set")
    }
}
