package app.postauto.core

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.java.Java

actual fun httpEngineClient(config: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(Java, config)
