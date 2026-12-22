package com.nuvio.app.features.player

import com.nuvio.app.features.streams.StreamSubtitle
import com.nuvio.app.isDesktop

internal fun String.isLocalSubtitleUri(): Boolean {
    val trimmed = trim()
    val scheme = trimmed.substringBefore(':', missingDelimiterValue = "")
        .lowercase()
    return when {
        scheme == "file" || scheme == "content" || scheme == "android.resource" -> true
        ':' !in trimmed && trimmed.startsWith("/") -> true
        // Windows drive / UNC paths have no URI scheme ("C:\\subs\\en.srt"
        // parses as scheme "c"); they are local files, not remote URLs.
        trimmed.length >= 3 && trimmed[0].isLetter() && trimmed[1] == ':' &&
            (trimmed[2] == '\\' || trimmed[2] == '/') -> true
        trimmed.startsWith("\\\\") -> true
        else -> false
    }
}

internal fun StreamSubtitle.toAddonSubtitle(): AddonSubtitle = AddonSubtitle(
    id = url,
    url = url,
    language = language,
    display = name?.takeIf { it.isNotBlank() } ?: language,
    addonName = name,
)

internal fun mergeStreamAndAddonSubtitles(
    addonSubtitles: List<AddonSubtitle>,
    streamSubtitles: List<StreamSubtitle>,
    // Android/iOS load local (downloaded) subtitles as native player tracks
    // via externalSubtitles, so pooling them here would duplicate them.
    // Desktop mpv only ever receives externalSubtitles as a headers lookup,
    // so without pooling, downloaded/local subtitles were neither listed
    // nor auto-selectable there (subtitles-final C1).
    includeLocalSubtitles: Boolean = isDesktop,
): List<AddonSubtitle> {
    val pooledStreamSubtitles = if (includeLocalSubtitles) {
        streamSubtitles
    } else {
        streamSubtitles.filterNot { it.url.isLocalSubtitleUri() }
    }
    if (pooledStreamSubtitles.isEmpty()) return addonSubtitles
    return (pooledStreamSubtitles.map { it.toAddonSubtitle() } + addonSubtitles)
        .distinctBy { "${it.id}|${it.url}" }
}
