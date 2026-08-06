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
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.extensions.runOnUiThread
import app.aaps.core.ui.toast.ToastUtils
import app.aaps.core.utils.extensions.safeEnable
import app.aaps.pump.equil.EquilConst
import app.aaps.pump.equil.ble.GattAttributes
import app.aaps.pump.equil.driver.definition.ActivationProgress
import app.aaps.pump.equil.driver.definition.BluetoothConnectionState
import app.aaps.pump.equil.keys.EquilStringKey
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.Utils
import app.aaps.pump.lumipod.R
import app.aaps.pump.lumipod.manager.command.CmdCapacityGet
import app.aaps.pump.lumipod.manager.command.CmdLumipodSession
import app.aaps.pump.lumipod.manager.command.CmdPairLumipod
import app.aaps.pump.lumipod.manager.command.CmdRunningModeGet
import app.aaps.pump.lumipod.manager.command.CmdTimeSet
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dagger.android.support.DaggerFragment
import java.util.regex.Pattern
import javax.inject.Inject

class LumipodPairFragment : DaggerFragment() {

    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var blePreCheck: BlePreCheck
    @Inject lateinit var commandQueue: CommandQueue
    @Inject lateinit var equilManager: EquilManager

    private val bluetoothAdapter: BluetoothAdapter? get() = (context?.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager?)?.adapter
    private var settings: ScanSettings? = null
    private var filters: List<ScanFilter>? = null
    private var bleScanner: BluetoothLeScanner? = null
    private var scanning = false
    private val handler = Handler(HandlerThread(this::class.simpleName + "Handler").also { it.start() }.looper)

    private val scanPeriodMillis: Long = 15000
    private var serialNumber = ""
    private var password = ""

    private var textTips: TextView? = null
    private var buttonPair: Button? = null
    private var progressPair: ProgressBar? = null
    private var lumipodPasswordText: TextInputEditText? = null
    private var lumipodTextInputLayout: TextInputLayout? = null
    private var devicesNameText: TextInputEditText? = null
    private var devicesNameInputLayout: TextInputLayout? = null
    private var passwordTextWatcher: TextWatcher? = null
    private var deviceNameTextWatcher: TextWatcher? = null

    private val stopScanAfterTimeoutRunnable = Runnable {
        if (scanning) {
            dismissLoading()
            stopLeDeviceScan()
            runOnUiThread {
                progressPair?.visibility = View.INVISIBLE
                textTips?.visibility = View.VISIBLE
                buttonPair?.text = rh.gs(app.aaps.pump.equil.R.string.equil_retry)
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
        lumipodPasswordText = view.findViewById(R.id.devicesPwd)
        lumipodTextInputLayout = view.findViewById(R.id.devicesPwdLayout)
        devicesNameText = view.findViewById(R.id.devicesName)
        devicesNameInputLayout = view.findViewById(R.id.devicesNameLayout)

        lumipodPasswordText?.setText(preferences.get(EquilStringKey.PairPassword))
        passwordTextWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun afterTextChanged(s: Editable?) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                s?.let { validatePassword(it.toString()) }
            }
        }
        lumipodPasswordText?.addTextChangedListener(passwordTextWatcher)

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
        val pattern = Pattern.compile(rh.gs(app.aaps.pump.equil.R.string.sixhexanumber))
        val matcher = pattern.matcher(deviceName)
        return if (matcher.matches()) {
            devicesNameText?.error = null
            devicesNameInputLayout?.isErrorEnabled = false
            true
        } else {
            devicesNameText?.error = rh.gs(app.aaps.pump.equil.R.string.error_mustbe6hexadidits)
            devicesNameInputLayout?.isErrorEnabled = true
            false
        }
    }

