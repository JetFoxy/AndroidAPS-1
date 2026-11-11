package app.aaps.pump.apex

import app.aaps.pump.apex.connectivity.commands.device.Bolus
import app.aaps.pump.apex.connectivity.commands.device.SetBluetoothPassword
import app.aaps.pump.apex.connectivity.commands.pump.Alarm
import app.aaps.pump.apex.connectivity.commands.pump.AlarmLength
import app.aaps.pump.apex.connectivity.commands.pump.AlarmType
import app.aaps.pump.apex.connectivity.commands.pump.BasalProfile
import app.aaps.pump.apex.connectivity.commands.pump.BolusDeliverySpeed
import app.aaps.pump.apex.connectivity.commands.pump.BolusEntry
import app.aaps.pump.apex.connectivity.commands.pump.CommandResponse
import app.aaps.pump.apex.connectivity.commands.pump.FillEntry
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpObject
import app.aaps.pump.apex.connectivity.commands.pump.ScreenBrightness
import app.aaps.pump.apex.connectivity.commands.pump.StatusV1
import app.aaps.pump.apex.connectivity.commands.pump.TDDEntry
import app.aaps.pump.apex.connectivity.commands.pump.Version
import app.aaps.pump.apex.interfaces.ApexDeviceInfo
import app.aaps.pump.apex.utils.ApexCrypto
import app.aaps.pump.apex.utils.keys.ApexStringKey
import app.aaps.core.utils.toHex
import app.aaps.shared.tests.TestBase
import org.joda.time.DateTime
import org.junit.jupiter.api.Test

class CommandsTest : TestBase() {
    private val info = object : ApexDeviceInfo {
        override var serialNumber = "12345678"
        override val version = Version(deserialiseHead(PumpObject.FirmwareEntry, ubyteArrayOf(0xaau, 0x10u, 0x00u, 0xa3u, 0x31u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x06u, 0x19u, 0x04u, 0x0au, 0x30u, 0xcfu).toByteArray()))
    }

    // Fill only ever applies at proto >=4.11 (see ApexService.getFillHistory's proto gate),
    // where dates are plain decimal, not the BCD-style encoding `info` above uses (proto 4.10)
    // - the Fill tests need this one, not the shared `info`, or their date bytes decode wrong.
    private val info411 = object : ApexDeviceInfo {
        override var serialNumber = "12345678"
        override val version = Version(deserialiseHead(PumpObject.FirmwareEntry, ubyteArrayOf(0xaau, 0x10u, 0x00u, 0xa3u, 0x31u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x06u, 0x1cu, 0x04u, 0x0bu, 0xe1u, 0x0eu).toByteArray()))
    }

    private fun deserialiseHead(expectedType: PumpObject, data: ByteArray): PumpCommand {
        val command = PumpCommand(data)
        assert(command.isCompleteCommand())
        assert(command.verify())
        assert(PumpObject.findObject(command.id!!, command.objectData) == expectedType)
        println("Processed $command")
        return command
    }

    @Test
    fun pump_commandResponse() {
        val command = deserialiseHead(PumpObject.CommandResponse, ubyteArrayOf(0xaau, 0x0au, 0x00u, 0xa1u, 0xa0u, 0xaau, 0x0cu, 0x00u, 0xdau, 0xf5u).toByteArray())
        val data = CommandResponse(command)
        assert(data.code == CommandResponse.Code.StandardBolusProgress)
        assert(data.dose == 12)

        assert(command.trailing == null)
    }

    @Test
    fun pump_bolusEntry() {
        val command = deserialiseHead(PumpObject.BolusEntry, ubyteArrayOf(0xaau, 0x16u, 0x80u, 0xa3u, 0x21u, 0x00u, 0x25u, 0x01u, 0x25u, 0x17u, 0x52u, 0x59u, 0x09u, 0x00u, 0x09u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x78u).toByteArray())
        val data = BolusEntry(command, info)
        assert(data.dateTime == DateTime(2025, 1, 25, 17, 52, 59))
        assert(data.extendedDose == 0)
        assert(data.standardDose == 9)

        assert(command.trailing == null)
    }

