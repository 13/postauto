package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent

const val USER_AGENT = "postauto/0.3"

/** Platform engine (OkHttp on Android, Java on desktop, Darwin on iOS). */
expect fun httpEngineClient(config: io.ktor.client.HttpClientConfig<*>.() -> Unit): HttpClient

/** One client for the app: 8 s to connect and between bytes, like the former HttpURLConnection setup. */
val sharedHttpClient: HttpClient by lazy {
    httpEngineClient {
        install(UserAgent) { agent = USER_AGENT }
        install(HttpTimeout) {
            connectTimeoutMillis = 8_000
            socketTimeoutMillis = 8_000
        }
        expectSuccess = false
    }
}
