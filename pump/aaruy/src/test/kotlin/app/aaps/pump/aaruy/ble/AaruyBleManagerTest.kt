package app.aaps.pump.aaruy.ble

import app.aaps.core.interfaces.pump.ble.BleAdapter
import app.aaps.core.interfaces.pump.ble.BleGatt
import app.aaps.core.interfaces.pump.ble.BleScanner
import app.aaps.core.interfaces.pump.ble.BleTransportListener
import app.aaps.core.interfaces.pump.ble.PairingState
import app.aaps.core.interfaces.pump.ble.ScannedDevice
import app.aaps.pump.aaruy.protocol.AaruyCommands
import app.aaps.pump.aaruy.protocol.AaruyFrame
import app.aaps.pump.aaruy.protocol.AaruyFrameCodec
import app.aaps.shared.tests.AAPSLoggerTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AaruyBleManagerTest {

    private val logger = AAPSLoggerTest()

    private fun manager(scope: TestScope, transport: FakeAaruyTransport) =
        AaruyBleManager(logger, transport, scope)

    @Test
    fun `connect opens gatt and discovers services on link up`() = runTest {
        val transport = FakeAaruyTransport()
        val m = manager(this, transport)

        m.connect("AA:BB:CC")
        assertEquals("AA:BB:CC", transport.gatt.connectAddress)

        transport.linkListener!!.onConnectionStateChanged(true)
        assertTrue(m.connected.value)
        assertEquals(1, transport.gatt.discovers)
    }

    @Test
    fun `ready only after notifications are enabled`() = runTest {
        val transport = FakeAaruyTransport()
        val m = manager(this, transport)

        m.connect("AA:BB:CC")
        transport.linkListener!!.onConnectionStateChanged(true)
        transport.linkListener!!.onServicesDiscovered(true)
        assertEquals(1, transport.gatt.notifications)
        assertFalse(m.ready.value, "not ready until the notify descriptor is written")

        transport.linkListener!!.onDescriptorWritten()
        assertTrue(m.ready.value)
    }

    @Test
    fun `writes queued while one is in flight`() = runTest {
        val transport = FakeAaruyTransport()
        val m = manager(this, transport)
        ready(transport, m)

        m.read(AaruyCommands.READ_CURRENT_STATUS)
        m.read(AaruyCommands.READ_BASIC_PARAM)
        assertEquals(1, transport.gatt.writes.size)

        transport.linkListener!!.onCharacteristicWritten()
        assertEquals(2, transport.gatt.writes.size)
    }

    @Test
    fun `incoming bytes become decoded frames`() = runTest {
        val transport = FakeAaruyTransport()
        val m = manager(this, transport)
        ready(transport, m)
        val frames = collect(m)

        val wire = AaruyFrameCodec.encode(AaruyCommands.TYPE_WRITE, 6, seq = 3, payload = byteArrayOf(1, 2, 3))
        transport.linkListener!!.onCharacteristicChanged(wire)

        assertEquals(1, frames.size)
        assertEquals(6, frames[0].opcode)
    }

    @Test
    fun `connect timeout retries then gives up`() = runTest {
        val transport = FakeAaruyTransport()
        val m = manager(this, transport)

        m.connect("AA:BB:CC")
        repeat(AaruyBleManager.MAX_RETRIES + 1) {
            advanceTimeBy(15_000)
            runCurrent()
        }

        assertEquals(AaruyBleManager.MAX_RETRIES + 1, transport.gatt.connects, "initial attempt + retries")
        assertEquals(AaruyBleManager.MAX_RETRIES + 1, transport.gatt.disconnects)
        assertFalse(m.connected.value)
        assertFalse(m.ready.value)
    }

    @Test
    fun `disconnect closes the link and clears state`() = runTest {
        val transport = FakeAaruyTransport()
        val m = manager(this, transport)
        ready(transport, m)

        m.disconnect()

        assertEquals(1, transport.gatt.disconnects)
        assertEquals(1, transport.gatt.closes)
        assertFalse(m.connected.value)
        assertFalse(m.ready.value)
    }

    private fun ready(transport: FakeAaruyTransport, m: AaruyBleManager) {
        m.connect("AA:BB:CC")
        transport.linkListener!!.onConnectionStateChanged(true)
        transport.linkListener!!.onServicesDiscovered(true)
        transport.linkListener!!.onDescriptorWritten()
    }

    private fun TestScope.collect(m: AaruyBleManager): MutableList<AaruyFrame> {
        val frames = mutableListOf<AaruyFrame>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { m.frames.collect { frames.add(it) } }
        return frames
    }
}

private class FakeAaruyTransport : AaruyBleTransport {

    var linkListener: BleTransportListener? = null
    override val gatt = FakeGatt()

    override val adapter = object : BleAdapter {
        override fun enable() {}
        override fun getDeviceName(address: String): String? = null
        override fun isDeviceBonded(address: String): Boolean = false
        override fun createBond(address: String): Boolean = false
        override fun removeBond(address: String) {}
    }

    override val scanner = object : BleScanner {
        private val flow = MutableSharedFlow<ScannedDevice>()
        override val scannedDevices: SharedFlow<ScannedDevice> = flow
        override fun startScan() {}
        override fun stopScan() {}
    }

    private val _pairingState = MutableStateFlow(PairingState())
    override val pairingState: StateFlow<PairingState> = _pairingState
    override fun updatePairingState(state: PairingState) { _pairingState.value = state }
    override fun setListener(listener: BleTransportListener?) { this.linkListener = listener }

    override var scanAddress: String? = null
    override var onGattError133: (() -> Unit)? = null
}

private class FakeGatt : BleGatt {

    var connectAddress: String? = null
    var connects = 0
    var disconnects = 0
    var closes = 0
    var discovers = 0
    var notifications = 0
    val writes = mutableListOf<ByteArray>()

    override fun connect(address: String): Boolean {
        connectAddress = address
        connects++
        return true
    }

    override fun disconnect() { disconnects++ }
    override fun close() { closes++ }
    override fun discoverServices() { discovers++ }
    override fun findCharacteristics(): Boolean = true
    override fun enableNotifications() { notifications++ }
    override fun writeCharacteristic(data: ByteArray) { writes.add(data) }
    override fun requestConnectionPriority(priority: Int) {}
}
