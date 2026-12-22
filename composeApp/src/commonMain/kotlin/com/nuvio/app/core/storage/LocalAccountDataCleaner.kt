package com.nuvio.app.core.storage

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.sync.SyncManager
import com.nuvio.app.core.sync.ProfileSettingsSync
import com.nuvio.app.core.tracking.ensureTrackingProvidersRegistered
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.catalog.CatalogRepository
import com.nuvio.app.features.cloud.CloudLibraryRepository
import com.nuvio.app.features.cloud.WebDavRepository
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.livetv.LiveTvRepository
import com.nuvio.app.features.ratings.UserRatingsRepository
import com.nuvio.app.features.collection.CollectionMobileSettingsRepository
import com.nuvio.app.features.collection.CollectionRepository
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.downloads.BatchDownloadCoordinator
import com.nuvio.app.features.downloads.BatchDownloadQueuer
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.SmartDownloadsManager
import com.nuvio.app.features.details.MetaScreenSettingsRepository
import com.nuvio.app.features.home.HomeCatalogSettingsRepository
import com.nuvio.app.features.home.HomeRepository
import com.nuvio.app.features.calendar.CalendarRepository
import com.nuvio.app.features.library.LibraryRepository
import com.nuvio.app.features.membership.MemberAccessRepository
import com.nuvio.app.features.library.LibraryDisplaySettingsRepository
import com.nuvio.app.features.notifications.EpisodeReleaseNotificationsRepository
import com.nuvio.app.features.player.ParentalGuideRepository
import com.nuvio.app.features.player.PlayerLaunchStore
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.player.SubtitleRepository
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.profiles.MAX_PROFILES
import com.nuvio.app.features.search.SearchRepository
import com.nuvio.app.features.servers.ServerRepository
import com.nuvio.app.core.diagnostics.SentryAccountState
import com.nuvio.app.features.settings.SentrySettingsRepository
import com.nuvio.app.features.settings.SettingsConfigTransfer
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.features.streams.StreamContextStore
import com.nuvio.app.features.streams.PinnedStreamSourcesRepository
import com.nuvio.app.features.streams.SmartStreamSettingsRepository
import com.nuvio.app.features.streams.StreamBadgeSettingsRepository
import com.nuvio.app.features.streams.StreamLaunchStore
import com.nuvio.app.features.streams.StreamsRepository
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.trakt.TraktCommentsSettings
import com.nuvio.app.core.poster.CustomPosterUrlRepository
import com.nuvio.app.core.ui.CardDepthStyleRepository
import com.nuvio.app.core.ui.background.AppBackgroundRepository
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.watchprogress.ContinueWatchingEnrichmentCache
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.WatchProgressSourceCoordinator
import com.nuvio.app.features.watched.WatchedRepository

internal object LocalAccountDataCleaner {
    fun wipe() {
        // Downloads first, before the platform storage wipe below: batch/
        // smart plans must not stay live in memory for the next account,
        // and in-flight transfers must be cancelled before their records/
        // files are deleted or they write back into the wiped tree
        // (swarm3 C3; Enhanced ordering).
        BatchDownloadCoordinator.clearLocalState()
        BatchDownloadQueuer.clearLocalState()
        SmartDownloadsManager.clearLocalState()
        DownloadsRepository.clearLocalState()
        ensureTrackingProvidersRegistered()
        TrackingProviderRegistry.removeStoredProfiles(1..MAX_PROFILES)
        SyncManager.cancelAccountSync()
        WatchProgressSourceCoordinator.clearLocalState()
        ProfileSettingsSync.clearAccountState()
        ContinueWatchingEnrichmentCache.clearLocalState()
        WatchProgressRepository.clearLocalState()
        WatchedRepository.clearLocalState()
        LibraryRepository.runAccountStorageWipe {
            wipePlatformStorage()
        }

        ProfileRepository.clearInMemory()
        MemberAccessRepository.clearLocalState()
        AddonRepository.clearLocalState()
        ServerRepository.clearLocalState()
        if (AppFeaturePolicy.pluginsEnabled) {
            PluginRepository.clearLocalState()
        }
        HomeRepository.clear()
        HomeCatalogSettingsRepository.clearLocalState()
        MetaScreenSettingsRepository.clearLocalState()
        com.nuvio.app.features.shuffle.EpisodeShuffleRepository.clearLocalState()
        LibraryRepository.clearLocalState()
        LibraryDisplaySettingsRepository.clearLocalState()
        ContinueWatchingPreferencesRepository.clearLocalState()
        EpisodeReleaseNotificationsRepository.clearLocalState()
        CalendarRepository.clearLocalState()
        CollectionMobileSettingsRepository.clearLocalState()
        CollectionRepository.clearLocalState()
        ThemeSettingsRepository.clearLocalState()
        // Pre-import undo snapshot is the wiped account's settings in
        // memory; it must not survive into the next account (backup C2).
        SettingsConfigTransfer.clearUndoSnapshot()
        PosterCardStyleRepository.clearLocalState()
        CardDepthStyleRepository.clearLocalState()
        CustomPosterUrlRepository.clearLocalState()
        AppBackgroundRepository.clearLocalState()
        TrackingProviderRegistry.clearLocalState()
        TrackingSettingsRepository.clearLocalState()
        TraktCommentsSettings.clearLocalState()
        PlayerSettingsRepository.clearLocalState()
        StreamBadgeSettingsRepository.clearLocalState()
        PinnedStreamSourcesRepository.clearLocalState()
        SmartStreamSettingsRepository.clearLocalState()
        // New-feature singletons + AppFileCache (LiveTV channels/EPG with
        // credential-bearing URLs, cloud items) live outside the platform
        // storage wipe; clear them explicitly or the next account inherits
        // the signed-out account's playlists/credentials/API keys.
        LiveTvRepository.clearLocalState()
        com.nuvio.app.features.omdb.OmdbSettingsRepository.clearLocalState()
        CloudLibraryRepository.clearLocalState()
        DebridSettingsRepository.clearLocalState()
        WebDavRepository.clearLocalState()
        UserRatingsRepository.clearLocalState()
        P2pSettingsRepository.clearLocalState()
        UsenetRepository.clearLocalState()
        CatalogRepository.clear()
        StreamsRepository.clear()
        MetaDetailsRepository.clear()
        SearchRepository.reset()
        SubtitleRepository.clear()
        ParentalGuideRepository.clear()
        PlayerLaunchStore.clear()
        StreamLaunchStore.clear()
        StreamContextStore.clear()
        // Whole file cache last, after every singleton above has cleared:
        // home snapshots, LiveTV/cloud payloads and other account-derived
        // files live there, outside the platform storage wipe (swarm3 C3).
        AppFileCache.clear()
        // Sentry scope/breadcrumbs/queued envelopes are the signed-out
        // account's (sentry-final C2); clear after the platform wipe so
        // nothing recorded during the wipe survives either, then re-derive
        // the enabled state from the surviving tombstone/store.
        SentryAccountState.clearForAccountChange()
        SentrySettingsRepository.reloadAfterAccountWipe()
    }

    internal fun wipePlatformStorage(wipeStorage: () -> Unit = PlatformLocalAccountDataCleaner::wipe) {
        try {
            wipeStorage()
        } finally {
            ContinueWatchingEnrichmentCache.clearLocalState()
        }
    }
}

internal expect object PlatformLocalAccountDataCleaner {
    fun wipe()
}
