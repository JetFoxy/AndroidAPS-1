package app.aaps.pump.aaruy.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Payload builders and parsers for the AARUY protocol. Little-endian throughout.
 *
 * Reconstructed from the vendor library (see docs/aaruy/protocol.md). Field names match the original
 * `toString()` output.
 */
object AaruyPayloads {

    // ---- Basic param ---------------------------------------------------------------------------

    data class BasicParamSetting(
        val settingTime: Int = 0,
        val bInit: Int = 0,
        val precision: Int = 25,
        val maxBasal: Int = 2000,
        val originBasal: Int = 500,
        val tempBasalState: Int = 0,
        val maxBolus: Int = 10000,
        val bolusStep: Int = 2,
        val bolusInc: Int = 2,
        val bolusDelayState: Int = 0,
        val fastBolusStep: Int = 0,
        val lowAlert: Int = 20,
        val noOperateWarning: Int = 0,
        val noRunWarning: Int = 0,
        val closeInjectSound: Int = 0,
        val softNeedleType: Int = 0,
        val storageCapacity: Int = 0,
        val pumpType: Int = 0,
        val dailyLimit: Int = 0,
        val timeZoneCorrection: Int = 0,
    )

    fun buildBasicParam(p: BasicParamSetting): ByteArray =
        le(32)
            .putInt(p.settingTime)
            .put(p.bInit.toByte())
            .putShort(p.precision.toShort())
            .putShort(p.maxBasal.toShort())
            .putShort(p.originBasal.toShort())
            .put(p.tempBasalState.toByte())
            .putShort(p.maxBolus.toShort())
            .put(p.bolusStep.toByte())
            .putShort(p.bolusInc.toShort())
            .put(p.bolusDelayState.toByte())
            .putShort(p.fastBolusStep.toShort())
            .putShort(p.lowAlert.toShort())
            .put(p.noOperateWarning.toByte())
            .put(p.noRunWarning.toByte())
            .put(p.closeInjectSound.toByte())
            .put(p.softNeedleType.toByte())
            .put(p.storageCapacity.toByte())
            .put(p.pumpType.toByte())
            .put(p.dailyLimit.toByte())
            .put(p.timeZoneCorrection.toByte())
            .put(ByteArray(2))
            .array()

    fun parseBasicParam(bytes: ByteArray): BasicParamSetting {
        val bb = wrap(bytes)
        return BasicParamSetting(
            settingTime = bb.int,
            bInit = bb.u8(),
            precision = bb.u16(),
            maxBasal = bb.u16(),
            originBasal = bb.u16(),
            tempBasalState = bb.u8(),
            maxBolus = bb.u16(),
            bolusStep = bb.u8(),
            bolusInc = bb.u16(),
            bolusDelayState = bb.u8(),
            fastBolusStep = bb.u16(),
            lowAlert = bb.u16(),
            noOperateWarning = bb.u8(),
            noRunWarning = bb.u8(),
            closeInjectSound = bb.u8(),
            softNeedleType = bb.u8(),
            storageCapacity = bb.u8(),
            pumpType = bb.u8(),
            dailyLimit = bb.u8(),
            timeZoneCorrection = bb.u8()
        )
    }

    // ---- Current status ------------------------------------------------------------------------

    data class BasalValue(
        val index: Int,
        val curValue: Int,
        val remainTime: Int,
        val runningTime: Int,
        val basalType: Int?
    )

    data class BolusValue(
        val state: Int,
        val curBolusNow: Int,
        val curBolusDelay: Int,
        val remainTime: Int,
        val bolusType: Int?
    )

    data class PauseValue(val index: Int, val pauseOrStopTime: Int)

    data class CurrentStatus(
        val settingTime: Int,
        val remainAmount: Int,
        val runningStatus: Int,
        val basalValue: BasalValue? = null,
        val tempBasalValue: BasalValue? = null,
        val bolusValue: BolusValue? = null,
        val pauseValue: PauseValue? = null
    )

    fun parseCurrentStatus(bytes: ByteArray): CurrentStatus {
        val bb = wrap(bytes)
        val settingTime = bb.int
        val remainAmount = bb.u16()
        val status = bb.u8()
        return when (status) {
            1, 2 -> {
                val value = BasalValue(
                    index = bb.u8(),
                    curValue = bb.u16(),
                    remainTime = bb.u16(),
                    runningTime = bb.u16(),
                    basalType = if (bytes.size > 14) bb.u8() else null
                )
                CurrentStatus(settingTime, remainAmount, status, basalValue = if (status == 1) value else null, tempBasalValue = if (status == 2) value else null)
            }

            3 -> CurrentStatus(
                settingTime, remainAmount, status,
                bolusValue = BolusValue(
                    state = bb.u8(),
                    curBolusNow = bb.u16(),
                    curBolusDelay = bb.u16(),
                    remainTime = bb.u16(),
                    bolusType = if (bytes.size > 14) bb.u8() else null
                )
            )

            7, 8 -> CurrentStatus(settingTime, remainAmount, status, pauseValue = PauseValue(bb.u8(), bb.int))

            else -> CurrentStatus(settingTime, remainAmount, status)
        }
    }