    @Test
    fun pump_bolusEntry_comboTotalPerformedSumsBothComponents() {
        // Real combo (dual-wave) bolus captured live 2026-08-01: ~1.0U delivered instantly plus
        // ~2.65U delivered over time, both logged in the same history slot. Built by hand (no
        // CRC) - BolusEntry only ever reads objectData.
        val command = PumpCommand(ubyteArrayOf(0xaau, 0x16u, 0x80u, 0xa3u, 0x21u, 0x00u, 0x25u, 0x01u, 0x25u, 0x17u, 0x52u, 0x59u, 0x28u, 0x00u, 0x28u, 0x00u, 0x69u, 0x00u, 0x6au, 0x00u, 0x00u, 0x00u).toByteArray())
        val data = BolusEntry(command, info)
        assert(data.standardDose == 40)
        assert(data.standardPerformed == 40)
        assert(data.extendedDose == 105)
        assert(data.extendedPerformed == 106)
        assert(data.totalPerformed == 146) { data.totalPerformed }
    }

    @Test
    fun pump_command_findMarker_findsLeadingMarkerAtZero() {
        assert(PumpCommand.findMarker(ubyteArrayOf(0xaau, 0x12u, 0x64u, 0xa3u).toByteArray()) == 0)
    }

    @Test
    fun pump_command_findMarker_skipsGarbageBeforeTheRealFrame() {
        // Simulates a notification with leftover bytes from a dropped/reordered BLE packet ahead
        // of the real frame start.
        val garbagePrefix = ubyteArrayOf(0x01u, 0x02u, 0x03u)
        val realFrame = ubyteArrayOf(0xaau, 0x12u, 0x64u, 0xa3u)
        assert(PumpCommand.findMarker((garbagePrefix + realFrame).toByteArray()) == garbagePrefix.size)
    }

    @Test
    fun pump_command_findMarker_returnsMinusOneWhenAbsent() {
        assert(PumpCommand.findMarker(ubyteArrayOf(0x01u, 0x02u, 0x03u).toByteArray()) == -1)
    }

    @Test
    fun pump_fillEntry_reservoirLoad() {
        // Layout verified against a real 2026-08-01 capture (163.275U reservoir load); CRC
        // computed fresh with ApexCrypto.crc16, not copy-pasted from the partial capture dump.
        val command = deserialiseHead(PumpObject.FillEntry, ubyteArrayOf(0xaau, 0x12u, 0x00u, 0xa3u, 0x04u, 0x00u, 0x1au, 0x08u, 0x01u, 0x11u, 0x2au, 0x00u, 0x83u, 0x19u, 0x01u, 0x00u, 0xdeu, 0x2eu).toByteArray())
        val data = FillEntry(command, info411)
        assert(data.dateTime == DateTime(2026, 8, 1, 17, 42, 0))
        assert(data.amount == 163.275) { data.amount }
        assert(data.isReservoirLoad)
    }

    @Test
    fun pump_fillEntry_cannulaFill() {
        // Real frame from a field log of 2026-08-18 (pump APEX32310158, fw 6.28): the 0.300U
        // cannula prime the pump records 3 min after a reservoir load. kind byte [10] = 0.
        val command = deserialiseHead(PumpObject.FillEntry, ubyteArrayOf(0xaau, 0x12u, 0x64u, 0xa3u, 0x04u, 0x00u, 0x1au, 0x08u, 0x12u, 0x08u, 0x15u, 0x00u, 0x0cu, 0x00u, 0x00u, 0x00u, 0x8du, 0xdeu).toByteArray())
        val data = FillEntry(command, info411)
        assert(data.validate() == null) { data.validate()!! }
        assert(data.dateTime == DateTime(2026, 8, 18, 8, 21, 0)) { data.dateTime }
        assert(data.amount == 0.30000000000000004) { data.amount }
        assert(!data.isReservoirLoad)
    }

    @Test
    fun pump_fillEntry_kindIsASingleByte() {
        // [11] is reserved and 0 in all 304 frames captured so far. Reading kind as a LE u16
        // across [10-11] would misclassify this reservoir load as a cannula fill.
        // Built by hand (no CRC) - FillEntry only ever reads objectData.
        val command = PumpCommand(ubyteArrayOf(0xaau, 0x12u, 0x64u, 0xa3u, 0x04u, 0x00u, 0x1au, 0x08u, 0x1au, 0x0bu, 0x38u, 0x00u, 0x5fu, 0x16u, 0x01u, 0x7fu, 0x00u, 0x00u).toByteArray())
        val data = FillEntry(command, info411)
        assert(data.validate() == null) { data.validate()!! }
        assert(data.isReservoirLoad)
    }

