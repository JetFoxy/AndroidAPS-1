package app.aaps.pump.lumipod.ui.fill

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.TextView
import app.aaps.core.interfaces.di.injectMetroMembers
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.extensions.runOnUiThread
import app.aaps.pump.equil.database.EquilHistoryRecord
import app.aaps.pump.equil.database.EquilHistoryRecordDao
import app.aaps.pump.equil.database.ResolvedResult
import app.aaps.pump.equil.driver.definition.ActivationProgress
import app.aaps.pump.equil.driver.definition.BluetoothConnectionState
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.equil.manager.command.BaseCmd
import app.aaps.pump.lumipod.LumipodPumpPlugin
import app.aaps.pump.lumipod.R
import app.aaps.pump.lumipod.manager.LumipodCommandOwner
import app.aaps.pump.lumipod.manager.LumipodCommandOwnerTimeoutException
import app.aaps.pump.lumipod.manager.command.CmdFillAction
import app.aaps.pump.lumipod.manager.command.CmdFillBusyGet
import app.aaps.pump.lumipod.manager.command.CmdFillProgressGet
import app.aaps.pump.lumipod.manager.command.CmdFillHeartbeat
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.pump.lumipod.manager.command.CmdModelSet
import app.aaps.pump.lumipod.manager.command.CmdPrimingSet
import app.aaps.pump.lumipod.manager.command.CmdTimeSet
import dev.zacsweers.metro.Inject

class LumipodFillFragment : LumipodWizardBaseFragment() {

    override val contentLayoutId: Int = R.layout.lumipod_fill_fragment

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var equilManager: EquilManager
    @Inject lateinit var lumipodPumpPlugin: LumipodPumpPlugin
    @Inject lateinit var lumipodCommandOwner: LumipodCommandOwner
    @Inject lateinit var lumipodOperationalState: LumipodOperationalState
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var equilHistoryRecordDao: EquilHistoryRecordDao
    @Inject lateinit var aapsSchedulers: AapsSchedulers
    @Inject lateinit var pumpEnactResultProvider: () -> PumpEnactResult

    override fun onAttach(context: Context) {
        context.injectMetroMembers(this)
        super.onAttach(context)
    }