    // ---- Bolus ---------------------------------------------------------------------------------

    data class BolusSetting(
        val settingTime: Int,
        val bolus: Int,
        val bolusNow: Int,
        val bolusDelayTime: Int
    )

    fun buildBolus(settingTime: Int, total: Double, immediate: Double, delayMinutes: Int): ByteArray =
        le(16)
            .putInt(settingTime)
            .putShort(AaruyUnits.milliUnits(total).toShort())
            .putShort(0).putShort(0).putShort(0)
            .putShort(AaruyUnits.milliUnits(immediate).toShort())
            .putShort(delayMinutes.toShort())
            .array()

    fun parseBolus(bytes: ByteArray): BolusSetting {
        val bb = wrap(bytes)
        val settingTime = bb.int
        val bolus = bb.u16()
        bb.short; bb.short; bb.short // reserved
        val now = bb.u16()
        val delay = bb.u16()
        return BolusSetting(settingTime, bolus, now, delay)
    }

    // ---- Temp basal ----------------------------------------------------------------------------

    data class TempBasalSetting(val settingTime: Int, val state: Int, val rate: Int, val duration: Int)

    fun buildTempBasal(settingTime: Int, set: Boolean, rate: Double, durationMinutes: Int): ByteArray =
        le(9)
            .putInt(settingTime)
            .put(if (set) 1 else 0)
            .putShort(AaruyUnits.milliUnits(rate).toShort())
            .putShort(durationMinutes.toShort())
            .array()

    fun parseTempBasal(bytes: ByteArray): TempBasalSetting {
        val bb = wrap(bytes)
        return TempBasalSetting(bb.int, bb.u8(), bb.u16(), bb.u16())
    }

    // ---- Basal profile (write opcode 1) --------------------------------------------------------

    data class BasalItem(val startTime: Int, val speed: Int)

    data class BasalInfo(val injectPerDay: Double, val segment: Int, val totalArea: Int, val items: List<BasalItem>)

    fun buildSetupBasal(settingTime: Int, totalBasal: Int, curIndex: Int, info: BasalInfo): ByteArray {
        val buffer = le(8 + 4 + info.items.size * 3)
            .putInt(settingTime)
            .put(totalBasal.toByte())
            .put(curIndex.toByte())
            .put(ByteArray(2))
            .putShort((info.injectPerDay * 10.0).toInt().toShort())
            .put(info.segment.toByte())
            .put(info.totalArea.toByte())
        info.items.forEach {
            buffer.put(it.startTime.toByte())
            buffer.putShort(it.speed.toShort())
        }
        return buffer.array()
    }

    fun parseBasalInfo(bytes: ByteArray): BasalInfo {
        val bb = wrap(bytes)
        val injectPerDay = bb.u16()
        val segment = bb.u8()
        val totalArea = bb.u8()
        val items = ArrayList<BasalItem>()
        while (bb.remaining() >= 3) items.add(BasalItem(bb.u8(), bb.u16()))
        return BasalInfo(injectPerDay / 10.0, segment, totalArea, items)
    }

    // ---- Report device info --------------------------------------------------------------------

    data class ReportDeviceInfo(val settingTime: Int, val deviceType: Int, val version: Int, val serial: Int)

    fun parseReportDevice(bytes: ByteArray): ReportDeviceInfo {
        val bb = wrap(bytes)
        return ReportDeviceInfo(bb.int, bb.u8(), bb.u8(), bb.u16())
    }

    // ---- Simple fixed payloads -----------------------------------------------------------------

    fun buildSetTime(secondsSinceBase: Int): ByteArray = le(4).putInt(secondsSinceBase).array()

    /** Start basal (opcode 7): `uint32 settingTime, u8 1, u8 0`. */
    fun buildStartBasal(settingTime: Int): ByteArray = le(6).putInt(settingTime).put(1).put(0).array()

    /** Cancel bolus (opcode 9): `uint32 settingTime, u8 0`. */
    fun buildCancelBolus(settingTime: Int): ByteArray = le(5).putInt(settingTime).put(0).array()

    fun buildAction(settingTime: Int, action: Int, extra: Byte? = null, extendedPayload: Boolean = false): ByteArray {
        val size = if (extendedPayload) 6 else 5
        val bb = le(size).putInt(settingTime).put(action.toByte())
        if (extendedPayload) bb.put(extra ?: 0)
        return bb.array()
    }

    fun buildHistoryRequest(offset: Int, kind: Int): ByteArray =
        le(6).putInt(offset).put(0).put(kind.toByte()).array()

    fun buildSingleByte(value: Int): ByteArray = byteArrayOf(value.toByte())

    // ---- Helpers -------------------------------------------------------------------------------

    private fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun wrap(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    private fun ByteBuffer.u8(): Int = get().toInt() and 0xFF

    private fun ByteBuffer.u16(): Int = short.toInt() and 0xFFFF
}
