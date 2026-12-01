package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GeoTest {
    @Test fun distance() {
        // Meran Bahnhof → Bozen Bahnhof is about 24 km as the crow flies
        val d = distanceMeters(46.6722, 11.1500, 46.4966, 11.3580)
        assertTrue(d in 23_000.0..26_000.0, d.toString())
        assertEquals(0.0, distanceMeters(46.0, 11.0, 46.0, 11.0), 0.001)
    }

    @Test fun nearestFirstWithinRadius() {
        val ids = listOf("far", "near", "mid", "nocoords")
        val lat = doubleArrayOf(46.10, 46.0005, 46.005, Double.NaN)
        val lon = doubleArrayOf(11.0, 11.0, 11.0, Double.NaN)
        val r = nearest(ids, lat, lon, 46.0, 11.0, limit = 5, maxMeters = 2000)
        assertEquals(listOf("near", "mid"), r.map { it.stationId })
        assertTrue(r[0].meters in 50..60)
    }
}