    private var status: TextView? = null
    private var fillButton: Button? = null
    private var prepareButton: Button? = null
    private var confirmButton: Button? = null
    private val handler = Handler(Looper.getMainLooper())
    private val sendNextFillRunnable = Runnable { sendNextFillAction() }
    private var holding = false
    private var commandPending = false
    private var successfulActions = 0
    private var prepared = false
    private var confirmInFlight = false
    private var holdStartedAt = 0L
    private var lastSendAt = 0L
    private var sendCount = 0
    private lateinit var fillSession: LumipodFillSession
    private var reconnectFailureCount = 0
    private var busyPolling = false
    private var busyPollCount = 0
    private val busyPollRunnable = Runnable { pollRewindBusy() }
    private var keepalivePending = false
    private val keepaliveRunnable = Runnable { sendKeepalive() }
    private var heartbeatPending = false
    private val heartbeatRunnable = Runnable { sendHeartbeat() }
    private val dropDetector = FillDropDetector()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        status = view.findViewById(R.id.lumipod_fill_status)
        fillButton = view.findViewById(R.id.lumipod_fill_action)
        prepareButton = view.findViewById(R.id.lumipod_fill_prepare)
        confirmButton = view.findViewById(R.id.lumipod_fill_confirm)
        updateButtonState()
        status?.setText(R.string.lumipod_fill_connecting)
        setWizardStep(R.string.lumipod_fill_step_prepare)
        lumipodPumpPlugin.holdConnectionForFill(true)
        fillSession = LumipodFillSession(object : PumpLink {
            override fun connect(): Boolean {
                lumipodPumpPlugin.connect("fill wizard")
                return lumipodOperationalState.isActive && isBleConnected()
            }

            override fun reconnect(): Boolean {
                lumipodOperationalState.clear()
                lumipodPumpPlugin.connect("fill recovery")
                return lumipodOperationalState.isActive && isBleConnected()
            }

            override fun isUp(): Boolean = lumipodOperationalState.isActive && isBleConnected()

            // PLAN O.2: route through the shared LumipodCommandOwner instead of calling
            // equilManager.executeCmd directly, so this fill screen's commands are serialised
            // against AAPS CommandQueue-driven traffic (bolus/TBR/basal profile) on the same
            // single worker -- see LumipodCommandOwner's kdoc. This LumipodFillSession instance
            // still owns the fill screen's own reconnect/backoff/UI-state lifecycle unchanged.
            override fun execute(command: BaseCmd): PumpEnactResult =
                try {
                    lumipodCommandOwner.runBlocking(
                        pumpEnactResultProvider().success(false).enacted(false).comment(lumipodPumpPlugin.rh.gs(R.string.lumipod_command_owner_unavailable))
                    ) { equilManager.executeCmd(command) }
                } catch (e: LumipodCommandOwnerTimeoutException) {
                    // Rewind/fill commands actuate the pump -- the command may still be running on
                    // the owner's worker and may still complete (see LumipodCommandOwner kdoc,
                    // "bounded wait"). Do not report a plain failure: that is exactly the shape that
                    // caused pump/apex's lost-ACK double dose if a caller resends on the back of it.
                    aapsLogger.error(LTag.PUMPCOMM, "Lumipod fill execute: ${e.message} -- outcome UNKNOWN, do not resend blindly")
                    pumpEnactResultProvider().success(false).enacted(false)
                        .comment(lumipodPumpPlugin.rh.gs(R.string.lumipod_command_unknown_stalled))
                }
        }, onState = { state ->
            runOnUiThread {
                if (state == LumipodFillSession.State.RECONNECTING) {
                    reconnectFailureCount++
                    status?.setText(if (reconnectFailureCount >= 10) R.string.lumipod_fill_check_pump else R.string.lumipod_fill_reconnecting)
                } else if (state == LumipodFillSession.State.READY) {
                    reconnectFailureCount = 0
                    if (!prepared) status?.setText(R.string.lumipod_fill_instructions)
                }
                updateButtonState()
            }
        })
        fillSession.start()
        scheduleHeartbeat()
        scheduleKeepalive()
        prepareButton?.setOnClickListener { prepareForFill() }
        fillButton?.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startFillHold()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    stopFillHold()
                    true
                }
                else -> true
            }
        }
        confirmButton?.setOnClickListener { confirmDrop() }
    }

    private fun isBleConnected(): Boolean = equilManager.equilState?.bluetoothConnectionState == BluetoothConnectionState.CONNECTED

    private fun startFillHold() {
        if (!prepared) {
            status?.setText(R.string.lumipod_fill_prepare_first)
            updateButtonState()
            return
        }
        if (sendCount >= MAX_SENDS) {
            status?.setText(R.string.lumipod_fill_limit_reached)
            updateButtonState()
            return
        }
        if (keepalivePending) {
            status?.setText(R.string.lumipod_fill_connecting)
            return
        }
        if (commandPending) {
            status?.setText(R.string.lumipod_fill_connecting)
            return
        }
        if (holding || confirmInFlight || keepalivePending) return
        holding = true
        dropDetector.reset()
        // Only the idle keepalive pauses during a hold. The heartbeat must keep running THROUGH the
        // hold -- the official app interleaves 06 00 inside its fill bursts, and a fill that goes
        // ~14 s without one gets silently dropped by the pump (see Plan E). Its chain is
        // self-sustaining (each success reschedules the next), so cancelling the pending callback
        // here would stop it permanently: nothing re-arms it while holding, and stopFillHold()
        // only restarts the keepalive.
        handler.removeCallbacks(keepaliveRunnable)
        holdStartedAt = SystemClock.elapsedRealtime()
        status?.setText(R.string.lumipod_fill_instructions)
        updateButtonState()
        sendNextFillAction()
    }

    private fun sendNextFillAction() {
        if (!holding || commandPending) return
        if (heartbeatPending || keepalivePending) {
            handler.postDelayed(sendNextFillRunnable, HEARTBEAT_RETRY_MS)
            return
        }
        if (SystemClock.elapsedRealtime() - holdStartedAt >= MAX_HOLD_MS || sendCount >= MAX_SENDS) {
            stopFillHold(true)
            return
        }
        commandPending = true
        sendCount++
        lastSendAt = SystemClock.elapsedRealtime()
        val command = CmdFillAction(aapsLogger, preferences, equilManager, lumipodOperationalState)
        fillSession.execute(command, retryOnReconnect = true) { result ->
            runOnUiThread {
                commandPending = false
                if (result?.success != true) {
                    aapsLogger.warn(LTag.PUMPCOMM, "Lumipod fill action failed")
                    stopFillHold(showConfirmation = false)
                    status?.setText(R.string.lumipod_fill_may_be_complete)
                    updateButtonState()
                    return@runOnUiThread
                }
                successfulActions++
                if (dropDetector.onProgressSample(command.progress)) {
                    // PLAN M.2: do not stop the hold automatically on detection. Bubbles produce a
                    // SUSTAINED run of non-zero progress (not isolated spikes), so no debounce
                    // threshold can tell a bubble from a real drop -- the L.2 debounce only turned
                    // "stops every pulse" into "stops every 3". Just surface the hint and make the
                    // confirm button reachable; the operator releases the button when they see the
                    // drop, which is what they do anyway (PLAN G). MAX_SENDS / MAX_HOLD_MS remain
                    // the only automatic stops.
                    status?.setText(R.string.lumipod_fill_contact_detected)
                    showDropConfirmation()
                }
                if (holding) {
                    val elapsed = SystemClock.elapsedRealtime() - lastSendAt
                    handler.postDelayed(sendNextFillRunnable, (FILL_PERIOD_MS - elapsed).coerceAtLeast(0L))
                } else {
                    showDropConfirmation()
                    scheduleKeepalive()
                }
            }
        }
    }

    private fun stopFillHold(hitLimit: Boolean = false, showConfirmation: Boolean = true) {
        holding = false
        handler.removeCallbacks(sendNextFillRunnable)
        if (hitLimit) status?.setText(R.string.lumipod_fill_limit_reached)
        if (showConfirmation && successfulActions > 0) showDropConfirmation()
        updateButtonState()
        if (!holding && !commandPending) scheduleKeepalive()
    }

    private fun showDropConfirmation() {
        setWizardStep(R.string.lumipod_fill_step_confirm)
        confirmButton?.visibility = View.VISIBLE
    }

    private fun prepareForFill() {
        prepared = false
        handler.removeCallbacks(keepaliveRunnable)
        handler.removeCallbacks(heartbeatRunnable)
        updateButtonState()
        status?.setText(R.string.lumipod_fill_preparing)
        setWizardStep(R.string.lumipod_fill_step_prepare)
        fillSession.execute(CmdPrimingSet(aapsLogger, preferences, equilManager, lumipodOperationalState), retryOnReconnect = false) { result ->
            runOnUiThread {
                if (result?.success == true) {
                    busyPolling = true
                    busyPollCount = 0
                    pollRewindBusy()
                } else {
                    status?.setText(R.string.lumipod_fill_failed)
                    updateButtonState()
                }
            }
        }
    }

    private fun pollRewindBusy() {
        if (!busyPolling) return
        if (++busyPollCount > MAX_BUSY_POLLS) {
            busyPolling = false
            status?.setText(R.string.lumipod_fill_prepare_timeout)
            updateButtonState()
            return
        }
        val command = CmdFillBusyGet(aapsLogger, preferences, equilManager, lumipodOperationalState)
        fillSession.execute(command, retryOnReconnect = true) { result ->
            runOnUiThread {
                if (!busyPolling) return@runOnUiThread
                if (result?.success != true) {
                    status?.setText(R.string.lumipod_fill_reconnecting)
                    handler.postDelayed(busyPollRunnable, BUSY_POLL_INTERVAL_MS)
                } else if (!command.busy) {
                    busyPolling = false
                    prepared = true
                    setWizardStep(R.string.lumipod_fill_step_fill)
                    status?.setText(R.string.lumipod_fill_instructions)
                    updateButtonState()
                    scheduleHeartbeat()
                    scheduleKeepalive()
                } else {
                    handler.postDelayed(busyPollRunnable, BUSY_POLL_INTERVAL_MS)
                }
            }
        }
    }

    private fun confirmDrop() {
        confirmInFlight = true
        handler.removeCallbacks(keepaliveRunnable)
        handler.removeCallbacks(heartbeatRunnable)
        updateButtonState()
        status?.setText(R.string.lumipod_fill_starting_delivery)
        fillSession.execute(CmdTimeSet(aapsLogger, preferences, equilManager, lumipodOperationalState), retryOnReconnect = false) { result ->
            runOnUiThread {
                if (result?.success == true) {
                    sendRunMode()
                } else {
                    finishConfirm(false)
                }
            }
        }
    }

    private fun sendRunMode() {
        fillSession.execute(CmdModelSet(1, aapsLogger, preferences, equilManager, lumipodOperationalState), retryOnReconnect = false) { result ->
            runOnUiThread {
                if (result?.success != true) {
                    finishConfirm(false)
                    return@runOnUiThread
                }
                // The pair screen marks the pod PRIMING; without this transition the persisted
                // state stayed PRIMING for the rest of the pod's life (HW 2026-11-25: every bolus
                // after a completed fill was refused as "still priming").
                equilManager.setActivationProgress(ActivationProgress.COMPLETED)
                val timestamp = System.currentTimeMillis()
                val serial = equilManager.equilState?.serialNumber ?: ""
                // Room refuses main-thread access, and this callback now arrives on the main thread:
                // LumipodFillSession.report() marshals through mainHandler (PLAN H), so after PLAN O.2
                // routed the fill screen through the command owner this insert started running on the
                // looper and crashed the app with IllegalStateException. The DB write is independent
                // of the UI updates below, so it goes to the io scheduler while they stay here.
                aapsSchedulers.io.scheduleDirect {
                    equilHistoryRecordDao.insert(
                        EquilHistoryRecord(
                            id = timestamp,
                            type = EquilHistoryRecord.EventType.FILL,
                            timestamp = timestamp,
                            serialNumber = serial,
                            resolvedAt = timestamp,
                            resolvedStatus = ResolvedResult.SUCCESS
                        )
                    )
                }
                (activity as? LumipodFillActivity)?.markCompleted()
                confirmButton?.visibility = View.GONE
                setWizardStep(R.string.lumipod_fill_step_done)
                status?.setText(R.string.lumipod_fill_done)
                handler.postDelayed({ activity?.finish() }, COMPLETION_DISPLAY_MS)
            }
        }
    }

    private fun finishConfirm(success: Boolean) {
        if (success) return
        runOnUiThread {
            confirmInFlight = false
            updateButtonState()
            status?.setText(R.string.lumipod_fill_failed)
        }
    }

    private fun scheduleKeepalive() {
        if (holding || commandPending || busyPolling || confirmInFlight || keepalivePending || heartbeatPending) return
        handler.removeCallbacks(keepaliveRunnable)
        handler.postDelayed(keepaliveRunnable, KEEPALIVE_INTERVAL_MS)
    }

    private fun sendKeepalive() {
        if (holding || commandPending || busyPolling || confirmInFlight || keepalivePending || heartbeatPending) return
        keepalivePending = true
        val command = CmdFillProgressGet(aapsLogger, preferences, equilManager, lumipodOperationalState)
        fillSession.execute(command, retryOnReconnect = true) { result ->
            runOnUiThread {
                keepalivePending = false
                if (result?.success == true) {
                    scheduleKeepalive()
                } else {
                    status?.setText(R.string.lumipod_fill_reconnecting)
                    scheduleKeepalive()
                }
            }
        }
    }

    private fun scheduleHeartbeat() {
        if (confirmInFlight || heartbeatPending) return
        handler.removeCallbacks(heartbeatRunnable)
        handler.postDelayed(heartbeatRunnable, HEARTBEAT_INTERVAL_MS)
    }

    private fun sendHeartbeat() {
        if (confirmInFlight || heartbeatPending) return
        if (commandPending || keepalivePending || busyPolling) {
            handler.postDelayed(heartbeatRunnable, HEARTBEAT_RETRY_MS)
            return
        }
        heartbeatPending = true
        fillSession.execute(CmdFillHeartbeat(aapsLogger, preferences, equilManager, lumipodOperationalState), retryOnReconnect = true) { result ->
            runOnUiThread {
                heartbeatPending = false
                if (result?.success == true) {
                    scheduleHeartbeat()
                } else {
                    status?.setText(R.string.lumipod_fill_reconnecting)
                    scheduleHeartbeat()
                }
            }
        }
    }

    override fun onDestroyView() {
        fillSession.stop()
        stopFillHold()
        handler.removeCallbacksAndMessages(null)
        busyPolling = false
        prepared = false
        commandPending = false
        handler.removeCallbacks(keepaliveRunnable)
        handler.removeCallbacks(heartbeatRunnable)
        lumipodPumpPlugin.holdConnectionForFill(false)
        fillButton?.setOnTouchListener(null)
        prepareButton?.setOnClickListener(null)
        confirmButton?.setOnClickListener(null)
        status = null
        fillButton = null
        prepareButton = null
        confirmButton = null
        super.onDestroyView()
    }

    override fun onPause() {
        fillSession.stop()
        stopFillHold()
        busyPolling = false
        commandPending = false
        handler.removeCallbacks(keepaliveRunnable)
        handler.removeCallbacks(heartbeatRunnable)
        updateButtonState()
        lumipodPumpPlugin.holdConnectionForFill(false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::fillSession.isInitialized) {
            lumipodPumpPlugin.holdConnectionForFill(true)
            fillSession.start()
            scheduleHeartbeat()
            scheduleKeepalive()
            if (prepared) verifyPreparedAfterResume()
        }
    }

    private fun verifyPreparedAfterResume() {
        busyPolling = true
        val command = CmdFillBusyGet(aapsLogger, preferences, equilManager, lumipodOperationalState)
        fillSession.execute(command, retryOnReconnect = true) { result ->
            busyPolling = false
            if (result?.success != true) {
                status?.setText(R.string.lumipod_fill_reconnecting)
            } else if (command.busy) {
                prepared = false
                status?.setText(R.string.lumipod_fill_prepare_first)
                updateButtonState()
            } else {
                updateButtonState()
            }
        }
    }

    private fun updateButtonState() {
        // Deliberately NOT gated on keepalivePending/holding/commandPending: a disabled View stops
        // receiving touch events, so ACTION_DOWN/ACTION_UP would be lost. That is what previously
        // let a hold run to the MAX_HOLD_MS cap instead of stopping on release. Transient busy
        // states are handled by the guards in startFillHold(), which report them in the status text.
        fillButton?.isEnabled = prepared && !confirmInFlight && sendCount < MAX_SENDS
        prepareButton?.isEnabled = !prepared && !busyPolling && !confirmInFlight
        confirmButton?.isEnabled = !confirmInFlight && !holding && successfulActions > 0
    }

    companion object {
        private const val FILL_PERIOD_MS = 280L
        // MAX_SENDS / MAX_HOLD_MS are runaway-motor backstops, NOT the intended stop condition.
        // The intended stops are the user releasing the button and drop detection (progress != 0).
        //
        // Do NOT tidy these back down. Counting 02 07 78 fill pulses in the reference captures of
        // the OFFICIAL app performing one COMPLETE fill:
        //     captures/official_fill_260811_110101.log   164 pulses
        //     captures/official_drop_260811_112431.log   174 pulses
        // i.e. ~55 s of continuous holding at the measured ~3.2 Hz. The previous values
        // (160 sends / 45 s) sat *below* that physical requirement, so a fill could never finish:
        // the 2026-08-11 hardware pass died on "limit reached" at the 161st pulse
        // (29 + 24 + 79 + 29 across four holds). sendCount is deliberately cumulative across all
        // holds in a screen session, so the cap has to clear the whole-fill total, not one hold.
        // 400 sends / 120 s leave roughly 2x headroom over the observed requirement.
        internal const val MAX_HOLD_MS = 120_000L
        internal const val MAX_SENDS = 400
        private const val BUSY_POLL_INTERVAL_MS = 250L
        private const val MAX_BUSY_POLLS = 60
        private const val KEEPALIVE_INTERVAL_MS = 5000L
        private const val HEARTBEAT_INTERVAL_MS = 5000L
        private const val HEARTBEAT_RETRY_MS = 100L
        private const val COMPLETION_DISPLAY_MS = 1000L
    }
}
