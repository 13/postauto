package app.postauto.presentation

import app.postauto.core.toRadians
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Which way a vehicle drives. The GTFS-RT vehicle feed has no bearing or speed (2026-12-04: none of ~250 vehicles),
 * so the heading is worked out from what is known: the stop a vehicle is driving to, its previous position, or for
 * the rider's own bus the ride's way at its position.
 */

private const val EARTH_RADIUS = 6_371_000.0

/** A vehicle must have moved this far since its last known position for that move to give a heading. */
const val MIN_MOVE_METERS = 15.0

/**
 * Closer to the stop it drives to than this, the direction to that stop says little: it may be beside or already past
 * it, as reports come a minute apart (2026-12-05: 6 of 14 arrows more than 90° off were within 20 to 60 m).
 */
const val MIN_TO_STOP_METERS = 80.0

/** The rider's bus counts as on its way when it is this close to the drawn way. */
const val ON_PATH_METERS = 40.0

/** A vehicle reported standing at a stop counts as there when it is this close to it. */
const val AT_STOP_METERS = 30.0

private fun toDegrees(r: Double) = r * 180.0 / PI

/** Great-circle distance in metres. */
fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
    val dLat = toRadians(b.lat - a.lat)
    val dLon = toRadians(b.lon - a.lon)
    val h = sin(dLat / 2) * sin(dLat / 2) + cos(toRadians(a.lat)) * cos(toRadians(b.lat)) * sin(dLon / 2) * sin(dLon / 2)
    return 2 * EARTH_RADIUS * asin(min(1.0, sqrt(h)))
}

/** Initial bearing from [from] to [to] in degrees clockwise from north, 0 until 360; null for the same point. */
fun bearingDegrees(from: GeoPoint, to: GeoPoint): Double? {
    if (from == to) return null
    val f1 = toRadians(from.lat)
    val f2 = toRadians(to.lat)
    val dl = toRadians(to.lon - from.lon)
    val y = sin(dl) * cos(f2)
    val x = cos(f1) * sin(f2) - sin(f1) * cos(f2) * cos(dl)
    return (toDegrees(atan2(y, x)) + 360.0) % 360.0
}

/**
 * A polyline measured along its length: where a point falls on it ([project]), the point at a distance along it
 * ([pointAt]) and its direction there ([bearingAt]). Flat-earth maths around the first point (fine within a ride).
 */
class PathMeasure(private val path: List<GeoPoint>) {
    private val kx: Double
    private val ky = EARTH_RADIUS * PI / 180
    /** Distance from the start to each point, in metres. */
    private val cumulative: DoubleArray

    init {
        require(path.size >= 2)
        kx = EARTH_RADIUS * cos(toRadians(path.first().lat)) * PI / 180
        cumulative = DoubleArray(path.size)
        for (i in 1 until path.size) cumulative[i] = cumulative[i - 1] + flat(path[i - 1], path[i])
    }

    val length: Double get() = cumulative.last()

    private fun flat(a: GeoPoint, b: GeoPoint): Double {
        val dx = (b.lon - a.lon) * kx
        val dy = (b.lat - a.lat) * ky
        return sqrt(dx * dx + dy * dy)
    }

    /** Where [p] falls on the path: metres along it, and how far [p] is from it. */
    data class Projection(val along: Double, val off: Double)

    /**
     * Where [p] falls on the path, only within [window] (metres along it): where the vehicle can be on its trip, so a
     * way that passes a road twice (out and back, a loop) does not put it on the other pass.
     */
    fun project(p: GeoPoint, window: ClosedFloatingPointRange<Double>? = null): Projection {
        var best = Projection(0.0, Double.MAX_VALUE)
        val from = window?.start?.coerceIn(0.0, length) ?: 0.0
        val to = window?.endInclusive?.coerceIn(from, length) ?: length
        for (i in 0 until path.lastIndex) {
            if (cumulative[i + 1] < from || cumulative[i] > to) continue
            val a = path[i]
            val b = path[i + 1]
            val dx = (b.lon - a.lon) * kx
            val dy = (b.lat - a.lat) * ky
            val px = (p.lon - a.lon) * kx
            val py = (p.lat - a.lat) * ky
            val len2 = dx * dx + dy * dy
            val seg = cumulative[i + 1] - cumulative[i]
            val tMin = if (seg == 0.0) 0.0 else ((from - cumulative[i]) / seg).coerceIn(0.0, 1.0)
            val tMax = if (seg == 0.0) 1.0 else ((to - cumulative[i]) / seg).coerceIn(tMin, 1.0)
            val t = if (len2 == 0.0) 0.0 else ((px * dx + py * dy) / len2).coerceIn(tMin, tMax)
            val qx = t * dx - px
            val qy = t * dy - py
            val off = sqrt(qx * qx + qy * qy)
            if (off < best.off) best = Projection(cumulative[i] + t * (cumulative[i + 1] - cumulative[i]), off)
        }
        return best
    }

