package com.nuvio.app.features.ratings

import com.nuvio.app.features.tracking.TrackingProviderId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserRatingEntryTest {
    @Test
    fun ratingFor_onlyCountsPreferredProviders() {
        val entry = UserRatingEntry(
            byProvider = mapOf(
                TrackingProviderId.TRAKT to null,
                TrackingProviderId.SIMKL to 8,
                TrackingProviderId.MDBLIST to 6,
            ),
        )
        // Preferred order wins; a provider outside the preferred (enabled) set never
        // supplies the displayed rating.
        assertEquals(8, entry.ratingFor(listOf(TrackingProviderId.TRAKT, TrackingProviderId.SIMKL)))
        assertEquals(6, entry.ratingFor(listOf(TrackingProviderId.MDBLIST)))
        assertNull(entry.ratingFor(listOf(TrackingProviderId.TRAKT)))
        assertNull(entry.ratingFor(emptyList()))
    }

    @Test
    fun loadingAndSavingFlagsFollowProviderSets() {
        assertFalse(UserRatingEntry().isLoading)
        assertTrue(UserRatingEntry(loadingProviders = setOf(TrackingProviderId.TRAKT)).isLoading)
        assertTrue(UserRatingEntry(savingProviders = setOf(TrackingProviderId.SIMKL)).isSaving)
    }
}
