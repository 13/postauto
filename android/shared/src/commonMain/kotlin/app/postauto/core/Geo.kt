package app.postauto.core

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.PI
import kotlin.math.sqrt

fun toRadians(deg: Double) = deg * PI / 180.0

data class Nearby(val stationId: String, val meters: Int)

/** Great-circle distance in metres. */
fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val dLat = toRadians(lat2 - lat1)
    val dLon = toRadians(lon2 - lon1)
    val a = sin(dLat / 2).let { it * it } +
        cos(toRadians(lat1)) * cos(toRadians(lat2)) * sin(dLon / 2).let { it * it }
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

/**
 * A plausible WGS84 position, else null: both known, in range and not (0, 0) (a missing GPS fix in GTFS-RT, an unset
 * timetable station). Also rejects projected coordinates (EFA's default output is in metres).
 */
fun wgs84(lat: Double?, lon: Double?): Pair<Double, Double>? {
    if (lat == null || lon == null || lat.isNaN() || lon.isNaN()) return null
    if (lat < -90 || lat > 90 || lon < -180 || lon > 180 || (lat == 0.0 && lon == 0.0)) return null
    return lat to lon
}
