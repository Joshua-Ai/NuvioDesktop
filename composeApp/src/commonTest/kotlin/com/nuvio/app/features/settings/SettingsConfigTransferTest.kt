package com.nuvio.app.features.settings

import com.nuvio.app.features.cloud.CloudTitleMeta
import com.nuvio.app.features.shuffle.EpisodeShuffleSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings config export/import ported from NuvioMobile-Enhanced (which has
 * no test for it). Only the pure [SettingsConfigTransfer.parse] gate is
 * covered here: export/import touch every settings repository and storage.
 * The critical property is that credentials can never ride in on import,
 * even from an Enhanced "include sensitive info" file.
 */
class SettingsConfigTransferTest {

    private fun config(settingsJson: String, format: String = "nuvio_settings_config", version: Int = 1): String =
        """{"format":"$format","version":$version,"settings":$settingsJson}"""

    @Test
    fun `valid config parses and keeps ordinary settings`() {
        val parsed = SettingsConfigTransfer.parse(
            config("""{"general":{"dns_provider":"cloudflare","search_history_enabled":true}}"""),
        )
        assertNotNull(parsed)
        val general = parsed.settings["general"] as JsonObject
        assertEquals(JsonPrimitive("cloudflare"), general["dns_provider"])
        assertEquals(JsonPrimitive(true), general["search_history_enabled"])
    }

    @Test
    fun `credential keys are scrubbed recursively including inside arrays`() {
        val parsed = SettingsConfigTransfer.parse(
            config(
                """
                {
                  "debrid_settings": {"apiKey": "secret", "enabled": true},
                  "player_settings": {"introdb_api_key": "secret", "access_token": "secret"},
                  "discord_rpc": {"application_id": "123", "client_id": "456", "enabled": true},
                  "webdav": {"password": "secret", "authorization": "Basic secret"},
                  "nested": {"list": [{"refreshToken": "secret", "keep": 1}, {"auth": "secret"}]}
                }
                """.trimIndent(),
            ),
        )
        assertNotNull(parsed)
        val settings = parsed.settings
        assertEquals(
            JsonObject(mapOf("enabled" to JsonPrimitive(true))),
            settings["debrid_settings"],
        )
        assertEquals(JsonObject(emptyMap()), settings["player_settings"])
        assertEquals(
            JsonObject(mapOf("enabled" to JsonPrimitive(true))),
            settings["discord_rpc"],
        )
        assertEquals(JsonObject(emptyMap()), settings["webdav"])
        val list = (settings["nested"] as JsonObject)["list"] as JsonArray
        assertEquals(JsonObject(mapOf("keep" to JsonPrimitive(1))), list[0])
        assertEquals(JsonObject(emptyMap()), list[1])
    }

    @Test
    fun `keys that merely contain credential substrings are kept`() {
        val parsed = SettingsConfigTransfer.parse(
            config("""{"general":{"author_sort":true,"tokens_label":"x"}}"""),
        )
        assertNotNull(parsed)
        val general = parsed.settings["general"] as JsonObject
        assertEquals(JsonPrimitive(true), general["author_sort"])
        assertEquals(JsonPrimitive("x"), general["tokens_label"])
    }

    @Test
    fun `wrong format version or shape is rejected`() {
        assertNull(SettingsConfigTransfer.parse(config("{}", format = "something_else")))
        // Missing/0 version is accepted, matching Enhanced.
        assertNotNull(SettingsConfigTransfer.parse(config("{}", version = 0)))
        assertNull(SettingsConfigTransfer.parse(config("{}", version = 2)))
        assertNull(SettingsConfigTransfer.parse("""{"format":"nuvio_settings_config","version":1}"""))
        assertNull(SettingsConfigTransfer.parse("""{"format":"nuvio_settings_config","version":1,"settings":[]}"""))
        assertNull(SettingsConfigTransfer.parse("not json"))
        assertNull(SettingsConfigTransfer.parse(""))
    }

    @Test
    fun `bom and surrounding whitespace are tolerated`() {
        val parsed = SettingsConfigTransfer.parse("\uFEFF  " + config("""{"general":{}}""") + "\n")
        assertNotNull(parsed)
        assertTrue(parsed.settings.containsKey("general"))
    }

    @Test
    fun `oversized imports are rejected before parsing`() {
        assertNull(SettingsConfigTransfer.parse(" ".repeat(4_000_001)))
    }

