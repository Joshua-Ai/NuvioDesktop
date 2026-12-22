package com.nuvio.app.features.player

import java.io.File

internal actual fun writeTemporaryHlsPlaylist(playlistText: String): String? = runCatching {
    val file = File.createTempFile("nuvio_player_quality_", ".m3u8")
    file.writeText(playlistText)
    file.deleteOnExit()
    // toURI gives a valid file: URL on Windows too (drive letter, backslashes).
    file.toURI().toASCIIString()
}.getOrNull()
