package app.postauto.presentation

import app.postauto.core.LineVehicles
import app.postauto.core.Mode
import app.postauto.core.between
import app.postauto.core.StopTime
import app.postauto.core.VehicleStatus
import app.postauto.core.nowLocal
import app.postauto.core.vehicleKey
import app.postauto.core.wgs84
import kotlinx.datetime.LocalDateTime

// What the map of the details sheet shows, decided here so both apps only draw it.

/** A WGS84 position. */
data class GeoPoint(val lat: Double, val lon: Double)

/** BOARD/ALIGHT: where the rider gets on and off (known ends of a ride); PLACE: an address or position a walk starts or ends at. */
enum class MapStopKind { BOARD, ALIGHT, STOP, PLACE }

/**
 * A stop on the map: of ride leg [leg] (index into [Details.legs]), [index] in its shown stop list (see [rideStops]);
 * a [MapStopKind.PLACE] has index -1. [key] identifies it for taps.
 */
data class MapStop(
    val name: String,
    val point: GeoPoint,
    val kind: MapStopKind,
    val colorArgb: Long,
    val leg: Int = 0,
    val index: Int = 0,
) {
    val key: String get() = "s:$leg:$index:${kind.name}"
}

/** One leg as a line along its way (street geometry, else straight through its stops): a ride in its line colour, or a walk (dashed). */
data class MapLine(val points: List<GeoPoint>, val colorArgb: Long, val walk: Boolean)

/** Positions older than this are drawn faded: the vehicle may well be elsewhere by now. */
const val STALE_SECONDS = 120L

/** The rider's bus is moved on along its way from its last report for at most this long ([MapVehicle.estimated]). */
const val MAX_ESTIMATE_SECONDS = 60L

/**
 * The rider's own vehicle on ride leg [leg]: its GPS position ([gps]), else the stop it is standing at. [bearing]:
 * which way it drives (degrees clockwise from north; null = unknown, no arrow). [ageSeconds]: how old the position
 * is now. [estimated]: [point] is moved on along the way from the last report (see [MAX_ESTIMATE_SECONDS]).
 * [towards]: the stop it is driving to, or standing at when [atStop] (see [drivingTo]). [key]: as the same vehicle
 * among the others.
 */
data class MapVehicle(
    val point: GeoPoint,
    val mode: Mode,
    val colorArgb: Long,
    val gps: Boolean,
    val key: String = "own",
    val line: String = "",
    val leg: Int = 0,
    val bearing: Double? = null,
    val ageSeconds: Long = 0,
    val estimated: Boolean = false,
    val towards: String? = null,
    val atStop: Boolean = false,
    /** The row of the leg's stop list it drives to or stands at ([atStop]); null when not among them. */
    val stopIndex: Int? = null,
    /** No GPS: placed by the ride's live (monitored) times along its way (see [estimatedVehicle]); drawn hollow. */
    val fromTimes: Boolean = false,
) {
    val stale: Boolean get() = ageSeconds > STALE_SECONDS
    val ageInMinutes: Boolean get() = ageSeconds >= 60
    val ageValue: Long get() = if (ageInMinutes) ageSeconds / 60 else ageSeconds
}

data class MapBounds(val south: Double, val west: Double, val north: Double, val east: Double) {
    val center: GeoPoint get() = GeoPoint((south + north) / 2, (west + east) / 2)
}

/**
 * Another vehicle on one of the ride's lines (all directions): [line] towards [destination] (null when the timetable
 * does not know its trip), its position [ageSeconds] old. [bearing]: worked out (see [vehicleHeading]; the feed has
 * none), null when unknown. [towards]: the stop it drives to (or stands at when [atStop]). [key] identifies it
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
    val bearing: Double? = null,
    val towards: String? = null,
    val atStop: Boolean = false,
    /** No GPS: placed by its live times (see [app.postauto.core.LineVehicle.fromTimes]); drawn hollow. */
    val fromTimes: Boolean = false,
) {
    val stale: Boolean get() = ageSeconds > STALE_SECONDS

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
    /** Seconds since the last vehicle poll answered ("updated 4 s ago"); null before the first. */
    val updatedSeconds: Long? = null,
) {
    /** The vehicles of [line] shown when [hidden] (line names whose others are switched off) is applied. */
    fun othersShown(hidden: Set<String>): List<MapOtherVehicle> = others.filter { it.line !in hidden }
}

