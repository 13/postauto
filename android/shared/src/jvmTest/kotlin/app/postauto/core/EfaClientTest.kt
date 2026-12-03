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
        val p = asked.single()
        assertEquals("Meran Rennweg 10", p["name_sf"])
        assertEquals("any", p["type_sf"])
        assertEquals("0", p["anyObjFilter_sf"])
        assertEquals("WGS84[dd.ddddd]", p["coordOutputFormat"])
    }
}
