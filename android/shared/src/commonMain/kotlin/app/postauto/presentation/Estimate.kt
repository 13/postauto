package app.postauto.presentation

import app.postauto.core.StopTime
import app.postauto.core.between
import app.postauto.core.plusSeconds
import kotlin.time.Duration

/**
 * A ride leg's whole timetable run: every stop of the trip ([stops], with the live estimates carried over from the
 * ride, see [withLiveTimes]), its way along the streets ([shape], the timetable's GTFS shape; empty when unknown),
 * and its GTFS trip id ([tripId], to tell it from the same trip among the line's vehicles).
 */
data class RideRun(
    val stops: List<StopTime>,
    val shape: List<Pair<Double, Double>> = emptyList(),
    val tripId: String? = null,
)

/**
 * [run] (a whole trip's stops, planned times) with the live estimates of [live] (the ride's stops as loaded, live
 * times where known): matched by trip sequence where both have one, else by station in order. A stop without its
 * own estimate takes the delay of the last matched stop before it (GTFS-RT propagation), stops before the first
 * match the delay of that one. Unchanged when [live] has no estimate at all: then nothing is monitored.
 */
fun withLiveTimes(run: List<StopTime>, live: List<StopTime>): List<StopTime> {
    val known = live.filter { it.depEstimated != null || it.arrEstimated != null }
    if (known.isEmpty() || run.isEmpty()) return run
    val delayAt = arrayOfNulls<Pair<Duration?, Duration?>>(run.size)
    var from = 0
    for (l in known) {
        val i = (from until run.size).firstOrNull { k ->
            val r = run[k]
            if (r.seq != null && l.seq != null) r.seq == l.seq else r.stationId != null && r.stationId == l.stationId
        } ?: continue
        val arr = l.arrEstimated?.let { e -> (l.arrPlanned ?: run[i].arrPlanned)?.let { between(it, e) } }
        val dep = l.depEstimated?.let { e -> (l.depPlanned ?: run[i].depPlanned)?.let { between(it, e) } }
        delayAt[i] = (arr ?: dep) to (dep ?: arr)
        from = i + 1
    }
    val first = delayAt.firstOrNull { it != null } ?: return run
    var last = first
    return run.mapIndexed { i, s ->
        val d = delayAt[i]?.also { last = it } ?: last.second.let { it to it }
        s.copy(
            arrEstimated = s.arrEstimated ?: d.first?.let { s.arrPlanned?.plusSeconds(it.inWholeSeconds) },
            depEstimated = s.depEstimated ?: d.second?.let { s.depPlanned?.plusSeconds(it.inWholeSeconds) },
        )
    }
}