    @Test
    fun pump_fillEntry_emptySlotIsSkippedNotReported() {
        // Unused ring-buffer slots must return "empty_slot" so ApexService skips them quietly
        // instead of raising an URGENT "invalid datetime - send log to developers" notification.
        val zeroed = PumpCommand(ubyteArrayOf(0xaau, 0x12u, 0x64u, 0xa3u, 0x04u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u).toByteArray())
        assert(FillEntry(zeroed, info411).validate() == "empty_slot")

        val padded = PumpCommand(ubyteArrayOf(0xaau, 0x12u, 0x64u, 0xa3u, 0x04u, 0x00u, 0xffu, 0xffu, 0xffu, 0xffu, 0xffu, 0xffu, 0xffu, 0xffu, 0xffu, 0xffu, 0x00u, 0x00u).toByteArray())
        assert(FillEntry(padded, info411).validate() == "empty_slot")
    }

    @Test
    fun pump_fillEntry_truncatedFrameDoesNotThrow() {
        val short = PumpCommand(ubyteArrayOf(0xaau, 0x0cu, 0x64u, 0xa3u, 0x04u, 0x00u, 0x1au, 0x08u, 0x1au, 0x0bu, 0x00u, 0x00u).toByteArray())
        assert(FillEntry(short, info411).validate() == "truncated")
    }

    @Test
    fun pump_tddEntry() {
        val command = deserialiseHead(PumpObject.TDDEntry, ubyteArrayOf(0xaau, 0x12u, 0x5cu, 0xa3u, 0x06u, 0x00u, 0x88u, 0x00u, 0x56u, 0x01u, 0x0cu, 0x00u, 0x25u, 0x01u, 0x26u, 0x00u, 0x50u, 0xa0u, 0xaau, 0x12u, 0x5cu, 0xa3u, 0x06u, 0x00u, 0x88u, 0x00u, 0x56u, 0x01u, 0x0cu, 0x00u, 0x25u, 0x01u, 0x26u, 0x00u, 0x50u, 0xa0u).toByteArray())
        val data = TDDEntry(command, info)
        assert(data.dateTime == DateTime(2025, 1, 26, 0, 0))
        assert(data.bolus == 136) { data.bolus }
        assert(data.basal == 342) { data.basal }
        assert(data.temporaryBasal == 12) { data.temporaryBasal }

        val trailing = command.trailing
        assert(trailing != null)
        assert(trailing!!.isCompleteCommand())
        assert(trailing.verify())
        assert(PumpObject.findObject(trailing.id!!, trailing.objectData) == PumpObject.TDDEntry)
    }

    @Test
    fun pump_basalPattern() {
        val command = deserialiseHead(PumpObject.BasalProfile, ubyteArrayOf(0xaau, 0x68u, 0x08u, 0xa3u, 0x08u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x27u, 0x00u, 0x27u, 0x00u, 0x27u, 0x00u, 0x27u, 0x00u, 0x28u, 0x00u, 0x28u, 0x00u, 0x28u, 0x00u, 0x28u, 0x00u, 0x26u, 0x00u, 0x26u, 0x00u, 0x26u, 0x00u, 0x26u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x23u, 0x00u, 0x23u, 0x00u, 0x22u, 0x00u, 0x22u, 0x00u, 0x22u, 0x00u, 0x22u, 0x00u, 0x22u, 0x00u, 0x22u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x24u, 0x00u, 0x40u, 0x6au).toByteArray())
        val data = BasalProfile(command)
        val rates = listOf(
            36, 36,
            39, 39,
            39, 39,
            40, 40,
            40, 40,
            38, 38,
            38, 38,
            36, 36,
            35, 35,
            34, 34,
            34, 34,
            34, 34,
            36, 36,
            36, 36,
            36, 36,
            36, 36,
            36, 36,
            36, 36,
            36, 36,
            36, 36,
            36, 36,
            36, 36,
            36, 36,
            36, 36,
        )
        assert(data.rates == rates)
        assert(data.index == 0)
    }

