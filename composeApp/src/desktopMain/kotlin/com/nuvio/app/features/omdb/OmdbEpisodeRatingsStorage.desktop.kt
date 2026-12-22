package com.nuvio.app.features.omdb

import com.nuvio.app.core.storage.DesktopStorage

internal actual object OmdbEpisodeRatingsStorage {
    private const val payloadKey = "omdb_episode_ratings_cache"
    private val store = DesktopStorage.store("nuvio_omdb_episode_ratings")

    actual fun loadPayload(): String? = store.getString(payloadKey)

    actual fun savePayload(payload: String) {
        store.putString(payloadKey, payload)
    }
}
