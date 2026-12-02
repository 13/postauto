package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.readRemaining
import kotlinx.io.IOException
import kotlinx.io.readByteArray

const val USER_AGENT = "postauto/0.3"

/** Platform engine (OkHttp on Android, Java on desktop, Darwin on iOS). */
expect fun httpEngineClient(config: io.ktor.client.HttpClientConfig<*>.() -> Unit): HttpClient

/** One client for the app: 8 s to connect and between bytes, 20 s per request (the timetable download overrides it). */
val sharedHttpClient: HttpClient by lazy {
    httpEngineClient {
        install(UserAgent) { agent = USER_AGENT }
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 8_000
            socketTimeoutMillis = 8_000
        }
        expectSuccess = false
    }
}

/** Largest response body read into memory; the realtime and EFA answers are far below this. */
const val MAX_BODY_BYTES = 8L * 1024 * 1024

/**
 * The body as UTF-8 text; a body over [MAX_BODY_BYTES] is refused before or while it is read. This bounds memory
 * only on a streamed response (inside `prepareGet(…).execute { }`): a plain `get()` has already saved the whole body.
 */
suspend fun HttpResponse.boundedText(): String {
    val declared = contentLength()
    if (declared != null && declared > MAX_BODY_BYTES) throw IOException("response too large")
    val bytes = bodyAsChannel().readRemaining(MAX_BODY_BYTES + 1).readByteArray()
    if (bytes.size > MAX_BODY_BYTES) throw IOException("response too large")
    return bytes.decodeToString()
}
