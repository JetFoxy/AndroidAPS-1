package app.aaps.pump.lumipod.manager

import app.aaps.pump.equil.events.EventEquilAlarm

/**
 * HW 2026-11-25: `Clear pump alarm` used a single `lastPumpAlarm`, so it acked reservoir-low while
 * the pod's latch was an occlusion, and the target could change again while the tap waited in the
 * command queue. This keeps every unacknowledged alert event, newest first, so the button can ack
 * all active faults in one action.
 */
class LumipodAlarmAckQueue(private val max: Int = 8) {

    data class Target(val eventIndex: Int, val event: Int, val eventValue: Int)

    private val targets = LinkedHashMap<Long, Target>()

    @Synchronized
    fun remember(alarm: EventEquilAlarm) {
        val index = alarm.eventIndex ?: return
        val port = alarm.port ?: return
        val type = alarm.type ?: return
        val level = alarm.level ?: return
        val target = Target(index, LumipodAlarmEvent.eventOf(port, type, level), alarm.parm ?: 0)
        val key = key(target)
        targets.remove(key)
        targets[key] = target
        while (targets.size > max) {
            targets.remove(targets.keys.first())
        }
    }

    @Synchronized
    fun snapshot(): List<Target> = targets.values.toList().asReversed()

    @Synchronized
    fun acknowledge(target: Target) {
        targets.remove(key(target))
    }

    @Synchronized
    fun clear() = targets.clear()

    private fun key(target: Target): Long =
        (target.eventIndex.toLong() shl 32) or (target.event.toLong() and 0xffffffffL)
}
