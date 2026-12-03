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
}
