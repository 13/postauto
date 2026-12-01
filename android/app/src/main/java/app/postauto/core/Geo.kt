package app.postauto.core

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Nearby(val stationId: String, val meters: Int)

/** Great-circle distance in metres. */
fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).let { it * it } +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).let { it * it }
    return 2 * r * asin(sqrt(a))
}

/** The [limit] closest points within [maxMeters], nearest first. NaN coordinates are skipped. */
fun nearest(ids: List<String>, lat: DoubleArray, lon: DoubleArray, atLat: Double, atLon: Double, limit: Int, maxMeters: Int): List<Nearby> =
    ids.indices.asSequence()
        .filter { !lat[it].isNaN() && !lon[it].isNaN() }
        .map { Nearby(ids[it], distanceMeters(atLat, atLon, lat[it], lon[it]).toInt()) }
        .filter { it.meters <= maxMeters }
        .sortedBy { it.meters }
        .take(limit)
        .toList()
