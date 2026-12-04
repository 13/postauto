package app.postauto.presentation

import app.postauto.core.LineVehicles
import app.postauto.core.Mode
import app.postauto.core.between
import app.postauto.core.StopTime
import app.postauto.core.VehicleStatus
import app.postauto.core.wgs84

// What the map of the details sheet shows, decided here so both apps only draw it.

/** A WGS84 position. */
data class GeoPoint(val lat: Double, val lon: Double)

/** BOARD/ALIGHT: where the rider gets on and off (known ends of a ride); PLACE: an address or position a walk starts or ends at. */
enum class MapStopKind { BOARD, ALIGHT, STOP, PLACE }

data class MapStop(val name: String, val point: GeoPoint, val kind: MapStopKind, val colorArgb: Long)

/** One leg as a line along its way (street geometry, else straight through its stops): a ride in its line colour, or a walk (dashed). */
data class MapLine(val points: List<GeoPoint>, val colorArgb: Long, val walk: Boolean)

/** A vehicle: its GPS position ([gps]), else the stop it is standing at. */
data class MapVehicle(val point: GeoPoint, val mode: Mode, val colorArgb: Long, val gps: Boolean)

data class MapBounds(val south: Double, val west: Double, val north: Double, val east: Double) {
    val center: GeoPoint get() = GeoPoint((south + north) / 2, (west + east) / 2)
}

/**
 * Another vehicle on one of the ride's lines (all directions): [line] towards [destination] (null when the timetable
 * does not know its trip), its position [ageSeconds] old. No heading: the feed has no bearing. [key] identifies it
 * across polls (for the tapped marker).
 */
data class MapOtherVehicle(
    val key: String,
    val point: GeoPoint,
    val line: String,
    val mode: Mode,
    val colorArgb: Long,
    val destination: String?,
    val ageSeconds: Long,
) {
    /** The age is shown in minutes ("3 min ago") from a minute on, else in seconds ("20 s ago"): [ageValue] in that unit. */
    val ageInMinutes: Boolean get() = ageSeconds >= 60
    val ageValue: Long get() = if (ageInMinutes) ageSeconds / 60 else ageSeconds
}

/** How many vehicles are on [line] now, the rider's own included: the map's legend ("4 buses on line 1 now"). */
data class MapLineCount(val line: String, val mode: Mode, val colorArgb: Long, val count: Int)

/**
 * [others] and [lineCounts]: the other vehicles of the ride's lines, only while the map is open and online (empty
 * otherwise; [lineCounts] empty means unknown, not none). [bounds] fit the ride and its own vehicle, never the others.
 */
data class RideMap(
    val lines: List<MapLine>,
    val stops: List<MapStop>,
    val vehicles: List<MapVehicle>,
    val bounds: MapBounds,
    val others: List<MapOtherVehicle> = emptyList(),
    val lineCounts: List<MapLineCount> = emptyList(),
)

/** Grey of a walk's dashed line. */
const val WALK_LINE_ARGB = 0xFF8A8A8A

/** Smallest span of [MapBounds] in degrees (≈ 200 m), so a short ride is not zoomed in to single houses. */
const val MIN_BOUNDS_SPAN = 0.002

private fun StopTime.point(): GeoPoint? = wgs84(lat, lon)?.let { (la, lo) -> GeoPoint(la, lo) }

private fun List<Pair<Double, Double>>.points(): List<GeoPoint> = map { (la, lo) -> GeoPoint(la, lo) }

/**
 * The ride's stops as lines and markers, plus the known vehicle positions; null when fewer than two places have a
 * position (then there is nothing to draw and the Map button is hidden). Stops without a position are skipped.
 * Uses the same stop lists as the sheet: the loaded stops, else the leg's own ends.
 */
