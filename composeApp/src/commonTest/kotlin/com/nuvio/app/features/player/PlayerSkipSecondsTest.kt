package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Skip/seek interval setting. The 3-second option must stay (fine rewinds).
 * Adapted from the enhanced-port test, minus its skip-intro-offset cases.
 */
class PlayerSkipSecondsTest {

    @Test
    fun `options include the 3 second choice and the 10 second default`() {
        assertEquals(listOf(3, 5, 10, 15, 30), PlayerSkipSecondsOptions)
        assertEquals(10, PLAYER_SKIP_SECONDS_DEFAULT)
        assertTrue(PLAYER_SKIP_SECONDS_DEFAULT in PlayerSkipSecondsOptions)
    }

    @Test
    fun `every offered option survives normalization`() {
        PlayerSkipSecondsOptions.forEach { seconds ->
            assertEquals(seconds, normalizePlayerSkipSeconds(seconds))
        }
    }

    @Test
    fun `missing or unsupported values fall back to the default`() {
        assertEquals(PLAYER_SKIP_SECONDS_DEFAULT, normalizePlayerSkipSeconds(null))
        assertEquals(PLAYER_SKIP_SECONDS_DEFAULT, normalizePlayerSkipSeconds(0))
        assertEquals(PLAYER_SKIP_SECONDS_DEFAULT, normalizePlayerSkipSeconds(-10))
        assertEquals(PLAYER_SKIP_SECONDS_DEFAULT, normalizePlayerSkipSeconds(7))
        assertEquals(PLAYER_SKIP_SECONDS_DEFAULT, normalizePlayerSkipSeconds(60))
    }
}
