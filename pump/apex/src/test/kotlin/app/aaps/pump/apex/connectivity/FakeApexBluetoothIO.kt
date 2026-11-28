package app.aaps.pump.apex.connectivity

import app.aaps.pump.apex.connectivity.commands.device.DeviceCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow

/**
 * Test double for [ApexBluetoothIO]. Scripts inbound frames and connection drops on demand,
 * records every outbound command so tests can assert what was actually sent — the "Flow of
 * canned PumpCommands + a recorded write log" the plan's Test strategy section calls for.
 */
class FakeApexBluetoothIO : ApexBluetoothIO {

    private val incomingChannel = Channel<PumpCommand>(Channel.UNLIMITED)
    private val connectedChannel = Channel<Boolean>(Channel.CONFLATED)

    override val incoming: Flow<PumpCommand> = incomingChannel.receiveAsFlow()
    override val connected: Flow<Boolean> = connectedChannel.receiveAsFlow()

    val sentCommands = mutableListOf<DeviceCommand>()

    /** Consumed once: makes the next [send] call throw this instead of recording the command. */
    var sendFailure: Throwable? = null

    override suspend fun send(command: DeviceCommand) {
        sendFailure?.let { failure ->
            sendFailure = null
            throw failure
        }
        sentCommands.add(command)
    }

    /** Feed a canned response as if it had just arrived from the pump. */
    suspend fun emitFromPump(command: PumpCommand) {
        incomingChannel.send(command)
    }

    /** Simulate a BLE connection-state change (e.g. a mid-command disconnect). */
    suspend fun setConnected(isConnected: Boolean) {
        connectedChannel.send(isConnected)
    }
}
