package app.aaps.pump.xindana

import app.aaps.core.data.pump.defs.DoseStepSize
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpRate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class XindanaPump {
	val manufacturer = ManufacturerType.Apex
	val model = PumpType.XINDANA
	var serialNumber = ""

	private val _lastDataTime = MutableStateFlow(0L)
	val lastDataTime: StateFlow<Long> = _lastDataTime

	private val _lastBolusTime = MutableStateFlow<Long?>(null)
	val lastBolusTime: StateFlow<Long?> = _lastBolusTime

	private val _lastBolusAmount = MutableStateFlow<PumpInsulin?>(null)
	val lastBolusAmount: StateFlow<PumpInsulin?> = _lastBolusAmount

	private val _reservoirLevel = MutableStateFlow(PumpInsulin(300.0))
	val reservoirLevel: StateFlow<PumpInsulin> = _reservoirLevel

	private val _batteryLevel = MutableStateFlow<Int?>(null)
	val batteryLevel: StateFlow<Int?> = _batteryLevel

	val baseBasalRate = PumpRate(0.05)

	fun updateLastDataTime(time: Long) {
		_lastDataTime.value = time
	}

	fun updateLastBolus(time: Long?, amount: Double?) {
		_lastBolusTime.value = time
		_lastBolusAmount.value = if (amount != null) PumpInsulin(amount) else null
	}

	fun updateReservoirLevel(level: Double) {
		_reservoirLevel.value = PumpInsulin(level)
	}

	fun updateBatteryLevel(level: Int?) {
		_batteryLevel.value = level
	}
}
