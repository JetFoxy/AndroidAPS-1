package app.aaps.pump.equil.manager.command

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * P.S1 of doc/LUMIPOD_ERROR_CODE_CATCH_PLAN_2026-11-22.md: `stopsDelivery` is the gate of the
 * shared fault machinery (`syncDeliveryStoppedGap`'s 0 U/h PUMP_SUSPEND, the in-flight bolus
 * correction, the announcement fallback). The user decision of 2026-11-24 adds the three fault
 * alarms that stop delivery just as hard — occlusion, motor error, auto-off — so BOTH drivers on
 * this transport (equil and lumipod) stop counting insulin that was never delivered when they
 * fire.
 */
class PumpEventTest {

    @Test
    fun `the original three delivery-stopping events remain`() {
        assertTrue(PumpEvent.stopsDelivery(5, 0, 2)) // battery empty
        assertTrue(PumpEvent.stopsDelivery(4, 1, 2)) // reservoir empty
        assertTrue(PumpEvent.stopsDelivery(5, 1, 2)) // abnormal delivery stop
    }

    @Test
    fun `occlusion motor error and auto off stop delivery`() {
        assertTrue(PumpEvent.stopsDelivery(4, 2, 2)) // ALARM_PUMP_OCCLUSION
        assertTrue(PumpEvent.stopsDelivery(4, 3, 2)) // ALARM_PUMP_MOTOR_ERROR
        assertTrue(PumpEvent.stopsDelivery(4, 6, 2)) // ALARM_PUMP_AUTO_OFF
    }

    @Test
    fun `service and informational events do not stop delivery`() {
        assertFalse(PumpEvent.stopsDelivery(4, 8, 0)) // rewind / reservoir change
        assertFalse(PumpEvent.stopsDelivery(4, 7, 0)) // priming
        assertFalse(PumpEvent.stopsDelivery(4, 3, 0)) // pump-back (motor reversal)
        assertFalse(PumpEvent.stopsDelivery(4, 0, 0)) // rate changed
        assertFalse(PumpEvent.stopsDelivery(4, 11, 0)) // temp basal end
        assertFalse(PumpEvent.stopsDelivery(5, 0, 1)) // battery low warning
        assertFalse(PumpEvent.stopsDelivery(4, 6, 1)) // about-to-auto-off warning
        assertFalse(PumpEvent.stopsDelivery(4, 6, 0)) // about-to-auto-off notification
    }
}
