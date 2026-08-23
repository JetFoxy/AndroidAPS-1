package app.aaps.pump.apex.connectivity

import app.aaps.pump.apex.connectivity.commands.device.DeviceCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import kotlinx.coroutines.flow.Flow

/**
 * The narrow surface Phase 2's command actor (`ApexSession`, not written yet) is meant to
 * depend on instead of ApexBluetooth's concrete GATT callback plumbing — see the "Target shape"
 * and "Test strategy" sections of doc/APEX_CONCURRENCY_REWRITE_PLAN.md. Lives in the test
 * sourceset only: nothing in main implements this yet, it exists purely so [FakeApexBluetoothIO]
 * can stand in for a real BLE connection under `runTest` virtual time ahead of Phase 2 landing.
 */
interface ApexBluetoothIO {
    /** Parsed frames arriving from the pump, in wire order. */
    val incoming: Flow<PumpCommand>

    /** Connection state; drives reconnect-mid-command scenarios in tests. */
    val connected: Flow<Boolean>

    /** Write a command to the pump. Suspends until the write itself completes (not the reply). */
    suspend fun send(command: DeviceCommand)
}