/** Grey of a walk's dashed line. */
const val WALK_LINE_ARGB = 0xFF8A8A8A

/** Smallest span of [MapBounds] in degrees (≈ 200 m), so a short ride is not zoomed in to single houses. */
const val MIN_BOUNDS_SPAN = 0.002

private fun StopTime.point(): GeoPoint? = wgs84(lat, lon)?.let { (la, lo) -> GeoPoint(la, lo) }

private fun List<Pair<Double, Double>>.points(): List<GeoPoint> = map { (la, lo) -> GeoPoint(la, lo) }

/**
 * The part of a ride's map that does not move: its [lines] and [stops], and per ride leg (index into
 * [Details.legs]) the [measures] along its line (for placing and turning its vehicle). Worth computing once per
 * change of the ride (legs, ways, runs), off the main thread: cutting a long street geometry to the ride is the
 * costly part, while the map is redrawn every second ([rideMap]).
 */
data class RideGeometry(
    val lines: List<MapLine>,
    val stops: List<MapStop>,
    val measures: Map<Int, PathMeasure>,
    /**
     * Per ride leg with a measure: how far along it each of its shown stops lies (null when it has no position), so a
     * vehicle is placed on the stretch it is on (see [PathMeasure.project]).
     */
    val stopsAlong: Map<Int, List<Double?>> = emptyMap(),
    /** What it was worked out from ([geometryKey]); see [fits]. */
    val key: GeometryKey? = null,
) {
    /** Worked out from details like [d]: its [measures] belong to [d]'s legs (not to the ones before a change). */
    fun fits(d: Details): Boolean = key == d.geometryKey()

    /** At least two distinct places: there is something to draw (else no map). */
    internal val drawable: Boolean

    /** The south-west and north-east corners around all [lines] and [stops] (empty when there are none). */
    internal val extent: List<GeoPoint>

    init {
        val all = stops.map { it.point } + lines.flatMap { it.points }
        drawable = all.distinct().size >= 2
        extent = if (all.isEmpty()) emptyList() else listOf(
            GeoPoint(all.minOf { it.lat }, all.minOf { it.lon }),
            GeoPoint(all.maxOf { it.lat }, all.maxOf { it.lon }),
        )
    }
}

/** The parts of [Details] that [rideGeometry] reads: equal keys, equal geometry. */
data class GeometryKey(
    val legs: List<Pair<app.postauto.core.Leg, List<StopTime>>>,
    val title: app.postauto.core.Leg?,
    val departure: Boolean,
    val paths: Map<Int, List<Pair<Double, Double>>>,
    val runs: Map<Int, RideRun>,
)

fun Details.geometryKey(): GeometryKey = GeometryKey(legs, title, departure != null, paths, runs)

/**
 * The ride's stops as lines and markers (see [rideGeometry]), plus the known vehicle positions; null when fewer than
 * two places have a position (then there is nothing to draw and the Map button is hidden).
 */
fun rideMap(d: Details, now: LocalDateTime = nowLocal()): RideMap? = rideMap(rideGeometry(d), d, now)

/**
 * The ride's lines and stop markers. Stops without a position are skipped. Uses the same stop lists as the sheet:
 * the loaded stops, else the leg's own ends. Depends on [Details.legs], [Details.title], [Details.departure] (whether
 * there is one), [Details.paths] and [Details.runs] only.
 */