    @Test
    fun `credential key spelling variants are all scrubbed`() {
        // Every spelling a provider section (or a hand-crafted / Enhanced
        // "include sensitive info" file) might use for the same secret.
        val credentialKeys = listOf(
            "password", "passwd", "pwd", "user_password", "dbPassword",
            "token", "access_token", "refresh-token", "accessToken", "idToken",
            "secret", "client_secret", "clientSecret", "app_secret",
            "api_key", "apiKey", "api-key", "x-api-key", "introdb_api_key",
            "auth", "authorization", "bearer", "cookie", "sessionkey",
            "credential", "credentials", "privatekey", "accesskey",
            "client_id", "animeskip_client_id", "discordClientId",
            "application_id", "discord_application_id",
        )
        val section = credentialKeys.joinToString(",") { "\"$it\":\"leak-$it\"" }
        val parsed = SettingsConfigTransfer.parse(
            config("""{"section":{$section,"keep_me":true}}"""),
        )
        assertNotNull(parsed)
        assertEquals(
            JsonObject(mapOf("keep_me" to JsonPrimitive(true))),
            parsed.settings["section"],
        )
    }

    @Test
    fun `scrub reaches deeply nested objects and mixed arrays`() {
        val parsed = SettingsConfigTransfer.parse(
            config(
                """
                {"a":{"b":{"c":{"api_key":"leak","keep":1}}},
                 "list":[1,"two",{"password":"leak","keep":2},[{"token":"leak"}]]}
                """.trimIndent(),
            ),
        )
        assertNotNull(parsed)
        val a = parsed.settings["a"] as JsonObject
        val c = (a["b"] as JsonObject)["c"] as JsonObject
        assertEquals(JsonObject(mapOf("keep" to JsonPrimitive(1))), c)
        val list = parsed.settings["list"] as JsonArray
        assertEquals(JsonPrimitive(1), list[0])
        assertEquals(JsonObject(mapOf("keep" to JsonPrimitive(2))), list[2])
        assertEquals(JsonArray(listOf(JsonObject(emptyMap()))), list[3])
    }

    @Test
    fun `non credential values survive scrubbing unchanged`() {
        val parsed = SettingsConfigTransfer.parse(
            config(
                """{"general":{"author":"x","secretary":"y","authorship":true,"monkey":"z"}}""",
            ),
        )
        assertNotNull(parsed)
        val general = parsed.settings["general"] as JsonObject
        assertEquals(JsonPrimitive("x"), general["author"])
        assertEquals(JsonPrimitive("y"), general["secretary"])
        assertEquals(JsonPrimitive(true), general["authorship"])
        assertEquals(JsonPrimitive("z"), general["monkey"])
    }

    @Test
    fun `enhanced inner keys translate to desktop sync keys`() {
        // Cross-app fixture shape: Enhanced debrid/player/badge sections use
        // unprefixed or renamed keys (config-transfer audit C2-C4).
        val debrid = SettingsConfigTransfer.remapKeys(
            JsonObject(
                mapOf(
                    "enabled" to JsonPrimitive("true"),
                    "stream_sort_mode" to JsonPrimitive("quality"),
                ),
            ),
            mapOf("enabled" to "debrid_enabled", "stream_sort_mode" to "debrid_stream_sort_mode"),
        )
        assertEquals(JsonPrimitive("true"), debrid["debrid_enabled"])
        assertEquals(JsonPrimitive("quality"), debrid["debrid_stream_sort_mode"])
        assertNull(debrid["enabled"])

        // Native target key wins when both spellings are present.
        val both = SettingsConfigTransfer.remapKeys(
            JsonObject(
                mapOf(
                    "show_in_player" to JsonPrimitive("false"),
                    "show_badges_in_player" to JsonPrimitive("true"),
                ),
            ),
            mapOf("show_in_player" to "show_badges_in_player"),
        )
        assertEquals(JsonPrimitive("true"), both["show_badges_in_player"])
        assertEquals(1, both.size)
    }

    @Test
    fun `export file name is dated json`() {
        val name = SettingsConfigTransfer.exportFileName()
        assertTrue(name.startsWith("nuvio-settings-"), name)
        assertTrue(name.endsWith(".json"), name)
    }

    @Test
    fun `parse surfaces export metadata for the confirm dialog`() {
        val parsed = SettingsConfigTransfer.parse(
            """{"format":"nuvio_settings_config","version":1,"app_version":"1.2.3",""" +
                """"exported_at":"2026-12-21T12:00:00Z","profile_name":"Kids","profile_index":2,""" +
                """"settings":{"general":{}}}""",
        )
        assertNotNull(parsed)
        assertEquals("2026-12-21T12:00:00Z", parsed.exportedAt)
        assertEquals("1.2.3", parsed.appVersion)
        assertEquals("Kids", parsed.profileName)
        assertEquals(2, parsed.profileIndex)
        // Absent / out-of-range metadata stays null instead of breaking import.
        val bare = SettingsConfigTransfer.parse(
            """{"format":"nuvio_settings_config","version":1,"profile_index":999,"settings":{}}""",
        )
        assertNotNull(bare)
        assertNull(bare.exportedAt)
        assertNull(bare.profileName)
        assertNull(bare.profileIndex)
    }

