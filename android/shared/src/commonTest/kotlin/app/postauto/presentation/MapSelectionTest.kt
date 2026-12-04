package app.postauto.presentation

import app.postauto.core.Departure
import app.postauto.core.Leg
import app.postauto.core.LineVehicle
import app.postauto.core.LineVehicles
import app.postauto.core.Mode
import app.postauto.core.Notice
import app.postauto.core.StopPlace
import app.postauto.core.StopTime
import app.postauto.core.VehicleState
import app.postauto.core.VehicleStatus
import app.postauto.data.VehicleView
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MapSelectionTest {
    private fun t(h: Int, m: Int) = LocalDateTime(2026, 12, 4, h, m)
    private fun stop(id: String, name: String, at: LocalDateTime, lat: Double, lon: Double, seq: Int, est: LocalDateTime? = null) =
        StopTime(id, name, at, est, at, est, platform = "B", seq = seq, lat = lat, lon = lon)

    private val a = stop("it:1:1", "A", t(7, 0), 46.50, 11.30, 1, t(7, 2))
    private val b = stop("it:1:2", "B", t(7, 5), 46.51, 11.32, 2, t(7, 7))
    private val c = stop("it:1:3", "C", t(7, 10), 46.52, 11.34, 3, t(7, 12))
    private val leg = Leg("201", Mode.BUS, "C", a, c)

    private fun details(vehicle: VehicleState? = null, others: List<LineVehicle> = emptyList()) = Details(
        null, null, listOf(leg to listOf(a, b, c)), loading = false,
        vehicles = vehicle?.let { mapOf(0 to VehicleView(it, 1)) }.orEmpty(),
        lineVehicles = listOf(LineVehicles("201", Mode.BUS, others)),
        polledAt = t(7, 6),
    )

    private val own = VehicleState("it:1:2", 2, "B", VehicleStatus.IN_TRANSIT_TO, t(7, 5), t(7, 6), 46.505, 11.31, vehicleId = "7")

    @Test fun vehiclesWinOverStopsThenTheNearest() {
        val stop = MapSelection.Stop("s")
        val bus = MapSelection.Vehicle("v")
        val bus2 = MapSelection.Vehicle("w")
        assertEquals(bus, chooseHit(listOf(MapHit(stop, 2f), MapHit(bus, 30f)), 48f))
        assertEquals(bus2, chooseHit(listOf(MapHit(bus, 20f), MapHit(bus2, 10f)), 48f))
        assertEquals(stop, chooseHit(listOf(MapHit(stop, 2f), MapHit(bus, 60f)), 48f))
        assertNull(chooseHit(listOf(MapHit(stop, 50f)), 48f), "empty map closes the card")
        assertNull(chooseHit(emptyList(), 48f))
    }

    @Test fun stopCardHasRoleTimesAndWhereTheBusIs() {
        val d = details(own)
        val map = assertNotNull(rideMap(d, t(7, 6)))
        val keys = map.stops.map { it.key }
        assertEquals(3, keys.toSet().size)
        val board = assertIs<MapCard.Stop>(mapCard(d, map, MapSelection.Stop(keys[0])))
        assertEquals(StopRole.BOARD, board.role)
        assertEquals(BusRelation.Passed, board.bus)
        assertEquals("B", board.platform)
        assertEquals(t(7, 0) to t(7, 2), board.time to board.estimated)
        val mid = assertIs<MapCard.Stop>(mapCard(d, map, MapSelection.Stop(keys[1])))
        assertNull(mid.role)
        assertEquals(BusRelation.Away(1), mid.bus)
        val end = assertIs<MapCard.Stop>(mapCard(d, map, MapSelection.Stop(keys[2])))
        assertEquals(StopRole.ALIGHT, end.role)
        assertTrue(end.arrival)
        assertEquals(BusRelation.Away(2), end.bus)
        assertEquals("it:1:3", end.stationId)
    }

    @Test fun busStandingAtAStop() {
        val d = details(own.copy(status = VehicleStatus.STOPPED_AT, lat = 46.5101, lon = 11.3201))
        val map = assertNotNull(rideMap(d, t(7, 6)))
        assertEquals(BusRelation.At, (mapCard(d, map, MapSelection.Stop(map.stops[1].key)) as MapCard.Stop).bus)
        assertEquals(BusRelation.Away(1), (mapCard(d, map, MapSelection.Stop(map.stops[2].key)) as MapCard.Stop).bus)
    }

    @Test fun stopCardNoticesOnlyOfItsLineAndTime() {
        val d = details()
        val map = assertNotNull(rideMap(d, t(7, 6)))
        val mine = Notice("Umleitung", "x", listOf("201"))
        val other = Notice("Streik", "y", listOf("211"))
        val over = Notice("Gestern", "z", listOf("201"), validity = listOf(t(6, 0) to t(7, 0)))
        val card = mapCard(d, map, MapSelection.Stop(map.stops[1].key), listOf(mine, other, over)) as MapCard.Stop
        assertEquals(listOf(mine), card.notices)
    }

    @Test fun ownVehicleCard() {
        val d = details(own).copy(departure = Departure(t(7, 0), t(7, 3), "201", Mode.BUS, "C", stationId = "it:1:1"))
        val map = assertNotNull(rideMap(d, t(7, 6)))
        val v = map.vehicles.single()
        assertEquals("v:7", v.key)
        val card = assertIs<MapCard.Vehicle>(mapCard(d, map, MapSelection.Vehicle("v:7")))
        assertTrue(card.own)
        assertEquals(3, card.delayMinutes)
        assertEquals("C", card.destination)
        assertEquals("B", card.towards)
        assertEquals(60, card.ageSeconds)
        assertNotNull(card.bearing)
    }

    @Test fun otherVehicleCardAndGone() {
        val other = LineVehicle(
            "v:9", 46.515, 11.33, "A", t(7, 4), t(7, 6), own = false,
            status = VehicleStatus.IN_TRANSIT_TO, stop = StopPlace("it:1:2", "B", 46.51, 11.32),
        )
        val d = details(own, listOf(other))
        val map = assertNotNull(rideMap(d, t(7, 7)))
        val o = map.others.single()
        // Driving to B, south-west of it.
        assertTrue(o.bearing!! in 180.0..270.0, "${o.bearing}")
        val card = assertIs<MapCard.Vehicle>(mapCard(d, map, MapSelection.Vehicle("v:9")))
        assertEquals(false, card.own)
        assertEquals("A", card.destination)
        assertEquals("B", card.towards)
        assertEquals(180, card.ageSeconds) // 2 min at the poll + 1 min since
        assertTrue(card.stale)
        assertNull(mapCard(d, map, MapSelection.Vehicle("v:gone")))
        assertNull(mapCard(d, map, MapSelection.Stop("s:9:9:STOP")))
    }

    @Test fun busDrivingToCIsPastB() {
        // As vehicleOn gives it for a bus between B and C whose feed still names B (see RealtimeTest).
        val d = details(own.copy(stationGid = "it:1:3", seq = 3, name = "C", lat = 46.515, lon = 11.33))
        val map = assertNotNull(rideMap(d, t(7, 6)))
        assertEquals("C", map.vehicles.single().towards)
        assertEquals(BusRelation.Passed, (mapCard(d, map, MapSelection.Stop(map.stops[1].key)) as MapCard.Stop).bus)
        assertEquals(BusRelation.Away(1), (mapCard(d, map, MapSelection.Stop(map.stops[2].key)) as MapCard.Stop).bus)
        // Its arrow points on towards C (north-east).
        assertTrue(map.vehicles.single().bearing!! in 0.0..90.0)
    }

    @Test fun busBeforeTheRideHeadsForTheStopOfItsTrip() {
        // Its feed stop is not on the ride: the line's vehicle list (map open) knows where it drives.
        val before = own.copy(stationGid = "it:1:0", seq = 0, name = "Z", lat = 46.49, lon = 11.30)
        val asLine = LineVehicle("v:7", 46.49, 11.30, "C", t(7, 5), t(7, 6), own = true, stop = StopPlace("it:1:9", "Y", 46.48, 11.30))
        val map = assertNotNull(rideMap(details(before, listOf(asLine)), t(7, 6)))
        val v = map.vehicles.single()
        assertEquals("Y", v.towards)
        assertTrue(v.bearing!! in 179.0..181.0, "south, to Y: ${v.bearing}")
    }
}
