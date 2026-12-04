package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LumipodOperationalCmdTest {

    private fun bytes(vararg b: Int): ByteArray = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun `subtype constants match PumpOperation java`() {
        assertEquals(0x00.toByte(), LumipodOperationalCodec.SUBTYPE_TIME)
        assertEquals(0x02.toByte(), LumipodOperationalCodec.SUBTYPE_BASAL_PROFILE)
        assertEquals(0x03.toByte(), LumipodOperationalCodec.SUBTYPE_BOLUS)
        assertEquals(0x04.toByte(), LumipodOperationalCodec.SUBTYPE_TEMP_BASAL)
        assertEquals(0x05.toByte(), LumipodOperationalCodec.SUBTYPE_SETTING)
        assertEquals(0x06.toByte(), LumipodOperationalCodec.SUBTYPE_REWINDING)
        assertEquals(0x07.toByte(), LumipodOperationalCodec.SUBTYPE_PRIMING)
        assertEquals(0x09.toByte(), LumipodOperationalCodec.SUBTYPE_CAPACITY)
        assertEquals(0x0a.toByte(), LumipodOperationalCodec.SUBTYPE_BOLUS_RATIO)
        assertEquals(0x0b.toByte(), LumipodOperationalCodec.SUBTYPE_ALARM)
        assertEquals(160, LumipodOperationalCodec.RATE_SCALE)
    }

    @Test
    fun `RATE_SCALE confirms with live captures`() {
        assertEquals(80, (0.5 * LumipodOperationalCodec.RATE_SCALE).toInt())
        assertEquals(144, (0.9 * LumipodOperationalCodec.RATE_SCALE).toInt())
        assertEquals(160, (1.0 * LumipodOperationalCodec.RATE_SCALE).toInt())
        assertEquals(320, (2.0 * LumipodOperationalCodec.RATE_SCALE).toInt())
        assertEquals(40, (0.5 * LumipodOperationalCodec.RATE_SCALE / 2).toInt())
    }

    @Test
    fun `CMD constants match confirmed capture mapping`() {
        assertEquals(0x01.toByte(), LumipodOperationalCodec.CMD_SET)
        assertEquals(0x02.toByte(), LumipodOperationalCodec.CMD_GET)
        assertEquals(0x05.toByte(), LumipodOperationalCodec.CMD_DATA)
        assertEquals(0x06.toByte(), LumipodOperationalCodec.CMD_ACK)
    }

    @Test
    fun `buildSetTimePayload produces 8 bytes with correct header`() {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        cal.set(2026, 7, 5, 15, 54, 33)
        val payload = LumipodOperationalCodec.buildSetTimePayload(cal)
        assertEquals(8, payload.size)
        assertEquals(LumipodOperationalCodec.CMD_SET, payload[0])
        assertEquals(LumipodOperationalCodec.SUBTYPE_TIME, payload[1])
        val expectedBody = bytes(0x1a, 0x08, 0x05, 0x0f, 0x36, 0x21)
        assertArrayEquals(expectedBody, payload.copyOfRange(2, 8))
    }
}
