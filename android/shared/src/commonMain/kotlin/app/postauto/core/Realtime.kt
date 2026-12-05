package app.postauto.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.offsetAt
import kotlinx.datetime.toInstant
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Identity of one trip run: GTFS trip, route and the service day it started on. */
data class TripKey(val tripId: String, val routeId: String, val serviceDay: LocalDate)

data class VehicleState(
    val stationGid: String,
    val seq: Int,
    val name: String,
    val status: VehicleStatus,
    val at: LocalDateTime,
    /** Server time of the feed this position came from; the reference for how old [at] is. */
    val feedAt: LocalDateTime,
    /** GPS position, when the feed has one. */
    val lat: Double? = null,
    val lon: Double? = null,
    /** The trip_id the feed labels this vehicle with (its own, or the shifted one, see [vehicleOn]). */
    val tripLabel: String? = null,
    /** The feed's id of the vehicle, when it has one. */
    val vehicleId: String? = null,
)

private val MAX_VEHICLE_AGE = 5.minutes

/**
 * How far a vehicle may be ahead of ([EARLIEST_VEHICLE]) or behind ([LATEST_VEHICLE]) the trip's timetable at the stop
 * it reports and still be taken for this trip. Narrower than an hour, so a vehicle labelled with a trip one hour off
 * (see [vehicleOn]) never passes for the wrong run.
 */
internal val EARLIEST_VEHICLE = 30.minutes
internal val LATEST_VEHICLE = 40.minutes

/**
 * The freshest position of this trip, resolved to one of its stations; null when stale, off the trip, or too far
 * from the trip's timetable.
 *
 * Some operators' vehicles come labelled with the trip that runs exactly one hour (the UTC offset) earlier than the
 * one they drive (seen on 2026-12-04 for SASA and others: the label's timetable lies 60 min + delay behind the
 * vehicle). Such a vehicle is found through [shifted], the trip ids of the same route one hour earlier (see
 * `OfflineTimetable.shiftedTripGids`); for both labels the vehicle must fit this trip's own times ([EARLIEST_VEHICLE],
 * [LATEST_VEHICLE]), which also keeps out the bus an hour later that wears this trip's label.
 */
fun vehicleOn(key: TripKey, stations: List<TripStation>, feed: Feed<VehiclePosition>, shifted: Set<String> = emptySet()): VehicleState? {
    return feed.items
        .filter { (it.tripId == key.tripId || it.tripId in shifted) && it.routeId == key.routeId && it.startDate == key.serviceDay }
        .groupBy { it.tripId }
        .values
        .mapNotNull { sameLabel ->
            // Duplicates of one label: the newest report.
            val v = sameLabel.maxBy { it.at }
            if (between(v.at, feed.at) > MAX_VEHICLE_AGE) return@mapNotNull null
            val gid = v.stopId?.let(::stationOf) ?: return@mapNotNull null
            val named = stations.filter { it.stationGid == gid }
                .minByOrNull { abs(between(it.planned, v.at).inWholeSeconds) } ?: return@mapNotNull null
            // The feed's stop is mostly one already served: where the vehicle really is on its trip.
            val (i, status) = vehiclePlace(v.lat, v.lon, stations.map { it.lat to it.lon }, stations.indexOf(named), v.status)
            val s = stations[i]
            val late = lateness(status, v.at, s, stations)
            if (late < -EARLIEST_VEHICLE || late > LATEST_VEHICLE) return@mapNotNull null
            late.absoluteValue to VehicleState(s.stationGid, s.seq, s.name, status, v.at, feed.at, v.lat, v.lon, v.tripId, v.vehicleId)
        }
        .minByOrNull { it.first }?.second
}

/**
 * How far the vehicle is behind (positive) or ahead of (negative) the timetable: at its stop, against the stop's time;
 * on the way to it, against the window from the previous stop's time to the stop's.
 */
private fun lateness(status: VehicleStatus, at: LocalDateTime, s: TripStation, stations: List<TripStation>): Duration {
    val toStop = between(s.planned, at)
    if (status == VehicleStatus.STOPPED_AT || toStop >= Duration.ZERO) return toStop
    val prev = stations.filter { it.seq < s.seq }.maxByOrNull { it.seq } ?: return toStop
    return between(prev.planned, at).coerceAtMost(Duration.ZERO)
}

/**
 * Where a vehicle at [lat], [lon] really is on its trip, whose stops are at [stops] (positions in stop order, null
 * when unknown), given the stop the feed names ([at], an index into [stops]) and its [status]: the index of the stop
 * it drives to or stands at, and whether it stands there. The one source of truth for the details sheet and the map.
 *
 * The feed says IN_TRANSIT_TO its stop_id, but that is mostly the stop the vehicle last served (2026-12-04: 180 of
 * 192 vehicles in transit were already past it on their trip's way, 12 before it). So it drives to the next stop
 * when it is nearer the stretch after the named one than the one before (see `drivingTo`). A vehicle reported
 * STOPPED_AT stands there only within `AT_STOP_METERS` of the stop (19 of 58 were already gone). Without a GPS
 * position, or the named stop's position unknown, the feed is taken as it is.
 */
