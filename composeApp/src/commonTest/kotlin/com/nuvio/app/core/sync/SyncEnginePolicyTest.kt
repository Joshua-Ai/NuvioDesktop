package com.nuvio.app.core.sync

import com.nuvio.app.features.servers.SyncedServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class SyncEnginePolicyTest {

    @Test
    fun `future provider keys and nested credentials are scrubbed generically`() {
        val payload = buildJsonObject {
            put("debrid_enabled", JsonPrimitive(true))
            put("debrid_new_provider_api_key", JsonPrimitive("secret"))
            put("refresh_token", JsonPrimitive("secret"))
            put("nested", buildJsonObject {
                put("client_id", JsonPrimitive("secret"))
                put("label", JsonPrimitive("keep"))
            })
            put("urls", buildJsonArray {
                add(JsonPrimitive("https://example.com/poster.jpg"))
                add(JsonPrimitive("https://example.com/x.jpg?token=secret"))
            })
            put("poster_url", JsonPrimitive("https://user:pass@example.com/x.jpg"))
        }

        val scrubbed = withoutProfileCredentials("any_feature", payload)

        assertEquals(JsonPrimitive(true), scrubbed["debrid_enabled"])
        assertFalse("debrid_new_provider_api_key" in scrubbed)
        assertFalse("refresh_token" in scrubbed)
        assertFalse("poster_url" in scrubbed)
        assertTrue(scrubbed.toString().contains("keep"))
        assertFalse(scrubbed.toString().contains("secret"))
    }

    @Test
    fun `non credential keys that merely mention api or auth survive`() {
        assertFalse(isCredentialSyncKey("api_enabled"))
        assertFalse(isCredentialSyncKey("author_name"))
        assertFalse(isCredentialSyncKey("show_catalog_accent_enabled"))
        assertTrue(isCredentialSyncKey("debrid_future_api_key"))
        assertTrue(isCredentialSyncKey("accessToken"))
        assertTrue(isCredentialSyncKey("client_id"))
    }

    @Test
    fun `opaque string payloads are scrubbed and credentialed urls dropped`() {
        val scrubbed = scrubSyncPayloadString(
            """{"enabled":true,"api_key":"secret","nested":{"password":"x"}}""",
        )
        assertFalse(scrubbed.contains("secret"))
        assertTrue(scrubbed.contains("enabled"))
        assertEquals("", scrubSyncPayloadString("https://example.com/?api_key=secret"))
        assertEquals("a,b,c", scrubSyncPayloadString("a,b,c"))
    }

    @Test
    fun `local credentials are preserved over remote for every feature`() {
        val remote = buildJsonObject {
            put("tmdb_enabled", JsonPrimitive(true))
            put("tmdb_api_key", JsonPrimitive("remote"))
        }
        val local = buildJsonObject { put("tmdb_api_key", JsonPrimitive("local")) }

        val merged = preservingLocalProfileCredentials(PROFILE_TMDB_SETTINGS_FEATURE, remote, local)

        assertEquals(JsonPrimitive("local"), merged["tmdb_api_key"])
        assertEquals(JsonPrimitive(true), merged["tmdb_enabled"])
    }

    @Test
    fun `dirty local settings win over a differing remote pull`() {
        assertEquals(
            SettingsPullDecision.PushLocalDirty,
            decideSettingsPull("local2", "remote2", "base", false, false, 4),
        )
        assertEquals(
            SettingsPullDecision.ApplyRemote,
            decideSettingsPull("base", "remote2", "base", false, false, 4),
        )
        assertEquals(
            SettingsPullDecision.ApplyRemote,
            decideSettingsPull("local", "remote", null, false, false, 4),
        )
    }

    @Test
    fun `empty remote and newer version never wipe local settings`() {
        assertEquals(
            SettingsPullDecision.KeepLocalEmptyRemote,
            decideSettingsPull("local", "empty", "base", true, false, 4),
        )
        assertEquals(
            SettingsPullDecision.RejectNewerVersion,
            decideSettingsPull("local", "remote", "base", false, false, 99),
        )
        assertEquals(
            SettingsPullDecision.AlreadyInSync,
            decideSettingsPull("same", "same", null, false, false, 4),
        )
    }

    @Test
    fun `signature hash is stable and contains no payload text`() {
        val signature = hashSyncSignature("""{"api_key":"super-secret-value"}""")
        assertEquals(signature, hashSyncSignature("""{"api_key":"super-secret-value"}"""))
        assertFalse(signature.contains("super-secret"))
    }

    @Test
    fun `media server credentials never leave the device`() {
        val server = SyncedServer(
            id = "1", providerId = "jellyfin", name = "Home",
            address = "https://user:pass@example.com:8096",
            remoteServerId = "srv", remoteUserId = "usr",
            userName = "joshua", token = "token-value",
        )
        val scrubbed = scrubSyncedServerForSync(server)
        assertEquals("", scrubbed.token)
        assertEquals("", scrubbed.userName)
        assertEquals("https://example.com:8096", scrubbed.address)

        val restored = restoreLocalServerCredentials(listOf(scrubbed), listOf(server))
        assertEquals("token-value", restored.single().token)
        assertEquals("joshua", restored.single().userName)

        val unknown = restoreLocalServerCredentials(listOf(scrubbed), emptyList())
        assertEquals("", unknown.single().token)
    }

    @Test
    fun `freshness does not leak across accounts with the same profile index`() {
        val freshness = ProfilePullFreshness().recordIfSuccessful(
            profileId = 1,
            completedAtEpochMs = 1_000L,
            result = ProfileSyncResult(emptySet()),
            userId = "user-a",
        )
        assertTrue(freshness.isRecent(1, 1_001L, 60_000L, userId = "user-a"))
        assertFalse(freshness.isRecent(1, 1_001L, 60_000L, userId = "user-b"))
    }
}
