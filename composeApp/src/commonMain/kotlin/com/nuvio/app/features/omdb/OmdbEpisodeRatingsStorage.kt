package com.nuvio.app.features.omdb

/**
 * Disk cache for fetched OMDb season ratings (public rating data only,
 * no credential). Not profile-scoped: ratings are the same for every
 * profile, and sharing the cache avoids repeat fetches on low-end
 * hardware. See [OmdbEpisodeRatingsService] for TTL / size caps.
 */
internal expect object OmdbEpisodeRatingsStorage {
    fun loadPayload(): String?
    fun savePayload(payload: String)
}
