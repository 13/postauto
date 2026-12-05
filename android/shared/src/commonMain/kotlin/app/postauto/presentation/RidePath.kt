package app.postauto.presentation

import app.postauto.core.toRadians
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

// The part of a run's street geometry that a ride uses, for the map.

/** A stop farther than this from the geometry means it belongs to another run (or is wrong): straight lines then. */
const val MAX_STOP_OFF_PATH_METERS = 300.0

/** Longer geometries are thinned ([simplify]) to this tolerance, so the map stays quick. */
const val SIMPLIFY_ABOVE_POINTS = 1000
const val SIMPLIFY_TOLERANCE_METERS = 3.0

/** A stop that is this close to an earlier stretch of a loop as well as a later one takes the earlier. */
private const val SAME_PLACE_METERS = 25.0

private const val EARTH_RADIUS = 6_371_000.0

/** Local flat coordinates in metres around [ref] (equirectangular: plenty accurate within a ride). */
private class Plane(ref: GeoPoint) {
    private val kx = EARTH_RADIUS * cos(toRadians(ref.lat)) * kotlin.math.PI / 180
    private val ky = EARTH_RADIUS * kotlin.math.PI / 180
    fun x(p: GeoPoint) = p.lon * kx
    fun y(p: GeoPoint) = p.lat * ky
}

/** Where a point falls on a polyline: segment [seg] (from point seg to seg + 1), at fraction [t] of it. */
private data class OnPath(val seg: Int, val t: Double, val meters: Double) : Comparable<OnPath> {
    override fun compareTo(other: OnPath) = compareValuesBy(this, other, { it.seg }, { it.t })
}