fun rideGeometry(d: Details): RideGeometry {
    val legs = d.shownLegs()
    val lines = ArrayList<MapLine>()
    val stops = ArrayList<MapStop>()
    val measures = HashMap<Int, PathMeasure>()
    val alongs = HashMap<Int, List<Double?>>()
    legs.forEachIndexed { li, (leg, loaded) ->
        if (leg.mode == Mode.WALK) {
            val a = leg.from.point()
            val b = leg.to.point()
            val way = leg.path.points().takeIf { it.size >= 2 } ?: listOfNotNull(a, b).takeIf { it.size == 2 }
            if (way != null) lines += MapLine(simplify(way), WALK_LINE_ARGB, walk = true)
            // A walk's outer end (the journey's start or destination) is a place of its own; inner ends are stops of rides.
            if (li == 0 && a != null) stops += MapStop(leg.from.name, a, MapStopKind.PLACE, WALK_LINE_ARGB, li, -1)
            if (li == legs.lastIndex && b != null) stops += MapStop(leg.to.name, b, MapStopKind.PLACE, WALK_LINE_ARGB, li, -1)
            return@forEachIndexed
        }
        val shown = rideStops(leg, loaded)
        val color = lineColorArgb(leg.line, leg.mode)
        val points = shown.map { it.point() }
        val known = points.filterNotNull()
        // Along the streets where the run's way is known, cut to the ride: EFA's (fetched for the map, or with the
        // journey) when online, else the timetable's (GTFS shape, also offline); else straight from stop to stop.
        val way = (d.paths[li] ?: leg.path).points()
        val line = ridePath(way, known, toEnd = d.departure != null)
            ?: d.runs[li]?.let { ridePath(it.shape.points(), known, toEnd = d.departure != null) }
            ?: known.takeIf { it.size >= 2 }
        line?.let { lines += MapLine(it, color, walk = false) }
        line?.takeIf { it.size >= 2 }?.let { way ->
            measures[li] = PathMeasure(way)
            stopsAlong(way, known)?.let { placed ->
                var k = 0
                alongs[li] = points.map { p -> if (p == null) null else placed[k++] }
            }
        }
        shown.forEachIndexed { i, st ->
            val p = points[i] ?: return@forEachIndexed
            val kind = when {
                i == 0 -> MapStopKind.BOARD
                // A departure's list runs to the end of the line, not to where the rider gets off.
                i == shown.lastIndex && d.departure == null -> MapStopKind.ALIGHT
                else -> MapStopKind.STOP
            }
            stops += MapStop(st.name, p, kind, color, li, i)
        }
    }
    return RideGeometry(lines, stops, measures, alongs, d.geometryKey())
}

/**
 * The ride's map at [now] from its static part [g] (worked out from [d] by [rideGeometry]): only the vehicles, their
 * ages and the others are worked out here, so this is cheap enough for every second the map is open. A [g] that does
 * not [fit][RideGeometry.fits] [d] (its legs changed, a new one is still being worked out) has no measures for them:
 * its lines are not used to place or turn the vehicles.
 */
