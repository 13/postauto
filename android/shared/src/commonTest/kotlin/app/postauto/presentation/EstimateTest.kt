package app.postauto.presentation

import app.postauto.core.Leg
import app.postauto.core.Mode
import app.postauto.core.StopTime
import app.postauto.core.VehicleState
import app.postauto.core.VehicleStatus
import app.postauto.core.plusMinutes
import app.postauto.core.vehicleKey
import app.postauto.data.VehicleView
import kotlinx.datetime.LocalDateTime
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EstimateTest {
    private fun t(h: Int, m: Int, s: Int = 0) = LocalDateTime(2026, 12, 5, h, m, s)

    /** A stop at [lat] on a north–south street (lon 11.2), planned [at], estimated [est] (null: not monitored). */
    private fun stop(seq: Int, lat: Double, at: LocalDateTime, est: LocalDateTime? = null) =
        StopTime("it:1:$seq", "S$seq", at, est, at, est, seq = seq, lat = lat, lon = 11.2)

    // The 221 from Dorf Tirol: 07:15, 07:20, 07:30; 3 min late everywhere.
    private val planned = listOf(stop(1, 46.70, t(7, 15)), stop(2, 46.68, t(7, 20)), stop(3, 46.66, t(7, 30)))
    private val monitored = planned.map { it.copy(arrEstimated = it.arrPlanned!!.plusMin(3), depEstimated = it.depPlanned!!.plusMin(3)) }

    private fun LocalDateTime.plusMin(m: Int) = plusMinutes(m.toLong())

    @Test fun noEstimateWithoutMonitoredTimes() {
        assertNull(runPosition(planned, t(7, 22)))
        assertNull(estimatedVehicle(RideRun(planned), t(7, 22)))
    }

    @Test fun boundaries() {
        assertNull(runPosition(monitored, t(7, 17)), "before it leaves the first stop (07:18)")
        assertEquals(RunPosition(0, 1, 0.0), runPosition(monitored, t(7, 18)))
        assertEquals(RunPosition(0, 1, 0.5), runPosition(monitored, t(7, 20, 30)))
        assertEquals(RunPosition(1, 2, 0.25), runPosition(monitored, t(7, 25, 30)))
        assertNull(runPosition(monitored, t(7, 33)), "arrived at the last stop")
        assertNull(runPosition(monitored, t(8, 0)))
    }

    @Test fun standsAtAStopDuringItsDwell() {
        val dwell = monitored.toMutableList()
        dwell[1] = dwell[1].copy(depEstimated = t(7, 25))
        assertEquals(RunPosition(1, 1, 0.0), runPosition(dwell, t(7, 24)))
        assertTrue(runPosition(dwell, t(7, 24))!!.atStop)
        assertEquals(1, runPosition(dwell, t(7, 26))!!.from)
    }

    @Test fun interpolatesAlongTheStraightLineWithoutShape() {
        val v = assertNotNull(estimatedVehicle(RideRun(monitored, tripId = "trip"), t(7, 20, 30)))
        assertEquals(46.69, v.state.lat!!, 1e-9)
        assertEquals(VehicleStatus.IN_TRANSIT_TO, v.state.status)
        assertEquals("S2", v.state.name)
        assertEquals("t:trip", v.state.vehicleKey)
        assertEquals(180.0, v.bearing!!, 0.5) // southwards
    }

    @Test fun followsTheShapeBetweenStops() {
        // From S1 the way swings 0.01° east and back to S2: halfway in time is at the far point of the bend.
        val shape = listOf(46.70 to 11.2, 46.69 to 11.21, 46.68 to 11.2, 46.66 to 11.2)
        val v = assertNotNull(estimatedVehicle(RideRun(monitored, shape), t(7, 20, 30)))
        assertEquals(46.69, v.state.lat!!, 1e-6)
        assertEquals(11.21, v.state.lon!!, 1e-6)
        // At a stop: there, no heading.
        val dwell = monitored.toMutableList().also { it[1] = it[1].copy(depEstimated = t(7, 25)) }
        val at = assertNotNull(estimatedVehicle(RideRun(dwell, shape), t(7, 24)))
        assertEquals(VehicleStatus.STOPPED_AT, at.state.status)
        assertTrue(abs(at.state.lat!! - 46.68) < 1e-6)
        assertNull(at.bearing)
    }

    @Test fun liveTimesAreCarriedToTheWholeRun() {
        // The ride from S2 on is live (+3); the stop before it takes the same delay.
        val live = listOf(monitored[1], monitored[2])
        val run = withLiveTimes(planned, live)
        assertEquals(monitored, run)
        // Without a live time nothing changes (not monitored).
        assertEquals(planned, withLiveTimes(planned, planned))
        // Matched by station when the ride's stops have no sequence (EFA journeys).
        val efa = listOf(monitored[1].copy(seq = null))
        assertEquals(t(7, 33), withLiveTimes(planned, efa)[2].arrEstimated)
    }

    @Test fun stopsAwayCountsLikeGps() {
        val run = RideRun(monitored)
        val driving = assertNotNull(estimatedVehicle(run, t(7, 20))).state // to S2
        assertEquals(2, runStopsAway(run, planned[2], driving))
        assertEquals(1, runStopsAway(run, planned[1], driving))
        assertEquals(0, runStopsAway(run, planned[0], driving))
    }

    private fun details(vehicles: Map<Int, VehicleView> = emptyMap()) = Details(
        null, null, listOf(Leg("221", Mode.BUS, "S3", planned[0], planned[2]) to monitored), loading = false,
        vehicles = vehicles, runs = mapOf(0 to RideRun(monitored, tripId = "trip")),
    )

    @Test fun gpsAlwaysWins() {
        val gps = VehicleView(VehicleState("it:1:2", 2, "S2", VehicleStatus.IN_TRANSIT_TO, t(7, 20), t(7, 20), 46.695, 11.2), 1)
        val d = details()
        assertEquals(mapOf(0 to gps), withEstimates(mapOf(0 to gps), setOf(0), d, t(7, 20)))
        val est = assertNotNull(withEstimates(emptyMap(), setOf(0), d, t(7, 20))[0])
        assertTrue(est.fromTimes)
        // Before departure, after arrival: nothing.
        assertTrue(withEstimates(emptyMap(), setOf(0), d, t(7, 0)).isEmpty())
        assertTrue(withEstimates(emptyMap(), setOf(0), d, t(7, 40)).isEmpty())
    }

    @Test fun mapDrawsTheEstimateHollowAndMovesIt() {
        val view = assertNotNull(withEstimates(emptyMap(), setOf(0), details(), t(7, 19))[0])
        val d = details(mapOf(0 to view))
        val early = assertNotNull(rideMap(d, t(7, 19)))
        val later = assertNotNull(rideMap(d, t(7, 21)))
        val a = early.vehicles.single()
        val b = later.vehicles.single()
        assertTrue(a.fromTimes)
        assertFalse(a.gps)
        assertTrue(b.point.lat < a.point.lat, "moved on south with the clock")
        val card = assertNotNull(mapCard(d, later, MapSelection.Vehicle(b.key)) as? MapCard.Vehicle)
        assertTrue(card.fromTimes)
        // Arrived: gone.
        assertTrue(rideMap(d, t(7, 40))!!.vehicles.isEmpty())
    }

    @Test fun mapUsesTheTimetableShapeWithoutStreetGeometryFromEfa() {
        val shape = listOf(46.71 to 11.2, 46.70 to 11.2, 46.69 to 11.21, 46.68 to 11.2, 46.66 to 11.2, 46.65 to 11.2)
        val d = details().copy(runs = mapOf(0 to RideRun(monitored, shape)))
        val line = assertNotNull(rideMap(d, t(7, 0))).lines.single().points
        assertTrue(line.any { abs(it.lon - 11.21) < 1e-9 }, "follows the bend")
        assertEquals(46.70, line.first().lat, 1e-9) // cut to the ride
        assertEquals(46.66, line.last().lat, 1e-9)
        // EFA's way first when there is one.
        val efa = listOf(46.70 to 11.2, 46.69 to 11.199, 46.68 to 11.2, 46.66 to 11.2)
        val withEfa = assertNotNull(rideMap(d.copy(paths = mapOf(0 to efa)), t(7, 0))).lines.single().points
        assertTrue(withEfa.any { abs(it.lon - 11.199) < 1e-9 })
        // Neither: straight through the stops.
        assertEquals(3, assertNotNull(rideMap(details().copy(runs = emptyMap()), t(7, 0))).lines.single().points.size)
    }
}
