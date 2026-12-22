package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AddonManifestCacheTest {
    @Test
    fun emptyServerNeverWipesLocalAddons() {
        assertTrue(shouldPreserveLocalAddons(emptyList(), listOf("https://a.example/manifest.json")))
        assertFalse(shouldPreserveLocalAddons(emptyList(), emptyList()))
        assertFalse(
            shouldPreserveLocalAddons(
                listOf("https://a.example/manifest.json"),
                listOf("https://b.example/manifest.json"),
            ),
        )
    }

    @Test
    fun cachedManifestRoundTripsWithinTtlAndExpiresAfter() {
        val payload = """{"id":"a"}"""
        val stored = encodeCachedManifest(payload, savedAtMs = 1_000L)
        assertEquals(payload, decodeCachedManifest(stored, nowMs = 1_000L + CACHED_MANIFEST_TTL_MS))
        assertNull(decodeCachedManifest(stored, nowMs = 1_001L + CACHED_MANIFEST_TTL_MS))
        // Clock skew: a future timestamp counts as fresh, not expired.
        assertEquals(payload, decodeCachedManifest(stored, nowMs = 0L))
    }

    @Test
    fun legacyBarePayloadCacheIsKept() {
        assertEquals("""{"id":"a"}""", decodeCachedManifest("""{"id":"a"}""", nowMs = Long.MAX_VALUE / 2))
    }

    @Test
    fun cacheBoundsEvictEldestByCountAndTotalChars() {
        val byCount = (1..MAX_CACHED_MANIFESTS + 5)
            .associateTo(mutableMapOf()) { "https://a$it.example/manifest.json" to "{}" }
        boundCachedManifestPayloads(byCount)
        assertEquals(MAX_CACHED_MANIFESTS, byCount.size)
        assertFalse(byCount.containsKey("https://a1.example/manifest.json"))
        assertTrue(byCount.containsKey("https://a${MAX_CACHED_MANIFESTS + 5}.example/manifest.json"))

        val big = "x".repeat(MAX_CACHED_MANIFEST_CHARS)
        val byChars = (1..20).associateTo(mutableMapOf()) { "https://b$it.example/manifest.json" to big }
        boundCachedManifestPayloads(byChars)
        assertTrue(byChars.values.sumOf { it.length } <= MAX_CACHED_MANIFEST_TOTAL_CHARS)
    }

    @Test
    fun normalizeManifestUrlIsCaseInsensitiveAndValidatesHost() {
        assertEquals(
            "https://addon.example/manifest.json",
            normalizeManifestUrl("HTTPS://addon.example"),
        )
        assertEquals(
            "https://addon.example/manifest.json",
            normalizeManifestUrl("Stremio://addon.example"),
        )
        assertEquals(
            "http://myserver:7000/manifest.json",
            normalizeManifestUrl("http://myserver:7000"),
        )
        assertFails { normalizeManifestUrl("foo") }
        assertFails { normalizeManifestUrl("https://") }
    }
}
