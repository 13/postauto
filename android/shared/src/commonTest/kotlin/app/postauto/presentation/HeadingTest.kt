package app.postauto.presentation

import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.StopTime
import app.postauto.core.VehicleState
import app.postauto.core.VehicleStatus
import app.postauto.data.VehicleView
import kotlinx.datetime.LocalDateTime
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HeadingTest {
    private fun near(expected: Double, actual: Double?, tol: Double = 0.5) {
        assertNotNull(actual)
        val d = abs(((actual - expected + 540) % 360) - 180)
        assertTrue(d <= tol, "expected $expected°, was $actual°")
    }

    private val meran = GeoPoint(46.67, 11.16)
    private fun north(m: Double) = GeoPoint(meran.lat + m / 111_195.0, meran.lon)
    private fun east(m: Double) = GeoPoint(meran.lat, meran.lon + m / (111_195.0 * kotlin.math.cos(meran.lat * kotlin.math.PI / 180)))

    @Test fun bearingsOfTheCompassPoints() {
        near(0.0, bearingDegrees(meran, north(100.0)))
        near(90.0, bearingDegrees(meran, east(100.0)))
        near(180.0, bearingDegrees(north(100.0), meran))
        near(270.0, bearingDegrees(east(100.0), meran))
        near(45.0, bearingDegrees(meran, GeoPoint(north(100.0).lat, east(100.0).lon)), 0.2)
        assertNull(bearingDegrees(meran, meran))
    }

    @Test fun distance() {
        assertEquals(100.0, distanceMeters(meran, north(100.0)), 0.5)
        assertEquals(100.0, distanceMeters(meran, east(100.0)), 0.5)
    }

    @Test fun trackerNeedsAMoveOfFifteenMetres() {
        val t = HeadingTracker()
        assertEquals(emptyMap(), t.update(mapOf("v:1" to meran)))
        assertEquals(emptyMap(), t.update(mapOf("v:1" to east(10.0))), "10 m is GPS noise")
        near(90.0, t.update(mapOf("v:1" to east(20.0)))["v:1"])
        // Standing (a move below 15 m) keeps the heading it had.
        near(90.0, t.update(mapOf("v:1" to east(25.0)))["v:1"])
        // Turning north.
        near(0.0, t.update(mapOf("v:1" to GeoPoint(north(50.0).lat, east(20.0).lon)))["v:1"], 15.0)
        // Only vehicles of this poll.
        assertEquals(emptyMap(), t.update(mapOf("v:2" to meran)))
    }

    @Test fun headingSourcesInOrder() {
        val path = PathMeasure(listOf(meran, east(200.0), GeoPoint(north(200.0).lat, east(200.0).lon)))
        // On the way: its direction there, whatever the stop or last move say.
        near(90.0, vehicleHeading(east(50.0), path, north(500.0), 180.0))
        near(0.0, vehicleHeading(GeoPoint(north(50.0).lat, east(200.0).lon), path, null, null))
        // Off the way: towards the stop it is driving to.
        near(0.0, vehicleHeading(GeoPoint(north(-300.0).lat, meran.lon), path, meran, 90.0), 0.5)
        // Right beside the stop: its last move.
        assertEquals(270.0, vehicleHeading(meran, null, east(10.0), 270.0))
        // 2026-12-05: within about 80 m the stop is mostly one it is just passing (its reports are a minute apart).
        assertEquals(270.0, vehicleHeading(meran, null, east(60.0), 270.0))
        near(90.0, vehicleHeading(meran, null, east(100.0), 270.0))
        assertNull(vehicleHeading(meran, null, null, null))
    }

    @Test fun outAndBackWayTurnsTheBusByWhereItIsOnItsTrip() {
        // Out east 400 m and back on the same road (10 m apart): a bus at 200 m east is on either pass.
        val back = north(10.0).lat
        val path = PathMeasure(listOf(meran, east(400.0), GeoPoint(back, east(400.0).lon), GeoPoint(back, meran.lon)))
        val bus = GeoPoint(north(6.0).lat, east(200.0).lon)
        // Between the stops of the way back (along 410 m to 810 m): westwards.
        near(270.0, vehicleHeading(bus, path, null, null, 410.0..810.0))
        near(90.0, vehicleHeading(bus, path, null, null, 0.0..400.0))
        assertEquals(610.0, path.project(bus, 410.0..810.0).along, 1.0)
        // Before the ride's first stop (window at its start), far from it: not on the way, the stop decides.
        near(0.0, vehicleHeading(GeoPoint(north(-300.0).lat, east(200.0).lon), path, GeoPoint(meran.lat, east(200.0).lon), null, 0.0..0.0), 0.5)
    }

    @Test fun pathMeasure() {
        val path = PathMeasure(listOf(meran, east(100.0), east(100.0), GeoPoint(north(100.0).lat, east(100.0).lon)))
        assertEquals(200.0, path.length, 0.5)
        assertEquals(150.0, path.project(GeoPoint(north(50.0).lat, east(110.0).lon)).along, 0.5)
        assertEquals(10.0, path.project(GeoPoint(north(50.0).lat, east(110.0).lon)).off, 0.5)
        assertEquals(0.0, distanceMeters(east(50.0), path.pointAt(50.0)), 0.5)
        near(0.0, path.bearingAt(100.0), 0.5) // the zero-length segment is skipped
    }

    private fun stopAt(at: LocalDateTime) = StopTime("x", "X", at, null, at, null)

    @Test fun estimateMovesOnAlongTheWayButNotPastTheStop() {
        val path = PathMeasure(listOf(meran, east(1000.0)))
        val t0 = LocalDateTime(2026, 12, 4, 8, 0, 0)
        // 600 m to go in 60 s: 10 m/s; after 30 s, 300 m on.
        val e = assertNotNull(estimatePosition(path, east(100.0), east(700.0), stopAt(LocalDateTime(2026, 12, 4, 8, 1, 0)), t0, LocalDateTime(2026, 12, 4, 8, 0, 30)))
        assertEquals(400.0, path.project(e).along, 1.0)
        // Never more than 60 s on.
        val far = assertNotNull(estimatePosition(path, east(0.0), east(1000.0), stopAt(LocalDateTime(2026, 12, 4, 8, 10, 0)), t0, LocalDateTime(2026, 12, 4, 8, 5, 0)))
        assertEquals(1000.0 / 600 * 60, path.project(far).along, 1.0)
        // Due already: no estimate (it is late, nobody knows where).
        assertNull(estimatePosition(path, east(100.0), east(700.0), stopAt(t0), t0, LocalDateTime(2026, 12, 4, 8, 0, 30)))
        // Stop behind it.
        assertNull(estimatePosition(path, east(700.0), east(100.0), stopAt(LocalDateTime(2026, 12, 4, 8, 1, 0)), t0, LocalDateTime(2026, 12, 4, 8, 0, 30)))
    }

    @Test fun ageTicksOnFromThePoll() {
        val at = LocalDateTime(2026, 12, 4, 8, 0, 0)
        val feed = LocalDateTime(2026, 12, 4, 8, 0, 20)
        assertEquals(20, ageSeconds(at, feed, null, LocalDateTime(2026, 12, 4, 9, 0)))
        assertEquals(27, ageSeconds(at, feed, LocalDateTime(2026, 12, 4, 7, 59, 0), LocalDateTime(2026, 12, 4, 7, 59, 7)))
    }

    @Test fun busOnItsWayToTheRidersStopPointsThere() {
        // The bus is still two stops before the rider's: its stop is not on the map, so the arrow points to the first.
        val t = LocalDateTime(2026, 12, 4, 8, 0)
        val a = StopTime("it:1:1", "A", t, null, t, null, seq = 5, lat = meran.lat, lon = meran.lon)
        val b = StopTime("it:1:2", "B", t, null, t, null, seq = 6, lat = north(500.0).lat, lon = meran.lon)
        val bus = VehicleState("it:1:0", 3, "Z", VehicleStatus.IN_TRANSIT_TO, t, t, east(400.0).lat, east(400.0).lon, vehicleId = "1")
        val d = Details(null, null, listOf(Leg("1", Mode.BUS, "B", a, b) to listOf(a, b)), loading = false, vehicles = mapOf(0 to VehicleView(bus, 2)))
        near(270.0, rideMap(d, t)!!.vehicles.single().bearing)
    }

    @Test fun drivingToTheNextStopOncePastTheFeedsOne() {
        val stops = listOf(meran, north(1000.0), north(2000.0))
        assertEquals(2, drivingTo(north(1300.0), stops, 1))
        assertEquals(1, drivingTo(north(700.0), stops, 1))
        assertEquals(2, drivingTo(north(2100.0), stops, 2), "the last stop: nothing after it")
        assertEquals(1, drivingTo(north(1300.0), listOf(meran, north(1000.0), null), 1), "next one unknown")
        assertEquals(1, drivingTo(north(1300.0), stops, 0), "first stop: no stretch before it")
    }
}
