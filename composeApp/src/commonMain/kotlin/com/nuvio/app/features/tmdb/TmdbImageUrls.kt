package com.nuvio.app.features.tmdb

import com.nuvio.app.features.settings.PerformanceSettingsRepository

private const val TMDB_W1280_IMAGE_PREFIX = "https://image.tmdb.org/t/p/w1280/"
private const val TMDB_ORIGINAL_IMAGE_PREFIX = "https://image.tmdb.org/t/p/original/"

/**
 * Upgrades a w1280 TMDB backdrop to the original size. In performance mode
 * (low-end devices) the upgrade is skipped and originals are capped at
 * w1280 instead: an original backdrop can be 3840x2160 (~33 MB decoded,
 * the real Surface Go 2 cost), while w1280 is 1280x720 (~3.7 MB, decoded
 * once and cached) and still looks sharp full-width under the hero
 * gradients. Capping further to w780 visibly softened the hero for a
 * negligible saving, so it is deliberately not done. The stored URLs and
 * user preferences are untouched; this only rewrites at load time.
 */
internal fun originalTmdbImageUrl(
    imageUrl: String?,
    performanceModeEnabled: Boolean = PerformanceSettingsRepository.isEnabled,
    viewportWidthPx: Float? = null,
): String? {
    if (imageUrl == null) return null
    // A viewport no wider than the 2048px decode ceiling cannot show the
    // extra pixels an original carries, so skip the upgrade: same picture,
    // less bandwidth and a smaller decode. (An already-original URL is left
    // alone; the decode cap bounds its memory, and downgrading it to w1280
    // would soften a 1920px-wide panel.)
    if (viewportWidthPx != null && viewportWidthPx <= 2048f && !performanceModeEnabled) {
        return imageUrl
    }
    if (performanceModeEnabled) {
        return if (imageUrl.startsWith(TMDB_ORIGINAL_IMAGE_PREFIX)) {
            TMDB_W1280_IMAGE_PREFIX + imageUrl.removePrefix(TMDB_ORIGINAL_IMAGE_PREFIX)
        } else {
            imageUrl
        }
    }
    if (!imageUrl.startsWith(TMDB_W1280_IMAGE_PREFIX)) return imageUrl
    return TMDB_ORIGINAL_IMAGE_PREFIX + imageUrl.removePrefix(TMDB_W1280_IMAGE_PREFIX)
}
