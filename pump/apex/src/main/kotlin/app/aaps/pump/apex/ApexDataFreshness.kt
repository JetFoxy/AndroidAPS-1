package app.aaps.pump.apex

import app.aaps.pump.apex.connectivity.commands.device.GetValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

@SingleIn(AppScope::class)
class ApexDataFreshness @Inject constructor(
    private val apexTrace: ApexTrace,
) {
    companion object {
        const val FILL_STALE_WARN_MS = 45 * 60_000L
        const val FILL_STALE_CRIT_MS = 6 * 60 * 60_000L
        const val FILL_STALE_NOTIFY_MS = FILL_STALE_CRIT_MS
        const val FILL_STALE_NOTIFY_MIN_FAILURES = 3
    }

    enum class Availability {
        Polled,
        Disabled,
        Unsupported,
    }

    data class ReadHealth(
        val value: GetValue.Value,
        val availability: Availability = Availability.Polled,
        val lastSuccessMs: Long = 0L,
        val lastAttemptMs: Long = 0L,
        val lastFailureMs: Long = 0L,
        val consecutiveFailures: Int = 0,
        val totalSuccesses: Int = 0,
        val totalFailures: Int = 0,
        val staleLogged: Boolean = false,
    ) {
        fun ageMs(now: Long): Long? = if (lastSuccessMs == 0L) null else now - lastSuccessMs
    }

    private val _health = MutableStateFlow<Map<GetValue.Value, ReadHealth>>(emptyMap())
    val health: StateFlow<Map<GetValue.Value, ReadHealth>> = _health.asStateFlow()

    fun onAttempt(value: GetValue.Value) {
        update(value) { it.copy(lastAttemptMs = now()) }
    }

    fun onSuccess(value: GetValue.Value) {
        val now = now()
        update(value) {
            it.copy(
                lastSuccessMs = now,
                consecutiveFailures = 0,
                totalSuccesses = it.totalSuccesses + 1,
                staleLogged = false,
            )
        }
    }

    fun onFailure(value: GetValue.Value) {
        val now = now()
        update(value) {
            it.copy(
                lastFailureMs = now,
                consecutiveFailures = it.consecutiveFailures + 1,
                totalFailures = it.totalFailures + 1,
                staleLogged = it.staleLogged || (it.ageMs(now)?.let { age -> age >= FILL_STALE_WARN_MS } == true),
            )
        }
    }

    fun onSkippedLinkDown(value: GetValue.Value) {
        update(value) { it.copy(lastAttemptMs = now()) }
    }

    fun markAvailability(value: GetValue.Value, availability: Availability) {
        update(value) { it.copy(availability = availability) }
    }

    fun get(value: GetValue.Value): ReadHealth? = health.value[value]

    fun msSinceLastSuccess(value: GetValue.Value, now: Long = this.now()): Long? = get(value)?.ageMs(now)

    private fun now(): Long = System.currentTimeMillis()

    private fun update(value: GetValue.Value, transform: (ReadHealth) -> ReadHealth) {
        while (true) {
            val current = _health.value
            val previous = current[value] ?: ReadHealth(value)
            val next = transform(previous)
            if (_health.compareAndSet(current, current + (value to next))) {
                if (!previous.staleLogged && next.staleLogged) {
                    apexTrace.event("freshness.stale", "value=${value.name}", "failures=${next.consecutiveFailures}")
                }
                if (previous.consecutiveFailures > 0 && next.consecutiveFailures == 0) {
                    apexTrace.event("freshness.recovered", "value=${value.name}")
                }
                return
            }
        }
    }
}
