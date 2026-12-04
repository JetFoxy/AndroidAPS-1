package app.aaps.pump.lumipod.manager

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Guards the battery/reservoir bit-unpacking against the two data points that revealed it (see
 * [LumipodStatusCodec]'s kdoc): a 2026-09-03 field report and the 2026-08-30 282 U fill from memory.
 */
class LumipodStatusCodecTest {

    @Test
    fun `today's field report -- battery=215, insulin=24 decodes to 87 percent and 280 units`() {
        assertEquals(87, LumipodStatusCodec.decodeBattery(215))
        assertEquals(280, LumipodStatusCodec.decodeReservoir(rawBattery = 215, rawInsulin = 24))
    }

    @Test
    fun `2026-08-30 282 U fill -- raw insulin=26 with the spillover bit set decodes to 282`() {
        // The top bit was necessarily set for the pump to have echoed 282 U back correctly; the
        // exact raw battery byte from that capture isn't recorded, only that its top bit was 1.
        assertEquals(282, LumipodStatusCodec.decodeReservoir(rawBattery = 0x80, rawInsulin = 26))
    }

    @Test
    fun `top bit clear -- reservoir is just the raw insulin byte, unchanged`() {
        assertEquals(36, LumipodStatusCodec.decodeReservoir(rawBattery = 37, rawInsulin = 36))
    }

    @Test
    fun `battery never exceeds 127 -- the top bit is never part of the percentage`() {
        assertEquals(0, LumipodStatusCodec.decodeBattery(0x80))
        assertEquals(127, LumipodStatusCodec.decodeBattery(0xFF))
    }

    @Test
    fun `reservoir spans the full 9-bit range`() {
        assertEquals(0, LumipodStatusCodec.decodeReservoir(rawBattery = 0, rawInsulin = 0))
        assertEquals(511, LumipodStatusCodec.decodeReservoir(rawBattery = 0xFF, rawInsulin = 0xFF))
    }
}
