package com.nuvio.app.features.ratings

import kotlin.test.Test
import kotlin.test.assertEquals

class UserRatingStarPickerGeometryTest {
    // Sheet geometry: 46dp stars, 8dp gaps, 262dp of stars inside a
    // ~412dp desktop dialog content width. Values in px at density 1.
    private val star = 46f
    private val gap = 8f
    private val pitch = star + gap
    private val contentWidth = pitch * USER_RATING_STAR_COUNT - gap

    private fun ratingAt(x: Float, rowWidth: Float = contentWidth, isRtl: Boolean = false): Int =
        userRatingAtPointerX(
            xPx = x,
            rowWidthPx = rowWidth,
            starSizePx = star,
            gapPx = gap,
            isRtl = isRtl,
        )

    @Test
    fun starCentresAndHalvesMapToHalfStarSteps() {
        for (index in 0 until USER_RATING_STAR_COUNT) {
            val left = index * pitch
            assertEquals(index * 2 + 1, ratingAt(left + star / 4f), "left half of star $index")
            assertEquals(index * 2 + 2, ratingAt(left + star * 3f / 4f), "right half of star $index")
            // Centre is the half-star boundary: right half wins.
            assertEquals(index * 2 + 2, ratingAt(left + star / 2f), "centre of star $index")
        }
        assertEquals(1, ratingAt(0f))
        assertEquals(10, ratingAt(contentWidth - 1f))
    }

    @Test
    fun wideRowDoesNotShrinkTheScale() {
        // Regression: dividing by the whole 412dp row width saved ~6/10
        // for the fifth star. Star positions are pitch-based, so the
        // extra row width must not change the mapping.
        val fifthStarCentre = 4 * pitch + star / 2f
        assertEquals(10, ratingAt(fifthStarCentre, rowWidth = 412f))
        assertEquals(9, ratingAt(4 * pitch + star / 4f, rowWidth = 412f))
        assertEquals(2, ratingAt(star / 2f, rowWidth = 412f))
    }

    @Test
    fun rtlMapsFromTheRightEdge() {
        // In RTL the first star is rightmost; its centre is star/2 from
        // the right edge of the (content-sized) row.
        assertEquals(2, ratingAt(contentWidth - star / 2f, isRtl = true))
        assertEquals(10, ratingAt(star / 2f, isRtl = true))
        assertEquals(9, ratingAt(star / 4f + pitch / 2f, isRtl = true))
    }
}
