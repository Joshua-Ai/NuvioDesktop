package com.nuvio.app.core.poster

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CustomPosterScreenTest {

    @Test
    fun nullKeysMeanNeverSetAllEnabled() {
        assertEquals(CustomPosterScreen.ALL, CustomPosterScreen.fromKeys(null))
        assertNull(CustomPosterScreen.storedKeys(null))
    }

    @Test
    fun emptyKeysMeanExplicitlyNone() {
        assertEquals(emptySet(), CustomPosterScreen.fromKeys(emptySet()))
        assertEquals(emptySet(), CustomPosterScreen.fromKeys(setOf(CustomPosterScreen.NONE_KEY)))
        // Round-trip through storage encoding keeps "all off".
        assertEquals(
            emptySet(),
            CustomPosterScreen.fromKeys(CustomPosterScreen.toKeys(emptySet())),
        )
        assertEquals(
            setOf(CustomPosterScreen.NONE_KEY),
            CustomPosterScreen.storedKeys(emptySet()),
        )
    }

    @Test
    fun subsetRoundTrips() {
        val screens = setOf(CustomPosterScreen.HOME, CustomPosterScreen.LIBRARY)
        assertEquals(screens, CustomPosterScreen.fromKeys(CustomPosterScreen.toKeys(screens)))
    }
}
