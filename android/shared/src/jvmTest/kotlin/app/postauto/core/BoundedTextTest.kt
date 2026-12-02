package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds
import kotlinx.io.IOException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BoundedTextTest {
    private fun client(body: ByteArray, withLength: Boolean) = HttpClient(MockEngine {
        respond(body, HttpStatusCode.OK, if (withLength) headersOf(HttpHeaders.ContentLength, body.size.toString()) else headersOf())
    })

    private suspend fun text(body: ByteArray, withLength: Boolean) =
        client(body, withLength).get("http://x/").boundedText()

    @Test fun oneByteOverTheCapIsRefused() = runBlocking {
        val body = ByteArray((MAX_BODY_BYTES + 1).toInt()) { 'a'.code.toByte() }
        for (withLength in listOf(true, false)) {
            val e = assertThrows<IOException> { text(body, withLength) }
            assertEquals("response too large", e.message, "withLength=$withLength")
        }
    }

    @Test fun bodyOfExactlyTheCapIsReturnedIntact() = runBlocking {
        val s = "ä".repeat((MAX_BODY_BYTES / 2).toInt()) // 2 bytes each
        val bytes = s.encodeToByteArray()
        assertEquals(MAX_BODY_BYTES, bytes.size.toLong())
        for (withLength in listOf(true, false)) assertEquals(s, text(bytes, withLength), "withLength=$withLength")
    }

    /**
     * A 64 MB body, of which a streamed read takes only the cap before giving up. A client that saves the whole body
     * first (ktor's default for get()) drains all of it into memory before boundedText() ever runs.
     */
    private class Huge {
        @Volatile var sent = 0L
        var writer: kotlinx.coroutines.Job? = null
        val client = HttpClient(MockEngine {
            val ch = ByteChannel()
            writer = GlobalScope.launch {
                val chunk = ByteArray(64 * 1024) { 'a'.code.toByte() }
                runCatching { while (sent < 64L * 1024 * 1024) { ch.writeFully(chunk); ch.flush(); sent += chunk.size } }
                ch.close()
            }
            respond(ch, HttpStatusCode.OK, headersOf())
        })

        suspend fun assertBounded(call: suspend (HttpClient) -> Unit) {
            val e = withTimeout(20.seconds) { assertThrows<IOException> { call(client) } }
            assertEquals("response too large", e.message)
            withTimeout(20.seconds) { writer!!.join() }
            assertTrue(sent < 2 * MAX_BODY_BYTES, "read $sent bytes for a cap of $MAX_BODY_BYTES")
        }
    }

    @Test fun realtimeClientStopsReadingAtTheCap() = runBlocking {
        Huge().assertBounded { RealtimeClient(it, "http://x/").alertsRaw() }
    }

    @Test fun efaClientStopsReadingAtTheCap() = runBlocking {
        Huge().assertBounded { EfaClient(it, "http://x/").departures("1", null) }
    }
}
