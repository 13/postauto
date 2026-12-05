package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.StopTime
import app.postauto.core.between
import app.postauto.core.distanceMeters
import app.postauto.core.plusMinutes
import app.postauto.core.wgs84
import kotlinx.datetime.LocalDateTime
import kotlin.math.ceil
import kotlin.math.roundToInt

/*
 * Walking instead of a bus, as the big planners do it (Google Maps, DB Navigator, ÖBB Scotty): when From and To are
 * close, the list of connections starts with a "Walk" row, and buses that would not get there meaningfully sooner than
 * walking are left out, so the board does not suggest a bus is needed for a few hundred metres.
 *
 * The walk is EFA's own footpath journey when the live planner returns one (it does for close pairs: real street
 * distance, time and way), else an estimate from the two positions (straight line × [WALK_DETOUR] at
 * [WALK_METERS_PER_MINUTE], as the stop picker's walk), marked approximate.
 */

/**
 * Walking is offered only up to this long: 20 min is about 1.6 km on foot (1.2 km as the crow flies with the
 * estimate), where the planners above still list walking as a real option and most people would walk rather than
 * wait for a bus. A longer walk gets no row and hides nothing.
 */
const val WALK_OFFER_MAX_MINUTES = 20

/**
 * A connection is shown next to a walk only when it saves at least this much: arriving at least 3 min sooner (or, for
 * "arrive by", leaving at least 3 min later). Less is within the error of the walk estimate and of waiting at a stop.
 */
const val WALK_MARGIN_MINUTES = 3

/**
 * Going on foot from [from] to [to] (names and positions; times once [timed]). [minutes] and [meters] are on foot
 * (along the streets for EFA's walk, estimated otherwise: [estimated]). [path]: EFA's way as [lat, lon] pairs, empty
 * when unknown (the map then draws a straight line).
 */
data class Walk(
    val minutes: Int,
    val meters: Int,
    val estimated: Boolean,
    val from: StopTime,
    val to: StopTime,
    val path: List<Pair<Double, Double>> = emptyList(),
) {
    /** When to set off; for "arrive by" the latest ("leave by"). Null until [timed]. */
    val leaves: LocalDateTime? get() = from.depPlanned

    /** When walking gets there. Null until [timed]. */
    val arrives: LocalDateTime? get() = to.arrPlanned

    /** Short enough to be offered (see [WALK_OFFER_MAX_MINUTES]). */
    val offered: Boolean get() = minutes <= WALK_OFFER_MAX_MINUTES

    /**
     * The walk set off at [at], or (with [arriveBy]) arriving at [at]. Times are whole minutes, like the connections'
     * rows.
     */
    fun timed(at: LocalDateTime, arriveBy: Boolean): Walk {
        val start = if (arriveBy) at.plusMinutes(-minutes.toLong()) else at
        val end = start.plusMinutes(minutes.toLong())
        return copy(
            from = from.copy(depPlanned = start, depEstimated = null, arrPlanned = null, arrEstimated = null),
            to = to.copy(arrPlanned = end, arrEstimated = null, depPlanned = null, depEstimated = null),
        )
    }

    /** As a connection of one walk leg, for the details sheet and its map. */
    fun asConnection(): Connection = Connection(listOf(Leg(null, Mode.WALK, to.name, from, to, path = path, meters = meters)))
}

/** Every leg is a walk: a footpath journey between two close places (EFA's, or the offline planner's between stops within 400 m); never a row of its own. */
fun isWalkOnly(c: Connection): Boolean = c.legs.isNotEmpty() && c.legs.all { it.mode == Mode.WALK }

/**
 * A walk-only journey [c] as a [Walk]: its duration (rounded up to whole minutes, at least 1), its distance (the legs'
 * own, else [WALK_DETOUR] × the straight line), and its way. EFA gives the distance along the streets; a journey
 * without one (the offline planner's walk between stops within 400 m) counts as [Walk.estimated]. Null when [c] is not
 * walk-only or has no times.
 */
fun journeyWalk(c: Connection): Walk? {
    if (!isWalkOnly(c)) return null
    val a = c.departure.planned ?: return null
    val b = c.arrival.planned ?: return null
    val minutes = ceil(between(a, b).inWholeSeconds / 60.0).toInt().coerceAtLeast(1)
    val meters = c.legs.sumOf { it.meters ?: 0 }.takeIf { it > 0 }
        ?: straightMeters(c.departure, c.arrival)?.let { (it * WALK_DETOUR).roundToInt() }
        ?: (minutes * WALK_METERS_PER_MINUTE).roundToInt()
    val estimated = c.legs.any { it.meters == null }
    return Walk(minutes, meters, estimated, from = c.departure, to = c.arrival, path = c.legs.flatMap { it.path })
}

