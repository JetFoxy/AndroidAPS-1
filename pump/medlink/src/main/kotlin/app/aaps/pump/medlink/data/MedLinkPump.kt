package app.aaps.pump.medlink.data

import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.pump.PumpInsulin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Holds current state of the Medtronic 554/754 pump as reported by the Med-Link dongle.
 * All values are updated from ASCII responses received via BLE notifications.
 *
 * Response formats documented in Med-Link-v3 protocol analysis:
 *   0xAB → comprehensive status (TBR, bolus, basal, battery, reservoir)
 *   0xCE → simple status (running / bolusing / stopped)
 *   0x98 → TBR status (percent, rate, remaining minutes)
 *   0x92 → basal profile (up to 16 segments)
 */
@SingleIn(AppScope::class)
class MedLinkPump @Inject constructor() {

    val pumpType = PumpType.MEDLINK_MEDTRONIC_554_754_VEO

    // Connection
    var isInitialized = false

    private val _lastDataTime = MutableStateFlow(0L)
    val lastDataTime: StateFlow<Long> = _lastDataTime
    fun updateLastDataTime(time: Long) {
        _lastDataTime.value = time
    }

    // Pump status (from 0xCE / 0xAB)
    var isRunning = true
    var isBolusActive = false

    private val _reservoirLevel = MutableStateFlow(PumpInsulin(0.0))
    val reservoirLevel: StateFlow<PumpInsulin> = _reservoirLevel
    fun updateReservoirLevel(units: Double) {
        _reservoirLevel.value = PumpInsulin(units)
    }

    private val _batteryLevel = MutableStateFlow<Int?>(null)
    val batteryLevel: StateFlow<Int?> = _batteryLevel
    fun updateBatteryVoltage(volts: Double) {
        _batteryLevel.value = if (volts > 0) (volts * 100 / 1.6).toInt().coerceIn(0, 100) else null
    }

    // Basal (from 0xAB / 0x92)
    var currentBasalRate = 0.0     // U/h
    var activeBasalProfileIndex = 0
    var basalProfile: List<BasalSegment> = emptyList()

    // TBR (from 0xAB / 0x98)
    var tbrPercent = 0             // 0 = no TBR active
    var tbrDurationMinutes = 0
    var tbrRemainingMinutes = 0

    // Last bolus
    private val _lastBolusTime = MutableStateFlow<Long?>(null)
    val lastBolusTime: StateFlow<Long?> = _lastBolusTime
    private val _lastBolusAmount = MutableStateFlow<PumpInsulin?>(null)
    val lastBolusAmount: StateFlow<PumpInsulin?> = _lastBolusAmount
    fun updateLastBolus(timestamp: Long, units: Double) {
        _lastBolusTime.value = timestamp
        _lastBolusAmount.value = PumpInsulin(units)
    }

    // Last BG (Veo built-in CGM receiver)
    var lastBgMgdl = 0
    var lastBgTimestamp = 0L

    /** Firmware / dongle version string */
    var dongleFirmwareVersion: String = "unknown"

    data class BasalSegment(
        val startMinutes: Int,   // minutes from midnight
        val rateUh: Double,      // U/h
    )
}
