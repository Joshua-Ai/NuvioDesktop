package com.nuvio.app.features.profiles

import com.nuvio.app.core.storage.DesktopStorage
import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.core.ui.background.AppBackgroundRepository
import com.nuvio.app.features.plugins.PluginRepository
import com.nuvio.app.features.plugins.PluginStorage
import com.nuvio.app.features.trakt.TraktCommentsSettings
import com.nuvio.app.features.watchprogress.ContinueWatchingPreferencesRepository
import com.nuvio.app.features.cloud.WebDavRepository
import com.nuvio.app.features.cloud.WebDavStorage
import com.nuvio.app.features.debrid.DebridSettingsRepository
import com.nuvio.app.features.livetv.LiveTvRepository
import com.nuvio.app.features.livetv.LiveTvStorage
import com.nuvio.app.features.livetv.LiveTvXtreamSettings
import com.nuvio.app.features.streams.SmartStreamSettingsRepository
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Profile-switch isolation for the subsystems whose leaks were fixed in
 * ProfileRepository.selectProfile (swarm3/test-gaps.md #3): LiveTV
 * playlists/Xtream credentials, debrid API keys, smart-stream settings and
 * WebDAV connections must neither show under another profile nor be
 * written back under its scoped keys.
 *
 * Uses profile indexes far outside the real range (profiles are 1..N) and
 * restores the originally active profile afterwards; the desktopTest task
 * also redirects HOME to a temp profile, so no real app data is touched.
 */
class ProfileIsolationDesktopTest {

    private companion object {
        const val PROFILE_A = 9871
        const val PROFILE_B = 9872
    }

    /** (store name, base key) pairs seeded by this test, for cleanup. */
    private val seededKeys = listOf(
        "nuvio_smart_stream_settings" to "smart_stream_sort_filter_settings",
        "nuvio_debrid_settings" to "debrid_torbox_api_key",
        "nuvio_webdav" to "webdav_connections",
        "nuvio_live_tv" to "playlist_url",
        "nuvio_live_tv" to "xtream_settings",
    )

    private fun clearSeededKeys() {
        seededKeys.forEach { (storeName, baseKey) ->
            val store = DesktopStorage.secureStore(storeName)
            store.remove(ProfileScopedKey.of(baseKey, PROFILE_A))
            store.remove(ProfileScopedKey.of(baseKey, PROFILE_B))
        }
    }

    @Test
    fun switchingProfileReloadsLiveTvDebridSmartAndWebDavState() = runBlocking {
        val originalProfile = ProfileRepository.activeProfileId
        clearSeededKeys()
        try {
            // Seed profile A through the same storage the repositories read.
            ProfileRepository.switchToProfile(PROFILE_A)
            SmartStreamSettingsRepository.update { it.copy(autoPlay = true) }
            DebridSettingsRepository.setTorboxApiKey("profile-a-torbox-key")
            assertTrue(
                WebDavStorage.save(
                    """[{"id":"a1","name":"A NAS","url":"https://a.example/dav",""" +
                        """"username":"a-user","password":"a-pass"}]""",
                ),
            )
            LiveTvStorage.savePlaylistUrl("https://a.example/playlist.m3u")
            LiveTvStorage.saveXtreamSettings(
                LiveTvXtreamSettings(
                    serverUrl = "https://a.example",
                    username = "a-user",
                    password = "a-pass",
                ),
            )
            // Reload in-memory state from the seeded storage.
            SmartStreamSettingsRepository.onProfileChanged()
            DebridSettingsRepository.onProfileChanged()
            WebDavRepository.clearLocalState()
            LiveTvRepository.ensureLoaded()
            LiveTvRepository.onProfileChanged()

            assertTrue(SmartStreamSettingsRepository.state.value.autoPlay)
            assertEquals("profile-a-torbox-key", DebridSettingsRepository.snapshot().torboxApiKey)
            assertEquals(
                listOf("A NAS"),
                WebDavRepository.reload().map { it.name },
            )
            assertEquals(
                "a-user",
                LiveTvRepository.uiState.value.xtreamSettings.username,
            )

            // Switch to a fresh profile B: none of A's state may show.
            ProfileRepository.switchToProfile(PROFILE_B)
            assertEquals(PROFILE_B, ProfileRepository.activeProfileId)
            assertEquals(false, SmartStreamSettingsRepository.state.value.autoPlay)
            assertEquals("", DebridSettingsRepository.snapshot().torboxApiKey)
            assertEquals(emptyList(), WebDavRepository.reload())
            assertEquals("", LiveTvRepository.uiState.value.xtreamSettings.username)
            assertEquals("", LiveTvRepository.uiState.value.xtreamSettings.password)

            // Writes under B land in B's scoped keys only.
            SmartStreamSettingsRepository.update { it.copy(autoPlay = false, smartSorting = false) }
            DebridSettingsRepository.setTorboxApiKey("profile-b-torbox-key")

            // Back to A: A's state is intact, B's writes did not leak in.
            ProfileRepository.switchToProfile(PROFILE_A)
            assertTrue(SmartStreamSettingsRepository.state.value.autoPlay)
            assertTrue(SmartStreamSettingsRepository.state.value.smartSorting)
            assertEquals("profile-a-torbox-key", DebridSettingsRepository.snapshot().torboxApiKey)
            assertEquals(listOf("A NAS"), WebDavRepository.reload().map { it.name })
            assertEquals("a-pass", LiveTvRepository.uiState.value.xtreamSettings.password)

            // And B still holds only its own key.
            ProfileRepository.switchToProfile(PROFILE_B)
            assertEquals("profile-b-torbox-key", DebridSettingsRepository.snapshot().torboxApiKey)
            assertEquals(emptyList(), WebDavRepository.reload())
        } finally {
            runCatching { ProfileRepository.switchToProfile(originalProfile) }
            clearSeededKeys()
            // Re-read the restored profile's real state into the singletons.
            SmartStreamSettingsRepository.onProfileChanged()
            DebridSettingsRepository.onProfileChanged()
            WebDavRepository.clearLocalState()
            LiveTvRepository.onProfileChanged()
        }
    }

    /**
     * Profile-delete sweep (profiles-final2 C1): erasing a non-active
     * profile must remove its debrid/WebDAV credentials, plugin state/code,
     * app background, continue-watching preferences and trakt-comments flag
     * so a recreated profile reusing the index inherits none of them, while
     * the active profile's stored data stays untouched. Deleting the active
     * profile must also drop the in-memory settings state.
     */
    @Test
    fun deletingNonActiveProfileErasesItsStoredDataOnly() = runBlocking {
        val originalProfile = ProfileRepository.activeProfileId
        // (secure store, store name, base key) seeded for both profiles.
        val seeded = listOf(
            Triple(true, "nuvio_debrid_settings", "debrid_torbox_api_key"),
            Triple(true, "nuvio_debrid_settings", "debrid_enabled"),
            Triple(true, "nuvio_webdav", "webdav_connections"),
            Triple(false, "nuvio_app_background", "enhanced_local_app_background"),
            Triple(false, "nuvio_continue_watching_preferences", "continue_watching_preferences"),
            Triple(
                false,
                "nuvio_continue_watching_preferences",
                "continue_watching_card_display_payload",
            ),
            Triple(false, "nuvio_trakt_comments", "trakt_comments_enabled"),
        )
        fun storeOf(secure: Boolean, name: String) =
            if (secure) DesktopStorage.secureStore(name) else DesktopStorage.store(name)
        fun clearAll() {
            seeded.forEach { (secure, name, key) ->
                storeOf(secure, name).remove(ProfileScopedKey.of(key, PROFILE_A))
                storeOf(secure, name).remove(ProfileScopedKey.of(key, PROFILE_B))
            }
            PluginStorage.removeProfile(PROFILE_A)
            PluginStorage.removeProfile(PROFILE_B)
        }
        clearAll()
        try {
            ProfileRepository.switchToProfile(PROFILE_A)
            seeded.forEach { (secure, name, key) ->
                storeOf(secure, name)
                    .putString(ProfileScopedKey.of(key, PROFILE_A), "a-value")
                storeOf(secure, name)
                    .putString(ProfileScopedKey.of(key, PROFILE_B), "b-value")
            }
            PluginStorage.saveState(PROFILE_A, "a-plugins")
            PluginStorage.saveState(PROFILE_B, "b-plugins")
            assertTrue(
                PluginStorage.saveScraperCode(PROFILE_B, "scraper-b", "code-b", overwrite = true),
            )

            // Delete non-active B through the same hooks
            // ProfileRepository.removeLocalProfileData calls.
            DebridSettingsRepository.removeProfile(PROFILE_B)
            WebDavRepository.removeProfile(PROFILE_B)
            PluginRepository.removeProfile(PROFILE_B)
            AppBackgroundRepository.removeProfileData(PROFILE_B)
            ContinueWatchingPreferencesRepository.removeProfileData(PROFILE_B)
            TraktCommentsSettings.removeProfileData(PROFILE_B)

            seeded.forEach { (secure, name, key) ->
                assertNull(
                    storeOf(secure, name).getString(ProfileScopedKey.of(key, PROFILE_B)),
                    "$name/$key for deleted profile must be erased",
                )
                assertEquals(
                    "a-value",
                    storeOf(secure, name).getString(ProfileScopedKey.of(key, PROFILE_A)),
                    "$name/$key for active profile must survive",
                )
            }
            assertNull(PluginStorage.loadState(PROFILE_B))
            assertNull(PluginStorage.loadScraperCode(PROFILE_B, "scraper-b"))
            assertEquals("a-plugins", PluginStorage.loadState(PROFILE_A))

            // Deleting the active profile drops in-memory settings too.
            TraktCommentsSettings.setEnabled(false)
            ContinueWatchingPreferencesRepository.setVisible(false)
            AppBackgroundRepository.setGlassEnabled(true)
            assertEquals(false, TraktCommentsSettings.enabled.value)
            assertEquals(false, ContinueWatchingPreferencesRepository.uiState.value.isVisible)
            assertTrue(AppBackgroundRepository.config.value.glassEnabled)

            TraktCommentsSettings.removeProfileData(PROFILE_A)
            ContinueWatchingPreferencesRepository.removeProfileData(PROFILE_A)
            AppBackgroundRepository.removeProfileData(PROFILE_A)

            assertEquals(true, TraktCommentsSettings.enabled.value)
            assertEquals(true, ContinueWatchingPreferencesRepository.uiState.value.isVisible)
            assertEquals(false, AppBackgroundRepository.config.value.glassEnabled)
        } finally {
            runCatching { ProfileRepository.switchToProfile(originalProfile) }
            clearAll()
            DebridSettingsRepository.onProfileChanged()
            WebDavRepository.clearLocalState()
            TraktCommentsSettings.onProfileChanged()
            ContinueWatchingPreferencesRepository.onProfileChanged()
            AppBackgroundRepository.onProfileChanged()
        }
    }

    @Test
    fun profileScopedKeysDifferPerProfile() {
        assertEquals("some_key_1", ProfileScopedKey.of("some_key", 1))
        assertEquals("some_key_2", ProfileScopedKey.of("some_key", 2))
    }
}