fun rideMap(g: RideGeometry, d: Details, now: LocalDateTime): RideMap? {
    if (!g.drawable) return null
    val measures = if (g.fits(d)) g.measures else emptyMap()
    val alongs = if (g.fits(d)) g.stopsAlong else emptyMap()
    val legs = d.shownLegs()
    val vehicles = ArrayList<MapVehicle>()
    legs.forEachIndexed { li, (leg, loaded) ->
        if (leg.mode == Mode.WALK) return@forEachIndexed
        val v = d.vehicles[li] ?: return@forEachIndexed
        val shown = rideStops(leg, loaded)
        val color = lineColorArgb(leg.line, leg.mode)
        val points = shown.map { it.point() }
        val run = d.runs[li]
        if (v.fromTimes) {
            // No GPS: where its live times put it now (moves on every second), along the run's way.
            val e = run?.let { estimatedVehicle(it, now) } ?: return@forEachIndexed
            val p = GeoPoint(e.state.lat ?: return@forEachIndexed, e.state.lon ?: return@forEachIndexed)
            val stopIndex = vehicleStopIndex(shown, e.state)
            val standing = e.state.status == VehicleStatus.STOPPED_AT
            vehicles += MapVehicle(
                p, leg.mode, color, gps = false, key = e.state.vehicleKey, line = leg.line.orEmpty(), leg = li,
                bearing = e.bearing, towards = e.state.name, atStop = standing, stopIndex = stopIndex, fromTimes = true,
            )
            return@forEachIndexed
        }
        val gps = wgs84(v.state.lat, v.state.lon)?.let { (la, lo) -> GeoPoint(la, lo) }
        // The vehicle's stop is where it really is (see vehiclePlace), as in the sheet's stop list.
        val stopIndex = vehicleStopIndex(shown, v.state)
        val standing = v.state.status == VehicleStatus.STOPPED_AT
        val at = if (gps == null && standing) stopIndex?.let { points[it] } else null
        val pos = gps ?: at ?: return@forEachIndexed
        val age = ageSeconds(v.state.at, v.state.feedAt, d.polledAt, now)
        val measure = measures[li]
        // Driving to a stop of the ride; before the ride's stops (map open), to the stop of its trip it drives to, as
        // worked out for the line's vehicles; else (still before the rider's stop) towards that first stop.
        val asLineVehicle = d.lineVehicles?.firstNotNullOfOrNull { l -> l.vehicles.firstOrNull { it.key == v.state.vehicleKey } }
        val nextStop = stopIndex?.let { points[it] }
            ?: asLineVehicle?.stop?.let { st -> wgs84(st.lat, st.lon)?.let { (la, lo) -> GeoPoint(la, lo) } }
            ?: points.firstOrNull { it != null }.takeIf { v.stopsAway > 0 }
        val window = alongs[li]?.let { stretchOf(it, stopIndex, standing, v.stopsAway > 0) }
        val bearing = vehicleHeading(pos, measure, nextStop.takeIf { !standing }, d.moved[v.state.vehicleKey], window)
        // Between reports: moved on along the way towards the stop it drives to, at the pace the timetable needs.
        val estimate = if (gps != null && !standing && measure != null && stopIndex != null) {
            estimatePosition(measure, gps, points[stopIndex], shown[stopIndex], v.state.at, now, window)
        } else {
            null
        }
        vehicles += MapVehicle(
            estimate ?: pos, leg.mode, color, gps = gps != null, key = v.state.vehicleKey, line = leg.line.orEmpty(), leg = li,
            bearing = estimate?.let { e -> measure?.let { m -> m.bearingAt(m.project(e, window).along) } } ?: bearing,
            ageSeconds = age, estimated = estimate != null,
            towards = stopIndex?.let { shown[it].name } ?: asLineVehicle?.stop?.name ?: v.state.name, atStop = standing, stopIndex = stopIndex,
        )
    }
    val lv = d.lineVehicles.orEmpty()
    return RideMap(g.lines, g.stops, vehicles, bounds(g.extent + vehicles.map { it.point }), otherVehicles(lv, d.moved, d.polledAt, now), lineCounts(lv),
        d.polledAt?.let { between(it, now).inWholeSeconds.coerceAtLeast(0) },
    )
}

/** Slack around a vehicle's stretch of the way ([stretchOf]): reports lag, and a stop's place on the way is approximate. */
const val STRETCH_SLACK_METERS = 50.0

/**
 * The stretch of a leg's way a vehicle can be on (metres along it, see [PathMeasure.project]), from where its shown
 * stops lie ([along], null = unknown): driving to stop [stopIndex], from the stop before to it; standing there, around
 * it; not yet at the first stop ([before]), the way's start. Null when unknown: the whole way.
 */
fun stretchOf(along: List<Double?>, stopIndex: Int?, standing: Boolean, before: Boolean): ClosedFloatingPointRange<Double>? {
    if (stopIndex == null) return if (before) 0.0..0.0 else null
    val at = along.getOrNull(stopIndex) ?: return null
    val prev = (stopIndex - 1 downTo 0).firstNotNullOfOrNull { along[it] } ?: 0.0
    val next = if (standing) (stopIndex + 1..along.lastIndex).firstNotNullOfOrNull { along[it] } ?: at else at
    return (prev - STRETCH_SLACK_METERS).coerceAtLeast(0.0)..(next + STRETCH_SLACK_METERS)
}

