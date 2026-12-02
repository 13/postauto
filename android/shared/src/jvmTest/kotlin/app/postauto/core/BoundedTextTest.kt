package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.io.IOException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.test.assertEquals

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
}
