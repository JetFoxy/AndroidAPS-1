package app.aaps.pump.apexcn

import android.content.Intent
import android.os.Binder
import android.os.IBinder
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventBTChange
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.apexcn.connectivity.ApexCnBluetooth
import app.aaps.pump.apexcn.connectivity.CnPacket
import app.aaps.pump.apexcn.connectivity.commands.device.*
import app.aaps.pump.apexcn.connectivity.commands.pump.*
import app.aaps.pump.apexcn.events.EventApexCnPumpDataChanged
import app.aaps.pump.apexcn.interfaces.ApexCnBluetoothCallback
import dagger.android.DaggerService
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import java.util.Timer
import javax.inject.Inject
import kotlin.concurrent.schedule

class ApexCnService : DaggerService(), ApexCnBluetoothCallback {
	@Inject lateinit var aapsLogger: AAPSLogger
	@Inject lateinit var aapsSchedulers: AapsSchedulers
	@Inject lateinit var preferences: Preferences
	@Inject lateinit var rxBus: RxBus
	@Inject lateinit var apexCnBluetooth: ApexCnBluetooth
	@Inject lateinit var status: ApexCnDriverStatus

	companion object {
		private const val HEARTBEAT_INTERVAL_MS = 120000L  // 2 minutes
	}

	private val binder = LocalBinder()
	private val disposable = CompositeDisposable()
	private var heartbeatTimer: Timer? = null
	private var manualDisconnect = false
	private var connectionFinished = false

	inner class LocalBinder : Binder() {
		fun getService(): ApexCnService = this@ApexCnService
	}

	override fun onBind(intent: Intent?): IBinder = binder

	override fun onCreate() {
		super.onCreate()
		aapsLogger.debug(LTag.PUMP, "ApexCnService created")
		apexCnBluetooth.setCallback(this)

		disposable += rxBus
			.toObservable(EventBTChange::class.java)
			.observeOn(aapsSchedulers.io)
			.subscribe({ event ->
				if (event.state == EventBTChange.Change.DISCONNECT) {
					aapsLogger.debug(LTag.PUMP, "System BT disconnect detected")
					apexCnBluetooth.disconnect()
					onDisconnect()
				}
			}, { aapsLogger.error(LTag.PUMP, "Error in BT change handler", it) })
	}

	override fun onDestroy() {
		aapsLogger.debug(LTag.PUMP, "ApexCnService destroyed")
		stopHeartbeat()
		apexCnBluetooth.disconnect()
		disposable.clear()
		super.onDestroy()
	}

	fun connect() {
		aapsLogger.debug(LTag.PUMP, "Connect requested")
		connectionFinished = false
		manualDisconnect = false
		apexCnBluetooth.connect()
	}

	fun disconnect() {
		aapsLogger.debug(LTag.PUMP, "Disconnect requested")
		manualDisconnect = true
		stopHeartbeat()
		apexCnBluetooth.disconnect()
	}

	override fun onConnect() {
		aapsLogger.debug(LTag.PUMP, "Connected to pump")
		status.updateConnectionState(ApexCnDriverStatus.ConnectionState.Connected)

		Thread {
			requestSerialNumber()
			Thread.sleep(500)
			requestTime()
			Thread.sleep(500)
			requestMainInfo()
			Thread.sleep(500)
			startHeartbeat()
			connectionFinished = true
			rxBus.send(EventApexCnPumpDataChanged())
		}.start()
	}

	override fun onDisconnect() {
		aapsLogger.debug(LTag.PUMP, "Disconnected from pump")
		stopHeartbeat()
		connectionFinished = false
		status.updateConnectionState(ApexCnDriverStatus.ConnectionState.Disconnected)

		if (!manualDisconnect) {
			aapsLogger.debug(LTag.PUMP, "Unexpected disconnect, attempting reconnect")
			Thread { connect() }.start()
		}
	}

	override fun onData(data: ByteArray) {
		val packet = CnPacket.decode(data) ?: return
		aapsLogger.debug(LTag.PUMP, "Received packet: opcode=0x${packet.opcode.toString(16).padStart(2, '0')}")

		when (packet.opcode.toInt() and 0xFF) {
			0x94 -> {
				val response = CnBigMainInfoResponse(packet)
				aapsLogger.debug(LTag.PUMP, "Status: insulin=${response.reservoirInsulin}, battery=${response.batteryPercentage}%")
			}
			0x8F -> {
				val response = CnTimeResponse(packet)
				aapsLogger.debug(LTag.PUMP, "Time: ${response.year}-${response.month}-${response.day} ${response.hour}:${response.minute}:${response.second}")
			}
			0xB5 -> {
				val response = CnSerialResponse(packet)
				aapsLogger.debug(LTag.PUMP, "Serial: ${response.serialNumber}")
			}
			0x86 -> {
				val response = CnBolusResponse(packet)
				aapsLogger.debug(LTag.PUMP, "Bolus response: result=${response.result}")
			}
			else -> {
				aapsLogger.debug(LTag.PUMP, "Unknown response opcode: 0x${packet.opcode.toString(16).padStart(2, '0')}")
			}
		}
	}

	private fun sendMainInfoInquire() {
		aapsLogger.debug(LTag.PUMP, "Requesting main info")
		val cmd = CnBigMainInfoInquire()
		apexCnBluetooth.send(cmd.encode())
	}

	private fun requestTime() {
		aapsLogger.debug(LTag.PUMP, "Requesting time")
		val cmd = CnTimeInquire()
		apexCnBluetooth.send(cmd.encode())
	}

	private fun requestSerialNumber() {
		aapsLogger.debug(LTag.PUMP, "Requesting serial number")
		val cmd = CnSerialInquire()
		apexCnBluetooth.send(cmd.encode())
	}

	private fun startHeartbeat() {
		stopHeartbeat()
		heartbeatTimer = Timer("ApexCnService-heartbeat")
		heartbeatTimer?.schedule(0, HEARTBEAT_INTERVAL_MS) {
			requestMainInfo()
		}
	}

	private fun stopHeartbeat() {
		heartbeatTimer?.cancel()
		heartbeatTimer = null
	}

	fun bolus(amount: Double, timestamp: Long) {
		aapsLogger.debug(LTag.PUMP, "Sending bolus: $amount units")
		val cmd = CnBolus(amount, timestamp)
		apexCnBluetooth.send(cmd.encode())
	}

	fun setTempBasal(ratePercent: Double, durationMinutes: Int) {
		aapsLogger.debug(LTag.PUMP, "Setting temp basal: $ratePercent% for $durationMinutes min")
		val cmd = CnTempBasal(ratePercent, durationMinutes)
		apexCnBluetooth.send(cmd.encode())
	}

	fun requestMainInfo() {
		apexCnBluetooth.send(CnBigMainInfoInquire().encode())
	}

	fun setTime() {
		aapsLogger.debug(LTag.PUMP, "Syncing time")
		val cmd = CnTimeSetting.fromCurrentTime()
		apexCnBluetooth.send(cmd.encode())
	}
}
