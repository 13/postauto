package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/** What the EFA client asks for. */
class EfaClientTest {
    private val asked = mutableListOf<Parameters>()
    private val efa = EfaClient(
        HttpClient(MockEngine { req ->
            asked += req.url.parameters
            respond("""{"journeys":[]}""", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        }),
        "http://efa/",
    )

    @Test fun tripRequestDepartOrArrive() = runBlocking {
        val at = LocalDateTime(2026, 12, 3, 8, 5)
        efa.connections("it:1:1", "it:1:2", at)
        efa.connections("it:1:1", "it:1:2", at, arriveBy = true)
        assertEquals(listOf("dep", "arr"), asked.map { it["itdTripDateTimeDepArr"] })
        assertEquals(listOf("20261203", "20261203"), asked.map { it["itdDate"] })
        assertEquals(listOf("0805", "0805"), asked.map { it["itdTime"] })
        assertEquals(listOf("WGS84[dd.ddddd]", "WGS84[dd.ddddd]"), asked.map { it["coordOutputFormat"] }, "stop positions for the map")
    }

    /** Without these EFA never walks to or from a nearby stop (Dorf Tirol → Theaterplatz: change at the station). */
    @Test fun tripRequestAllowsWalksToAndFromNearbyStops() = runBlocking {
        val at = LocalDateTime(2026, 12, 7, 8, 40)
        efa.connections("it:22021:2401", "it:22021:2014", at)
        efa.connections("it:22021:2401", "it:22021:2014", at, arriveBy = true)
        efa.connections(Station.hereId(46.67, 11.16), "it:22021:2014", null)
        assertEquals(3, asked.size)
        for (p in asked) {
            assertEquals("1", p["ptOptionsActive"])
            assertEquals("1", p["useProxFootSearch"])
        }
    }

    @Test fun tripRequestForAddressAndCoordinate() = runBlocking {
        val address = "streetID:7:10:22021051:-1:Rennweg:Meran"
        val here = Station.hereId(46.671681234, 11.1594609)
        assertEquals("coord:11.15946:46.67168:WGS84[dd.ddddd]", here)
        efa.connections(address, here, null)
        efa.connections(here, "it:22021:468", null)
        val (a, b) = asked
        assertEquals(listOf("any", address, "coord", "11.15946:46.67168:WGS84[dd.ddddd]"),
            listOf(a["type_origin"], a["name_origin"], a["type_destination"], a["name_destination"]))
        assertEquals(listOf("coord", "11.15946:46.67168:WGS84[dd.ddddd]", "any", "it:22021:468"),
            listOf(b["type_origin"], b["name_origin"], b["type_destination"], b["name_destination"]))
    }

    @Test fun stopFinderAsksForAllKindsInWgs84() = runBlocking {
        efa.places("Meran Rennweg 10")
        assertEquals(setOf("de", "it"), asked.map { it["language"] }.toSet(), "street names match only in the request language")
        for (p in asked) {
            assertEquals("Meran Rennweg 10", p["name_sf"])
            assertEquals("any", p["type_sf"])
            assertEquals("0", p["anyObjFilter_sf"])
            assertEquals("WGS84[dd.ddddd]", p["coordOutputFormat"])
        }
    }

    @Test fun placesMergeKeepsPreferredNameAndBestQuality() {
        val it = Station("a", "Merano, Via delle Corse 10", kind = PlaceKind.ADDRESS) to 120
        val itOnly = Station("b", "Merano, Piazza della Rena 10", kind = PlaceKind.ADDRESS) to 168
        val de = Station("a", "Meran, Rennweg 10", kind = PlaceKind.ADDRESS) to 250
        val merged = EfaClient.mergePlaces(listOf(listOf(it, itOnly), listOf(de)))
        assertEquals(listOf("Merano, Via delle Corse 10", "Merano, Piazza della Rena 10"), merged.map { m -> m.name })
    }

    @Test fun placesSurviveOneFailingLanguage() = runBlocking {
        val body = """{"locations":[{"type":"singlehouse","id":"x","name":"Meran, Rennweg 10","matchQuality":250,"coord":[46.67,11.16]}]}"""
        val client = EfaClient(
            HttpClient(MockEngine { req ->
                if (req.url.parameters["language"] == "it") respond("", HttpStatusCode.InternalServerError)
                else respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }),
            "http://efa/", language = "it",
        )
        assertEquals(listOf("Meran, Rennweg 10"), client.places("rennweg 10").map { it.name })
    }
}
