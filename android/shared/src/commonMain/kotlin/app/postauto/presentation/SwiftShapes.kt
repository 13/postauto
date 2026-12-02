package app.postauto.presentation

import app.postauto.core.Connection
import app.postauto.core.Leg
import app.postauto.core.between
import app.postauto.core.Station
import app.postauto.core.StopTime
import kotlinx.datetime.LocalDateTime

// Kotlin Pair exports to Swift as an untyped KotlinPair; these named shapes keep the types.

data class StationDistance(val station: Station, val meters: Int)

data class LegStops(val leg: Leg, val stops: List<StopTime>)

/** The nearby stops when found, else null. */
fun NearbyState.foundStops(): List<StationDistance>? =
    (this as? NearbyState.Found)?.stops?.map { (s, m) -> StationDistance(s, m) }

fun Details.legList(): List<LegStops> = legs.map { (leg, stops) -> LegStops(leg, stops) }

// Kotlin Duration (a value class) reaches Swift as an untyped object; these give plain numbers.

fun Connection.durationParts(): DurationParts? = duration?.parts()

/** Whole minutes from [a] to [b], or null when either is unknown (transfer waits, walks). */
fun minutesBetween(a: LocalDateTime?, b: LocalDateTime?): Long? =
    if (a == null || b == null) null else between(a, b).inWholeMinutes
