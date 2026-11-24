package app.aaps.pump.lumipod.ui.pair

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.lifecycle.lifecycleScope
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.extensions.runOnUiThread
import app.aaps.core.utils.extensions.safeEnable
import app.aaps.pump.equil.ble.GattAttributes
import app.aaps.pump.equil.driver.definition.ActivationProgress
import app.aaps.pump.equil.driver.definition.BluetoothConnectionState
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.Utils
import app.aaps.pump.lumipod.R
import app.aaps.pump.lumipod.manager.LumipodIdentity
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.pump.lumipod.manager.command.CmdLumipodSession
import app.aaps.pump.lumipod.manager.command.CmdSmartModeGet
import app.aaps.pump.lumipod.manager.command.CmdSmartModeSet
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import androidx.fragment.app.Fragment
import app.aaps.core.interfaces.di.injectMetroMembers
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.launch
import java.util.regex.Pattern

class LumipodPairFragment : Fragment() {

    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var blePreCheck: BlePreCheck
    @Inject lateinit var commandQueue: CommandQueue
    @Inject lateinit var equilManager: EquilManager
    @Inject lateinit var lumipodOperationalState: LumipodOperationalState

    override fun onAttach(context: Context) {
        context.injectMetroMembers(this)
        super.onAttach(context)
    }

    private val bluetoothAdapter: BluetoothAdapter? get() = (context?.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter
    private var settings: ScanSettings? = null
    private var filters: List<ScanFilter>? = null
    private var bleScanner: BluetoothLeScanner? = null
    private var scanning = false
    private val handler = Handler(HandlerThread(this::class.simpleName + "Handler").also { it.start() }.looper)

    private val scanPeriodMillis: Long = 15000
    private var serialNumber = ""

    private var textTips: TextView? = null
    private var buttonPair: Button? = null
    private var progressPair: ProgressBar? = null
    private var devicesNameText: TextInputEditText? = null
    private var devicesNameInputLayout: TextInputLayout? = null
    private var deviceNameTextWatcher: TextWatcher? = null

    private val stopScanAfterTimeoutRunnable = Runnable {
        if (scanning) {
            dismissLoading()
            stopLeDeviceScan()
            runOnUiThread {
                progressPair?.visibility = View.INVISIBLE
                textTips?.visibility = View.VISIBLE
                buttonPair?.text = rh.gs(R.string.lumipod_retry)
                buttonPair?.isClickable = true
                buttonPair?.alpha = 1f
            }
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.lumipod_pair_serial_number_fragment, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        buttonPair = view.findViewById(R.id.button_pair)
        textTips = view.findViewById(R.id.text_tips)
        progressPair = view.findViewById(R.id.progress_pair)
        devicesNameText = view.findViewById(R.id.devicesName)
        devicesNameInputLayout = view.findViewById(R.id.devicesNameLayout)

        deviceNameTextWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: Editable?) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                s?.let { validateDeviceName(it.toString()) }
            }
        }
        devicesNameText?.addTextChangedListener(deviceNameTextWatcher)

