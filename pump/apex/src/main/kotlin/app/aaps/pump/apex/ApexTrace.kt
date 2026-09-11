package app.aaps.pump.apex

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import java.util.concurrent.atomic.AtomicLong
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * Phase 0 instrumentation for the concurrency rewrite (see doc/APEX_CONCURRENCY_REWRITE_PLAN.md).
 *
 * The driver's connection state is five independent booleans plus [ApexBluetooth.Status]. Nothing
 * records which of their combinations actually occur, so the rewrite's state machine would have to
 * be designed from guesswork. This emits one greppable line per state-affecting event so it can be
 * designed from evidence instead.
 *
 * Purely additive: it reads state, never writes it, and holds nothing but a counter.
 *
 * Log analysis:
 * ```
 * grep APEXTRACE aaps.log | grep -o 'state=\[[^]]*\]' | sort | uniq -c | sort -rn
 * ```
 * gives the census of state combinations that really happen. Grepping by event name instead
 * reconstructs the transition sequence around a specific incident.
 *
 * ponytail: no new state, no new enum, no separate log file. A LinkState enum here would be the
 * rewrite's answer smuggled into the phase whose whole job is to find out what that answer is;
 * the raw flag tuple is deliberately dumb so the census is not pre-filtered by today's guess.
 * Routed through AAPSLogger/PUMPCOMM because users already know how to export that.
 */
@SingleIn(AppScope::class)
class ApexTrace @Inject constructor(
    private val aapsLogger: AAPSLogger,
) {
    private val seq = AtomicLong(0)

    /**
     * @param event  short stable identifier, e.g. `connect.start`, `disconnect.suppressed`
     * @param state  caller's state snapshot; keep the key set fixed so the census groups
     * @param detail free-form extra context, omitted from the census
     */
    fun event(event: String, state: String, detail: String = "") {
        val n = seq.incrementAndGet()
        val tail = if (detail.isEmpty()) "" else " $detail"
        aapsLogger.debug(LTag.PUMPCOMM, "APEXTRACE $n $event state=[$state]$tail")
    }

    /**
     * A protocol value the driver does not recognise, logged with its raw bytes.
     *
     * The native app's own enums (doc/APEX_NATIVE_APP_ENUMS.md) list values we have no byte value
     * for — notably a `declined` command-response code distinct from `invalid`, which currently
     * lands in [app.aaps.pump.apex.connectivity.commands.pump.CommandResponse.Code.Unknown] and is
     * reported as a generic failure. Static RE stalled on extracting those bytes; a week of field
     * logs resolves them for free, so Phase 0 collects them while it is collecting state.
     */
    fun unknownProtocolValue(what: String, raw: String, context: String = "") {
        val n = seq.incrementAndGet()
        val tail = if (context.isEmpty()) "" else " $context"
        aapsLogger.warn(LTag.PUMPCOMM, "APEXTRACE $n protocol.unknown what=$what raw=$raw$tail")
    }
}
