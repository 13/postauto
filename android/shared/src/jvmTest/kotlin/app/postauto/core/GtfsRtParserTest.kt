package app.postauto.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toLocalDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Instant

class GtfsRtParserTest {
    private fun res(name: String) =
        GtfsRtParserTest::class.java.getResource("/gtfsrt/$name.json")!!.readText()

    private fun at(epoch: Long): LocalDateTime = Instant.fromEpochSeconds(epoch).toLocalDateTime(ZONE)

    @Test fun vehiclesParsed() {
        val feed = GtfsRtParser.vehicles(res("vehicle-positions"))
        assertEquals(5, feed.items.size) // 6 entities, one without trip_id
        assertEquals(at(1796246580), feed.at)
        val v = feed.items.first { it.tripId == "19.TA.6-250-B-26a-24.8.H" }
        assertEquals(
            VehiclePosition(
                tripId = "19.TA.6-250-B-26a-24.8.H", routeId = "6-250-B-26a-24", startDate = LocalDate(2026, 12, 2),
                stopId = "it:22021:2502:0:99", status = VehicleStatus.IN_TRANSIT_TO, at = at(1796246555),
                lat = 46.6795, lon = 11.0899, vehicleId = "5339",
            ),
            v,
        )
        assertTrue(feed.items.any { it.status == VehicleStatus.STOPPED_AT })
    }

    @Test fun vehicleWithoutOrZeroPositionHasNone() {
        val trip = """{"trip":{"trip_id":"t","route_id":"r","start_date":"20261202"}"""
        val body = """{"header":{"timestamp":1796246580},"entity":[
            {"id":"1","vehicle":$trip}},
            {"id":"2","vehicle":$trip,"position":{"latitude":0,"longitude":0}}}]}"""
        assertEquals(listOf(null, null), GtfsRtParser.vehicles(body).items.map { it.lat })
    }

    @Test fun tripUpdatesParsed() {
        val feed = GtfsRtParser.tripUpdates(res("trip-updates"))
        assertEquals(4, feed.items.size) // 5 entities, one without trip_id
        val a = feed.items.first { it.tripId == "83.TA.89-450-26a-7.14.R" }
        assertEquals(LocalDate(2026, 12, 2), a.startDate)
        assertEquals("89-450-26a-7", a.routeId)
        assertFalse(a.cancelled)
        assertEquals(6, a.stops.size)
        assertEquals(StopUpdate(12, a.stops[0].stopId, 280, 280, false), a.stops[0])
        assertTrue(a.stops[2].skipped)
        assertFalse(a.stops[3].skipped)
        assertTrue(feed.items.first { it.tripId == "117.TA.87-401-26a-14.17.R" }.cancelled)
        val b = feed.items.first { it.tripId == "66.TA.90-431-26a-14.16.R" }
        assertNull(b.stops[0].arrivalDelay)
        assertEquals(187, b.stops[0].departureDelay)
    }

    @Test fun alertsParsed() {
        val feed = GtfsRtParser.alerts(res("service-alerts"))
        assertEquals(4, feed.items.size) // 5 entities, one without any text
        val stop = feed.items.first { it.id == "2026-4571434" }
        assertEquals(setOf("it:22021:1217:0:7095"), stop.stopIds)
        assertTrue(stop.routeIds.isEmpty())
        assertEquals("NO_SERVICE", stop.effect)
        assertEquals(listOf<Pair<LocalDateTime?, LocalDateTime?>>(at(1792361100) to at(1797634680)), stop.periods)
        assertFalse(stop.activeAt(at(1792361100 - 60)))
        assertTrue(stop.activeAt(at(1792361100 + 60)))
        assertFalse(stop.activeAt(at(1797634680 + 60)))

        val route = feed.items.first { it.id == "2026-4571438" }
        assertEquals(setOf("21-308-26a-3", "21-308-26a-4", "21-308-26a-5"), route.routeIds)
        assertTrue(route.stopIds.isEmpty())
        assertEquals("Cantiere", route.title("it"))
        assertEquals("Baustelle", route.title("de"))
        assertEquals("Baustelle", route.title("en")) // falls back to German
        assertEquals("", route.text("en"))
        assertTrue(route.activeAt(at(2000000000))) // open end
        assertFalse(route.activeAt(at(1793315100 - 60)))

        val noPeriod = feed.items.first { it.id == "noperiod" }
        assertTrue(noPeriod.periods.isEmpty())
        assertTrue(noPeriod.activeAt(at(1)))
        assertEquals("Construction site", noPeriod.title("en"))
    }

    @Test fun garbageThrows() {
        assertThrows(Exception::class.java) { GtfsRtParser.vehicles("{") }
        assertThrows(Exception::class.java) { GtfsRtParser.tripUpdates("{") }
        assertThrows(Exception::class.java) { GtfsRtParser.alerts("{") }
        // valid JSON, but not a feed object
        assertThrows(Exception::class.java) { GtfsRtParser.vehicles("[]") }
        assertThrows(Exception::class.java) { GtfsRtParser.tripUpdates("[]") }
        assertThrows(Exception::class.java) { GtfsRtParser.alerts("[]") }
    }

    private fun vehicle(id: String, startDate: String) =
        """{"id":"$id","vehicle":{"trip":{"trip_id":"t$id","route_id":"r","start_date":"$startDate"},""" +
            """"stop_id":"s","current_status":"STOPPED_AT","timestamp":1796246555}}"""

    @Test fun malformedStartDateSkipsOnlyThatVehicle() {
        val body = """{"header":{"timestamp":1796246580},"entity":[${vehicle("1", "2026-12-02")},${vehicle("2", "20261202")},${vehicle("3", "20261342")}]}"""
        assertEquals(listOf("t2"), GtfsRtParser.vehicles(body).items.map { it.tripId })
    }

    @Test fun nonObjectEntitiesAreSkipped() {
        val body = """{"header":{"timestamp":1796246580},"entity":["oops",42,null,[],${vehicle("2", "20261202")}]}"""
        assertEquals(listOf("t2"), GtfsRtParser.vehicles(body).items.map { it.tripId })
        assertEquals(0, GtfsRtParser.tripUpdates(body).items.size)
        assertEquals(0, GtfsRtParser.alerts(body).items.size)
    }

    @Test fun wrongTypedFieldsDegradeToNullNotFailure() {
        // Non-numeric stop_sequence / delay are read as absent; the update and the feed survive.
        val body = """{"header":{"timestamp":1796246580},"entity":[
            {"id":"a","trip_update":{"trip":{"trip_id":"t1","route_id":"r","start_date":"20261202"},
              "stop_time_update":[{"stop_sequence":"x","stop_id":"s1","arrival":{"delay":"late"},"departure":{"delay":60}},
                                  {"stop_sequence":2,"stop_id":"s2","arrival":"oops"}]}},
            {"id":"b","trip_update":{"trip":{"trip_id":"t2","route_id":"r","start_date":"20261202"},"stop_time_update":"nope"}}
        ]}"""
        val items = GtfsRtParser.tripUpdates(body).items
        assertEquals(listOf("t1", "t2"), items.map { it.tripId })
        assertEquals(StopUpdate(null, "s1", null, 60, false), items[0].stops[0])
        assertEquals(StopUpdate(2, "s2", null, null, false), items[0].stops[1])
        assertTrue(items[1].stops.isEmpty())
    }
}