    @Test
    fun `profile slug is filename safe`() {
        assertEquals("kids-tv", SettingsConfigTransfer.profileSlug("Kids TV!", 2))
        assertEquals("profile-3", SettingsConfigTransfer.profileSlug("  ", 3))
        assertEquals("profile-1", SettingsConfigTransfer.profileSlug(null, 1))
    }

    @Test
    fun `live tv channel ids cannot smuggle urls`() {
        // Favorites/recents travel, playlist/stream URLs never do: a crafted
        // file must not plant a credentialed URL that a later export leaks.
        val ids = SettingsConfigTransfer.sanitizeChannelIds(
            listOf(
                "live:abc123:0", "xtream:42", "stalker:7",
                "https://user:pass@host/live.m3u8?token=x",
                "http://host/stream", "has space", "", "live:abc123:0",
            ),
        )
        assertEquals(listOf("live:abc123:0", "xtream:42", "stalker:7"), ids)
    }

    @Test
    fun `new ported sections survive scrubbing without credentials`() {
        val parsed = SettingsConfigTransfer.parse(
            config(
                """
                {"smart_streams":{"sort_mode":"BEST_MATCH","auto_play":true},
                 "watched_threshold":{"percent":95},
                 "live_tv_preferences":{"navigation_enabled":false,
                   "favorite_channel_ids":["live:abc:0"],"password":"leak"},
                 "cloud_library_view":{"poster_mode":false},
                 "app_language":{"code":"de"},
                 "app_font":{"custom_font_name":"MyFont.ttf"}}
                """.trimIndent(),
            ),
        )
        assertNotNull(parsed)
        val liveTv = parsed.settings["live_tv_preferences"] as JsonObject
        assertEquals(JsonPrimitive(false), liveTv["navigation_enabled"])
        assertNull(liveTv["password"])
        assertTrue(parsed.settings.containsKey("smart_streams"))
        assertTrue(parsed.settings.containsKey("watched_threshold"))
    }

    @Test
    fun `export shape section names are known and validate clean`() {
        // Export-shape guard (backup-final2 C6): every section export()
        // emits must be a known section (else import would report it
        // unrecognized/partial) and a well-formed instance of each new
        // section must pass validate-before-apply.
        val exported = setOf(
            "theme_settings", "theme", "poster_card_style", "custom_poster",
            "card_depth_style", "player_settings", "player",
            "stream_badge_settings", "stream_badges", "debrid_settings",
            "debrid", "tmdb_settings", "tmdb", "mdblist_settings", "mdblist",
            "meta_screen", "collection_layout", "continue_watching",
            "continue_watching_card_display", "app_background",
            "tracking_preferences", "trakt_comments", "subtitle_auto_sync",
            "subtitle_device_style", "details", "library_display", "home",
            "general", "p2p", "discord_rpc", "plugins", "smart_streams",
            "watched_threshold", "live_tv_preferences", "cloud_library_view",
            "app_font", "app_language", "cloud_fix_matches",
            "ratings_preferences", "shuffle_shows",
        )
        assertTrue(exported.all { it in SettingsConfigTransfer.knownSectionNames })
        val parsed = SettingsConfigTransfer.parse(
            config(
                """
                {"cloud_fix_matches":{"entries":[
                   {"keys":["movie|dune|2021"],"tmdb_id":438631,
                    "imdb_id":"tt1160419","type":"movie","name":"Dune",
                    "year":2021,"poster":"https://x/y?api_key=leak"}]},
                 "ratings_preferences":{"in_app_rating_enabled":false,
                   "disabled_providers":["trakt"]},
                 "shuffle_shows":{"shows":{"tt123":{"enabled":true,
                   "include_watched":false}}}}
                """.trimIndent(),
            ),
        )
        assertNotNull(parsed)
        assertEquals(
            emptyList(),
            SettingsConfigTransfer.validateImportSections(parsed.settings),
        )
    }