/** The stops a ride leg shows (in the sheet and on the map): the loaded ones, else its own ends that have a time. */
fun rideStops(leg: app.postauto.core.Leg, loaded: List<StopTime>): List<StopTime> =
    loaded.ifEmpty { listOf(leg.from, leg.to).filter { it.planned != null } }

/**
 * How old a position reported at [at] is at [now]: its age by the feed's clock ([feedAt]) when it was polled
 * ([polledAt], device clock), plus the time since. Without [polledAt] just the age by the feed's clock.
 */
fun ageSeconds(at: LocalDateTime, feedAt: LocalDateTime, polledAt: LocalDateTime?, now: LocalDateTime): Long {
    val atPoll = between(at, feedAt).inWholeSeconds.coerceAtLeast(0)
    val since = polledAt?.let { between(it, now).inWholeSeconds.coerceAtLeast(0) } ?: 0
    return atPoll + since
}

/**
 * The rider's bus moved on from its last report ([reported], at [reportedAt]) along [path] towards the stop it is
 * driving to ([stopPoint], [stop]), at the pace that brings it there at the stop's expected time (estimate, else
 * timetable): never past that stop and for at most [MAX_ESTIMATE_SECONDS]. Null when there is nothing sensible to
 * estimate (off the way, the stop behind it, the expected time already passed, no time, or not moved by 5 m).
 * [window]: the stretch of the way it is on ([stretchOf]).
 */
fun estimatePosition(
    path: PathMeasure,
    reported: GeoPoint,
    stopPoint: GeoPoint?,
    stop: StopTime,
    reportedAt: LocalDateTime,
    now: LocalDateTime,
    window: ClosedFloatingPointRange<Double>? = null,
): GeoPoint? {
    stopPoint ?: return null
    val from = path.project(reported, window)
    val to = path.project(stopPoint, window)
    if (from.off > ON_PATH_METERS || to.off > ON_PATH_METERS || to.along <= from.along) return null
    val due = stop.arrEstimated ?: stop.depEstimated ?: stop.arrPlanned ?: stop.depPlanned ?: return null
    val left = between(reportedAt, due).inWholeSeconds
    if (left <= 5) return null
    val elapsed = between(reportedAt, now).inWholeSeconds.coerceIn(0, MAX_ESTIMATE_SECONDS)
    // A bus does not go faster than about 90 km/h in town and valley; a later time than that is a timetable oddity.
    val speed = ((to.along - from.along) / left).coerceAtMost(25.0)
    val along = (from.along + speed * elapsed).coerceAtMost(to.along)
    if (along - from.along < 5.0) return null
    return path.pointAt(along)
}

/**
 * The vehicles of the ride's lines other than the rider's own (that one is [RideMap.vehicles]), each with its
 * heading: towards the stop it drives to, else its last move ([moved], by key).
 */
fun otherVehicles(
    lines: List<LineVehicles>,
    moved: Map<String, Double> = emptyMap(),
    polledAt: LocalDateTime? = null,
    now: LocalDateTime = polledAt ?: nowLocal(),
): List<MapOtherVehicle> =
    lines.flatMap { l ->
        val color = lineColorArgb(l.line, l.mode)
        l.vehicles.filter { !it.own }.map { v ->
            val p = GeoPoint(v.lat, v.lon)
            val inTransit = v.status != VehicleStatus.STOPPED_AT
            val stop = v.stop?.let { s -> wgs84(s.lat, s.lon)?.let { (la, lo) -> GeoPoint(la, lo) } }
            MapOtherVehicle(
                v.key, p, l.line, l.mode, color, v.destination,
                if (v.fromTimes) 0 else ageSeconds(v.at, v.feedAt, polledAt, now),
                bearing = vehicleHeading(p, null, stop.takeIf { inTransit }, moved[v.key]),
                towards = v.stop?.name,
                atStop = !inTransit,
                fromTimes = v.fromTimes,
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
