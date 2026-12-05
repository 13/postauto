package app.postauto.presentation

import app.postauto.core.StopTime
import app.postauto.core.VehicleState
import app.postauto.core.VehicleStatus
import app.postauto.core.between
import app.postauto.core.plusSeconds
import app.postauto.core.wgs84
import app.postauto.data.VehicleView
import kotlinx.datetime.LocalDateTime
import kotlin.time.Duration

/*
 * Where a bus without GPS probably is: the public vehicle feed often lacks a bus whose times are monitored (EFA
 * "MONITORED" with estimated times; 2026-12-05 the 221 at 07:15 from Dorf Tirol never appeared in it). Between the
 * last stop it has left (by its estimated time) and the next one, it is placed by time along the run's way.
 */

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
 * Where on its run a vehicle is: between stop [from] and stop [to] (indexes into the run's stops), [fraction] of
 * the time between leaving the one and reaching the other; at stop [from] when [from] == [to].
 */
data class RunPosition(val from: Int, val to: Int, val fraction: Double) {
    val atStop: Boolean get() = from == to
}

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

/**
 * Where on [stops] (a run in order, with live estimates) the vehicle is at [now], by the estimated times alone
 * (planned where a stop has none). Null when nothing is monitored (no estimate at all), before it leaves its first
 * stop, from its arrival at the last one on, or when the times do not say (missing, or running backwards).
 */
fun runPosition(stops: List<StopTime>, now: LocalDateTime): RunPosition? {
    if (stops.size < 2 || stops.none { it.depEstimated != null || it.arrEstimated != null }) return null
    fun arrives(s: StopTime) = s.arrEstimated ?: s.depEstimated ?: s.arrPlanned ?: s.depPlanned
    fun leaves(s: StopTime) = s.depEstimated ?: s.arrEstimated ?: s.depPlanned ?: s.arrPlanned
    val start = leaves(stops.first()) ?: return null
    val end = arrives(stops.last()) ?: return null
    if (now < start || now >= end) return null
    for (i in 0 until stops.lastIndex) {
        val a = arrives(stops[i])
        val l = leaves(stops[i]) ?: continue
        if (i > 0 && a != null && a <= now && now < l) return RunPosition(i, i, 0.0)
        if (now < l) continue
        // The next stop with a time (a stop without one is passed through).
        val j = (i + 1..stops.lastIndex).firstOrNull { arrives(stops[it]) != null } ?: return null
        val next = arrives(stops[j])!!
        if (now >= next) continue
        val total = between(l, next).inWholeMilliseconds
        if (total <= 0) return RunPosition(j, j, 0.0)
        return RunPosition(i, j, between(l, now).inWholeMilliseconds.toDouble() / total)
    }
    return null
}

/**
 * The point of [pos] on the run: along [path] (the run's way, see [stopsAlong]) between the two stops, else on the
 * straight line between them; with the heading of the way there (null while standing at a stop). Null when a
 * stop's position is unknown.
 */
fun runPoint(stops: List<StopTime>, path: List<GeoPoint>, pos: RunPosition): Pair<GeoPoint, Double?>? {
    val points = stops.map { s -> wgs84(s.lat, s.lon)?.let { (la, lo) -> GeoPoint(la, lo) } }
    val a = points.getOrNull(pos.from) ?: return null
    val b = points.getOrNull(pos.to) ?: return null
    if (path.size >= 2) {
        val along = stopsAlong(path, listOf(a, b))
        if (along != null) {
            val m = PathMeasure(path)
            val at = along[0] + (along[1] - along[0]) * pos.fraction.coerceIn(0.0, 1.0)
            return m.pointAt(at) to (if (pos.atStop) null else m.bearingAt(at))
        }
    }
    if (pos.atStop) return a to null
    val f = pos.fraction.coerceIn(0.0, 1.0)
    return GeoPoint(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f) to bearingDegrees(a, b)
}

/** A vehicle placed by its times: as the sheet and map take a vehicle ([state]), with the heading of its way ([bearing]). */
data class RunVehicle(val state: VehicleState, val bearing: Double?)

/**
 * The vehicle of [run] at [now] as the sheet and map show a vehicle, estimated from its times ([runPosition],
 * [runPoint]): driving to (or standing at) the stop [RunPosition.to], reported at [now]. Its trip label is the run's
 * trip id, so the map knows it among the line's vehicles. Null when there is nothing to estimate.
 */
fun estimatedVehicle(run: RideRun, now: LocalDateTime): RunVehicle? {
    val pos = runPosition(run.stops, now) ?: return null
    val (p, bearing) = runPoint(run.stops, run.shape.map { (la, lo) -> GeoPoint(la, lo) }, pos) ?: return null
    val s = run.stops[pos.to]
    val state = VehicleState(
        s.stationId.orEmpty(), s.seq ?: pos.to, s.name,
        if (pos.atStop) VehicleStatus.STOPPED_AT else VehicleStatus.IN_TRANSIT_TO,
        now, now, p.lat, p.lon, tripLabel = run.tripId ?: "run:${run.stops.first().stationId}:${run.stops.first().planned}",
    )
    return RunVehicle(state, bearing)
}

/**
 * Stops from the vehicle of [run] (at stop index [to] of its run, [atStop] standing there) to the boarding stop
 * [boarding] (the ride's first stop) as [app.postauto.core.stopsAway] counts them; 0 or less: at or past it.
 */
fun runStopsAway(run: RideRun, boarding: StopTime?, pos: VehicleState): Int {
    boarding ?: return 0
    val b = run.stops.indexOfFirst { if (it.seq != null && boarding.seq != null) it.seq == boarding.seq else it.stationId == boarding.stationId }
    if (b < 0) return 0
    val v = run.stops.indexOfFirst { if (it.seq != null) it.seq == pos.seq else it.stationId == pos.stationGid }
    if (v < 0) return 0
    return if (pos.status == VehicleStatus.STOPPED_AT) b - v else b - v + 1
}

/**
 * The vehicles of the ride legs [legs] of [d] at [now]: [found] (GPS, by leg index; always first) plus, for each leg
 * without one, the bus as estimated from the leg's run ([estimatedVehicle]; only when its times are monitored),
 * marked [VehicleView.fromTimes].
 */
fun withEstimates(found: Map<Int, VehicleView>, legs: Set<Int>, d: Details, now: LocalDateTime): Map<Int, VehicleView> {
    val estimated = legs.filter { it !in found }.mapNotNull { i ->
        val run = d.runs[i] ?: return@mapNotNull null
        val v = estimatedVehicle(run, now)?.state ?: return@mapNotNull null
        val boarding = d.legs.getOrNull(i)?.let { (leg, stops) -> stops.firstOrNull() ?: leg.from }
        i to VehicleView(v, runStopsAway(run, boarding, v), fromTimes = true)
    }
    return if (estimated.isEmpty()) found else found + estimated
}
