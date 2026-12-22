package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MpvDiscTitlesTest {
    @Test
    fun `bluray titles are read from disc-shaped editions`() {
        val properties = mapOf(
            "edition-list/count" to "3",
            "edition-list/0/id" to "0",
            "edition-list/0/title" to "title: 1 (00:00:26.000) (00000.mpls)",
            "edition-list/1/id" to "1",
            "edition-list/1/title" to "title: 2 (01:43:04.500) (00800.mpls)",
            "edition-list/2/id" to "2",
            "edition-list/2/title" to "title: 3 (00:12:30.000) (00100.mpls)",
            "edition" to "1",
        )

        val parsed = mpvDiscTitles(properties::get)

        assertEquals("edition", parsed?.selectProperty)
        assertEquals(1, parsed?.activeIndex)
        assertEquals(1, parsed?.featureIndex)
        assertEquals(listOf(0, 1, 2), parsed?.selectIds)
        assertEquals(
            listOf(
                PlayerDiscTitle("Title 1", 26_000L, isFeature = false, playlistName = "00000.mpls"),
                PlayerDiscTitle("Title 2", 6_184_500L, isFeature = true, playlistName = "00800.mpls"),
                PlayerDiscTitle("Title 3", 750_000L, isFeature = false, playlistName = "00100.mpls"),
            ),
            parsed?.titles,
        )
    }

    @Test
    fun `dvd titles without playlist names still parse`() {
        val properties = mapOf(
            "edition-list/count" to "2",
            "edition-list/0/id" to "0",
            "edition-list/0/title" to "title: 1 (00:02:00.000)",
            "edition-list/1/id" to "1",
            "edition-list/1/title" to "title: 2 (01:30:00.000)",
            "edition" to "0",
        )

        val parsed = mpvDiscTitles(properties::get)

        assertEquals(0, parsed?.activeIndex)
        assertEquals(1, parsed?.featureIndex)
        assertEquals(null, parsed?.titles?.first()?.playlistName)
    }

    @Test
    fun `matroska editions are not disc titles`() {
        val properties = mapOf(
            "edition-list/count" to "2",
            "edition-list/0/id" to "0",
            "edition-list/0/title" to "Theatrical Cut",
            "edition-list/1/id" to "1",
            "edition-list/1/title" to "Director's Cut",
            "edition" to "0",
        )

        assertNull(mpvDiscTitles(properties::get))
    }

    @Test
    fun `disc-title-list wins over editions when present`() {
        val properties = mapOf(
            "disc-title-list/count" to "2",
            "disc-title-list/0/id" to "1",
            "disc-title-list/0/title" to "00800.mpls",
            "disc-title-list/0/duration" to "6184.5",
            "disc-title-list/1/id" to "2",
            "disc-title-list/1/title" to "00100.mpls",
            "disc-title-list/1/duration" to "750",
            "disc-title" to "2",
            "edition-list/count" to "2",
            "edition-list/0/title" to "title: 1 (00:00:26.000) (00000.mpls)",
            "edition-list/1/title" to "title: 2 (01:43:04.500) (00800.mpls)",
        )

        val parsed = mpvDiscTitles(properties::get)

        assertEquals("disc-title", parsed?.selectProperty)
        assertEquals(1, parsed?.activeIndex)
        assertEquals(0, parsed?.featureIndex)
        assertEquals(listOf(1, 2), parsed?.selectIds)
        assertEquals(6_184_500L, parsed?.titles?.first()?.durationMs)
    }

    @Test
    fun `a single title or no list means no disc titles`() {
        assertNull(mpvDiscTitles { null })
        assertNull(
            mpvDiscTitles(
                mapOf(
                    "edition-list/count" to "1",
                    "edition-list/0/title" to "title: 1 (01:43:04.000) (00800.mpls)",
                )::get,
            ),
        )
    }

    @Test
    fun `active falls back to the feature off-title`() {
        val properties = mapOf(
            "edition-list/count" to "3",
            "edition-list/0/id" to "0",
            "edition-list/0/title" to "menu",
            "edition-list/1/id" to "1",
            "edition-list/1/title" to "title: 1 (01:43:04.000) (00800.mpls)",
            "edition-list/2/id" to "2",
            "edition-list/2/title" to "title: 2 (00:12:30.000) (00100.mpls)",
            "edition" to "0",
        )

        val parsed = mpvDiscTitles(properties::get)

        assertEquals(2, parsed?.titles?.size)
        assertEquals(0, parsed?.featureIndex)
        assertEquals(0, parsed?.activeIndex)
        assertEquals(listOf(1, 2), parsed?.selectIds)
    }
}
