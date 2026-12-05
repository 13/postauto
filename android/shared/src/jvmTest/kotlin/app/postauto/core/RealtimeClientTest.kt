package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.io.IOException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The conditional GET of [RealtimeClient]: an unchanged feed costs a 304 and no body. */
class RealtimeClientTest {
    private val fixture = RealtimeClientTest::class.java.getResource("/gtfsrt/vehicle-positions.json")!!.readText()

    /** One scripted answer per request, in order; the engine records what the client sent. */
    private class Script(private vararg val answers: Pair<HttpStatusCode, Pair<String?, String>>) {
        val ifNoneMatch = mutableListOf<String?>()
        val client = HttpClient(MockEngine { req ->
            ifNoneMatch += req.headers[HttpHeaders.IfNoneMatch]
            val (status, etagAndBody) = answers[ifNoneMatch.size - 1]
            val (etag, body) = etagAndBody
            respond(body, status, if (etag != null) headersOf(HttpHeaders.ETag, etag) else headersOf())
        })
    }

    @Test fun secondFetchSendsIfNoneMatchAndReusesFeedOn304() = runBlocking {
        val s = Script(HttpStatusCode.OK to ("W/\"a\"" to fixture), HttpStatusCode.NotModified to (null to ""))
        val c = RealtimeClient(s.client, "http://x/")
        val first = c.vehicles()
        val second = c.vehicles()
        assertEquals(listOf(null, "W/\"a\""), s.ifNoneMatch)
        assertEquals(first.items, second.items)
        assertEquals(5, second.items.size)
    }

    @Test fun newEtagReplacesCachedFeed() = runBlocking {
        val other = fixture.replace("\"5339\"", "\"9999\"")
        val s = Script(
            HttpStatusCode.OK to ("W/\"a\"" to fixture),
            HttpStatusCode.OK to ("W/\"b\"" to other),
            HttpStatusCode.NotModified to (null to ""),
        )
        val c = RealtimeClient(s.client, "http://x/")
        val first = c.vehicles()
        val second = c.vehicles()
        val third = c.vehicles()
        assertEquals(listOf(null, "W/\"a\"", "W/\"b\""), s.ifNoneMatch)
        assertEquals(second.items, third.items)
        assert(first.items != second.items) { "the fixture edit must change the parsed feed" }
    }

    @Test fun responseWithoutEtagClearsTheEntry() = runBlocking {
        val s = Script(
            HttpStatusCode.OK to ("W/\"a\"" to fixture),
            HttpStatusCode.OK to (null to fixture),
            HttpStatusCode.OK to (null to fixture),
        )
        val c = RealtimeClient(s.client, "http://x/")
        repeat(3) { c.vehicles() }
        assertEquals(listOf(null, "W/\"a\"", null), s.ifNoneMatch)
    }

    @Test fun notModifiedWithoutCacheIsAnError() {
        val s = Script(HttpStatusCode.NotModified to (null to ""))
        assertThrows<IOException> { runBlocking { RealtimeClient(s.client, "http://x/").vehicles() } }
    }

    @Test fun otherStatusStillFails() {
        val s = Script(HttpStatusCode.InternalServerError to (null to "boom"))
        assertThrows<IOException> { runBlocking { RealtimeClient(s.client, "http://x/").tripUpdates() } }
    }

    @Test fun feedsAreCachedSeparately() = runBlocking {
        val alerts = RealtimeClientTest::class.java.getResource("/gtfsrt/service-alerts.json")!!.readText()
        val s = Script(
            HttpStatusCode.OK to ("W/\"v\"" to fixture),
            HttpStatusCode.OK to ("W/\"s\"" to alerts),
            HttpStatusCode.NotModified to (null to ""),
        )
        val c = RealtimeClient(s.client, "http://x/")
        c.vehicles()
        assertNull(s.ifNoneMatch[0])
        c.alertsRaw()
        assertNull(s.ifNoneMatch[1]) // the vehicles ETag is not sent for alerts
        assertEquals(alerts, c.alertsRaw())
    }
}
