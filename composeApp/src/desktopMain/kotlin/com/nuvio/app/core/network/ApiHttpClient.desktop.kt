package com.nuvio.app.core.network

import com.nuvio.app.features.settings.PerformanceSettingsRepository
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout

internal actual fun createApiHttpClient(): HttpClient = HttpClient(CIO) {
    followRedirects = false
    expectSuccess = false
    install(HttpTimeout) {
        requestTimeoutMillis = 30_000
        connectTimeoutMillis = 15_000
        socketTimeoutMillis = 30_000
    }
    // Performance mode (Surface Go 2 class): cap connection concurrency so
    // hydration bursts queue inside CIO instead of opening dozens of
    // simultaneous TLS handshakes that compete with the UI thread and
    // playback. Invisible apart from background work finishing a little
    // later. Read at client creation; clients built before a toggle keep
    // their caps until recreated (same caveat as the image loader).
    if (PerformanceSettingsRepository.isEnabled) {
        engine {
            maxConnectionsCount = 32
            // Ktor 3.4.1 CIOEngineConfig exposes endpoint as a plain
            // val (no endpoint {} builder); set the route cap on it.
            endpoint.maxConnectionsPerRoute = 6
        }
    }
}