    private fun validatePassword(password: String): Boolean {
        if (password.isEmpty()) {
            lumipodPasswordText?.error = null
            lumipodTextInputLayout?.isErrorEnabled = false
            return true
        }
        val matcher = Pattern.compile(rh.gs(app.aaps.core.validators.R.string.fourhexanumber)).matcher(password)
        return if (matcher.matches()) {
            lumipodPasswordText?.error = null
            lumipodTextInputLayout?.isErrorEnabled = false
            true
        } else {
            lumipodPasswordText?.error = rh.gs(app.aaps.core.validators.R.string.error_mustbe4hexadidits)
            lumipodTextInputLayout?.isErrorEnabled = true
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
            ToastUtils.errorToast(activity, getString(app.aaps.core.ui.R.string.need_connect_permission))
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
                scanRecord.scanRecord?.bytes?.let {
                    if (it.size > 24) {
                        val historyIndex = Utils.bytesToInt(it[24], it[23])
                        equilManager.setStartHistoryIndex(historyIndex)
                        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod historyIndex $historyIndex")
                    }
                }
                handler.removeCallbacks(stopScanAfterTimeoutRunnable)
                stopLeDeviceScan()
                equilManager.equilState?.address = scanRecord.device.address
                equilManager.setSerialNumber(serialNumber)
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

    @SuppressLint("MissingPermission")
    private fun pair(scanResult: BluetoothDevice) {
        pairing = true
        equilManager.setActivationProgress(ActivationProgress.PRIMING)
        equilManager.setBluetoothConnectionState(BluetoothConnectionState.CONNECTED)
        aapsLogger.debug(LTag.PUMPCOMM, "Lumipod pair ${scanResult.name} / ${scanResult.address}")
        commandQueue.customCommand(CmdPairLumipod(scanResult.name.toString(), scanResult.address.toString(), password, aapsLogger, preferences, equilManager), object : Callback() {
            override fun run() {
                if (activity == null) return
                aapsLogger.debug(LTag.PUMPCOMM, "Lumipod pair result ${result.success} / ${result.enacted}")
                if (result.success && result.enacted) {
                    dismissLoading()
                    equilManager.setAddress(scanResult.address.toString())
                    equilManager.setSerialNumber(scanResult.name.toString())
                    ToastUtils.okToast(requireContext(), rh.gs(app.aaps.pump.equil.R.string.equil_success))
                    activity?.finish()
                } else {
                    dismissLoading()
                    showPairError(if (result.success) R.string.lumipod_pair_rejected else app.aaps.pump.equil.R.string.equil_pair_error)
                    val identity = "2a2b54d18fe257a8345b61455e5f8373".toByteArray(Charsets.US_ASCII)
                    val sessionCmd = CmdLumipodSession(identity, aapsLogger, preferences, equilManager)
                    commandQueue.customCommand(sessionCmd, object : Callback() {
                        override fun run() {
                            aapsLogger.debug(LTag.PUMPCOMM, "Lumipod session result: ${result.success}")
                            if (result.success) {
                                commandQueue.customCommand(CmdTimeSet(aapsLogger, preferences, equilManager), null)
                                commandQueue.customCommand(CmdRunningModeGet(aapsLogger, preferences, equilManager), null)
                                commandQueue.customCommand(CmdCapacityGet(aapsLogger, preferences, equilManager), null)
                            }
                        }
                    })
                }
            }
        })
    }

    private fun showPairError(messageRes: Int) {
        runOnUiThread {
            progressPair?.visibility = View.INVISIBLE
            buttonPair?.isClickable = true
            textTips?.visibility = View.VISIBLE
            textTips?.text = rh.gs(messageRes)
            buttonPair?.text = rh.gs(app.aaps.pump.equil.R.string.equil_retry)
            buttonPair?.alpha = 1f
        }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacksAndMessages(null)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        lumipodPasswordText?.removeTextChangedListener(passwordTextWatcher)
        devicesNameText?.removeTextChangedListener(deviceNameTextWatcher)
        buttonPair?.setOnClickListener(null)
        passwordTextWatcher = null
        deviceNameTextWatcher = null
        textTips = null
        buttonPair = null
        progressPair = null
        lumipodPasswordText = null
        lumipodTextInputLayout = null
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
    }
}
