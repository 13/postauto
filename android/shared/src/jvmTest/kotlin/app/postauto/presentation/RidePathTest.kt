package app.postauto.presentation

import app.postauto.core.EfaParser
import app.postauto.core.distanceMeters
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Cutting a run's street geometry to the ride, with real EFA geometry (Meran line 1, a loop past the station twice). */
class RidePathTest {
    private fun res(name: String) = javaClass.getResource("/efa/$name")!!.readText()

    private fun p(lat: Double, lon: Double) = GeoPoint(lat, lon)

    private fun meters(a: GeoPoint, b: GeoPoint) = distanceMeters(a.lat, a.lon, b.lat, b.lon)

    /** Distance from [x] to the polyline [line] (nearest vertex after densifying to ~1 m steps). */
    private fun offLine(line: List<GeoPoint>, x: GeoPoint): Double =
        line.zipWithNext().minOf { (a, b) ->
            val n = (meters(a, b)).toInt().coerceAtLeast(1)
            (0..n).minOf { i -> meters(p(a.lat + (b.lat - a.lat) * i / n, a.lon + (b.lon - a.lon) * i / n), x) }
        }

    private fun length(line: List<GeoPoint>) = line.zipWithNext().sumOf { (a, b) -> meters(a, b) }

    /** XML_STOPSEQCOORD_REQUEST of Meran line 1 (Touriseum → Maria Himmelfahrt, 2026-12-04 16:03). */
    private val seq = Json.parseToJsonElement(res("stopseq_meran_1.json")).jsonObject["leg"]!!.jsonObject
    private val runPath = EfaParser.tripPath(res("stopseq_meran_1.json")).map { (la, lo) -> p(la, lo) }
    private val runStops = (seq["stopSequence"] as JsonArray).map {
        val c = it.jsonObject["coord"]!!.jsonArray
        p(c[0].jsonPrimitive.double, c[1].jsonPrimitive.double)
    }

    @Test fun departureCutFromBoardingStopToEnd() {
        assertEquals(368, runPath.size)
        // Boarding at Meran station (13 of 21 stops): the run's first 13 stops are not part of the ride.
        val ride = runStops.drop(13)
        val cut = assertNotNull(ridePath(runPath, ride, toEnd = true))
        assertTrue(meters(cut.first(), ride.first()) < 30, "starts at the boarding stop: ${meters(cut.first(), ride.first())} m")
        assertEquals(runPath.last(), cut.last())
        // Every stop of the ride lies on it; the stops before boarding (Touriseum …) do not.
        ride.forEach { assertTrue(offLine(cut, it) < 30, "stop $it is ${offLine(cut, it)} m off") }
        assertTrue(offLine(cut, runStops.first()) > 1000)
        // Along the streets: longer than straight lines through the stops, shorter than the whole run.
        val straight = length(ride)
        assertTrue(length(cut) > straight && length(cut) < length(runPath), "${length(cut)} vs straight $straight")
    }

    @Test fun loopPassingTheSamePlaceTwiceIsCutInOrder() {
        // Meran station (13) to Via Foro Boario (18): the loop comes back within ~150 m of the station.
        val ride = runStops.subList(13, 19)
        val cut = assertNotNull(ridePath(runPath, ride))
        assertTrue(meters(cut.first(), ride.first()) < 30)
        assertTrue(meters(cut.last(), ride.last()) < 30)
        ride.forEach { assertTrue(offLine(cut, it) < 30) }
        assertTrue(offLine(cut, runStops[20]) > 100, "ends at Foro Boario, not at Maria Himmelfahrt")
    }

    @Test fun journeyLegKeepsItsWay() {
        val leg = EfaParser.connections(res("trip_meran_coords.json")).first().legs.first()
        val path = leg.path.map { (la, lo) -> p(la, lo) }
        val stops = leg.stops.mapNotNull { s -> s.lat?.let { p(it, s.lon!!) } }
        val cut = assertNotNull(ridePath(path, stops))
        assertTrue(meters(cut.first(), stops.first()) < 30)
        assertTrue(meters(cut.last(), stops.last()) < 30)
    }

    @Test fun stopFarFromTheWayGivesNoPath() {
        val elsewhere = p(46.50, 11.35) // Bozen
        assertNull(ridePath(runPath, listOf(runStops[13], elsewhere)))
        assertNull(ridePath(runPath, emptyList()))
        assertNull(ridePath(listOf(runPath.first()), listOf(runStops.first())))
    }

    @Test fun earlierPassOfALoopWins() {
        // Out along y = 0 to x = 4, up, and back along y ≈ 0.0001° (~11 m beside the outward way).
        val way = listOf(p(46.0, 11.0), p(46.0, 11.004), p(46.0001, 11.004), p(46.0001, 11.0))
        val atStartOut = p(46.00005, 11.001)
        val farEnd = p(46.00005, 11.004)
        val cut = assertNotNull(ridePath(way, listOf(atStartOut, farEnd)))
        assertEquals(11.001, cut.first().lon, 1e-9)
        assertEquals(46.0, cut.first().lat, 1e-9)
        // Getting on at the far end and off near the start: the way back, not the way out.
        val back = assertNotNull(ridePath(way, listOf(farEnd, atStartOut)))
        assertEquals(46.0001, back.last().lat, 1e-9)
    }

    @Test fun longWaysAreThinned() {
        val straight = (0..2000).map { p(46.0, 11.0 + it * 1e-5) }
        assertEquals(listOf(straight.first(), straight.last()), simplify(straight))
        val corner = straight + (1..2000).map { p(46.0 + it * 1e-5, 11.02) }
        val s = simplify(corner)
        assertEquals(3, s.size)
        assertEquals(p(46.0, 11.02), s[1])
        // Short ones stay as they are.
        assertEquals(straight.take(500), simplify(straight.take(500)))
    }
}
