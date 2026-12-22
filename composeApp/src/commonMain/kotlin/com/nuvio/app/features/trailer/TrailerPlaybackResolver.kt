package com.nuvio.app.features.trailer

expect object TrailerPlaybackResolver {
    /**
     * [maxHeight] caps the selected video stream height (ambient trailers
     * in performance mode: 720p hero / 480p hover, hardware-decodable
     * codecs preferred). Null selects the best available stream.
     */
    suspend fun resolveFromYouTubeUrl(
        youtubeUrl: String,
        maxHeight: Int? = null,
    ): TrailerPlaybackSource?

    /** One URL with video and audio together, for playing a YouTube video as a stream. */
    suspend fun resolveSingleUrlFromYouTubeUrl(youtubeUrl: String): String?
}
