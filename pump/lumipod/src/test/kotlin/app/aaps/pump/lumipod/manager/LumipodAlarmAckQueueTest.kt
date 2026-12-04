package app.aaps.pump.lumipod.manager

import app.aaps.pump.equil.events.EventEquilAlarm
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * HW 2026-11-25: the single `lastPumpAlarm` field made the Clear button ack reservoir-low while the
 * pod's latch was an occlusion, and it could change again while the tap sat in the command queue.
 * This queue keeps every unacknowledged alert event so the button can acknowledge the active ones.
 */
class LumipodAlarmAckQueueTest {

    private fun alarm(
        index: Int,
        port: Int,
        type: Int,
        level: Int,
        parm: Int? = 0
    ) = EventEquilAlarm("x", port = port, type = type, level = level, parm = parm, eventIndex = index)

    @Test
    fun `remembers occlusion with parm as event value`() {
        val queue = LumipodAlarmAckQueue()

        queue.remember(alarm(37, 4, 2, 2, parm = 5))

        assertEquals(
            listOf(LumipodAlarmAckQueue.Target(37, LumipodAlarmEvent.ALARM_PUMP_OCCLUSION, 5)),
            queue.snapshot()
        )
    }

    @Test
    fun `same index and event replace instead of duplicating`() {
        val queue = LumipodAlarmAckQueue()

        queue.remember(alarm(37, 4, 2, 2, parm = 5))
        queue.remember(alarm(37, 4, 2, 2, parm = 7))

        assertEquals(listOf(LumipodAlarmAckQueue.Target(37, LumipodAlarmEvent.ALARM_PUMP_OCCLUSION, 7)), queue.snapshot())
    }

    @Test
    fun `snapshot returns the newest alarm first`() {
        val queue = LumipodAlarmAckQueue()

        queue.remember(alarm(1, 4, 2, 2))
        queue.remember(alarm(2, 4, 1, 2))
        queue.remember(alarm(3, 4, 6, 2))

        assertEquals(listOf(3, 2, 1), queue.snapshot().map { it.eventIndex })
    }

    @Test
    fun `oldest alarms are dropped when the queue is full`() {
        val queue = LumipodAlarmAckQueue(max = 2)

        queue.remember(alarm(1, 4, 2, 2))
        queue.remember(alarm(2, 4, 1, 2))
        queue.remember(alarm(3, 4, 6, 2))

        assertEquals(listOf(3, 2), queue.snapshot().map { it.eventIndex })
    }

    @Test
    fun `acknowledge removes only the matching target`() {
        val queue = LumipodAlarmAckQueue()
        queue.remember(alarm(1, 4, 2, 2))
        queue.remember(alarm(2, 4, 1, 2))

        queue.acknowledge(LumipodAlarmAckQueue.Target(2, LumipodAlarmEvent.ALARM_PUMP_RESERVOIR_EMPTY, 0))

        assertEquals(listOf(1), queue.snapshot().map { it.eventIndex })
    }

    @Test
    fun `an alarm without the raw triple is ignored`() {
        val queue = LumipodAlarmAckQueue()

        queue.remember(EventEquilAlarm("no triple"))
        queue.remember(EventEquilAlarm("no index", port = 4, type = 2, level = 2))

        assertTrue(queue.snapshot().isEmpty())
    }

    @Test
    fun `missing parm becomes event value zero`() {
        val queue = LumipodAlarmAckQueue()

        queue.remember(alarm(9, 4, 2, 2, parm = null))

        assertEquals(0, queue.snapshot().single().eventValue)
    }
}
