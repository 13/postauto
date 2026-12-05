package app.postauto.presentation

import app.postauto.core.Mode
import app.postauto.core.Notice
import app.postauto.core.StopTime
import app.postauto.core.between
import app.postauto.core.noticeMarks

/*
 * What a tap on the ride map selects and what its card shows, decided here so Android and iOS show the same.
 */

/** The selected element of the ride map: a stop ([MapStop.key]) or a vehicle ([MapVehicle.key], [MapOtherVehicle.key]). */
sealed interface MapSelection {
    val key: String

    data class Stop(override val key: String) : MapSelection
    data class Vehicle(override val key: String) : MapSelection
}

/** A map element near a tap: what it would select and how far from the finger it is drawn (screen pixels). */
data class MapHit(val selection: MapSelection, val distance: Float)

/**
 * The element a tap at [hits] selects: within [radius] (a finger's width, ≥ 44–48 dp), a vehicle before a stop (it
 * is drawn on top and moves, so it is the harder one to hit), and of those the nearest. Null: the tap was on empty
 * map (which closes the card).
 */
fun chooseHit(hits: List<MapHit>, radius: Float): MapSelection? {
    val near = hits.filter { it.distance <= radius }
    val vehicles = near.filter { it.selection is MapSelection.Vehicle }
    return (vehicles.ifEmpty { near }).minByOrNull { it.distance }?.selection
}

/** Where the rider's bus is, seen from a stop of its ride. */
sealed interface BusRelation {
    data object At : BusRelation
    data class Away(val stops: Int) : BusRelation
    data object Passed : BusRelation
}

/** A stop's part in the ride: where the rider gets on or off, or the place a walk starts or ends at. */
enum class StopRole { BOARD, ALIGHT, PLACE }

/** The card of a selected map element. */
sealed interface MapCard {
    val key: String
    val point: GeoPoint

    /**
     * A stop of ride leg [leg] ([stop]: its row in the stop list; null for a place). [time]/[estimated]: when the
     * ride is there ([arrival]: arrives, at the stop where the rider gets off; else departs). [bus]: where the
     * rider's bus is from here, when known. [notices]: notices of the leg's line that apply then. [stationId]: the
     * stop's id when it is a stop the app knows ("Departures from here").
     */
    data class Stop(
        override val key: String,
        override val point: GeoPoint,
        val name: String,
        val leg: Int,
        val stop: StopTime?,
        val line: String?,
        val mode: Mode,
        val colorArgb: Long,
        val platform: String?,
        val plannedPlatform: String?,
        val time: kotlinx.datetime.LocalDateTime?,
        val estimated: kotlinx.datetime.LocalDateTime?,
        val arrival: Boolean,
        val role: StopRole?,
        val bus: BusRelation?,
        val notices: List<Notice>,
        val stationId: String?,
    ) : MapCard

    /**
     * A vehicle: [own] the rider's bus (with its [delayMinutes] at the boarding stop when known) or another of the
     * ride's lines. [towards]: the stop it drives to ([atStop]: stands at). [ageSeconds] as on the map.
     */
    data class Vehicle(
        override val key: String,
        override val point: GeoPoint,
        val line: String,
        val mode: Mode,
        val colorArgb: Long,
        val destination: String?,
        val own: Boolean,
        val ageSeconds: Long,
        val towards: String?,
        val atStop: Boolean,
        val delayMinutes: Int?,
        val estimated: Boolean,
        val bearing: Double?,
        /** No GPS: the place is estimated from live times; the card says so instead of the position's age. */
        val fromTimes: Boolean = false,
    ) : MapCard {
        val stale: Boolean get() = ageSeconds > STALE_SECONDS
        val ageInMinutes: Boolean get() = ageSeconds >= 60
        val ageValue: Long get() = if (ageInMinutes) ageSeconds / 60 else ageSeconds
    }
}

/**
 * The card for [selection] on [map] (built from [d], whose map it is); [notices]: the board's notices. Null when the
 * element is gone (a vehicle that left the feed, hidden others): the card closes then.
 */
