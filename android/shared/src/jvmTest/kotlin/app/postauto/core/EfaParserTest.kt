package app.postauto.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class EfaParserTest {
    private fun res(name: String) = javaClass.getResource("/efa/$name")!!.readText()

    @Test fun departures() {
        val d = EfaParser.departures(res("dm_dorf_tirol.json"), "it:22021:2401")
        assertEquals(3, d.size)
        val first = d[0]
        assertEquals(LocalDateTime(2026, 12, 1, 15, 47), first.planned) // 14:47Z = 15:47 CET
        assertEquals(0L, first.delayMinutes)
        assertEquals("221", first.line)
        assertEquals(Mode.BUS, first.mode)
        assertEquals("Meran Bahnhof", first.destination)
        assertFalse(first.cancelled)
        assertNull(d[1].estimated)
    }

    /**
     * Meran Bahnhof → Theaterplatz (720 m): EFA adds a footpath-only journey (product class 100) as the last one. It
     * must survive parsing as one walk leg with EFA's distance and way: the board turns it into the walk row.
     */
    @Test fun walkOnlyJourneyIsKept() {
        val c = EfaParser.connections(res("trip_meran_walk.json"))
        assertEquals(7, c.size)
        val walk = c.last()
        assertEquals(listOf(Mode.WALK), walk.legs.map { it.mode })
        assertEquals(798, walk.legs[0].meters)
        assertEquals(48, walk.legs[0].path.size)
        assertEquals("it:22021:210", walk.departure.stationId)
        assertEquals("it:22021:2014", walk.arrival.stationId)
        assertEquals(LocalDateTime(2026, 12, 7, 10, 0), walk.departure.planned)
        assertEquals(LocalDateTime(2026, 12, 7, 10, 11, 57), walk.arrival.planned)
        assertNull(c[0].legs[0].meters, "a ride has no distance from EFA")
    }

    @Test fun connectionsWithTransfer() {
        val c = EfaParser.connections(res("trip_dorf_tirol_brixen.json"))
        assertTrue(c.isNotEmpty())
        val j = c[0]
        assertEquals(1, j.transfers)
        assertEquals("221", j.legs[0].line)
        assertEquals(Mode.BUS, j.legs[0].mode)
        assertEquals(Mode.TRAIN, j.legs[1].mode)
        assertEquals("REG", j.legs[1].line)
        assertEquals("it:22021:2401", j.legs[0].from.stationId)
        assertEquals("it:22021:998", j.legs.last().to.stationId)
        assertEquals(LocalDateTime(2026, 12, 1, 15, 17), j.departure.planned)
        assertEquals("A", j.legs[0].from.platform)
        assertTrue(j.legs[0].stops.size >= 2)
    }

    @Test fun wheelchairFromLegProperties() {
        val j = EfaParser.connections(res("trip_dorf_tirol_brixen.json"))[0]
        // The bus says nothing (unknown, never "no"); the train has PlanWheelChairAccess = 1. EFA has no bike info.
        assertNull(j.legs[0].wheelchair)
        assertEquals(true, j.legs[1].wheelchair)
        assertTrue(j.legs.all { it.bikes == null })
        assertTrue(EfaParser.departures(res("dm_dorf_tirol.json"), "it:22021:2401").all { it.wheelchair == null && it.bikes == null })
    }

    @Test fun trackedFromRealtimeControlled() {
        val d = EfaParser.departures(res("dm_dorf_tirol.json"), "it:22021:2401")
        assertEquals(LocalDateTime(2026, 12, 1, 15, 47), d[0].planned) // 14:47Z
        assertTrue(d[0].tracked)
        assertEquals(LocalDateTime(2026, 12, 1, 16, 17), d[1].planned) // 15:17Z
        assertFalse(d[1].tracked)
    }

    @Test fun platformChange() {
        val d = EfaParser.departures(res("dm_platform_change.json"), "it:22021:2401")
        assertEquals("3", d[0].platform)
        assertEquals("1", d[0].plannedPlatform)
        d.drop(1).forEach { assertEquals("A", it.platform); assertNull(it.plannedPlatform) }
    }

    @Test fun legTrackedFromLegFlag() {
        val body = res("trip_dorf_tirol_brixen.json")
        val rawLegs = Json.parseToJsonElement(body).jsonObject["journeys"]!!.jsonArray
            .map { j -> j.jsonObject["legs"]!!.jsonArray.map { it.jsonObject } }
        val legs = EfaParser.connections(body).map { it.legs }
        assertEquals(rawLegs.size, legs.size)
        for ((raw, parsed) in rawLegs.zip(legs)) {
            assertEquals(raw.size, parsed.size)
            raw.zip(parsed).forEach { (r, l) ->
                assertEquals(r["isRealtimeControlled"]?.jsonPrimitive?.booleanOrNull ?: false, l.tracked)
            }
        }
        assertTrue(legs.flatten().any { !it.tracked && it.from.depEstimated != null })
    }

    @Test fun timeConversionHandlesSummerTime() =
        assertEquals(LocalDateTime(2027, 7, 1, 10, 0), EfaParser.time("2027-07-01T08:00:00Z"))

    @Test fun noticesAreMergedPerText() {
        val body = javaClass.getResource("/efa/dm_bozen_notices.json")!!.readText()
        val n = EfaParser.notices(body)
        // 28 info entries on two departures, but only two different texts
        assertEquals(2, n.size, n.map { it.title }.toString())
        assertTrue(n.any { it.title.startsWith("Bozen: Strecken wegen Fußballspiel") })
        assertTrue(n.all { it.lines == listOf("7B") })
        assertTrue(n.all { it.text.isNotBlank() })
        assertEquals(4, EfaParser.departures(body, "it:22021:468").size)
    }

    @Test fun departuresAndNoticesFromOneParse() {
        val body = javaClass.getResource("/efa/dm_bozen_notices.json")!!.readText()
        val live = EfaParser.parseDepartureResponse(body, "it:22021:468")
        assertEquals(EfaParser.departures(body, "it:22021:468"), live.items)
        assertEquals(EfaParser.notices(body), live.notices)
        assertTrue(live.items.isNotEmpty() && live.notices.isNotEmpty())
    }

    @Test fun noNoticesInPlainBoard() {
        val body = javaClass.getResource("/efa/dm_dorf_tirol.json")!!.readText()
        assertTrue(EfaParser.notices(body).isEmpty())
    }

    /** Live stop finder answer (2026-12-03) for "Meran Rennweg 10": a stop and the address. */
    @Test fun placesFromStopFinderSkipStops() {
        val p = EfaParser.places(res("sf_meran_rennweg.json"))
        assertEquals(1, p.size)
        val a = p.single()
        assertEquals(PlaceKind.ADDRESS, a.kind)
        assertEquals("Meran, Rennweg 10", a.name)
        assertEquals("Meran", a.locality)
        assertTrue(a.id.startsWith("streetID:7:10:22021051:"))
        assertEquals(46.671246, a.lat)
        assertEquals(11.159587, a.lon)
        assertTrue(a.isPlace)
    }

    @Test fun placeKindsOrderAndBrokenEntries() {
        val body = """{"locations":[
            {"id":"streetID:1","name":"Bozen, Museumstraße","type":"street","coord":[46.5,11.34],"matchQuality":200},
            {"id":"poiID:9","name":"Bozen, Museion","type":"poi","coord":[46.49,11.35],"matchQuality":300},
            {"id":"suburbID:1","name":"Oetz","type":"suburb","coord":[47.2,10.9],"matchQuality":400},
            {"id":"poiID:10","name":"No coordinates","type":"poi","matchQuality":500},
            {"name":"No id","type":"singlehouse","coord":[46.0,11.0]},
            {"id":"poiID:9","name":"Bozen, Museion","type":"poi","coord":[46.49,11.35],"matchQuality":100}
        ]}"""
        val p = EfaParser.places(body)
        assertEquals(listOf("poiID:9", "streetID:1"), p.map { it.id }) // best match first, no duplicates
        assertEquals(listOf(PlaceKind.POI, PlaceKind.ADDRESS), p.map { it.kind })
        assertTrue(EfaParser.places("""{"version":"x","locations":[]}""").isEmpty())
    }

    /** Live trip (2026-12-03) from an address: a footpath to the first stop, then two buses. */
    @Test fun connectionFromAddressStartsWithWalk() {
        val c = EfaParser.connections(res("trip_address_bozen.json")).single()
        val walk = c.legs.first()
        assertEquals(Mode.WALK, walk.mode)
        assertNull(walk.line)
        assertEquals("Meran, Rennweg 10", walk.from.name)
        assertNull(walk.from.stationId, "an address is not a station")
        assertEquals(LocalDateTime(2026, 12, 3, 6, 51), walk.from.depPlanned)
        assertEquals("it:22021:2014", c.legs[1].from.stationId)
        assertEquals("201", c.legs[1].line)
        assertEquals(1, c.transfers)
        assertEquals(LocalDateTime(2026, 12, 3, 6, 51), c.departure.planned)
    }

    @Test fun stopPositionsOnlyInWgs84() {
        // Without coordOutputFormat EFA answers in a projected grid (metres): not taken as a position.
        val c = EfaParser.connections(res("trip_dorf_tirol_brixen.json")).first()
        assertTrue(c.legs.flatMap { listOf(it.from, it.to) + it.stops }.all { it.lat == null && it.lon == null })
        val leg = """{"journeys":[{"legs":[{"transportation":{"number":"201","product":{"class":5}},
            "origin":{"id":"it:22021:1:0:1","name":"A","type":"platform","coord":[46.5,11.35],"departureTimePlanned":"2026-12-03T06:51:00Z"},
            "destination":{"id":"it:22021:2:0:1","name":"B","type":"platform","parent":{"id":"it:22021:2","name":"B","type":"stop","coord":[46.6,11.2]},
            "arrivalTimePlanned":"2026-12-03T07:10:00Z"}}]}]}"""
        val l = EfaParser.connections(leg).single().legs.single()
        assertEquals(46.5 to 11.35, l.from.lat to l.from.lon)
        assertEquals(46.6 to 11.2, l.to.lat to l.to.lon, "the stop's position when the stop point has none")
    }

    @Test fun legWayFromCoords() {
        // coordOutputFormat=WGS84[dd.ddddd]: each ride leg has its way along the streets as [lat, lon].
        val leg = EfaParser.connections(res("trip_meran_coords.json")).first().legs.first()
        assertEquals(157, leg.path.size)
        assertEquals(46.672904 to 11.149913, leg.path.first())
        // Without it EFA answers in a projected grid: no way then (straight lines on the map).
        assertTrue(EfaParser.connections(res("trip_dorf_tirol_brixen.json")).first().legs.all { it.path.isEmpty() })
    }

    @Test fun departureKeepsEfaIdsForItsWay() {
        val d = EfaParser.departures(res("dm_dorf_tirol.json"), "it:22021:2401").first()
        assertEquals("apb:01221: :R:26a", d.lineId)
        assertEquals("39", d.tripCode)
        assertEquals("it:22021:2401:0:730", d.stopPointId)
    }

    @Test fun runWayFromStopSequenceRequest() {
        val path = EfaParser.tripPath(res("stopseq_meran_1.json"))
        assertEquals(368, path.size)
        assertEquals(46.662268 to 11.184508, path.first())
        assertTrue(EfaParser.tripPath("""{"leg":{}}""").isEmpty())
    }
}
