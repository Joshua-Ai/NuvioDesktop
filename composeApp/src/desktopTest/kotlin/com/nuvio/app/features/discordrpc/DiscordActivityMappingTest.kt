package com.nuvio.app.features.discordrpc

import com.nuvio.app.core.ui.PresenceSnapshot
import com.nuvio.app.features.settings.DiscordActivityType
import com.nuvio.app.features.settings.DiscordRichPresenceSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiscordActivityMappingTest {
    @Test
    fun textFieldsStayWithinDiscordLimits() {
        assertEquals(128, "x".repeat(300).toDiscordActivityText()?.length)
        assertEquals(2, "x".toDiscordActivityText()?.length)
        assertNull("   ".toDiscordActivityText())
        assertEquals("Dune", " Dune ".toDiscordActivityText())
    }

    @Test
    fun truncationNeverSplitsASurrogatePair() {
        val split = ("x".repeat(126) + "\uD83D\uDE00B").toDiscordActivityText()
        assertEquals("x".repeat(126) + "…", split)
        val kept = ("x".repeat(125) + "\uD83D\uDE00" + "y".repeat(10)).toDiscordActivityText()
        assertEquals("x".repeat(125) + "\uD83D\uDE00…", kept)
        assertEquals(128, kept?.length)
    }

    @Test
    fun onlyShortHttpImagesAreSent() {
        assertEquals("https://img.example/p.jpg", "https://img.example/p.jpg".toDiscordActivityImage())
        val longestAccepted = "https://img.example/" + "a".repeat(300 - "https://img.example/".length)
        assertEquals(longestAccepted, longestAccepted.toDiscordActivityImage())
        assertNull((longestAccepted + "a").toDiscordActivityImage())
        assertNull("data:image/png;base64,AAAA".toDiscordActivityImage())
        assertNull(null.toDiscordActivityImage())
    }

    @Test
    fun playerActivityWithLongMetadataIsClamped() {
        val activity = PresenceSnapshot.Player(
            title = "T".repeat(200),
            episodeLabel = "S1E2 - " + "E".repeat(200),
            posterUrl = "https://img.example/" + "a".repeat(300),
            isPlaying = true,
            positionMs = 10_000L,
            durationMs = 60_000L,
        ).toDiscordActivity()
        assertEquals(128, activity.details?.length)
        assertTrue((activity.state?.length ?: 0) <= 128)
        assertNull(activity.assets?.largeImage)
        assertNotNull(activity.timestamps)
    }

    @Test
    fun pausedSuffixSurvivesALongEpisodeLabel() {
        val playing = PresenceSnapshot.Player(
            title = "Dune",
            episodeLabel = "S1E2 - " + "E".repeat(200),
            posterUrl = null,
            isPlaying = true,
            positionMs = 0L,
            durationMs = 60_000L,
        )
        val playingState = playing.toDiscordActivity().state
        // Default showPlaybackState = true is the case that must say Paused
        // (was inverted: the suffix only appeared with the toggle off).
        val pausedState = playing.copy(isPlaying = false).toDiscordActivity().state
        assertNotNull(pausedState)
        assertTrue(pausedState.endsWith("… • Paused"))
        assertTrue(pausedState.length <= 128)
        assertFalse(playingState.orEmpty().endsWith("Paused"))
        assertEquals("S1, E2 • Paused", playing.copy(episodeLabel = "S1E2", isPlaying = false).toDiscordActivity().state)
        assertEquals("Paused", playing.copy(episodeLabel = null, isPlaying = false).toDiscordActivity().state)
        val noPlaybackState = DiscordRichPresenceSettings(showPlaybackState = false)
        assertEquals("S1, E2", playing.copy(episodeLabel = "S1E2", isPlaying = false).toDiscordActivity(noPlaybackState).state)
        assertNull(playing.copy(episodeLabel = null, isPlaying = false).toDiscordActivity(noPlaybackState).state)
    }

    @Test
    fun displaySettingsGateActivityFields() {
        val player = PresenceSnapshot.Player(
            title = "Dune",
            episodeLabel = "S1E2",
            posterUrl = "https://img.example/p.jpg",
            isPlaying = true,
            positionMs = 0L,
            durationMs = 60_000L,
            imdbId = "tt1160419",
        )
        val defaults = player.toDiscordActivity()
        assertEquals(DiscordActivityType.Watching.value, defaults.type)
        assertEquals("Dune", defaults.name)
        assertEquals("https://img.example/p.jpg", defaults.assets?.largeImage)
        // No small_text without a small_image asset (hover text for nothing).
        assertNull(defaults.assets?.smallText)
        assertNull(defaults.assets?.smallImage)
        assertNotNull(defaults.timestamps)
        assertEquals("https://www.imdb.com/title/tt1160419/", defaults.buttons?.single()?.url)

        val noPoster = player.toDiscordActivity(DiscordRichPresenceSettings(showPoster = false))
        assertNull(noPoster.assets)

        val minimal = player.toDiscordActivity(
            DiscordRichPresenceSettings(
                activityType = DiscordActivityType.Playing.value,
                showTitleAsName = false,
                showPoster = false,
                showPlaybackState = false,
                showTimestamps = false,
                showImdbButton = false,
            ),
        )
        assertEquals(DiscordActivityType.Playing.value, minimal.type)
        assertNull(minimal.name)
        assertNull(minimal.assets)
        assertNull(minimal.timestamps)
        assertNull(minimal.buttons)
    }
}
