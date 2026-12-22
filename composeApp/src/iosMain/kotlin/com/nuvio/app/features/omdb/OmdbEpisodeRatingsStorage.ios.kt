package com.nuvio.app.features.omdb

import platform.Foundation.NSUserDefaults

internal actual object OmdbEpisodeRatingsStorage {
    private const val payloadKey = "omdb_episode_ratings_cache"

    actual fun loadPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(payloadKey)

    actual fun savePayload(payload: String) {
        NSUserDefaults.standardUserDefaults.setObject(payload, forKey = payloadKey)
    }
}