fun rideMap(d: Details): RideMap? {
    val legs = d.legs.ifEmpty { listOfNotNull(d.title?.let { it to emptyList<StopTime>() }) }
    val lines = ArrayList<MapLine>()
    val stops = ArrayList<MapStop>()
    val vehicles = ArrayList<MapVehicle>()
    legs.forEachIndexed { li, (leg, loaded) ->
        if (leg.mode == Mode.WALK) {
            val a = leg.from.point()
            val b = leg.to.point()
            val way = leg.path.points().takeIf { it.size >= 2 } ?: listOfNotNull(a, b).takeIf { it.size == 2 }
            if (way != null) lines += MapLine(simplify(way), WALK_LINE_ARGB, walk = true)
            // A walk's outer end (the journey's start or destination) is a place of its own; inner ends are stops of rides.
            if (li == 0 && a != null) stops += MapStop(leg.from.name, a, MapStopKind.PLACE, WALK_LINE_ARGB)
            if (li == legs.lastIndex && b != null) stops += MapStop(leg.to.name, b, MapStopKind.PLACE, WALK_LINE_ARGB)
            return@forEachIndexed
        }
        val shown = loaded.ifEmpty { listOf(leg.from, leg.to).filter { it.planned != null } }
        val color = lineColorArgb(leg.line, leg.mode)
        val points = shown.map { it.point() }
        val known = points.filterNotNull()
        // Along the streets where the run's way is known (fetched for the map, or with the journey), cut to the ride;
        // else straight from stop to stop.
        val way = (d.paths[li] ?: leg.path).points()
        val line = ridePath(way, known, toEnd = d.departure != null) ?: known.takeIf { it.size >= 2 }
        line?.let { lines += MapLine(it, color, walk = false) }
        shown.forEachIndexed { i, st ->
            val p = points[i] ?: return@forEachIndexed
            val kind = when {
                i == 0 -> MapStopKind.BOARD
                // A departure's list runs to the end of the line, not to where the rider gets off.
                i == shown.lastIndex && d.departure == null -> MapStopKind.ALIGHT
                else -> MapStopKind.STOP
            }
            stops += MapStop(st.name, p, kind, color)
        }
        val v = d.vehicles[li] ?: return@forEachIndexed
        val gps = wgs84(v.state.lat, v.state.lon)?.let { (la, lo) -> GeoPoint(la, lo) }
        val at = if (gps == null && v.state.status == VehicleStatus.STOPPED_AT) vehicleStopIndex(shown, v.state)?.let { points[it] } else null
        (gps ?: at)?.let { vehicles += MapVehicle(it, leg.mode, color, gps = gps != null) }
    }
    val all = stops.map { it.point } + lines.flatMap { it.points }
    if (all.distinct().size < 2) return null
    val lv = d.lineVehicles.orEmpty()
    return RideMap(lines, stops, vehicles, bounds(all + vehicles.map { it.point }), otherVehicles(lv), lineCounts(lv))
}

/** The vehicles of the ride's lines other than the rider's own (that one is [RideMap.vehicles]). */
fun otherVehicles(lines: List<LineVehicles>): List<MapOtherVehicle> =
    lines.flatMap { l ->
        val color = lineColorArgb(l.line, l.mode)
        l.vehicles.filter { !it.own }.map { v ->
            MapOtherVehicle(
                v.key, GeoPoint(v.lat, v.lon), l.line, l.mode, color, v.destination,
                between(v.at, v.feedAt).inWholeSeconds.coerceAtLeast(0),
            )
        }
    }.distinctBy { it.key }

/** Per line: how many vehicles run on it now, the rider's own included. */
fun lineCounts(lines: List<LineVehicles>): List<MapLineCount> =
    lines.map { MapLineCount(it.line, it.mode, lineColorArgb(it.line, it.mode), it.vehicles.size) }

/** Whether the details have a map to show (the Map button). */
fun hasMap(d: Details): Boolean = rideMap(d) != null

/** The box around [points], at least [MIN_BOUNDS_SPAN] wide and high around its centre. */
fun bounds(points: List<GeoPoint>): MapBounds {
    var s = points.minOf { it.lat }
    var n = points.maxOf { it.lat }
    var w = points.minOf { it.lon }
    var e = points.maxOf { it.lon }
    if (n - s < MIN_BOUNDS_SPAN) {
        val c = (s + n) / 2
        s = c - MIN_BOUNDS_SPAN / 2
        n = c + MIN_BOUNDS_SPAN / 2
    }
    if (e - w < MIN_BOUNDS_SPAN) {
        val c = (w + e) / 2
        w = c - MIN_BOUNDS_SPAN / 2
        e = c + MIN_BOUNDS_SPAN / 2
    }
    return MapBounds(s, w, n, e)
}
