package com.nuvio.app.features.notifications

/** Local ISO date for an epoch-ms instant, for inferring follow dates. */
internal expect object EpisodeReleaseNotificationsClock {
    fun isoDateFromEpochMs(epochMs: Long): String
}
