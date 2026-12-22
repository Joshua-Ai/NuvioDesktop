package com.nuvio.app.core.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal const val PROFILE_PLAYER_SETTINGS_FEATURE = "player_settings"
internal const val PROFILE_DEBRID_SETTINGS_FEATURE = "debrid_settings"
internal const val PROFILE_TMDB_SETTINGS_FEATURE = "tmdb_settings"
internal const val PROFILE_MDBLIST_SETTINGS_FEATURE = "mdblist_settings"

/**
 * Credentials never sync (Joshua's rule): every profile-settings payload is
 * scrubbed generically before it leaves the device, and a remote (legacy)
 * payload is scrubbed again before it is applied, so a blob written by an
 * older/other client can neither plant nor overwrite a local credential.
 * Scrubbing is by key *shape*, not a hard-coded provider list, so a future
 * debrid provider / API-key setting cannot leak by omission.
 */
private val credentialKeyTokens = setOf(
    "apikey", "api", "token", "secret", "password", "passwd", "pwd",
    "credential", "credentials", "auth", "authorization", "private",
    "clientid", "accesskey", "sessionkey", "cookie",
)

private val knownCredentialKeys = setOf(
    "animeskip_client_id", "introdb_api_key", "tmdb_api_key",
    "mdblist_api_key", "debrid_torbox_api_key",
    "debrid_premiumize_api_key", "debrid_real_debrid_api_key",
)

/** Splits snake_case / camelCase / kebab-case keys into lowercase tokens. */
internal fun isCredentialSyncKey(key: String): Boolean {
    val normalized = key.lowercase()
    if (normalized in knownCredentialKeys) return true
    val tokens = key
        .replace(Regex("([a-z0-9])([A-Z])"), "$1_$2")
        .lowercase()
        .split(Regex("[^a-z0-9]+"))
        .filter { it.isNotEmpty() }
    // "api" alone is too broad (e.g. api_enabled); only api+key / apikey.
    if ("apikey" in tokens) return true
    if ("api" in tokens && "key" in tokens) return true
    if ("client" in tokens && "id" in tokens) return true
    if ("access" in tokens && "key" in tokens) return true
    if ("private" in tokens && "key" in tokens) return true
    if ("session" in tokens && ("key" in tokens || "token" in tokens)) return true
    return tokens.any { it in credentialKeyTokens - setOf("api", "private", "clientid", "accesskey", "sessionkey") }
}

/** True for URLs embedding userinfo or credential-looking query params. */
internal fun syncUrlLooksCredentialed(url: String): Boolean {
    val lower = url.lowercase()
    if (Regex("://[^/@\\s]+@").containsMatchIn(lower)) return true
    return listOf(
        "key=", "token=", "apikey=", "api_key=", "auth=", "secret=",
        "password=", "passwd=", "client_id=", "application_id=",
        "access_token=", "credential=",
    ).any { marker -> lower.contains(marker) }
}

/** Strips `user:pass@` userinfo from a URL, keeping scheme/host/path. */
internal fun stripSyncUrlUserinfo(url: String): String =
    url.replace(Regex("^(\\w[\\w+.-]*://)[^/@\\s]+@"), "$1")

internal fun scrubSyncJsonElement(element: JsonElement): JsonElement = when (element) {
    is JsonObject -> JsonObject(
        element.entries
            .filterNot { (key, value) ->
                isCredentialSyncKey(key) ||
                    (value is JsonPrimitive && value.isString &&
                        syncUrlLooksCredentialed(value.contentOrNull.orEmpty()))
            }
            .associate { (key, value) -> key to scrubSyncJsonElement(value) },
    )
    is JsonArray -> JsonArray(
        element
            .filterNot {
                it is JsonPrimitive && it.isString &&
                    syncUrlLooksCredentialed(it.contentOrNull.orEmpty())
            }
            .map(::scrubSyncJsonElement),
    )
    else -> element
}

internal fun withoutProfileCredentials(feature: String, payload: JsonObject): JsonObject =
    scrubSyncJsonElement(payload) as JsonObject

/**
 * Remote payload with credentials removed and this device's local
 * credential values re-injected (top level), so applying a synced blob
 * never clears or replaces a device-local key — TMDB included.
 */
internal fun preservingLocalProfileCredentials(
    feature: String,
    remotePayload: JsonObject,
    localPayload: JsonObject,
): JsonObject {
    val merged = withoutProfileCredentials(feature, remotePayload).toMutableMap()
    localPayload.forEach { (key, value) ->
        if (isCredentialSyncKey(key)) merged[key] = value
    }
    return JsonObject(merged)
}

private val payloadJson = Json { ignoreUnknownKeys = true }

/**
 * Opaque string payloads (poster/meta/trakt/CW …) travel verbatim, so a
 * JSON-shaped one is scrubbed structurally; a bare credentialed URL is
 * dropped; anything else (comma lists, enum names) passes through.
 */
internal fun scrubSyncPayloadString(payload: String): String {
    val trimmed = payload.trim()
    if (trimmed.isEmpty()) return payload
    if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
        val parsed = runCatching { payloadJson.parseToJsonElement(trimmed) }.getOrNull()
            ?: return if (syncUrlLooksCredentialed(trimmed)) "" else payload
        return scrubSyncJsonElement(parsed).toString()
    }
    return if (syncUrlLooksCredentialed(trimmed)) "" else payload
}