        buttonPair?.setOnClickListener {
            equilManager.setAddress("")
            equilManager.setSerialNumber("")
            serialNumber = devicesNameText?.text?.toString()?.trim() ?: ""
            if (validateDeviceName(serialNumber)) {
                val imm = activity?.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(devicesNameText?.windowToken, 0)
                buttonPair?.isClickable = false
                buttonPair?.alpha = 0.3f
                textTips?.visibility = View.INVISIBLE
                buttonPair?.text = rh.gs(app.aaps.pump.equil.R.string.equil_pair)
                startLeDeviceScan()
            }
        }
    }

    private fun validateDeviceName(deviceName: String): Boolean {
        val matcher = SIX_HEX_DIGITS.matcher(deviceName)
        return if (matcher.matches()) {
            devicesNameText?.error = null
            devicesNameInputLayout?.isErrorEnabled = false
            true
        } else {
            devicesNameText?.error = rh.gs(R.string.lumipod_error_must_be_6_hex_digits)
            devicesNameInputLayout?.isErrorEnabled = true
            false
        }
    }

    override fun onResume() {
        super.onResume()
        prepareForScanning()
    }

    private fun prepareForScanning() {
        val checkOK = activity?.let { blePreCheck.prerequisitesCheck(it as AppCompatActivity) }
        if (checkOK == true) {
            bleScanner = bluetoothAdapter?.bluetoothLeScanner
            settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            filters = listOf(
                ScanFilter.Builder().setServiceUuid(
                    ParcelUuid.fromString(GattAttributes.SERVICE_RADIO)
                ).build()
            )
        } else {
            activity?.let { Toast.makeText(it, getString(app.aaps.core.ui.R.string.need_connect_permission), Toast.LENGTH_LONG).show() }
            activity?.finish()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLeDeviceScan() {
        if (bleScanner == null) {
            aapsLogger.error(LTag.PUMPBTCOMM, "Lumipod startLeDeviceScan failed: bleScanner is null")
            return
        }
        scanning = true
        progressPair?.visibility = View.VISIBLE
        handler.postDelayed(stopScanAfterTimeoutRunnable, scanPeriodMillis)
        if (bluetoothAdapter?.isEnabled != true) bluetoothAdapter?.safeEnable(waitMilliseconds = 3000)
        bleScanner?.startScan(filters, settings, bleScanCallback)
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod startLeDeviceScan: Scanning Start")
    }

    private var pairing = false

    @SuppressLint("MissingPermission")
    private val bleScanCallback: ScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, scanRecord: ScanResult) {
            if (pairing) return
            aapsLogger.debug(LTag.PUMPBTCOMM, scanRecord.toString())
            val name = scanRecord.device.name
            if (!TextUtils.isEmpty(name) && name.startsWith(EQUIL_NAME_PREFIX) && name.contains(serialNumber)) {
                // Set before any further work: onScanResult fires once per advertisement packet
                // (every ~20-100ms) and Android can have several already queued for delivery before
                // stopScan() below actually takes effect. Setting `pairing` only inside pair() (as
                // before) left a window where multiple already-queued callbacks all still saw
                // pairing==false and each built and ran its own competing CmdLumipodSession.
                pairing = true
                scanRecord.scanRecord?.bytes?.let {
                    if (it.size > 24) {
                        val historyIndex = Utils.bytesToInt(it[24], it[23])
                        equilManager.setStartHistoryIndex(historyIndex)
                        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod historyIndex $historyIndex")
                    }
                }
                handler.removeCallbacks(stopScanAfterTimeoutRunnable)
                stopLeDeviceScan()
                pair(scanRecord.device)
            }
        }

        override fun onBatchScanResults(results: List<ScanResult>) {}
    }

    private fun stopLeDeviceScan() {
        if (scanning) {
            scanning = false
            if (bluetoothAdapter?.isEnabled == true && bluetoothAdapter?.state == BluetoothAdapter.STATE_ON)
                if (context?.let { ActivityCompat.checkSelfPermission(it, Manifest.permission.BLUETOOTH_SCAN) } == PackageManager.PERMISSION_GRANTED) {
                    bleScanner?.stopScan(bleScanCallback)
                }
            aapsLogger.debug(LTag.PUMPBTCOMM, "Lumipod stopLeDeviceScan: Scanning Stop")
        }
    }

    /**
     * Pairing is the session handshake ([CmdLumipodSession]); there is no separate pairing protocol.
     * The pump binds to the first identity it sees after being unbound, so the identity is created
     * and persisted before the handshake starts.
     *
     * `equilManager.setAddress()`/`setSerialNumber()` must happen *before* building the command:
     * [CmdLumipodSession] reads the address and the serial (which derives the round-1 key) from
     * `equilManager.equilState`.
     */
    @SuppressLint("MissingPermission")
    private fun pair(scanResult: BluetoothDevice) {
        pairing = true
        equilManager.setActivationProgress(ActivationProgress.PRIMING)
        equilManager.setBluetoothConnectionState(BluetoothConnectionState.CONNECTED)
        equilManager.setAddress(scanResult.address.toString())
        equilManager.setSerialNumber(scanResult.name.toString())
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod pair ${scanResult.name} / ${scanResult.address}")
        // Persisted before the handshake: once the pump binds to it there is no way back without it.
        val identity = LumipodIdentity.getOrCreateForPairing(preferences)
        val sessionCmd = CmdLumipodSession(identity, aapsLogger, preferences, equilManager, lumipodOperationalState)
        viewLifecycleOwner.lifecycleScope.launch {
            val result = commandQueue.customCommand(sessionCmd)
            if (activity == null) return@launch
            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod pair result ${result.success}")
            if (result.success) {
                // The pump reliably redelivers round-3's response a second time ~150-300ms after
                // the first. Sleeping here before returning to the caller keeps EquilBLE.baseCmd
                // pointed at the now-completed CmdLumipodSession long enough for its own
                // `completed` guard to absorb that duplicate -- same reasoning as
                // LumipodPumpPlugin.sessionDrainDelayMs.
                SystemClock.sleep(400)
                // P.SM4: a pod moved off the official app can still be in smart mode, where it may
                // change basal/suspend delivery on its own. Read it now and disable it here; a failed
                // or missing reply is logged but never blocks pairing.
                try {
                    val getCmd = CmdSmartModeGet(aapsLogger, preferences, equilManager, lumipodOperationalState)
                    val getResult = commandQueue.customCommand(getCmd)
                    val state = getCmd.value
                    if (!getResult.success || state == null) {
                        aapsLogger.warn(LTag.PUMPCOMM, "Lumipod smart mode at pairing: state unavailable; continuing pairing")
                    } else {
                        aapsLogger.warn(LTag.PUMPCOMM, "Lumipod smart mode at pairing: state=$state")
                        if (state != 0) {
                            val setCmd = CmdSmartModeSet(false, aapsLogger, preferences, equilManager, lumipodOperationalState)
                            val setResult = commandQueue.customCommand(setCmd)
                            aapsLogger.warn(LTag.PUMPCOMM, "Lumipod smart mode disable at pairing: success=${setResult.success && setCmd.ackOk}")
                        }
                    }
                } catch (e: Exception) {
                    aapsLogger.warn(LTag.PUMPCOMM, "Lumipod smart mode check at pairing failed: ${e.message}; continuing pairing")
                }
                dismissLoading()
                activity?.let { Toast.makeText(it, rh.gs(app.aaps.pump.equil.R.string.equil_success), Toast.LENGTH_SHORT).show() }
                activity?.finish()
            } else {
                dismissLoading()
                showPairError(if (sessionCmd.rejectedByPump) R.string.lumipod_pair_rejected else app.aaps.pump.equil.R.string.equil_pair_error)
            }
        }
    }

    private fun showPairError(messageRes: Int) {
        runOnUiThread {
            progressPair?.visibility = View.INVISIBLE
            buttonPair?.isClickable = true
            textTips?.visibility = View.VISIBLE
            textTips?.text = rh.gs(messageRes)
            buttonPair?.text = rh.gs(R.string.lumipod_retry)
            buttonPair?.alpha = 1f
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacksAndMessages(null)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        devicesNameText?.removeTextChangedListener(deviceNameTextWatcher)
        buttonPair?.setOnClickListener(null)
        deviceNameTextWatcher = null
        textTips = null
        buttonPair = null
        progressPair = null
        devicesNameText = null
        devicesNameInputLayout = null
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        handler.looper.quitSafely()
    }

    private fun showLoading() {}

    private fun dismissLoading() {
        runOnUiThread {
            progressPair?.visibility = View.INVISIBLE
        }
    }

    companion object {

        private const val EQUIL_NAME_PREFIX = "Equil - "
        private val SIX_HEX_DIGITS: Pattern = Pattern.compile("[0-9A-Fa-f]{6}")
    }
}