fun mapCard(d: Details, map: RideMap, selection: MapSelection?, notices: List<Notice> = emptyList()): MapCard? = when (selection) {
    null -> null
    is MapSelection.Vehicle -> vehicleCard(d, map, selection.key)
    is MapSelection.Stop -> stopCard(d, map, selection.key, notices)
}

private fun vehicleCard(d: Details, map: RideMap, key: String): MapCard.Vehicle? {
    map.vehicles.firstOrNull { it.key == key }?.let { v ->
        val leg = d.shownLegs().getOrNull(v.leg)?.first
        // The delay at the boarding stop: what the sheet shows for this ride.
        val planned = d.departure?.planned ?: leg?.from?.depPlanned
        val est = d.departure?.estimated ?: leg?.from?.depEstimated
        val delay = if (planned != null && est != null) between(planned, est).inWholeMinutes.toInt() else null
        val destination = d.departure?.destination ?: leg?.direction?.ifBlank { null }
        return MapCard.Vehicle(
            v.key, v.point, v.line, v.mode, v.colorArgb, destination, own = true, v.ageSeconds, v.towards, v.atStop,
            delay, v.estimated, v.bearing, v.fromTimes,
        )
    }
    val o = map.others.firstOrNull { it.key == key } ?: return null
    return MapCard.Vehicle(o.key, o.point, o.line, o.mode, o.colorArgb, o.destination, own = false, o.ageSeconds, o.towards, o.atStop, null, false, o.bearing, o.fromTimes)
}

private fun stopCard(d: Details, map: RideMap, key: String, notices: List<Notice>): MapCard.Stop? {
    val s = map.stops.firstOrNull { it.key == key } ?: return null
    val legs = d.shownLegs()
    val (leg, loaded) = legs.getOrNull(s.leg) ?: return null
    if (s.kind == MapStopKind.PLACE) {
        val end = if (s.leg == 0 && leg.from.name == s.name) leg.from else leg.to
        return MapCard.Stop(
            s.key, s.point, s.name, s.leg, null, null, Mode.WALK, s.colorArgb, null, null,
            end.planned, null, arrival = end === leg.to, StopRole.PLACE, null, emptyList(), null,
        )
    }
    val shown = rideStops(leg, loaded)
    val st = shown.getOrNull(s.index) ?: return null
    val alight = s.kind == MapStopKind.ALIGHT
    val time = if (alight) st.arrPlanned ?: st.depPlanned else st.depPlanned ?: st.arrPlanned
    val est = if (alight) st.arrEstimated ?: st.depEstimated else st.depEstimated ?: st.arrEstimated
    val role = when (s.kind) {
        MapStopKind.BOARD -> StopRole.BOARD
        MapStopKind.ALIGHT -> StopRole.ALIGHT
        else -> null
    }
    return MapCard.Stop(
        s.key, s.point, st.name, s.leg, st, leg.line, leg.mode, s.colorArgb, st.platform, st.plannedPlatform,
        time, est, arrival = alight, role, busRelation(map, s.leg, s.index),
        notices.filter { n -> noticeMarks(listOf(n), leg.line, time) }, st.stationId,
    )
}

/**
 * Where the rider's bus of leg [leg] is from stop [index] of the leg's stop list, as the map places it ([map]'s
 * vehicle and its [MapVehicle.stopIndex]): at it, N stops away (counting the stop it drives to), or past it. Null
 * when the bus or its place in the list is unknown.
 */
fun busRelation(map: RideMap, leg: Int, index: Int): BusRelation? {
    val v = map.vehicles.firstOrNull { it.leg == leg } ?: return null
    val at = v.stopIndex ?: return null
    return when {
        v.atStop && index == at -> BusRelation.At
        index < at -> BusRelation.Passed
        v.atStop -> BusRelation.Away(index - at)
        else -> BusRelation.Away(index - at + 1)
    }
}
