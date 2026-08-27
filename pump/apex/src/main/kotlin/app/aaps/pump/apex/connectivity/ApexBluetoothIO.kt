package app.aaps.pump.apex.connectivity

import app.aaps.pump.apex.connectivity.commands.device.DeviceCommand
import app.aaps.pump.apex.connectivity.commands.pump.PumpCommand
import kotlinx.coroutines.flow.Flow

/**
 * The narrow surface [ApexCommandActor] depends on instead of [ApexBluetooth]'s concrete GATT
 * callback plumbing — see the "Target shape" and "Test strategy" sections of
 * doc/APEX_CONCURRENCY_REWRITE_PLAN.md.
 *
 * [ApexBluetooth] does not implement this yet: its `send()` is still synchronous, because its
 * callers in `ApexService` are. Conformance lands with the actor cutover commit that absorbs
 * them. Until then the only implementation is the test double, `FakeApexBluetoothIO`.
 */
interface ApexBluetoothIO {
    /** Parsed frames arriving from the pump, in wire order. */
    val incoming: Flow<PumpCommand>

    /** Connection state; drives reconnect-mid-command scenarios in tests. */
    val connected: Flow<Boolean>

    /** Write a command to the pump. Suspends until the write itself completes (not the reply). */
    suspend fun send(command: DeviceCommand)
}
