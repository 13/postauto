package app.postauto.presentation

import app.postauto.core.Station
import app.postauto.data.Favorite
import kotlin.math.ceil

/**
 * What the stop picker for [PickTarget] suggests before anything is typed.
 * [here]: offer "Current location"; [nearby]: show the "Nearby" block (both only when picking From: the current
 * location or a stop around it as the destination is no use). [nearbyStops]: the stops found near the user, with
 * the estimated walk; null while there is no result (the UI then shows the locate action or the problem).
 */
data class PickerSuggestions(
    val here: Boolean,
    val nearby: Boolean,
    val nearbyStops: List<NearbyStop>?,
    val favorites: List<Station>,
    val recents: List<Station>,
)

/** A stop near the user: straight-line distance and the estimated walk ([walkMinutes]). */
data class NearbyStop(val station: Station, val meters: Int, val walkMinutes: Int)

/** At most this many nearby stops are suggested. */
const val NEARBY_SHOWN = 5

/**
 * The picker's suggestions for [target] while [from] and [to] are chosen. What the *other* field holds is never
 * offered (picking it would only swap the two); the field's own current value is not offered among the recent and
 * nearby stops either (it is already chosen), though a favourite keeps its place. Stops and places compare by id.
 */
fun pickerSuggestions(
    target: PickTarget,
    from: Station?,
    to: Station?,
    favorites: List<Favorite>,
    recents: List<Station>,
    nearby: NearbyState,
): PickerSuggestions {
    val other = otherField(target, from, to)?.id
    val own = (if (target == PickTarget.FROM) from else to)?.id
    val forFrom = target == PickTarget.FROM
    val favStations = favorites.flatMap { listOfNotNull(it.from, it.to) }.distinctBy { it.id }.filter { it.id != other }
    val nearbyStops = if (!forFrom) {
        null
    } else {
        (nearby as? NearbyState.Found)?.stops
            ?.filter { (s, _) -> s.id != other && s.id != own }
            ?.take(NEARBY_SHOWN)
            ?.map { (s, m) -> NearbyStop(s, m, walkMinutes(m)) }
    }
    return PickerSuggestions(
        here = forFrom,
        nearby = forFrom,
        nearbyStops = nearbyStops,
        favorites = favStations,
        recents = recents.filter { it.id != other && it.id != own },
    )
}

/** Search results (stops or places) for [target] without what the other field already holds. */
fun withoutOtherField(results: List<Station>, target: PickTarget, from: Station?, to: Station?): List<Station> {
    val other = otherField(target, from, to)?.id ?: return results
    return results.filter { it.id != other }
}

private fun otherField(target: PickTarget, from: Station?, to: Station?): Station? = if (target == PickTarget.FROM) to else from

/** Walking speed of the estimate: 4.8 km/h. */
const val WALK_METERS_PER_MINUTE = 80.0

/** Streets are not straight: the walk is taken as this much longer than the straight line. */
const val WALK_DETOUR = 1.3

/**
 * Estimated minutes on foot for [straightMeters] as the crow flies: × [WALK_DETOUR] at [WALK_METERS_PER_MINUTE],
 * rounded up, at least 1. Offline and approximate (the UI marks it with "~").
 */
fun walkMinutes(straightMeters: Int): Int =
    ceil(straightMeters.coerceAtLeast(0) * WALK_DETOUR / WALK_METERS_PER_MINUTE).toInt().coerceAtLeast(1)

/** [walkMinutes] between two positions (WGS84 degrees), by the great-circle distance. */
fun walkMinutes(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int =
    walkMinutes(app.postauto.core.distanceMeters(lat1, lon1, lat2, lon2).toInt())

/** A position older than this no longer says how far the user is from a stop (they may have moved on). */
const val WALK_FIX_MAX_AGE_MINUTES = 10L

/**
 * The estimated walk to [from] on Home: when it is a stop among the [nearby] stops found at [foundAt] (the one-shot
 * position, e.g. "Nearest stop"), at most [WALK_FIX_MAX_AGE_MINUTES] before [now]; else null (shown as nothing).
 */
fun walkToFrom(from: Station?, nearby: NearbyState, foundAt: kotlinx.datetime.LocalDateTime?, now: kotlinx.datetime.LocalDateTime): Int? {
    if (from == null || from.isPlace || foundAt == null) return null
    val age = app.postauto.core.between(foundAt, now).inWholeMinutes
    if (age !in 0..WALK_FIX_MAX_AGE_MINUTES) return null
    val meters = (nearby as? NearbyState.Found)?.stops?.firstOrNull { it.first.id == from.id }?.second ?: return null
    return walkMinutes(meters)
}