    @Test
    fun pump_statusV1() {
        val command = deserialiseHead(PumpObject.StatusV1, ubyteArrayOf(0xaau, 0x60u, 0x01u, 0xa3u, 0x00u, 0xaau, 0x04u, 0x01u, 0x00u, 0x00u, 0x06u, 0x01u, 0x00u, 0x01u, 0x14u, 0x04u, 0x00u, 0x00u, 0x00u, 0x00u, 0x2cu, 0x01u, 0xb7u, 0x05u, 0x00u, 0x00u, 0x96u, 0x00u, 0x00u, 0x00u, 0xa0u, 0x00u, 0x0cu, 0x03u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x19u, 0x01u, 0x1cu, 0x15u, 0x0eu, 0x00u, 0x00u, 0x00u, 0x15u, 0x35u, 0x01u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x24u, 0x00u, 0x0du, 0x0eu, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0xc5u, 0xb3u).toByteArray())
        val data = StatusV1(command, info)
        assert(data.batteryLevel!!.approximatePercentage == 100)
        assert(data.alarmType == AlarmType.Vibration)
        assert(data.deliverySpeed == BolusDeliverySpeed.Standard)
        assert(data.brightness == ScreenBrightness.P10)
        assert(data.keyboardLockEnabled)
        assert(!data.autoSuspendEnabled)
        assert(data.autoSuspendDuration == 1)
        assert(data.lowReservoirThreshold == 20)
        assert(data.lowReservoirTimeLeftThreshold == 4)
        assert(!data.totalDailyDoseLimitEnabled)
        assert(data.screenTimeout == 300)
        assert(data.currentBasalRate == 36)
    }

    // Real StatusV1 frame from the field log of 2026-10-13 10:47:05: reservoir 19.650 U, low
    // reservoir threshold 20 U, alarm slot 0x103. Table calls 0x103 ButtonError, but this is
    // a plain low-reservoir condition - no button was involved.
    private val lowReservoirFrame = "aa6001a300aa04010000000100011404000007002c01830200006400000050009001b50002000300040005000600070008001a0a0d0a2f000001c24c00000301000000000000000000000000000000000000140000000000010078001a00a76f"
        .chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun statusV1With(reservoir: Int? = null, alarm: Int? = null): StatusV1 {
        val frame = lowReservoirFrame.copyOf()
        // Offsets in the frame: objectData starts at 4; reservoir at objectData[54], alarm slot 0 at [58].
        reservoir?.let { for (i in 0..3) frame[4 + 54 + i] = (it shr (8 * i)).toByte() }
        alarm?.let { for (i in 0..1) frame[4 + 58 + i] = (it shr (8 * i)).toByte() }
        return StatusV1(PumpCommand(frame), info411)
    }

    @Test
    fun statusV1_realFrame_alarm0x103BelowThresholdIsLowReservoir() {
        val command = deserialiseHead(PumpObject.StatusV1, lowReservoirFrame)
        val data = StatusV1(command, info411)
        assert(data.reservoir == 19650)
        assert(data.lowReservoirThreshold == 20)
        assert(data.alarms == listOf(Alarm.LowReservoir))
    }

    @Test
    fun statusV1_alarm0x103AtOrAboveThresholdStaysButtonError() {
        assert(statusV1With(reservoir = 20000).alarms == listOf(Alarm.ButtonError))
        assert(statusV1With(reservoir = 150000).alarms == listOf(Alarm.ButtonError))
    }

    @Test
    fun statusV1_alarm0x104IsStillLowReservoir() {
        assert(statusV1With(alarm = 0x104).alarms == listOf(Alarm.LowReservoir))
        assert(statusV1With(reservoir = 150000, alarm = 0x104).alarms == listOf(Alarm.LowReservoir))
    }

    @Test
    fun statusV1_otherAlarmsAreNotRemappedBelowThreshold() {
        assert(statusV1With(alarm = 0x101).alarms == listOf(Alarm.LowBattery))
        assert(statusV1With(alarm = 0x10d).alarms == listOf(Alarm.NoDosage))
    }

