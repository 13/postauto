package app.postauto.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RealtimeTest {
    private val day = LocalDate(2026, 12, 2)
    private fun t(h: Int, m: Int, d: LocalDate = day) = LocalDateTime(d, kotlinx.datetime.LocalTime(h, m))
    private val key = TripKey("T1", "R1", day)

    private fun st(seq: Int, gid: String, h: Int, m: Int, d: LocalDate = day) =
        TripStation(seq, gid, gid, t(h, m, d))

    private val stations = listOf(
        st(1, "it:1:1", 10, 0), st(2, "it:1:2", 10, 5), st(3, "it:1:3", 10, 10),
        st(4, "it:1:4", 10, 15), st(5, "it:1:5", 10, 20),
    )

    private fun vp(
        stop: String? = "it:1:3:0:1", status: VehicleStatus = VehicleStatus.STOPPED_AT,
        at: LocalDateTime = t(10, 8), trip: String = "T1", route: String = "R1", start: LocalDate = day,
    ) = VehiclePosition(trip, route, start, stop, status, at)

    private fun feed(vararg v: VehiclePosition) = Feed(t(10, 9), v.toList())

    @Test fun vehicleExactMatch() {
        val s = vehicleOn(key, stations, feed(vp()))
        assertEquals(VehicleState("it:1:3", 3, "it:1:3", VehicleStatus.STOPPED_AT, t(10, 8), t(10, 9), tripLabel = "T1"), s)
    }

    @Test fun vehicleFreshnessUsesFeedTime() {
        // The phone clock is 10 minutes ahead of the server; the position is 1 minute old by server time.
        val f = Feed(t(10, 9), listOf(vp(at = t(10, 8))))
        val s = vehicleOn(key, stations, f)
        assertNotNull(s)
        assertEquals(t(10, 9), s.feedAt)
    }

    @Test fun staleRelativeToFeedIsDropped() {
        val f = Feed(t(10, 9), listOf(vp(at = t(10, 3))))
        assertNull(vehicleOn(key, stations, f))
    }

    @Test fun vehicleWrongRouteOrDateIgnored() {
        assertNull(vehicleOn(key, stations, feed(vp(route = "R2"))))
        assertNull(vehicleOn(key, stations, feed(vp(trip = "T2"))))
        assertNull(vehicleOn(key, stations, feed(vp(start = day.plusDays(1)))))
    }

    @Test fun vehicleOlderThanFiveMinutesIgnored() {
        assertNotNull(vehicleOn(key, stations, feed(vp(at = t(10, 4)))))
        assertNull(vehicleOn(key, stations, feed(vp(at = t(10, 3)))))
        assertNull(vehicleOn(key, stations, feed(vp(stop = "it:9:9:0:1"))))
        assertNull(vehicleOn(key, stations, feed(vp(stop = null))))
    }

    @Test fun vehicleMatchesPreviousServiceDay() {
        val prev = LocalDate(2026, 12, 1)
        val k = TripKey("T1", "R1", prev)
        val sts = listOf(st(1, "it:1:1", 23, 50, prev), st(2, "it:1:2", 0, 20, day))
        val now = t(0, 22)
        val f = Feed(now, listOf(vp(stop = "it:1:2:0:1", at = t(0, 21), start = prev)))
        assertEquals(2, vehicleOn(k, sts, f)?.seq)
        assertNull(vehicleOn(k, sts, Feed(now, listOf(vp(stop = "it:1:2:0:1", at = t(0, 21), start = day)))))
    }

    @Test fun loopLinePicksNearestOccurrence() {
        val sts = listOf(st(2, "it:1:7", 10, 5), st(9, "it:1:7", 10, 40))
        val s = vehicleOn(key, sts, feed(vp(stop = "it:1:7:0:1", at = t(10, 38))))
        assertEquals(9, s?.seq)
        val s2 = vehicleOn(key, sts, feed(vp(stop = "it:1:7:0:1", at = t(10, 6))))
        assertEquals(2, s2?.seq)
    }

    @Test fun duplicateVehiclesNewestWins() {
        val s = vehicleOn(
            key, stations,
            feed(vp(stop = "it:1:2:0:1", at = t(10, 6)), vp(stop = "it:1:4:0:1", at = t(10, 8)), vp(stop = "it:1:1:0:1", at = t(10, 5))),
        )
        assertEquals(4, s?.seq)
    }

    // Real shape (vehicle feed 2026-12-04 16:12, SASA line 1 in Meran): the bus driving trip 197.T0 (Bahnhof 16:17) came
    // labelled "205.T0", the trip of the same route one hour earlier; nothing in the feed carried "197.T0".
    @Test fun vehicleLabelledWithTripOneHourEarlierIsFound() {
        val k = TripKey("197.T0.1-M01-26a-1.4.R", "1-M01-26a-1", day)
        val sts = listOf(st(5, "it:22021:2259", 16, 8), st(7, "it:22021:2258", 16, 10), st(14, "it:22021:210", 16, 17))
        val shiftedVp = VehiclePosition(
            "205.T0.1-M01-26a-1.4.R", "1-M01-26a-1", day, "it:22021:2259:0:804", VehicleStatus.IN_TRANSIT_TO, t(16, 11), 46.67, 11.17,
        )
        val f = Feed(t(16, 12), listOf(shiftedVp))
        // Strict trip_id matching alone finds nothing (the bug).
        assertNull(vehicleOn(k, sts, f))
        val s = assertNotNull(vehicleOn(k, sts, f, shifted = setOf("205.T0.1-M01-26a-1.4.R")))
        assertEquals(5, s.seq)
        assertEquals(46.67, s.lat)
        assertEquals(3, stopsAway(14, s, sts)) // 5, 7 and 14 of the stations listed here
    }

    @Test fun vehicleMustFitTheTripsTimes() {
        // On time at C (10:10): found; 45 min late or 35 min early at C: not this run.
        assertNotNull(vehicleOn(key, stations, Feed(t(10, 12), listOf(vp(at = t(10, 10))))))
        assertNull(vehicleOn(key, stations, Feed(t(10, 56), listOf(vp(at = t(10, 55))))))
        assertNull(vehicleOn(key, stations, Feed(t(9, 36), listOf(vp(at = t(9, 35))))))
    }

    @Test fun bestFittingLabelWins() {
        // Both labels in the feed: a bus waiting at A wears this trip's label (12 min after its 10:00), the bus at C
        // wears the earlier trip's (2 min after this trip's 10:10). The one that fits this trip's times best wins.
        val f = Feed(
            t(10, 13),
            listOf(vp(stop = "it:1:1:0:1", at = t(10, 12)), vp(trip = "T0", stop = "it:1:3:0:1", at = t(10, 12))),
        )
        assertEquals(3, vehicleOn(key, stations, f, shifted = setOf("T0"))?.seq)
        // Correctly labelled feeds: the earlier trip's own bus (an hour ahead of this one's times) is not taken.
        val g = Feed(t(9, 21), listOf(vp(trip = "T0", stop = "it:1:5:0:1", at = t(9, 20))))
        assertNull(vehicleOn(key, stations, g, shifted = setOf("T0")))
    }

    @Test fun stopsAwayCounts() {
        fun v(seq: Int, status: VehicleStatus) = VehicleState("g", seq, "n", status, t(10, 0), t(10, 0))
        assertEquals(3, stopsAway(5, v(2, VehicleStatus.STOPPED_AT), stations))
        assertEquals(3, stopsAway(5, v(3, VehicleStatus.IN_TRANSIT_TO), stations))
        assertEquals(0, stopsAway(5, v(5, VehicleStatus.STOPPED_AT), stations))
        assertTrue(stopsAway(3, v(5, VehicleStatus.IN_TRANSIT_TO), stations) <= 0)
    }

    private fun tu(cancelled: Boolean = false, vararg s: StopUpdate) =
        TripUpdate("T1", "R1", day, cancelled, s.toList())

    private fun su(seq: Int?, arr: Int? = null, dep: Int? = null, skipped: Boolean = false) =
        StopUpdate(seq, null, arr, dep, skipped)

    @Test fun delayExactAndPropagated() {
        val f = Feed(t(10, 0), listOf(tu(false, su(2, dep = 120, arr = 60), su(5, arr = 300))))
        assertEquals(RtDelay(120, false), delayAt(key, 4, f))
        assertEquals(RtDelay(120, false), delayAt(key, 2, f))
        assertEquals(RtDelay(300, false), delayAt(key, 5, f))
        assertEquals(RtDelay(null, false), delayAt(key, 1, f))
        assertNull(delayAt(TripKey("X", "R1", day), 2, f))
    }

    @Test fun arrivalDelayPreferredForArrival() {
        val f = Feed(t(10, 0), listOf(tu(false, su(2, dep = 120, arr = 60), su(5, arr = 300))))
        assertEquals(RtDelay(60, false), delayAt(key, 2, f, arrival = true))
        assertEquals(RtDelay(300, false), delayAt(key, 5, f, arrival = true))
        // Propagated from an earlier stop: that stop's departure delay carries on.
        assertEquals(RtDelay(120, false), delayAt(key, 4, f, arrival = true))
        assertEquals(RtDelay(120, false), delayAt(TripKey("T1", "R1", day), 2, Feed(t(10, 0), listOf(tu(false, su(2, dep = 120)))), arrival = true))
    }

    @Test fun delayCancelledTripAndSkippedStop() {
        assertEquals(RtDelay(null, true), delayAt(key, 3, Feed(t(10, 0), listOf(tu(true)))))
        val f = Feed(t(10, 0), listOf(tu(false, su(2, dep = 60), su(3, skipped = true))))
        assertEquals(RtDelay(null, true), delayAt(key, 3, f))
        assertEquals(RtDelay(60, false), delayAt(key, 2, f))
    }

    private fun alert(stops: Set<String> = emptySet(), routes: Set<String> = emptySet(), periods: List<Pair<LocalDateTime?, LocalDateTime?>> = emptyList()) =
        Alert("a", periods, stops, routes, "X", mapOf("de" to "t"), emptyMap())

    @Test fun alertOpenEndedAndOtherStation() {
        val a = alert(stops = setOf("it:22021:47:1:1564"))
        assertEquals(listOf(a), alertsFor(listOf(a), "it:22021:47", emptySet(), t(10, 0)))
        assertTrue(alertsFor(listOf(a), "it:22021:470", emptySet(), t(10, 0)).isEmpty())
        val open = alert(stops = setOf("it:22021:47:1:1564"), periods = listOf(t(9, 0) to null))
        assertEquals(1, alertsFor(listOf(open), "it:22021:47", emptySet(), t(10, 0)).size)
        assertTrue(alertsFor(listOf(open), "it:22021:47", emptySet(), t(8, 0)).isEmpty())
        val byRoute = alert(routes = setOf("R1"))
        assertEquals(1, alertsFor(listOf(byRoute), null, setOf("R1"), t(10, 0)).size)
        assertTrue(alertsFor(listOf(byRoute), null, setOf("R2"), t(10, 0)).isEmpty())
    }

    // ---------------------------------------------------------------- every vehicle of a line (map)

    private fun gps(
        trip: String, route: String, at: LocalDateTime, id: String? = null, lat: Double? = 46.6, lon: Double? = 11.1,
    ) = VehiclePosition(trip, route, day, "it:1:3:0:1", VehicleStatus.IN_TRANSIT_TO, at, lat, lon, id)

    @Test fun vehiclesOnRoutesKeepsFreshPositionsOfTheLine() {
        val f = Feed(
            t(10, 10),
            listOf(
                gps("a", "R1", t(10, 9), id = "1"),
                gps("b", "R1b", t(10, 5), id = "2"), // another variant of the line, exactly 5 min old: kept
                gps("c", "R1", t(10, 4), id = "3"), // 6 min old: dropped
                gps("d", "R9", t(10, 9), id = "4"), // another line
                gps("e", "R1", t(10, 9), id = "5", lat = null, lon = null), // no GPS: cannot be drawn
                gps("f", "R1", t(10, 7), id = "1"), // an older report of vehicle 1
            ),
        )
        val v = vehiclesOnRoutes(setOf("R1", "R1b"), f)
        assertEquals(listOf("a", "b"), v.map { it.tripId })
        assertEquals(listOf("v:1", "v:2"), v.map { it.vehicleKey })
        // Without a vehicle id, each trip label is one vehicle.
        assertEquals("t:x", gps("x", "R1", t(10, 9)).vehicleKey)
    }

    @Test fun ownVehicleIsMarkedByIdElseLabel() {
        val f = Feed(t(10, 10), listOf(gps("T0", "R1", t(10, 9), id = "7"), gps("T2", "R1", t(10, 9), id = "8"), gps("T3", "R1", t(10, 9))))
        // The rider's bus came labelled with the trip an hour earlier (T0); it is vehicle 7.
        val own = assertNotNull(vehicleOn(key, stations, Feed(t(10, 10), listOf(gps("T0", "R1", t(10, 9), id = "7").copy(startDate = day))), setOf("T0")))
        assertEquals("T0", own.tripLabel)
        assertEquals("7", own.vehicleId)
        val line = lineVehicles(LineRoutes("1", Mode.BUS, setOf("R1")), f, mapOf("T0" to "Maria Himmelfahrt", "T2" to "Bahnhof"), listOf(own))
        // Ordered by key: T3 (no id), vehicle 7, vehicle 8.
        assertEquals(listOf("t:T3", "v:7", "v:8"), line.vehicles.map { it.key })
        assertEquals(listOf(false, true, false), line.vehicles.map { it.own })
        // Destination from the label's trip; unknown trips have none.
        assertEquals(listOf(null, "Maria Himmelfahrt", "Bahnhof"), line.vehicles.map { it.destination })
        assertEquals(t(10, 10), line.vehicles.first().feedAt)
        // Without ids the trip label decides.
        val noId = own.copy(vehicleId = null, tripLabel = "T3")
        assertEquals(listOf(true, false, false), lineVehicles(LineRoutes("1", Mode.BUS, setOf("R1")), f, emptyMap(), listOf(noId)).vehicles.map { it.own })
        assertTrue(lineVehicles(LineRoutes("1", Mode.BUS, setOf("R1")), f, emptyMap(), emptyList()).vehicles.none { it.own })
    }

    @Test fun lineVehicleDrivesToTheStopAfterTheOneItPassed() {
        // The feed names it:1:2 (IN_TRANSIT_TO), but the bus is already halfway to it:1:3: it drives to it:1:3.
        val places = mapOf(
            "it:1:1" to StopPlace("it:1:1", "A", 46.50, 11.30),
            "it:1:2" to StopPlace("it:1:2", "B", 46.51, 11.30),
            "it:1:3" to StopPlace("it:1:3", "C", 46.52, 11.30),
        )
        val trip = mapOf("T1" to listOf("it:1:1" to 36000, "it:1:2" to 36300, "it:1:3" to 36600))
        fun at(lat: Double, status: VehicleStatus = VehicleStatus.IN_TRANSIT_TO) =
            VehiclePosition("T1", "R1", day, "it:1:2:0:1", status, t(10, 8), lat = lat, lon = 11.30, vehicleId = "1")
        fun drivesTo(p: VehiclePosition) = lineVehicles(LineRoutes("1", Mode.BUS, setOf("R1")), Feed(t(10, 9), listOf(p)), emptyMap(), emptyList(), places, trip)
            .vehicles.single().let { it.status to it.stop?.name }
        assertEquals(VehicleStatus.IN_TRANSIT_TO to "C", drivesTo(at(46.515)))
        assertEquals(VehicleStatus.IN_TRANSIT_TO to "B", drivesTo(at(46.505)), "before it: the feed's stop")
        assertEquals(VehicleStatus.STOPPED_AT to "B", drivesTo(at(46.5101, VehicleStatus.STOPPED_AT)))
        assertEquals(VehicleStatus.IN_TRANSIT_TO to "C", drivesTo(at(46.515, VehicleStatus.STOPPED_AT)), "reported standing, but already gone")
        // Without the trip's stops: the feed's stop as it is.
        assertEquals("B", lineVehicles(LineRoutes("1", Mode.BUS, setOf("R1")), Feed(t(10, 9), listOf(at(46.515))), emptyMap(), emptyList(), places).vehicles.single().stop?.name)
    }

    @Test fun loopLineVehicleDrivesOnFromThePassOfTheStationThatFitsItsTime() {
        // Out and back (2026-12-05, line 261): the trip passes station X twice. The bus reports X at 10:21, on its way
        // back: it drives on to Z, not to Y as after the first pass at 10:05.
        val places = mapOf(
            "it:1:1" to StopPlace("it:1:1", "W", 46.50, 11.30),
            "it:1:2" to StopPlace("it:1:2", "X", 46.51, 11.30),
            "it:1:3" to StopPlace("it:1:3", "Y", 46.52, 11.30),
            "it:1:4" to StopPlace("it:1:4", "Z", 46.51, 11.31),
        )
        val trip = mapOf("T1" to listOf("it:1:1" to 36000, "it:1:2" to 36300, "it:1:3" to 36600, "it:1:2" to 37200, "it:1:4" to 37500))
        val p = VehiclePosition("T1", "R1", day, "it:1:2:0:1", VehicleStatus.IN_TRANSIT_TO, t(10, 21), lat = 46.51, lon = 11.302, vehicleId = "1")
        val v = lineVehicles(LineRoutes("1", Mode.BUS, setOf("R1")), Feed(t(10, 22), listOf(p)), emptyMap(), emptyList(), places, trip).vehicles.single()
        assertEquals("Z", v.stop?.name)
        // Labelled with the trip an hour earlier (see vehicleOn): its times an hour on.
        val shifted = p.copy(at = t(11, 21))
        assertEquals("Z", lineVehicles(LineRoutes("1", Mode.BUS, setOf("R1")), Feed(t(11, 22), listOf(shifted)), emptyMap(), emptyList(), places, trip).vehicles.single().stop?.name)
    }

    @Test fun vehicleMissingFromOneDownloadIsKeptWhileFresh() {
        // 2026-12-05: buses in transit left the feed for 90 to 210 s and came back further on.
        val a = gps("T1", "R1", t(10, 8), id = "1")
        val b = gps("T2", "R1", t(10, 8), id = "2")
        val first = Feed(t(10, 9), listOf(a, b))
        val second = Feed(t(10, 10), listOf(b.copy(at = t(10, 10), lat = 46.7)))
        val merged = keepMissingVehicles(first, second)
        assertEquals(t(10, 10), merged.at)
        assertEquals(listOf(a, second.items.single()).sortedBy { it.vehicleKey }, merged.items.sortedBy { it.vehicleKey })
        // Its last report older than five minutes by the new feed's clock: gone.
        assertEquals(second.items, keepMissingVehicles(first, Feed(t(10, 14), second.items)).items)
        // Back in the feed (here under its next trip): only the new report.
        val back = Feed(t(10, 11), listOf(a.copy(tripId = "T3", at = t(10, 11))))
        assertEquals(back.items, keepMissingVehicles(first, back).items.filter { it.vehicleId == "1" })
        // The feed's clock went back: a report newer than it is not kept.
        assertEquals(emptyList(), keepMissingVehicles(first, Feed(t(10, 7), emptyList())).items)
        // Nothing before: the feed as it is.
        assertEquals(first, keepMissingVehicles(null, first))
    }

    // Real-shaped (2026-12-04): IN_TRANSIT_TO with the stop_id of the stop the bus has just served.
    private val placed = listOf(
        TripStation(1, "it:1:1", "A", t(10, 0), 46.50, 11.30), TripStation(2, "it:1:2", "B", t(10, 5), 46.51, 11.30),
        TripStation(3, "it:1:3", "C", t(10, 10), 46.52, 11.30), TripStation(4, "it:1:4", "D", t(10, 15), 46.53, 11.30),
        TripStation(5, "it:1:5", "E", t(10, 20), 46.54, 11.30),
    )

    private fun onTrip(lat: Double, stop: String = "it:1:2:0:1", status: VehicleStatus = VehicleStatus.IN_TRANSIT_TO, at: LocalDateTime = t(10, 7)) =
        vehicleOn(key, placed, Feed(t(10, 8), listOf(VehiclePosition("T1", "R1", day, stop, status, at, lat, 11.30, "9"))))

    @Test fun vehiclePastTheFeedsStopDrivesToTheNext() {
        // Named B, but 500 m past it towards C: it drives to C, and is 2 stations from boarding at D.
        val v = assertNotNull(onTrip(46.515))
        assertEquals("it:1:3" to 3, v.stationGid to v.seq)
        assertEquals(VehicleStatus.IN_TRANSIT_TO, v.status)
        assertEquals(2, stopsAway(4, v, placed))
        // Still before B: the feed's stop.
        assertEquals("it:1:2", assertNotNull(onTrip(46.507)).stationGid)
    }

    @Test fun reportedStandingButAlreadyGone() {
        val gone = assertNotNull(onTrip(46.515, status = VehicleStatus.STOPPED_AT))
        assertEquals(VehicleStatus.IN_TRANSIT_TO to "it:1:3", gone.status to gone.stationGid)
        val there = assertNotNull(onTrip(46.5101, status = VehicleStatus.STOPPED_AT))
        assertEquals(VehicleStatus.STOPPED_AT to "it:1:2", there.status to there.stationGid)
        assertEquals(2, stopsAway(4, there, placed))
    }

    @Test fun withoutPositionsTheFeedAsItIs() {
        val v = assertNotNull(vehicleOn(key, placed.map { it.copy(lat = null, lon = null) }, Feed(t(10, 8), listOf(VehiclePosition("T1", "R1", day, "it:1:2:0:1", VehicleStatus.IN_TRANSIT_TO, t(10, 7), 46.515, 11.30)))))
        assertEquals("it:1:2", v.stationGid)
    }
}