private fun project(plane: Plane, path: List<GeoPoint>, p: GeoPoint, seg: Int): OnPath {
    val ax = plane.x(path[seg]); val ay = plane.y(path[seg])
    val bx = plane.x(path[seg + 1]); val by = plane.y(path[seg + 1])
    val px = plane.x(p); val py = plane.y(p)
    val dx = bx - ax; val dy = by - ay
    val len2 = dx * dx + dy * dy
    val t = if (len2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
    val qx = ax + t * dx - px; val qy = ay + t * dy - py
    return OnPath(seg, t, sqrt(qx * qx + qy * qy))
}

private fun pointAt(path: List<GeoPoint>, o: OnPath): GeoPoint {
    val a = path[o.seg]
    val b = path[o.seg + 1]
    return GeoPoint(a.lat + (b.lat - a.lat) * o.t, a.lon + (b.lon - a.lon) * o.t)
}

/**
 * The stretch of [path] (a run's way along the streets) that the ride along [stops] uses: from the first stop to
 * the last, or to the end of [path] with [toEnd] (a departure, which has no stop to get off at). Each stop is placed
 * on the path in turn, never before the previous one, so a loop line that passes a place twice is cut right.
 * Null when it cannot be used: fewer than two path points, no stop, or a stop more than [MAX_STOP_OFF_PATH_METERS]
 * away from it (then the map draws straight lines). Long results are [simplify]d.
 */
fun ridePath(path: List<GeoPoint>, stops: List<GeoPoint>, toEnd: Boolean = false): List<GeoPoint>? {
    if (path.size < 2 || stops.isEmpty()) return null
    val placed = place(Plane(path.first()), path, stops) ?: return null
    val start = placed.first()
    val end = if (toEnd || placed.size < 2) OnPath(path.lastIndex - 1, 1.0, 0.0) else placed.last()
    if (end <= start) return null
    val out = ArrayList<GeoPoint>()
    out += pointAt(path, start)
    for (i in start.seg + 1..end.seg) out += path[i]
    out += pointAt(path, end)
    return simplify(out.filterIndexed { i, p -> i == 0 || p != out[i - 1] })
}

/**
 * How far along [path] each of [stops] lies, in metres (as [PathMeasure] measures it), each placed as [ridePath]
 * places them: in turn, never before the one before. Null as there (fewer than two path points, no stop, or a stop
 * too far from the path).
 */
fun stopsAlong(path: List<GeoPoint>, stops: List<GeoPoint>): DoubleArray? {
    if (path.size < 2 || stops.isEmpty()) return null
    val plane = Plane(path.first())
    val placed = place(plane, path, stops) ?: return null
    val cumulative = DoubleArray(path.size)
    for (i in 1 until path.size) cumulative[i] = cumulative[i - 1] + distance(plane, path[i - 1], path[i])
    return DoubleArray(placed.size) { k ->
        val o = placed[k]
        cumulative[o.seg] + o.t * (cumulative[o.seg + 1] - cumulative[o.seg])
    }
}

/**
 * Each of [stops] on [path] in turn (see [ridePath]); null when one is farther than [MAX_STOP_OFF_PATH_METERS].
 * One pass per stop keeps the running minimum (and each segment's distance in a reused array), so no candidate is
 * built per segment: the place is then the earliest segment about as near as the nearest.
 */
private fun place(plane: Plane, path: List<GeoPoint>, stops: List<GeoPoint>): List<OnPath>? {
    val placed = ArrayList<OnPath>(stops.size)
    val meters = DoubleArray(path.lastIndex)
    var from = OnPath(0, 0.0, 0.0)
    for (s in stops) {
        // On the segment it shares with the previous stop: not behind that stop.
        fun on(seg: Int): OnPath {
            val o = project(plane, path, s, seg)
            if (seg != from.seg || o.t >= from.t) return o
            val c = o.copy(t = from.t)
            return c.copy(meters = distance(plane, pointAt(path, c), s))
        }
        var best = Double.MAX_VALUE
        for (seg in from.seg until path.lastIndex) {
            val m = on(seg).meters
            meters[seg] = m
            if (m < best) best = m
        }
        if (best > MAX_STOP_OFF_PATH_METERS) return null
        // The earliest stretch about as near as the nearest one: a loop's first pass, not its second.
        val seg = (from.seg until path.lastIndex).first { meters[it] <= best + SAME_PLACE_METERS }
        from = on(seg)
        placed += from
    }
    return placed
}

private fun distance(plane: Plane, a: GeoPoint, b: GeoPoint): Double {
    val dx = plane.x(a) - plane.x(b)
    val dy = plane.y(a) - plane.y(b)
    return sqrt(dx * dx + dy * dy)
}

/**
 * [points] thinned with Douglas–Peucker to [toleranceMeters] when there are more than [above]; the ends are kept.
 */
fun simplify(points: List<GeoPoint>, above: Int = SIMPLIFY_ABOVE_POINTS, toleranceMeters: Double = SIMPLIFY_TOLERANCE_METERS): List<GeoPoint> {
    if (points.size <= above || points.size < 3) return points
    val plane = Plane(points.first())
    val keep = BooleanArray(points.size)
    keep[0] = true
    keep[points.lastIndex] = true
    val stack = ArrayDeque<Pair<Int, Int>>()
    stack.addLast(0 to points.lastIndex)
    while (stack.isNotEmpty()) {
        val (a, b) = stack.removeLast()
        if (b - a < 2) continue
        val ax = plane.x(points[a]); val ay = plane.y(points[a])
        val bx = plane.x(points[b]); val by = plane.y(points[b])
        val dx = bx - ax; val dy = by - ay
        val len = sqrt(dx * dx + dy * dy)
        var far = -1
        var farDist = toleranceMeters
        for (i in a + 1 until b) {
            val px = plane.x(points[i]) - ax
            val py = plane.y(points[i]) - ay
            val d = if (len == 0.0) sqrt(px * px + py * py) else abs(px * dy - py * dx) / len
            if (d > farDist) {
                far = i
                farDist = d
            }
        }
        if (far >= 0) {
            keep[far] = true
            stack.addLast(a to far)
            stack.addLast(far to b)
        }
    }
    return points.filterIndexed { i, _ -> keep[i] }
}