    // The pump_statusV1 fixture frame with byte edits applied before the CRC16 is recomputed -
    // lets the lock-flag tests flip single objectData bytes without hand-maintaining checksums.
    private fun statusV1FrameWith(vararg edits: Pair<Int, Byte>): ByteArray {
        val frame = ubyteArrayOf(0xaau, 0x60u, 0x01u, 0xa3u, 0x00u, 0xaau, 0x04u, 0x01u, 0x00u, 0x00u, 0x06u, 0x01u, 0x00u, 0x01u, 0x14u, 0x04u, 0x00u, 0x00u, 0x00u, 0x00u, 0x2cu, 0x01u, 0xb7u, 0x05u, 0x00u, 0x00u, 0x96u, 0x00u, 0x00u, 0x00u, 0xa0u, 0x00u, 0x0cu, 0x03u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x19u, 0x01u, 0x1cu, 0x15u, 0x0eu, 0x00u, 0x00u, 0x00u, 0x15u, 0x35u, 0x01u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x24u, 0x00u, 0x0du, 0x0eu, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0xc5u, 0xb3u).toByteArray()
        for ((index, value) in edits) frame[index] = value
        val crc = ApexCrypto.crc16(frame, frame[1].toInt() - 2)
        frame[frame[1].toInt() - 2] = crc[0]
        frame[frame[1].toInt() - 1] = crc[1]
        return frame
    }

    @Test
    fun pump_statusV1_refBasalFlagIsNotTheLockFlag() {
        // Field frame 2026-11-07: byte[12]=1 (refBasalSwitch - AAPS always drives basal through a
        // preset pattern) while byte[13]=0 (lockModeSwitch - pump NOT locked). isLocked used to
        // read byte[12] as well, so every closed-loop session posted PUMP_IS_LOCKED each cycle.
        val command = deserialiseHead(PumpObject.StatusV1, statusV1FrameWith(16 to 0x01))
        val data = StatusV1(command, info)
        assert(data.isDefaultBasal)
        assert(!data.isLocked)
    }

    @Test
    fun pump_statusV1_lockFlagIsByte13() {
        val command = deserialiseHead(PumpObject.StatusV1, statusV1FrameWith(17 to 0x01))
        val data = StatusV1(command, info)
        assert(data.isLocked)
        assert(!data.isDefaultBasal)
    }

    @Test
    fun settings_alarmTypePreferenceExists() {
        assert(ApexStringKey.AlarmSignalType.defaultValue == AlarmType.Sound.name)
        assert(ApexStringKey.AlarmSignalType.entries.keys == setOf(
            AlarmType.Sound.name,
            AlarmType.Vibration.name,
            AlarmType.VibrationAndSound.name
        ))
    }

    @Test
    fun statusV1_toUpdateSettingsV1_usesProvidedAlarmType() {
        val command = deserialiseHead(PumpObject.StatusV1, ubyteArrayOf(0xaau, 0x60u, 0x01u, 0xa3u, 0x00u, 0xaau, 0x04u, 0x01u, 0x00u, 0x00u, 0x06u, 0x01u, 0x00u, 0x01u, 0x14u, 0x04u, 0x00u, 0x00u, 0x00u, 0x00u, 0x2cu, 0x01u, 0xb7u, 0x05u, 0x00u, 0x00u, 0x96u, 0x00u, 0x00u, 0x00u, 0xa0u, 0x00u, 0x0cu, 0x03u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x19u, 0x01u, 0x1cu, 0x15u, 0x0eu, 0x00u, 0x00u, 0x00u, 0x15u, 0x35u, 0x01u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x24u, 0x00u, 0x0du, 0x0eu, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0xc5u, 0xb3u).toByteArray())
        val data = StatusV1(command, info)

        // Same argument shape ApexService.updateSettings() uses: AAPS owns these five, everything
        // else is echoed back from the pump's own reported state.
        val update = data.toUpdateSettingsV1(
            info = info,
            alarmLength = AlarmLength.Short,
            alarmType = AlarmType.VibrationAndSound,
            bolusSpeed = BolusDeliverySpeed.Low,
            enableAdvancedBolus = false,
            maxBasalRate = 80,
            maxSingleBolus = 400,
        )

        assert(update.alarmType == AlarmType.VibrationAndSound)
        assert(update.bolusSpeed == BolusDeliverySpeed.Low)
        assert(update.maxBasalRate == 80)
        assert(update.maxSingleBolus == 400)
        assert(!update.enableAdvancedBolus)
        // Untouched fields still come from the parsed status, not from defaults.
        assert(update.alarmLength == AlarmLength.Short)
        assert(update.screenBrightness == data.brightness)
        assert(update.maxTDD == data.maxTDD)
    }