fun vehiclePlace(lat: Double?, lon: Double?, stops: List<Pair<Double?, Double?>>, at: Int, status: VehicleStatus): Pair<Int, VehicleStatus> {
    val p = wgs84(lat, lon)?.let { (la, lo) -> app.postauto.presentation.GeoPoint(la, lo) } ?: return at to status
    val points = stops.map { (la, lo) -> wgs84(la, lo)?.let { (a, b) -> app.postauto.presentation.GeoPoint(a, b) } }
    val here = points.getOrNull(at) ?: return at to status
    if (status == VehicleStatus.STOPPED_AT && app.postauto.presentation.distanceMeters(p, here) <= app.postauto.presentation.AT_STOP_METERS) {
        return at to VehicleStatus.STOPPED_AT
    }
    return app.postauto.presentation.drivingTo(p, points, at) to VehicleStatus.IN_TRANSIT_TO
}

/** Stations from the vehicle to the boarding stop; 0 or less means at or past it. */
fun stopsAway(boardingSeq: Int, v: VehicleState, stations: List<TripStation>): Int =
    stations.count {
        when (v.status) {
            VehicleStatus.STOPPED_AT -> it.seq > v.seq && it.seq <= boardingSeq
            else -> it.seq >= v.seq && it.seq <= boardingSeq
        }
    }

data class RtDelay(val delaySeconds: Int?, val cancelled: Boolean)

/**
 * Delay at stop [seq]: its own update, else the last earlier one (GTFS-RT propagation). Departure delay first; for
 * an [arrival] the stop's own arrival delay first (an earlier stop's departure delay is what propagates).
 */
fun delayAt(key: TripKey, seq: Int, feed: Feed<TripUpdate>, arrival: Boolean = false): RtDelay? {
    val u = feed.items.firstOrNull {
        it.tripId == key.tripId && it.routeId == key.routeId && it.startDate == key.serviceDay
    } ?: return null
    if (u.cancelled || u.stops.any { it.seq == seq && it.skipped }) return RtDelay(null, true)
    val own = u.stops.firstOrNull { it.seq == seq }
    if (own != null && arrival) return RtDelay(own.arrivalDelay ?: own.departureDelay, false)
    val s = own ?: u.stops.filter { it.seq != null && it.seq < seq }.maxByOrNull { it.seq!! }
    return RtDelay(s?.let { it.departureDelay ?: it.arrivalDelay }, false)
}

fun alertsFor(alerts: List<Alert>, stationGid: String?, routeIds: Set<String>, at: LocalDateTime): List<Alert> =
    alerts.filter { a ->
        a.activeAt(at) && (
            (stationGid != null && a.stopIds.any { stationOf(it) == stationGid }) ||
                a.routeIds.any { it in routeIds }
            )
    }

/** One vehicle of the feed: its feed id, else its trip label (vehicles without an id carry one trip each). */
val VehiclePosition.vehicleKey: String get() = vehicleId?.let { "v:$it" } ?: "t:$tripId"

/**
 * The vehicles now on any of [routeIds] (the routes of a line, all directions): with a GPS position no older than
 * [MAX_VEHICLE_AGE] by the feed's clock, one per vehicle ([vehicleKey], its newest report), in a stable order.
 */
fun vehiclesOnRoutes(routeIds: Set<String>, feed: Feed<VehiclePosition>): List<VehiclePosition> =
    feed.items
        .filter { it.routeId in routeIds && it.lat != null && it.lon != null && between(it.at, feed.at) <= MAX_VEHICLE_AGE }
        .groupBy { it.vehicleKey }
        .values.map { same -> same.maxBy { it.at } }
        .sortedBy { it.vehicleKey }

/**
 * The vehicles of [next] plus those of [previous] (the download before, itself kept this way) that [next] lacks, while
 * their last report is no older than [MAX_VEHICLE_AGE] by [next]'s clock. The feed drops buses in transit for a few
 * downloads (2026-12-05: absent for 90 to 210 s, then back 800 m on): without this they vanish from the sheet and map.
 * Their age keeps growing, so the map fades them ([app.postauto.presentation.STALE_SECONDS]) as for any old report.
 */
fun keepMissingVehicles(previous: Feed<VehiclePosition>?, next: Feed<VehiclePosition>): Feed<VehiclePosition> {
    if (previous == null || previous === next) return next
    val present = next.items.mapTo(HashSet()) { it.vehicleKey }
    // Not newer than the new feed either: its clock may go back (another server's copy).
    val kept = previous.items.filter { it.vehicleKey !in present && between(it.at, next.at) in Duration.ZERO..MAX_VEHICLE_AGE }
    return if (kept.isEmpty()) next else Feed(next.at, next.items + kept)
}

/** Whether [p] is the vehicle found for the rider's own ride ([own], see [vehicleOn]): same feed id, else same trip label. */
fun isSameVehicle(p: VehiclePosition, own: VehicleState): Boolean =
    if (p.vehicleId != null && own.vehicleId != null) p.vehicleId == own.vehicleId else p.tripId == own.tripLabel

