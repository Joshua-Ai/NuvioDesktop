package com.nuvio.app.features.tmdb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TmdbImageUrlsTest {

    @Test
    fun `w1280 tmdb image uses original size`() {
        assertEquals(
            "https://image.tmdb.org/t/p/original/backdrop.jpg?language=en",
            originalTmdbImageUrl(
                "https://image.tmdb.org/t/p/w1280/backdrop.jpg?language=en",
                performanceModeEnabled = false,
            ),
        )
    }

    @Test
    fun `other tmdb sizes remain unchanged`() {
        val posterUrl = "https://image.tmdb.org/t/p/w500/poster.jpg"

        assertEquals(posterUrl, originalTmdbImageUrl(posterUrl, performanceModeEnabled = false))
    }

    @Test
    fun `non tmdb urls remain unchanged`() {
        val imageUrl = "https://example.com/t/p/w1280/backdrop.jpg"

        assertEquals(imageUrl, originalTmdbImageUrl(imageUrl, performanceModeEnabled = false))
    }

    @Test
    fun `null image url remains null`() {
        assertNull(originalTmdbImageUrl(null, performanceModeEnabled = false))
    }

    @Test
    fun `performance mode caps original at w1280 and keeps w1280`() {
        // w1280 stays: it decodes once, caches cheaply, and keeps the
        // full-width hero sharp on low-end hardware. Only the potentially
        // 4K "original" is capped.
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/backdrop.jpg",
            originalTmdbImageUrl(
                "https://image.tmdb.org/t/p/w1280/backdrop.jpg",
                performanceModeEnabled = true,
            ),
        )
        assertEquals(
            "https://image.tmdb.org/t/p/w1280/backdrop.jpg",
            originalTmdbImageUrl(
                "https://image.tmdb.org/t/p/original/backdrop.jpg",
                performanceModeEnabled = true,
            ),
        )
    }

    @Test
    fun `performance mode leaves smaller sizes unchanged`() {
        val posterUrl = "https://image.tmdb.org/t/p/w500/poster.jpg"

        assertEquals(posterUrl, originalTmdbImageUrl(posterUrl, performanceModeEnabled = true))
    }
}