    @Test
    fun pump_heartbeat() {
        deserialiseHead(PumpObject.Heartbeat, ubyteArrayOf(0xaau, 0x06u, 0x00u, 0xa5u, 0x01u, 0x00u, 0x81u, 0xa2u).toByteArray())
    }

    @Test
    fun pump_version() {
        val command = deserialiseHead(PumpObject.FirmwareEntry, ubyteArrayOf(0xaau, 0x10u, 0x00u, 0xa3u, 0x31u, 0x00u, 0x00u, 0x00u, 0x00u, 0x00u, 0x06u, 0x19u, 0x04u, 0x0au, 0x30u, 0xcfu).toByteArray())
        val data = Version(command)

        assert(data.firmwareMajor == 6)
        assert(data.firmwareMinor == 25)
        assert(data.protocolMajor == 4)
        assert(data.protocolMinor == 10)
    }

    @Test
    fun device_setBluetoothPassword() {
        // 35/A1/35 with the payload from PROTOCOL.md's captured change: pin 487613 goes on the
        // wire as 487613 + 65536 = 553149, one decimal digit per byte.
        // Byte 4 is the opcode and the whole point of this test: 0x32 next door rewrites the
        // settings block (max bolus / max basal) and 0x34 writes the active basal profile, so an
        // off-by-one here would silently reconfigure the pump instead of setting a password.
        val expected = ubyteArrayOf(
            0x35u, 0x1au, 0x00u, 0xa1u, 0x35u, 0xaau,
            0x41u, 0x50u, 0x45u, 0x58u, 0x31u, 0x32u, 0x33u, 0x34u, 0x35u, 0x36u, 0x37u, 0x38u,
            0x05u, 0x05u, 0x03u, 0x01u, 0x04u, 0x09u,
            0xebu, 0x7fu
        ).toByteArray()
        val command = SetBluetoothPassword.set(info, "487613")
        assert(expected.contentEquals(command.serialize()))
    }

    @Test
    fun device_setBluetoothPassword_neverLogsThePin() {
        // toString() reaches the log on every send.
        val rendered = SetBluetoothPassword.set(info, "487613").toString()
        assert(!rendered.contains("487613")) { "PIN leaked into toString(): $rendered" }
    }

    @Test
    fun device_setBluetoothPassword_outgoingChunkIsRedactedNotJustToString() {
        // ApexBluetooth.send() used to log the raw serialized chunk via toHex(), independently of
        // this command's own redacted toString() — the new password's digits (487613 + 65536 =
        // 553149, see device_setBluetoothPassword above) were still recoverable from that hex dump
        // on every password change. loggableChunk() is the fix: the call site that used to log
        // chunk.toHex() unconditionally now goes through this instead.
        val command = SetBluetoothPassword.set(info, "487613")
        val chunk = command.serialize()
        val logged = app.aaps.pump.apex.connectivity.ApexBluetooth.loggableChunk(command, chunk)
        assert(!logged.contains("05050301"))  // the pin+offset digit bytes 05 05 03 01 04 09, hex-adjacent
        assert(!logged.contains(chunk.toHex())) { "redacted log still contains the raw chunk hex: $logged" }
    }

    @Test
    fun device_bolus_outgoingChunkIsLoggedUnredacted() {
        // Only SetBluetoothPassword's payload is a secret — every other command's bytes must keep
        // being logged as-is, unchanged, so this fix doesn't quietly blind debugging for everything.
        val command = Bolus(info, 60)
        val chunk = command.serialize()
        val logged = app.aaps.pump.apex.connectivity.ApexBluetooth.loggableChunk(command, chunk)
        assert(logged == chunk.toHex())
    }

    @Test
    fun device_bolus() {
        val expected = ubyteArrayOf(0x35u, 0x17u, 0x00u, 0xa1u, 0x12u, 0xaau, 0x41u, 0x50u, 0x45u, 0x58u, 0x31u, 0x32u, 0x33u, 0x34u, 0x35u, 0x36u, 0x37u, 0x38u, 0x3cu, 0x00u, 0x00u, 0x6fu, 0x65u).toByteArray()
        val command = Bolus(info, 60)
        assert(expected.contentEquals(command.serialize()))
    }
}