/**
 * A line of a ride ([line] as shown, [mode]) and the GTFS route ids it runs as around the ride (see
 * `OfflineTimetable.lineRouteGids`): the routes whose vehicles count as "this line".
 */
data class LineRoutes(val line: String, val mode: Mode, val routeIds: Set<String>)

/**
 * A vehicle of a line on the map. [destination]: where its trip goes, from the timetable via the trip label (which
 * may be the run an hour earlier on the same route, see [vehicleOn]: route and direction are still right; its times
 * are never shown). [own]: the vehicle of the rider's ride. [at]: time of the position, by the feed's clock ([feedAt]).
 */
data class LineVehicle(
    val key: String,
    val lat: Double,
    val lon: Double,
    val destination: String?,
    val at: LocalDateTime,
    val feedAt: LocalDateTime,
    val own: Boolean,
    /**
     * Driving to or standing at [stop], when the timetable knows it: the station of the feed's stop_id, or the one
     * after it on the trip when the vehicle is already past it (see `drivingTo`).
     */
    val status: VehicleStatus = VehicleStatus.IN_TRANSIT_TO,
    val stop: StopPlace? = null,
    /** No GPS: placed by its live (monitored) times along its trip's way; [at] is then the time of the estimate. */
    val fromTimes: Boolean = false,
)

/** A station by name and position (for the map: where a vehicle is driving to). */
data class StopPlace(val gid: String, val name: String, val lat: Double?, val lon: Double?)

/** The key of the rider's own vehicle, as [vehicleKey] gives it for the same vehicle in the feed. */
val VehicleState.vehicleKey: String get() = vehicleId?.let { "v:$it" } ?: "t:$tripLabel"

/** The vehicles now on one line of the ride, the rider's own included ([LineVehicle.own]). */
data class LineVehicles(val line: String, val mode: Mode, val vehicles: List<LineVehicle>)

/**
 * The vehicles of [line] in [feed] ([vehiclesOnRoutes]), with the destination of their trip label from
 * [destinations] (trip_id → name) and marked [LineVehicle.own] when they are one of [own] (the rider's found vehicles);
 * [stops]: the stations their stop_ids name, by station gid.
 */
fun lineVehicles(
    line: LineRoutes,
    feed: Feed<VehiclePosition>,
    destinations: Map<String, String>,
    own: Collection<VehicleState>,
    stops: Map<String, StopPlace> = emptyMap(),
    tripStations: Map<String, List<Pair<String, Int?>>> = emptyMap(),
): LineVehicles = LineVehicles(
    line.line,
    line.mode,
    vehiclesOnRoutes(line.routeIds, feed).map { p ->
        val (status, stop) = drivenTo(p, stops, tripStations[p.tripId])
        LineVehicle(p.vehicleKey, p.lat!!, p.lon!!, destinations[p.tripId], p.at, feed.at, own.any { isSameVehicle(p, it) }, status, stop)
    },
)

/**
 * The stop a vehicle drives to or stands at: the feed's stop_id when it stands there, else (it is mostly the stop
 * just served, see `drivingTo`) the one of its trip's [trip] stations (gid and planned seconds from the service day)
 * it is on the way to. [stops]: places by gid.
 */
private fun drivenTo(p: VehiclePosition, stops: Map<String, StopPlace>, trip: List<Pair<String, Int?>>?): Pair<VehicleStatus, StopPlace?> {
    val gid = p.stopId?.let(::stationOf) ?: return p.status to null
    val named = stops[gid]
    val list = trip?.takeIf { t -> t.any { it.first == gid } } ?: listOf(gid to null)
    val (i, status) = vehiclePlace(p.lat, p.lon, list.map { stops[it.first]?.lat to stops[it.first]?.lon }, passOf(p, list, gid), p.status)
    return status to (stops[list[i].first] ?: named)
}

/**
 * Which pass of station [gid] on its trip [trip] the vehicle [p] reports: a loop or out-and-back trip passes some
 * stations twice (2026-12-05: 3 of 14 wrong arrows), and the pass after it decides where the bus drives on to. The
 * one whose planned time is nearest the report, also counting the label an hour (the UTC offset) off (see [vehicleOn]).
 */
private fun passOf(p: VehiclePosition, trip: List<Pair<String, Int?>>, gid: String): Int {
    val passes = trip.indices.filter { trip[it].first == gid }
    if (passes.size < 2) return passes.firstOrNull() ?: 0
    val at = between(LocalDateTime(p.startDate, LocalTime(0, 0)), p.at).inWholeSeconds
    val offset = ZONE.offsetAt(p.at.toInstant(ZONE)).totalSeconds.toLong()
    return passes.minBy { i ->
        val planned = trip[i].second ?: return@minBy Long.MAX_VALUE
        minOf(abs(at - planned), abs(at - 3600 - planned), abs(at - offset - planned))
    }
}
