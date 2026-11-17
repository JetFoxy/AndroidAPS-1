package app.aaps.core.objects.aps

import app.aaps.core.data.iob.InMemoryGlucoseValue

/** UKF-smoothed readings as fit input: the smoothed value where there is one, else the reading itself. */
fun List<InMemoryGlucoseValue>.smoothedFitInput(): List<Pair<Long, Double>> = map { it.timestamp to (it.smoothed ?: it.value) }
