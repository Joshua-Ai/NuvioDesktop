package com.nuvio.app.features.whatsnew

/**
 * What's New models, ported from NuvioMobile-Enhanced and adapted to
 * Desktop releases.
 *
 * The release history shown here always comes from the running build's
 * own update source (`AppUpdaterPlatform.releaseSource` — on desktop
 * that is NuvioMedia/NuvioDesktop, never the Enhanced fork's repo), and
 * the "current version" is `AppUpdaterPlatform.currentVersionName`
 * (the desktop version name on desktop builds).
 */
internal enum class WhatsNewNoteCategory {
    FEATURES,
    FIXES,
    PERFORMANCE,
    LOCALIZATION,
    OTHER,
}

internal data class WhatsNewNote(
    val category: WhatsNewNoteCategory,
    /**
     * Contribution wording from the GitHub release body, excluding the
     * author credit and, for Desktop's generated notes, the leading
     * short commit hash (see `WhatsNewSnapshotBuilder.cleanReleaseNotes`).
     */
    val text: String,
    /** GitHub login explicitly credited on the release-body line, when present. */
    val authorLogin: String?,
)

internal data class WhatsNewRelease(
    /** Normalized version (no leading `v`), e.g. `1.4.0` or `1.4.0-beta.2`. */
    val version: String,
    val title: String,
    val notes: List<WhatsNewNote>,
    val publishedAt: String?,
    val releaseUrl: String?,
    /** True for GitHub prereleases / prerelease versions (Desktop ships betas this way). */
    val isPrerelease: Boolean = false,
)

internal data class WhatsNewSnapshot(
    /** Eligible releases, newest first, deduplicated by version. */
    val releases: List<WhatsNewRelease>,
    val currentVersion: String,
    /** Releases newer than [currentVersion]; only meaningful when [hasCompleteSinceVersion]. */
    val sinceYourVersion: List<WhatsNewRelease>,
    val hasCompleteSinceVersion: Boolean,
) {
    /** The release matching the running build, when it is in the loaded history. */
    val currentRelease: WhatsNewRelease?
        get() = releases.firstOrNull { it.version == currentVersion }
}

internal data class WhatsNewContent(
    val snapshot: WhatsNewSnapshot,
    val fromCache: Boolean,
    val isStale: Boolean,
    val fetchedAtMillis: Long,
)
