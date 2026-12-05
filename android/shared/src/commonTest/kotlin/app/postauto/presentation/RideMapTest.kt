package app.postauto.presentation

import app.postauto.core.Departure
import app.postauto.core.Leg
import app.postauto.core.LineVehicle
import app.postauto.core.LineVehicles
import app.postauto.core.Mode
import app.postauto.core.StopTime
import app.postauto.core.VehicleState
import app.postauto.core.VehicleStatus
import app.postauto.data.VehicleView
import app.postauto.core.plusSeconds
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RideMapTest {
    private fun t(h: Int, m: Int) = LocalDateTime(2026, 12, 3, h, m)

    private fun stop(id: String?, name: String, at: LocalDateTime, lat: Double?, lon: Double?, seq: Int? = null) =
        StopTime(id, name, at, null, at, null, seq = seq, lat = lat, lon = lon)

    private val a = stop("it:1:1", "A", t(7, 0), 46.50, 11.30, 1)
    private val b = stop("it:1:2", "B", t(7, 5), null, null, 2)
    private val c = stop("it:1:3", "C", t(7, 10), 46.52, 11.34, 3)
    private val d = stop("it:1:4", "D", t(7, 15), 46.54, 11.36, 4)

    private val ride = Leg("201", Mode.BUS, "D", a, d)

    private fun connection(vararg legs: Pair<Leg, List<StopTime>>, vehicles: Map<Int, VehicleView> = emptyMap()) =
        Details(null, null, legs.toList(), loading = false, vehicles = vehicles)

    private fun vehicle(status: VehicleStatus, gid: String, seq: Int, lat: Double? = null, lon: Double? = null) =
        VehicleView(VehicleState(gid, seq, "x", status, t(7, 6), t(7, 6), lat, lon), 0)

    @Test fun stopsWithoutPositionAreSkipped() {
        val m = assertNotNull(rideMap(connection(ride to listOf(a, b, c, d))))
        assertEquals(listOf("A", "C", "D"), m.stops.map { it.name })
        assertEquals(listOf(MapStopKind.BOARD, MapStopKind.STOP, MapStopKind.ALIGHT), m.stops.map { it.kind })
        val line = m.lines.single()
        assertEquals(3, line.points.size)
        assertFalse(line.walk)
        assertEquals(lineColorArgb("201", Mode.BUS), line.colorArgb)
        assertEquals(MapBounds(46.50, 11.30, 46.54, 11.36), m.bounds)
    }

    @Test fun noMapWithFewerThanTwoPositions() {
        assertNull(rideMap(connection(ride to listOf(a, b))))
        assertFalse(hasMap(connection(ride to listOf(a, b))))
        assertTrue(hasMap(connection(ride to listOf(a, c))))
        // Two stops at the same spot are one place.
        assertNull(rideMap(connection(ride to listOf(a, a.copy(name = "A2")))))
    }

    @Test fun legEndsWhenNoStopList() {
        val m = assertNotNull(rideMap(connection(ride to emptyList())))
        assertEquals(listOf("A", "D"), m.stops.map { it.name })
    }

    @Test fun departureHasNoAlightingStop() {
        val dep = Departure(t(7, 0), null, "201", Mode.BUS, "D", stationId = "it:1:1")
        val title = Leg("201", Mode.BUS, "D", a, StopTime(null, "D", null, null, null, null))
        val m = assertNotNull(rideMap(Details(title, dep, listOf(title to listOf(a, c, d)), loading = false)))
        assertEquals(listOf(MapStopKind.BOARD, MapStopKind.STOP, MapStopKind.STOP), m.stops.map { it.kind })
    }

    @Test fun walksAreDashedAndOuterEndsArePlaces() {
        val home = stop(null, "Home", t(6, 50), 46.49, 11.29)
        val walk = Leg(null, Mode.WALK, "", home, a)
        val m = assertNotNull(rideMap(connection(walk to emptyList(), ride to listOf(a, c, d))))
        assertEquals(listOf(true, false), m.lines.map { it.walk })
        assertEquals(WALK_LINE_ARGB, m.lines[0].colorArgb)
        assertEquals(listOf("Home" to MapStopKind.PLACE, "A" to MapStopKind.BOARD), m.stops.take(2).map { it.name to it.kind })
        assertEquals(46.49, m.bounds.south)
    }

    @Test fun vehicleAtGpsPositionWidensBounds() {
        val m = assertNotNull(rideMap(connection(ride to listOf(a, c, d), vehicles = mapOf(0 to vehicle(VehicleStatus.IN_TRANSIT_TO, "it:1:3", 3, 46.45, 11.31)))))
        val v = m.vehicles.single()
        assertEquals(GeoPoint(46.45, 11.31), v.point)
        assertTrue(v.gps)
        assertEquals(46.45, m.bounds.south)
    }

    @Test fun vehicleWithoutGpsOnlyWhenStandingAtAStop() {
        val stopped = rideMap(connection(ride to listOf(a, c, d), vehicles = mapOf(0 to vehicle(VehicleStatus.STOPPED_AT, "it:1:3", 3))))!!
        assertEquals(GeoPoint(46.52, 11.34), stopped.vehicles.single().point)
        assertFalse(stopped.vehicles.single().gps)
        val moving = rideMap(connection(ride to listOf(a, c, d), vehicles = mapOf(0 to vehicle(VehicleStatus.IN_TRANSIT_TO, "it:1:3", 3))))!!
        assertTrue(moving.vehicles.isEmpty())
        // Standing at a stop without a position: nothing to place.
        val atB = rideMap(connection(ride to listOf(a, b, c, d), vehicles = mapOf(0 to vehicle(VehicleStatus.STOPPED_AT, "it:1:2", 2))))!!
        assertTrue(atB.vehicles.isEmpty())
    }

    @Test fun boundsHaveAMinimumSpan() {
        val b = bounds(listOf(GeoPoint(46.5, 11.3), GeoPoint(46.5001, 11.3)))
        assertEquals(MIN_BOUNDS_SPAN, b.north - b.south, 1e-9)
        assertEquals(MIN_BOUNDS_SPAN, b.east - b.west, 1e-9)
        assertEquals(46.50005, b.center.lat, 1e-9)
    }

    /** A way from A over a bend (46.50, 11.36) to C and on to D, roughly along the stops. */
    private val way = listOf(46.50 to 11.30, 46.50 to 11.36, 46.52 to 11.34, 46.54 to 11.36)

    @Test fun rideFollowsItsWay() {
        val m = assertNotNull(rideMap(connection(ride.copy(path = way) to listOf(a, c))))
        // A → bend → C: the way, cut where the ride ends (C), not the straight line A → C.
        assertEquals(listOf(GeoPoint(46.50, 11.30), GeoPoint(46.50, 11.36), GeoPoint(46.52, 11.34)), m.lines.single().points)
    }

    @Test fun departureUsesTheWayFetchedForTheMapToTheEnd() {
        val dep = Departure(t(7, 0), null, "201", Mode.BUS, "D", stationId = "it:1:1")
        val details = Details(ride, dep, listOf(ride to listOf(a, c)), loading = false)
        // Not fetched (offline, timetable departure, failure): straight from stop to stop.
        assertEquals(2, assertNotNull(rideMap(details)).lines.single().points.size)
        // Fetched: from the boarding stop along the way to the end of the run.
        val m = assertNotNull(rideMap(details.copy(paths = mapOf(0 to way))))
        assertEquals(way.map { (la, lo) -> GeoPoint(la, lo) }, m.lines.single().points)
    }

    @Test fun wayThatDoesNotFitIsIgnored() {
        val elsewhere = listOf(47.0 to 12.0, 47.1 to 12.1)
        val m = assertNotNull(rideMap(connection(ride.copy(path = elsewhere) to listOf(a, c, d))))
        assertEquals(listOf(GeoPoint(46.50, 11.30), GeoPoint(46.52, 11.34), GeoPoint(46.54, 11.36)), m.lines.single().points)
    }

    // ---------------------------------------------------------------- the other vehicles of the line

    private fun lv(key: String, lat: Double, dest: String?, ageS: Int, own: Boolean = false) =
        LineVehicle(key, lat, 11.2, dest, t(7, 6).plusSeconds(-ageS.toLong()), t(7, 6), own)

    @Test fun otherVehiclesOfTheLineWithoutTheOwnAndOutsideTheBounds() {
        val lines = listOf(
            LineVehicles("201", Mode.BUS, listOf(lv("v:1", 46.51, "D", 20, own = true), lv("v:2", 46.90, "A", 20), lv("v:3", 46.10, null, 150))),
            LineVehicles("10A", Mode.BUS, emptyList()),
        )
        val plain = assertNotNull(rideMap(connection(ride to listOf(a, c, d))))
        val m = assertNotNull(rideMap(connection(ride to listOf(a, c, d)).copy(lineVehicles = lines)))
        // Far away vehicles do not widen the view: it still fits the ride.
        assertEquals(plain.bounds, m.bounds)
        assertEquals(listOf("v:2", "v:3"), m.others.map { it.key })
        val far = m.others.first()
        assertEquals(GeoPoint(46.90, 11.2), far.point)
        assertEquals("201", far.line)
        assertEquals("A", far.destination)
        assertEquals(lineColorArgb("201", Mode.BUS), far.colorArgb)
        assertEquals(20, far.ageSeconds)
        assertFalse(far.ageInMinutes)
        assertEquals(20, far.ageValue)
        assertTrue(m.others[1].ageInMinutes)
        assertEquals(2, m.others[1].ageValue)
        assertNull(m.others[1].destination)
        // The count includes the rider's own bus; a line with none says so.
        assertEquals(listOf("201" to 3, "10A" to 0), m.lineCounts.map { it.line to it.count })
        // Map closed or offline: nothing extra.
        assertTrue(plain.others.isEmpty())
        assertTrue(plain.lineCounts.isEmpty())
    }

    // ---------------------------------------------------------------- static geometry once, the moving part per tick

    /** Three rides for the geometry split, each with its vehicle: see [splitGeometryMatchesTheFullRebuildBeforeIt]. */
    private fun splitRides(): List<Details> {
        val home = stop(null, "Home", t(6, 50), 46.49, 11.29)
        val walk = Leg(null, Mode.WALK, "", home, a)
        // A walk and a ride along its way, the bus reported between A and C (moved on between reports), others around.
        val lines = listOf(LineVehicles("201", Mode.BUS, listOf(lv("v:1", 46.51, "D", 20, own = true), lv("v:2", 46.90, "A", 20))))
        val walking = connection(
            walk to emptyList(), ride.copy(path = way) to listOf(a, c, d),
            vehicles = mapOf(1 to vehicle(VehicleStatus.IN_TRANSIT_TO, "it:1:3", 3, 46.50, 11.33)),
        ).copy(lineVehicles = lines, polledAt = t(7, 6), moved = mapOf("v:2" to 90.0))
        // A departure along the way fetched for the map, its bus standing at C.
        val dep = Departure(t(7, 0), null, "201", Mode.BUS, "D", stationId = "it:1:1")
        val departure = Details(
            ride, dep, listOf(ride to listOf(a, c, d)), loading = false,
            vehicles = mapOf(0 to vehicle(VehicleStatus.STOPPED_AT, "it:1:3", 3)), paths = mapOf(0 to way),
        )
        // No GPS: the bus placed by the run's live times along its shape.
        val live = listOf(a.copy(depEstimated = t(7, 1)), c.copy(arrEstimated = t(7, 11)), d.copy(arrEstimated = t(7, 16)))
        val timed = connection(ride to live, vehicles = mapOf(0 to VehicleView(VehicleState("it:1:1", 1, "A", VehicleStatus.IN_TRANSIT_TO, t(7, 2), t(7, 2)), 0, fromTimes = true)))
            .copy(runs = mapOf(0 to RideRun(live, way)))
        return listOf(walking, departure, timed)
    }

    private val splitTimes = listOf(t(7, 6), t(7, 6).plusSeconds(10), t(7, 6).plusSeconds(45), t(7, 9), t(7, 14))

    /** Coordinates in 1e-7 degrees and bearings in 1e-6 degrees, so the text is the same on every platform. */
    private fun e7(x: Double) = kotlin.math.round(x * 1e7).toLong()
    private fun e6(x: Double?) = x?.let { kotlin.math.round(it * 1e6).toLong() }
    private fun e7(p: GeoPoint) = "${e7(p.lat)},${e7(p.lon)}"

    /** What a map shows, as text: its bounds, lines (size, first and last point), stops, vehicles and others. */
    private fun summary(m: RideMap?): String {
        m ?: return "null"
        val b = m.bounds
        return "bounds=${e7(b.south)},${e7(b.west)},${e7(b.north)},${e7(b.east)}" +
            " lines=" + m.lines.joinToString(";") { "${it.points.size}:${e7(it.points.first())}>${e7(it.points.last())}:${it.walk}" } +
            " stops=" + m.stops.joinToString(";") { "${it.name}:${it.kind}:${e7(it.point)}:${it.leg}:${it.index}" } +
            " vehicles=" + m.vehicles.joinToString(";") { "${e7(it.point)}:${e6(it.bearing)}:${it.estimated}:${it.ageSeconds}:${it.towards}:${it.stopIndex}" } +
            " others=" + m.others.joinToString(";") { "${it.key}:${e6(it.bearing)}:${it.ageSeconds}" } +
            " updated=${m.updatedSeconds}"
    }

    /**
     * [summary] of [splitRides] at [splitTimes], as `rideMap(d, now)` drew them before static geometry was split off
     * (captured from 2d48e95, ride by ride, time by time).
     */
    private val golden = listOf(
        "bounds=464900000,112900000,465400000,113600000 lines=2:464900000,112900000>465000000,113000000:true;4:465000000,113000000>465400000,113600000:false stops=Home:PLACE:464900000,112900000:0:-1;A:BOARD:465000000,113000000:1:0;C:STOP:465200000,113400000:1:1;D:ALIGHT:465400000,113600000:1:2 vehicles=465000000,113300000:89978239:false:0:C:1 others=v:2:90000000:20 updated=0",
        "bounds=464900000,112900000,465400000,113600000 lines=2:464900000,112900000>465000000,113000000:true;4:465000000,113000000>465400000,113600000:false stops=Home:PLACE:464900000,112900000:0:-1;A:BOARD:465000000,113000000:1:0;C:STOP:465200000,113400000:1:1;D:ALIGHT:465400000,113600000:1:2 vehicles=465000000,113327197:89978239:true:10:C:1 others=v:2:90000000:30 updated=10",
        "bounds=464900000,112900000,465400000,113600000 lines=2:464900000,112900000>465000000,113000000:true;4:465000000,113000000>465400000,113600000:false stops=Home:PLACE:464900000,112900000:0:-1;A:BOARD:465000000,113000000:1:0;C:STOP:465200000,113400000:1:1;D:ALIGHT:465400000,113600000:1:2 vehicles=465000000,113422387:89978239:true:45:C:1 others=v:2:90000000:65 updated=45",
        "bounds=464900000,112900000,465400000,113600000 lines=2:464900000,112900000>465000000,113000000:true;4:465000000,113000000>465400000,113600000:false stops=Home:PLACE:464900000,112900000:0:-1;A:BOARD:465000000,113000000:1:0;C:STOP:465200000,113400000:1:1;D:ALIGHT:465400000,113600000:1:2 vehicles=465000000,113463182:89978239:true:180:C:1 others=v:2:90000000:200 updated=180",
        "bounds=464900000,112900000,465400000,113600000 lines=2:464900000,112900000>465000000,113000000:true;4:465000000,113000000>465400000,113600000:false stops=Home:PLACE:464900000,112900000:0:-1;A:BOARD:465000000,113000000:1:0;C:STOP:465200000,113400000:1:1;D:ALIGHT:465400000,113600000:1:2 vehicles=465000000,113463182:89978239:true:480:C:1 others=v:2:90000000:500 updated=480",
        "bounds=465000000,113000000,465400000,113600000 lines=4:465000000,113000000>465400000,113600000:false stops=A:BOARD:465000000,113000000:0:0;C:STOP:465200000,113400000:0:1;D:STOP:465400000,113600000:0:2 vehicles=465200000,113400000:325470419:false:0:C:1 others= updated=null",
        "bounds=465000000,113000000,465400000,113600000 lines=4:465000000,113000000>465400000,113600000:false stops=A:BOARD:465000000,113000000:0:0;C:STOP:465200000,113400000:0:1;D:STOP:465400000,113600000:0:2 vehicles=465200000,113400000:325470419:false:0:C:1 others= updated=null",
        "bounds=465000000,113000000,465400000,113600000 lines=4:465000000,113000000>465400000,113600000:false stops=A:BOARD:465000000,113000000:0:0;C:STOP:465200000,113400000:0:1;D:STOP:465400000,113600000:0:2 vehicles=465200000,113400000:325470419:false:0:C:1 others= updated=null",
        "bounds=465000000,113000000,465400000,113600000 lines=4:465000000,113000000>465400000,113600000:false stops=A:BOARD:465000000,113000000:0:0;C:STOP:465200000,113400000:0:1;D:STOP:465400000,113600000:0:2 vehicles=465200000,113400000:325470419:false:0:C:1 others= updated=null",
        "bounds=465000000,113000000,465400000,113600000 lines=4:465000000,113000000>465400000,113600000:false stops=A:BOARD:465000000,113000000:0:0;C:STOP:465200000,113400000:0:1;D:STOP:465400000,113600000:0:2 vehicles=465200000,113400000:325470419:false:0:C:1 others= updated=null",
        "bounds=465000000,113000000,465400000,113600000 lines=4:465000000,113000000>465400000,113600000:false stops=A:BOARD:465000000,113000000:0:0;C:STOP:465200000,113400000:0:1;D:ALIGHT:465400000,113600000:0:2 vehicles=465000000,113476365:89978239:false:0:C:1 others= updated=null",
        "bounds=465000000,113000000,465400000,113600000 lines=4:465000000,113000000>465400000,113600000:false stops=A:BOARD:465000000,113000000:0:0;C:STOP:465200000,113400000:0:1;D:ALIGHT:465400000,113600000:0:2 vehicles=465000000,113492244:89978239:false:0:C:1 others= updated=null",
        "bounds=465000000,113000000,465400000,113600000 lines=4:465000000,113000000>465400000,113600000:false stops=A:BOARD:465000000,113000000:0:0;C:STOP:465200000,113400000:0:1;D:ALIGHT:465400000,113600000:0:2 vehicles=465000000,113547819:89978239:false:0:C:1 others= updated=null",
        "bounds=465000000,113000000,465400000,113600000 lines=4:465000000,113000000>465400000,113600000:false stops=A:BOARD:465000000,113000000:0:0;C:STOP:465200000,113400000:0:1;D:ALIGHT:465400000,113600000:0:2 vehicles=465091959,113508041:325470419:false:0:C:1 others= updated=null",
        "bounds=465000000,113000000,465400000,113600000 lines=4:465000000,113000000>465400000,113600000:false stops=A:BOARD:465000000,113000000:0:0;C:STOP:465200000,113400000:0:1;D:ALIGHT:465400000,113600000:0:2 vehicles=465320000,113520000:34519730:false:0:D:2 others= updated=null",
    )

    @Test fun splitGeometryMatchesTheFullRebuildBeforeIt() {
        val rides = splitRides()
        for ((r, d) in rides.withIndex()) {
            // One geometry for every second, as the map open uses it.
            val g = rideGeometry(d)
            for ((i, now) in splitTimes.withIndex()) {
                val expected = golden[r * splitTimes.size + i]
                assertEquals(expected, summary(rideMap(g, d, now)), "ride $r at $now (reused geometry)")
                assertEquals(expected, summary(rideMap(rideGeometry(d), d, now)), "ride $r at $now (fresh geometry)")
                assertEquals(rideMap(rideGeometry(d), d, now), rideMap(g, d, now))
            }
        }
    }

    @Test fun geometryOfOtherLegsDoesNotPlaceTheVehicles() {
        val walking = splitRides().first()
        val g = rideGeometry(walking)
        val now = splitTimes[1]
        // A new poll (vehicles, time) keeps the geometry: the bus is moved on along its way.
        val polled = walking.copy(polledAt = t(7, 6).plusSeconds(5))
        assertTrue(g.fits(polled))
        assertTrue(rideMap(g, polled, now)!!.vehicles.single().estimated)
        // The legs changed (the stops reloaded) and the new geometry is not there yet: the old one's way is not used.
        val reloaded = walking.copy(legs = walking.legs.mapIndexed { i, l -> if (i == 1) l.first to listOf(a, b, c, d) else l })
        assertFalse(g.fits(reloaded))
        val stale = assertNotNull(rideMap(g, reloaded, now))
        assertFalse(stale.vehicles.single().estimated)
        assertTrue(rideGeometry(reloaded).fits(reloaded))
    }
}