    private fun segmentAt(along: Double): Int {
        val s = along.coerceIn(0.0, length)
        for (i in 0 until path.lastIndex) if (s <= cumulative[i + 1] && cumulative[i + 1] > cumulative[i]) return i
        return (path.lastIndex - 1).coerceAtLeast(0)
    }

    fun pointAt(along: Double): GeoPoint {
        val i = segmentAt(along)
        val a = path[i]
        val b = path[i + 1]
        val seg = cumulative[i + 1] - cumulative[i]
        val t = if (seg == 0.0) 0.0 else ((along.coerceIn(0.0, length) - cumulative[i]) / seg).coerceIn(0.0, 1.0)
        return GeoPoint(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t)
    }

    /** The direction of the path [along] metres from its start (the segment there; the last one past the end). */
    fun bearingAt(along: Double): Double? {
        val i = segmentAt(along)
        // A zero-length segment has no direction: the next one that has.
        for (j in i until path.lastIndex) bearingDegrees(path[j], path[j + 1])?.let { return it }
        return null
    }
}

/** Distance in metres from [p] to the segment from [a] to [b] (flat-earth maths, fine over a few km). */
fun segmentDistanceMeters(p: GeoPoint, a: GeoPoint, b: GeoPoint): Double {
    val kx = EARTH_RADIUS * cos(toRadians(a.lat)) * PI / 180
    val ky = EARTH_RADIUS * PI / 180
    val bx = (b.lon - a.lon) * kx
    val by = (b.lat - a.lat) * ky
    val px = (p.lon - a.lon) * kx
    val py = (p.lat - a.lat) * ky
    val len2 = bx * bx + by * by
    val t = if (len2 == 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
    return sqrt((px - t * bx) * (px - t * bx) + (py - t * by) * (py - t * by))
}

/**
 * Which of a trip's [stops] (positions in stop order; null = unknown) a vehicle at [p] is driving to, given the stop
 * the feed names ([at], an index into [stops]). The feed says IN_TRANSIT_TO that stop, but its stop_id is mostly the
 * stop the vehicle last served: on 2026-12-04, 180 of 192 vehicles in transit were already past it on their trip's
 * way, 12 before it. So the vehicle drives to the next stop when it is nearer the stretch after [at] than the one
 * before. [at] itself when there is no next stop or the positions are unknown.
 */
fun drivingTo(p: GeoPoint, stops: List<GeoPoint?>, at: Int): Int {
    val here = stops.getOrNull(at) ?: return at
    val next = stops.getOrNull(at + 1) ?: return at
    val after = segmentDistanceMeters(p, here, next)
    val before = stops.getOrNull(at - 1)?.let { segmentDistanceMeters(p, it, here) } ?: Double.MAX_VALUE
    return if (after < before) at + 1 else at
}

/**
 * Where a vehicle drove, kept between polls of one open details sheet: each vehicle's last position and the heading
 * of its last move of at least [MIN_MOVE_METERS] (a bus standing or creeping keeps the heading it had).
 */
class HeadingTracker {
    private val last = HashMap<String, GeoPoint>()
    private val headings = HashMap<String, Double>()

    /** Records the positions of one poll ([key] to position); returns the heading of every vehicle that has one. */
    fun update(positions: Map<String, GeoPoint>): Map<String, Double> {
        for ((key, p) in positions) {
            val before = last[key]
            if (before == null) {
                last[key] = p
                continue
            }
            if (distanceMeters(before, p) >= MIN_MOVE_METERS) {
                bearingDegrees(before, p)?.let { headings[key] = it }
                last[key] = p
            }
        }
        return positions.keys.mapNotNull { k -> headings[k]?.let { k to it } }.toMap()
    }
}

/**
 * The heading of a vehicle at [at] (degrees clockwise from north), from the best source there is: the direction of
 * the ride's way where the vehicle is on it ([path], the rider's own bus; within [window], see [PathMeasure.project]),
 * the direction to the stop it is driving to ([nextStop], when in transit and not within [MIN_TO_STOP_METERS]), else
 * the direction of its last move ([moved]). Null when none is known: no arrow then.
 */
fun vehicleHeading(at: GeoPoint, path: PathMeasure?, nextStop: GeoPoint?, moved: Double?, window: ClosedFloatingPointRange<Double>? = null): Double? {
    if (path != null) {
        val p = path.project(at, window)
        if (p.off <= ON_PATH_METERS && p.along < path.length) path.bearingAt(p.along)?.let { return it }
    }
    if (nextStop != null && distanceMeters(at, nextStop) >= MIN_TO_STOP_METERS) bearingDegrees(at, nextStop)?.let { return it }
    return moved
}
