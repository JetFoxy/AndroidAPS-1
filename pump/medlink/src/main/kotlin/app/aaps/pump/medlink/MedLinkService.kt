package app.aaps.pump.medlink

import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.collectResilient
import app.aaps.core.interfaces.rx.events.EventBTChange
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.pump.medlink.ble.MedLinkBluetooth
import app.aaps.pump.medlink.data.MedLinkPump
import app.aaps.pump.medlink.data.MedLinkResponseParser
import app.aaps.pump.medlink.keys.MedLinkStringKey
import app.aaps.pump.medlink.protocol.MedLinkCommandType
import app.aaps.pump.medlink.protocol.MedLinkPumpMessage
import app.aaps.core.objects.workflow.MetroService
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.Timer
import java.util.TimerTask
import kotlin.concurrent.schedule

class MedLinkService : MetroService() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var rxBus: RxBus
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var pumpSync: PumpSync
    @Inject lateinit var notificationManager: NotificationManager
    @Inject lateinit var medLinkBluetooth: MedLinkBluetooth
    @Inject lateinit var pump: MedLinkPump

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var heartbeatTimer: Timer? = null
    private var reconnectTimer: Timer? = null

    inner class LocalBinder : Binder() {
        fun getService(): MedLinkService = this@MedLinkService
    }

    private val binder = LocalBinder()

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        aapsLogger.info(LTag.PUMP, "MedLinkService onCreate")
        setupBleCallbacks()
        subscribeToEvents()
        startConnection()
    }

    override fun onDestroy() {
        aapsLogger.info(LTag.PUMP, "MedLinkService onDestroy")
        heartbeatTimer?.cancel()
        reconnectTimer?.cancel()
        serviceScope.cancel()
        medLinkBluetooth.disconnect()
        super.onDestroy()
    }

    // --- BLE setup ---

    private fun setupBleCallbacks() {
        medLinkBluetooth.onConnected = {
            aapsLogger.info(LTag.PUMP, "Med-Link connected")
            notificationManager.dismiss(NotificationId.PUMP_UNREACHABLE)
            onConnect()
        }
        medLinkBluetooth.onDisconnected = {
            aapsLogger.info(LTag.PUMP, "Med-Link disconnected")
            pump.isInitialized = false
            scheduleReconnect()
        }
        medLinkBluetooth.onCharacteristicChanged = { answer, lastCharacteristic ->
            handleResponse(answer, lastCharacteristic)
        }
    }

    private fun subscribeToEvents() {
        // UNDISPATCHED because RxBus has no replay, so a scheduled collector could miss an event
        // sent before it starts.
        rxBus.toFlow(EventBTChange::class)
            .collectResilient(serviceScope, aapsLogger, LTag.PUMP, start = CoroutineStart.UNDISPATCHED) { event ->
                if (event.state == EventBTChange.Change.DISCONNECT) {
                    aapsLogger.warn(LTag.PUMP, "BT system disconnect detected")
                    medLinkBluetooth.disconnect()
                }
            }
    }

    // --- Connection lifecycle ---

    private fun startConnection() {
        val mac = preferences.getIfExists(MedLinkStringKey.MacAddress)
        medLinkBluetooth.startScan(mac) { device: BluetoothDevice ->
            aapsLogger.info(LTag.PUMP, "Found Med-Link device: ${device.address}")
            medLinkBluetooth.connect(device)
        }
    }

    private fun onConnect() {
        // Initial pump status read
        medLinkBluetooth.enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.GetState, btSleepMs = 1500))
        startHeartbeat()
    }

    private fun scheduleReconnect(delayMs: Long = 10_000L) {
        reconnectTimer?.cancel()
        reconnectTimer = Timer().also {
            it.schedule(delayMs) { startConnection() }
        }
    }

    private fun startHeartbeat() {
        heartbeatTimer?.cancel()
        heartbeatTimer = Timer().also {
            it.schedule(object : TimerTask() {
                override fun run() {
                    if (medLinkBluetooth.isConnected) {
                        medLinkBluetooth.enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.GetState))
                    }
                }
            }, 30_000L, 30_000L)
        }
    }

    // --- Response parsing ---

    private fun handleResponse(answer: String, lastCharacteristic: String) {
        val combined = lastCharacteristic + answer
        when {
            "pump no response" in combined -> {
                aapsLogger.warn(LTag.PUMPBTCOMM, "Pump no response")
                scheduleReconnect(5_000L)
            }
            "ready" in combined || "ok+conn" in combined.lowercase() -> {
                aapsLogger.info(LTag.PUMPBTCOMM, "Dongle ready/connected")
                medLinkBluetooth.commandCompleted()
            }
            "set bolus" in combined -> {
                aapsLogger.info(LTag.PUMPBTCOMM, "Bolus accepted by pump")
                pump.updateLastDataTime(System.currentTimeMillis())
                medLinkBluetooth.commandCompleted()
            }
            else -> {
                MedLinkResponseParser.tryParse(answer, pump)?.let { parsed ->
                    aapsLogger.debug(LTag.PUMPBTCOMM, "Parsed pump state: $parsed")
                    pump.isInitialized = true
                    pump.updateLastDataTime(System.currentTimeMillis())
                }
                medLinkBluetooth.commandCompleted()
            }
        }
    }

    // --- Public API called by MedLinkPumpPlugin ---

    fun deliverBolus(units: Double): Boolean {
        if (!medLinkBluetooth.isConnected) return false
        // Format: "X  5.5\r\n" (double space < 10U, single space >= 10U)
        val arg = if (units < 10.0) "  %.3f".format(units) else " %.3f".format(units)
        medLinkBluetooth.enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.Bolus, argument = arg, btSleepMs = 2000))
        // Confirm with BOLUS amount command
        medLinkBluetooth.enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.BolusAmount, argument = "  %.3f".format(units), btSleepMs = 1000))
        return true
    }

    fun stopPump(): Boolean {
        if (!medLinkBluetooth.isConnected) return false
        medLinkBluetooth.enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.StopPump, btSleepMs = 1500))
        return true
    }

    fun startPump(): Boolean {
        if (!medLinkBluetooth.isConnected) return false
        medLinkBluetooth.enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.StartPump, btSleepMs = 1500))
        return true
    }

    fun requestStatus() {
        medLinkBluetooth.enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.GetState))
    }

    fun requestBasalProfile() {
        medLinkBluetooth.enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.BaseProfile))
    }

    fun requestBolusHistory() {
        medLinkBluetooth.enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.BolusHistory))
        medLinkBluetooth.enqueueCommand(MedLinkPumpMessage(MedLinkCommandType.PreviousBolusHistory))
    }

    val isConnected: Boolean get() = medLinkBluetooth.isConnected
    val isPumpInitialized: Boolean get() = pump.isInitialized
}
