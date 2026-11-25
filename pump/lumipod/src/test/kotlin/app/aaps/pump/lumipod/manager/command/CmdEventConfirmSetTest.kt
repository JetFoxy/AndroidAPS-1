package app.aaps.pump.lumipod.manager.command

import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodAlarmEvent
import app.aaps.pump.lumipod.manager.LumipodOperationalCodec
import app.aaps.shared.tests.TestBaseWithProfile
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mock
import app.aaps.pump.lumipod.manager.LumipodOperationalState

/**
 * PLAN P.7: `SET_EVENT_CONFIRMED` acknowledges the pump's own alarm latch (the orange LED).
 * Byte layout and the port/cmd/subtype triple are transcribed from the native
 * `PumpController::setEventConfirmed(uint16 eventIndex, uint32 event, uint8 eventValue)` —
 * `objdump` at `0x63728`, `BleController::send(port=5, cmd=1, subtype=2, data, len=6)` — see
 * doc/LUMIPOD_OPERATIONAL_PORT_FIX_2026-08-10.md § "P.7 SOLVED".
 */
class CmdEventConfirmSetTest : TestBaseWithProfile() {

    @Mock
    private lateinit var equilManager: EquilManager

    private val operationalState = LumipodOperationalState()

    /**
     * This is the single most important assertion in P.7. `SUBTYPE_EVENT_CONFIRM` (0x02) is
     * byte-identical to `SUBTYPE_BASAL_PROFILE` (0x02) — the *only* thing that keeps this
     * command from being read by the pump as a basal profile write is the wire port it goes out
     * on. `PORT_CONTROL` ("0404") is where `SUBTYPE_BASAL_PROFILE` lives; this command must
     * NEVER be sent there. If a future edit ever flips this back to `PORT_CONTROL` -- even by
     * accident, e.g. copy-pasting from another Cmd* class -- this test must fail.
     */
    @Test
    fun `wirePort is PORT_CONFIG, never PORT_CONTROL`() {
        val cmd = CmdEventConfirmSet(
            eventIndex = 1705,
            event = LumipodAlarmEvent.WARNING_PUMP_RESERVOIR_LOW,
            eventValue = 0,
            aapsLogger = aapsLogger,
            preferences = preferences,
            equilManager = equilManager,
            operationalState = operationalState
        )

        assertEquals(LumipodOperationalCodec.PORT_CONFIG, cmd.wirePort)
        assert(cmd.wirePort != LumipodOperationalCodec.PORT_CONTROL) {
            "CmdEventConfirmSet must never share a port with SUBTYPE_BASAL_PROFILE writes"
        }
    }

    /**
     * The reservoir-low case named in the PLAN P.7 brief: `eventIndex=1705`,
     * `event=WARNING_PUMP_RESERVOIR_LOW` (`0x040101` -> cat=4, level=1, parm=1), `eventValue=0`.
     * `1705` as LE16 is `0xA9 0x06`.
     */
    @Test
    fun `buildPayload emits the byte-exact reservoir-low acknowledgement`() {
        val cmd = CmdEventConfirmSet(
            eventIndex = 1705,
            event = LumipodAlarmEvent.WARNING_PUMP_RESERVOIR_LOW,
            eventValue = 0,
            aapsLogger = aapsLogger,
            preferences = preferences,
            equilManager = equilManager,
            operationalState = operationalState
        )

        val expected = byteArrayOf(
            LumipodOperationalCodec.CMD_SET, LumipodOperationalCodec.SUBTYPE_EVENT_CONFIRM,
            0xA9.toByte(), 0x06, // eventIndex 1705 LE16
            0x04, 0x01, 0x01,    // category, level, parm from 0x040101
            0x00                 // eventValue
        )
        assertArrayEquals(expected, cmd.buildPayload())
    }

    @Test
    fun `buildPayload emits the byte-exact reservoir-empty acknowledgement`() {
        val cmd = CmdEventConfirmSet(
            eventIndex = 42,
            event = LumipodAlarmEvent.ALARM_PUMP_RESERVOIR_EMPTY,
            eventValue = 7,
            aapsLogger = aapsLogger,
            preferences = preferences,
            equilManager = equilManager,
            operationalState = operationalState
        )

        val expected = byteArrayOf(
            LumipodOperationalCodec.CMD_SET, LumipodOperationalCodec.SUBTYPE_EVENT_CONFIRM,
            0x2A, 0x00, // eventIndex 42 LE16
            0x04, 0x01, 0x02, // category, level, parm from 0x040102
            0x07
        )
        assertArrayEquals(expected, cmd.buildPayload())
    }

    @Test
    fun `ack status is surfaced instead of treating any decrypted reply as accepted`() {
        val cmd = CmdEventConfirmSet(
            eventIndex = 37,
            event = LumipodAlarmEvent.ALARM_PUMP_OCCLUSION,
            eventValue = 0,
            aapsLogger = aapsLogger,
            preferences = preferences,
            equilManager = equilManager,
            operationalState = operationalState
        )

        cmd.parseOperationalResponse(
            ByteArray(4) + byteArrayOf(
                LumipodOperationalCodec.CMD_ACK,
                LumipodOperationalCodec.SUBTYPE_EVENT_CONFIRM,
                0x95.toByte()
            )
        )

        assertEquals(0x95, cmd.ackStatus)
    }

    @Test
    fun `eventIndex above 255 is encoded as LE16, not truncated to one byte`() {
        val cmd = CmdEventConfirmSet(
            eventIndex = 300, // 0x012C
            event = LumipodAlarmEvent.WARNING_PUMP_RESERVOIR_LOW,
            eventValue = 0,
            aapsLogger = aapsLogger,
            preferences = preferences,
            equilManager = equilManager,
            operationalState = operationalState
        )

        val payload = cmd.buildPayload()
        assertEquals(0x2C, payload[2].toInt() and 0xff)
        assertEquals(0x01, payload[3].toInt() and 0xff)
    }
}
