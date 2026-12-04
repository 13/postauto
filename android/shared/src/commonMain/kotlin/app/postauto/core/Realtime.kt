package app.postauto.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.math.abs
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
)

private val MAX_VEHICLE_AGE = 5.minutes

/** The freshest position of this trip, resolved to one of its stations; null when stale or off the trip. */
fun vehicleOn(key: TripKey, stations: List<TripStation>, feed: Feed<VehiclePosition>): VehicleState? {
    val v = feed.items
        .filter { it.tripId == key.tripId && it.routeId == key.routeId && it.startDate == key.serviceDay }
        .maxByOrNull { it.at } ?: return null
    if (between(v.at, feed.at) > MAX_VEHICLE_AGE) return null
    val gid = v.stopId?.let(::stationOf) ?: return null
    val s = stations.filter { it.stationGid == gid }
        .minByOrNull { abs(between(it.planned, v.at).inWholeSeconds) } ?: return null
    return VehicleState(gid, s.seq, s.name, v.status, v.at, feed.at, v.lat, v.lon)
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