private fun straightMeters(a: StopTime, b: StopTime): Double? {
    val p = wgs84(a.lat, a.lon) ?: return null
    val q = wgs84(b.lat, b.lon) ?: return null
    return distanceMeters(p.first, p.second, q.first, q.second)
}

/**
 * The estimated walk between two named positions (untimed): [walkMinutes] of the straight line, and that line ×
 * [WALK_DETOUR] as the distance on foot. Null when a position is unknown.
 */
fun estimatedWalk(fromName: String, fromLat: Double?, fromLon: Double?, toName: String, toLat: Double?, toLon: Double?): Walk? {
    val p = wgs84(fromLat, fromLon) ?: return null
    val q = wgs84(toLat, toLon) ?: return null
    val straight = distanceMeters(p.first, p.second, q.first, q.second)
    return Walk(
        minutes = walkMinutes(straight.toInt()),
        meters = (straight * WALK_DETOUR).roundToInt(),
        estimated = true,
        from = StopTime(null, fromName, null, null, null, null, lat = p.first, lon = p.second),
        to = StopTime(null, toName, null, null, null, null, lat = q.first, lon = q.second),
    )
}

/**
 * The walk to offer above the connections [loaded] for a search at [at] (depart at, or [arriveBy]): EFA's walk-only
 * journey when it sent one, else [estimate], else another walk-only journey of [loaded] (the offline planner's); timed
 * from [at]; null when none is known or it is longer than [WALK_OFFER_MAX_MINUTES].
 */
fun walkFor(loaded: List<Connection>, estimate: Walk?, at: LocalDateTime, arriveBy: Boolean): Walk? {
    val journeys = loaded.mapNotNull(::journeyWalk)
    return (journeys.firstOrNull { !it.estimated } ?: estimate ?: journeys.firstOrNull())?.takeIf { it.offered }?.timed(at, arriveBy)
}

/**
 * A connection that is no use next to [walk]: it does not arrive at least [WALK_MARGIN_MINUTES] sooner than walking
 * (for [arriveBy]: does not let you leave at least that much later than walking would). Live times count where known.
 * Never true without a time to compare.
 */
fun pointlessNextToWalk(c: Connection, walk: Walk, arriveBy: Boolean): Boolean {
    val margin = WALK_MARGIN_MINUTES.toLong()
    return if (arriveBy) {
        val leaveBy = walk.leaves ?: return false
        val departs = c.departure.estimated ?: c.departure.planned ?: return false
        departs < leaveBy.plusMinutes(margin)
    } else {
        val walked = walk.arrives ?: return false
        val arrives = c.arrival.estimated ?: c.arrival.planned ?: return false
        arrives > walked.plusMinutes(-margin)
    }
}

/**
 * The connection rows of [loaded]: never EFA's walk-only journeys (the walk is a row of its own), and with a [walk]
 * offered, only those that beat it ([pointlessNextToWalk]).
 */
fun connectionRows(loaded: List<Connection>, walk: Walk?, arriveBy: Boolean): List<Connection> =
    loaded.filter { !isWalkOnly(it) && (walk == null || !pointlessNextToWalk(it, walk, arriveBy)) }

/**
 * Whole minutes on foot of a walk leg (rounded up, at least 1), as rows and the details sheet show it; null for a ride,
 * a walk without times, or one of no time at all (EFA's change of platform within a stop).
 */
fun walkLegMinutes(leg: Leg): Int? {
    if (leg.mode != Mode.WALK) return null
    val a = leg.from.planned ?: return null
    val b = leg.to.planned ?: return null
    val secs = between(a, b).inWholeSeconds
    if (secs <= 0) return null
    return ceil(secs / 60.0).toInt()
}

/**
 * One part of a connection row, in order: a ride (its line badge) or a walk ([walkMinutes] set) like the official STA
 * app's "221 › 🚶 3". A walk before, after or between rides is a part of its own, never a change; a walk of no time
 * (EFA's change of platform within a stop) is left out.
 */
data class RowPart(val leg: Leg, val walkMinutes: Int?) {
    val walk: Boolean get() = leg.mode == Mode.WALK
}

/** The parts of a connection's row (see [RowPart]); a walk-only journey is its one walk. */
fun rowParts(c: Connection): List<RowPart> = c.legs.mapNotNull { leg ->
    if (leg.mode != Mode.WALK) return@mapNotNull RowPart(leg, null)
    val m = walkLegMinutes(leg)
    if (m == null && c.legs.size > 1 && leg.from.planned != null && leg.to.planned != null) null else RowPart(leg, m)
}
