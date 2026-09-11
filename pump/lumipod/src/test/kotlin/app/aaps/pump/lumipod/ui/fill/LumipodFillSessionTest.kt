package app.aaps.pump.lumipod.ui.fill

import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.pump.equil.manager.command.BaseCmd
import app.aaps.pump.equil.manager.EquilManager
import app.aaps.pump.lumipod.manager.LumipodOperationalState
import app.aaps.pump.lumipod.manager.command.CmdPrimingSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito

class LumipodFillSessionTest {

    @Test
    fun `retryable command retries after reconnect and reports success`() {
        val link = FakePumpLink(results = listOf(result(false), result(true)))
        val session = LumipodFillSession(link, {}, { action -> action() })
        val callback = CountDownLatch(1)
        var success = false

        session.start()
        session.execute(Mockito.mock(BaseCmd::class.java), retryOnReconnect = true) {
            success = it?.success == true
            callback.countDown()
        }

        assertTrue(callback.await(2, TimeUnit.SECONDS))
        assertTrue(success)
        assertEquals(1, link.reconnects)
        session.stop()
    }

    @Test
    fun `stopping while reconnecting completes callback exactly once`() {
        val link = FakePumpLink(connects = false)
        val session = LumipodFillSession(link, {}, { action -> action() })
        val callbackCount = AtomicInteger()
        val callback = CountDownLatch(1)

        session.start()
        session.execute(Mockito.mock(BaseCmd::class.java)) {
            callbackCount.incrementAndGet()
            callback.countDown()
        }
        Thread.sleep(20)
        session.stop()

        assertTrue(callback.await(2, TimeUnit.SECONDS))
        Thread.sleep(20)
        assertEquals(1, callbackCount.get())
        assertEquals(0, link.executeCalls)
        }

    @Test
    fun `non retryable command is executed only once after a failed response`() {
        val link = FakePumpLink(results = listOf(result(false), result(true)))
        val session = LumipodFillSession(link, {}, { action -> action() })
        val callback = CountDownLatch(1)

        session.start()
        session.execute(Mockito.mock(BaseCmd::class.java), retryOnReconnect = false) { callback.countDown() }

        assertTrue(callback.await(2, TimeUnit.SECONDS))
        assertEquals(1, link.executeCalls)
        assertEquals(0, link.reconnects)
        session.stop()
    }

    @Test
    fun `priming command is never retried after a failed response`() {
        val link = FakePumpLink(results = listOf(result(false)))
        val session = LumipodFillSession(link, {}, { action -> action() })
        val callback = CountDownLatch(1)

        session.start()
        session.execute(
            CmdPrimingSet(
                Mockito.mock(app.aaps.core.interfaces.logging.AAPSLogger::class.java),
                Mockito.mock(app.aaps.core.keys.interfaces.Preferences::class.java),
                Mockito.mock(EquilManager::class.java),
                LumipodOperationalState()
            )
        ) {
            callback.countDown()
        }

        assertTrue(callback.await(2, TimeUnit.SECONDS))
        assertEquals(1, link.executeCalls)
        session.stop()
    }

    @Test
    fun `reconnect keeps trying beyond ten failures`() {
        val link = FakePumpLink(connects = false)
        val session = LumipodFillSession(link, {}, { action -> action() }, longArrayOf(0L))

        session.start()
        repeat(100) { if (link.connectAttempts > 10) return@repeat Thread.sleep(1) else Thread.sleep(2) }

        assertTrue(link.connectAttempts > 10)
        session.stop()
    }

    @Test
    fun `commands submitted during reconnect complete in order`() {
        val link = FakePumpLink(connects = false)
        val session = LumipodFillSession(link, {}, { action -> action() }, longArrayOf(0L))
        val callbacks = CountDownLatch(2)
        val order = mutableListOf<Int>()

        session.start()
        session.execute(Mockito.mock(BaseCmd::class.java)) { order += 1; callbacks.countDown() }
        session.execute(Mockito.mock(BaseCmd::class.java)) { order += 2; callbacks.countDown() }
        Thread.sleep(10)
        link.connects = true

        assertTrue(callbacks.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(1, 2), order)
        session.stop()
    }

    private inner class FakePumpLink(
        private val results: List<PumpEnactResult> = emptyList(),
        var connects: Boolean = true
    ) : PumpLink {
        private var connected = false
        private var resultIndex = 0
        var reconnects = 0
        var executeCalls = 0
        var connectAttempts = 0

        override fun connect(): Boolean {
            connectAttempts++
            connected = connects
            return connected
        }

        override fun reconnect(): Boolean {
            reconnects++
            connected = true
            return true
        }

        override fun isUp(): Boolean = connected

        override fun execute(command: BaseCmd): PumpEnactResult {
            executeCalls++
            return results.getOrElse(resultIndex++) { result(true) }
        }
    }

    private fun result(success: Boolean): PumpEnactResult =
        Mockito.mock(PumpEnactResult::class.java).also {
            Mockito.`when`(it.success).thenReturn(success)
        }
}
