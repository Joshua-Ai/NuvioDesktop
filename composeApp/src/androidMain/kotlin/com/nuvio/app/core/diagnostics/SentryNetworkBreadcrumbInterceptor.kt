package com.nuvio.app.core.diagnostics

import com.nuvio.app.features.player.PlayerSettingsRepository
import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryLevel
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

class SentryNetworkBreadcrumbInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        // Private viewing (sentry-final C3): no http breadcrumb trail of
        // addon/player/subtitle hosts may be recorded, let alone ride
        // along with a later crash report. Read the published state only;
        // never trigger a settings load on a network thread.
        if (!Sentry.isEnabled() ||
            PlayerSettingsRepository.uiState.value.privateViewingEnabled
        ) {
            return chain.proceed(request)
        }

        val startedAtNs = System.nanoTime()
        try {
            val response = chain.proceed(request)
            record(
                url = request.url,
                method = request.method,
                statusCode = response.code,
                elapsedMs = elapsedMs(startedAtNs),
                error = null,
            )
            return response
        } catch (error: IOException) {
            record(
                url = request.url,
                method = request.method,
                statusCode = null,
                elapsedMs = elapsedMs(startedAtNs),
                error = error,
            )
            throw error
        } catch (error: RuntimeException) {
            record(
                url = request.url,
                method = request.method,
                statusCode = null,
                elapsedMs = elapsedMs(startedAtNs),
                error = error,
            )
            throw error
        }
    }

    private fun record(
        url: HttpUrl,
        method: String,
        statusCode: Int?,
        elapsedMs: Long,
        error: Throwable?,
    ) {
        // Re-check at record time: private viewing may have been enabled
        // while this request was in flight.
        if (PlayerSettingsRepository.uiState.value.privateViewingEnabled) return
        val breadcrumb = if (statusCode == null) {
            Breadcrumb.http(scrubbedUrl(url), method)
        } else {
            Breadcrumb.http(scrubbedUrl(url), method, statusCode)
        }
        breadcrumb.setCategory("http.client")
        breadcrumb.setLevel(levelFor(statusCode, error))
        breadcrumb.setData("host", url.host)
        // No path: addon/debrid/stream URLs carry config tokens and API keys
        // in path segments (swarm3/sentry.md C1). Host + method + status is
        // enough to tell which service failed.
        breadcrumb.setData("elapsed_ms", elapsedMs)
        if (error != null) {
            breadcrumb.setData("error_type", error.javaClass.name)
            error.message?.let {
                breadcrumb.setData(
                    "error_message",
                    SentryEventSanitizer.scrubText(it.take(240)).orEmpty(),
                )
            }
        }
        Sentry.addBreadcrumb(breadcrumb)
    }

    private fun levelFor(statusCode: Int?, error: Throwable?): SentryLevel {
        if (error != null) return SentryLevel.ERROR
        val code = statusCode ?: return SentryLevel.INFO
        return when {
            code >= 500 -> SentryLevel.ERROR
            code >= 400 -> SentryLevel.WARNING
            else -> SentryLevel.INFO
        }
    }

    // Scheme + host only. The previous version stripped query/fragment but
    // kept userinfo (user:pass@) and the full path, which is exactly where
    // addon config tokens and debrid keys live.
    private fun scrubbedUrl(url: HttpUrl): String =
        "${url.scheme}://${url.host}/[redacted]"

    private fun elapsedMs(startedAtNs: Long): Long =
        (System.nanoTime() - startedAtNs) / 1_000_000L
}