    @Test
    fun `cloud fix matches round trip without urls or credentials`() {
        val entry = SettingsConfigTransfer.CloudFixMatchEntry(
            keys = listOf("movie|dune|2021", "movie|dune|"),
            meta = CloudTitleMeta(
                tmdbId = 438631,
                imdbId = "tt1160419",
                type = "movie",
                name = "Dune",
                poster = "https://image.example/p.jpg?api_key=leak",
                background = "https://image.example/b.jpg",
                year = 2021,
                genreIds = listOf(878, 12),
                manual = true,
            ),
        )
        val encoded = SettingsConfigTransfer.encodeCloudFixMatches(listOf(entry))
        assertTrue("leak" !in encoded.toString())
        assertTrue("poster" !in encoded.toString())
        val decoded = SettingsConfigTransfer.decodeCloudFixMatches(encoded)
        assertNotNull(decoded)
        assertEquals(1, decoded.size)
        assertEquals(entry.keys.sorted(), decoded[0].keys.sorted())
        assertEquals(438631, decoded[0].meta.tmdbId)
        assertEquals("tt1160419", decoded[0].meta.imdbId)
        assertEquals(null, decoded[0].meta.poster)
        // Manual unmatch (tmdb 0) round-trips; malformed entries reject
        // the whole section so validate-before-apply skips it.
        val unmatch = SettingsConfigTransfer.encodeCloudFixMatches(
            listOf(
                SettingsConfigTransfer.CloudFixMatchEntry(
                    listOf("tv|show|2020"),
                    CloudTitleMeta(manual = true),
                ),
            ),
        )
        assertEquals(
            0,
            SettingsConfigTransfer.decodeCloudFixMatches(unmatch)?.get(0)?.meta?.tmdbId,
        )
        val bad = SettingsConfigTransfer.parse(
            config(
                """{"cloud_fix_matches":{"entries":[
                  {"keys":["https://evil.example/x"],"tmdb_id":1}]}}""",
            ),
        )
        assertNotNull(bad)
        assertEquals(
            listOf("cloud_fix_matches"),
            SettingsConfigTransfer.validateImportSections(bad.settings),
        )
    }

    @Test
    fun `ratings and shuffle sections round trip`() {
        val ratings = SettingsConfigTransfer.RatingsPreferences(
            inAppRatingEnabled = false,
            disabledProviders = listOf("trakt", "simkl"),
        )
        assertEquals(
            ratings.copy(disabledProviders = listOf("simkl", "trakt")),
            SettingsConfigTransfer.decodeRatingsPreferences(
                SettingsConfigTransfer.encodeRatingsPreferences(ratings),
            ),
        )
        val shows = mapOf(
            "tt123" to EpisodeShuffleSettings(enabled = true, includeWatched = true),
            "tt456" to EpisodeShuffleSettings(enabled = false, includeWatched = true),
        )
        assertEquals(
            shows,
            SettingsConfigTransfer.decodeShuffleShows(
                SettingsConfigTransfer.encodeShuffleShows(shows),
            ),
        )
        val badShuffle = SettingsConfigTransfer.parse(
            config("""{"shuffle_shows":{"shows":{"https://evil.example":{"enabled":true}}}}"""),
        )
        assertNotNull(badShuffle)
        assertEquals(
            listOf("shuffle_shows"),
            SettingsConfigTransfer.validateImportSections(badShuffle.settings),
        )
    }

    @Test
    fun `validate before apply rejects malformed known sections`() {
        val parsed = SettingsConfigTransfer.parse(
            config(
                """
                {"general":{"dns_provider":"cloudflare"},
                 "watched_threshold":{"percent":"high"},
                 "smart_streams":{"sort_mode":"NOPE"},
                 "tracking_preferences":"{not json",
                 "app_language":{"code":"xx-invalid"},
                 "unknown_future_section":{"x":1}}
                """.trimIndent(),
            ),
        )
        assertNotNull(parsed)
        val invalid = SettingsConfigTransfer.validateImportSections(parsed.settings)
        assertEquals(
            setOf(
                "watched_threshold", "smart_streams",
                "tracking_preferences", "app_language",
            ),
            invalid.toSet(),
        )
    }

    @Test
    fun `opaque payload scrub removes nested credentials`() {
        val scrubbed = SettingsConfigTransfer.scrubPayloadString(
            """{"rating_source":"trakt","api_key":"leak","nested":{"access_token":"leak2","keep":1}}""",
        )
        assertTrue("leak" !in scrubbed)
        assertTrue("trakt" in scrubbed)
        assertTrue("\"keep\":1" in scrubbed.replace(" ", ""))
    }

    @Test
    fun `undo owner identity distinguishes recreated profile index`() {
        val original = SettingsConfigTransfer.stableProfileIdentity(
            serverId = "profile-uuid-1",
            userId = "user-1",
            createdAt = "2026-01-01T00:00:00Z",
            name = "Joshua",
            profileIndex = 2,
        )
        val recreatedSameIndex = SettingsConfigTransfer.stableProfileIdentity(
            serverId = "profile-uuid-2",
            userId = "user-1",
            createdAt = "2026-12-21T00:00:00Z",
            name = "Joshua",
            profileIndex = 2,
        )
        assertTrue(original != recreatedSameIndex)
        assertEquals(
            original,
            SettingsConfigTransfer.stableProfileIdentity(
                "profile-uuid-1", "user-1", "2026-01-01T00:00:00Z", " joshua ", 2,
            ),
        )
    }
}
