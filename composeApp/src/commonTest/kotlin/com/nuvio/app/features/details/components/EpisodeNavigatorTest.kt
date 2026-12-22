package com.nuvio.app.features.details.components

import androidx.compose.ui.text.SpanStyle
import com.nuvio.app.features.details.MetaVideo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Episode navigator filtering/sorting/highlighting (tests-final2 C4:
 * EpisodeNavigator had zero tests). Pure logic only; the sheets/bar are
 * Compose UI and stay covered by manual/CI UI runs.
 */
class EpisodeNavigatorTest {

    private fun episode(
        number: Int,
        title: String,
        rating: Double? = null,
        released: String? = null,
        overview: String? = null,
    ) = MetaVideo(
        id = "ep$number",
        title = title,
        season = 1,
        episode = number,
        rating = rating,
        released = released,
        overview = overview,
    )

    private val episodes = listOf(
        episode(1, "Pilot", rating = 7.0, released = "2020-01-01", overview = "A beginning"),
        episode(2, "The Storm", rating = 9.0, released = "2020-01-08"),
        episode(3, "Calm", rating = null, released = null, overview = "After the storm"),
        episode(4, "Finale", rating = 8.0, released = "2020-01-22"),
    )

    private fun List<MetaVideo>.numbers() = map { it.episode }

    @Test
    fun `first to last keeps order and last to first reverses it`() {
        assertEquals(
            listOf(1, 2, 3, 4),
            episodes.filteredAndSortedForNavigator("", EpisodeSortOrder.FirstToLast, { false }).numbers(),
        )
        assertEquals(
            listOf(4, 3, 2, 1),
            episodes.filteredAndSortedForNavigator("", EpisodeSortOrder.LastToFirst, { false }).numbers(),
        )
    }

    @Test
    fun `highest rated puts unrated episodes last`() {
        assertEquals(
            listOf(2, 4, 1, 3),
            episodes.filteredAndSortedForNavigator("", EpisodeSortOrder.HighestRated, { false }).numbers(),
        )
    }

    @Test
    fun `highest rated prefers the caller supplied rating`() {
        // IMDb map says the unrated episode is actually the best one.
        val sorted = episodes.filteredAndSortedForNavigator(
            "",
            EpisodeSortOrder.HighestRated,
            { false },
            ratingFor = { if (it.episode == 3) 10.0 else it.rating },
        )
        assertEquals(3, sorted.first().episode)
    }

    @Test
    fun `newest aired puts undated episodes last`() {
        assertEquals(
            listOf(4, 2, 1, 3),
            episodes.filteredAndSortedForNavigator("", EpisodeSortOrder.NewestAired, { false }).numbers(),
        )
    }

    @Test
    fun `unwatched first is stable within each group`() {
        val sorted = episodes.filteredAndSortedForNavigator(
            "",
            EpisodeSortOrder.UnwatchedFirst,
            isWatched = { it.episode == 1 || it.episode == 3 },
        )
        assertEquals(listOf(2, 4, 1, 3), sorted.numbers())
    }

    @Test
    fun `numeric query matches the episode number`() {
        val matched = episodes.filteredAndSortedForNavigator("3", EpisodeSortOrder.FirstToLast, { false })
        assertEquals(listOf(3), matched.numbers())
    }

    @Test
    fun `text query matches title and overview case insensitively and trims`() {
        val matched = episodes.filteredAndSortedForNavigator("  STORM ", EpisodeSortOrder.FirstToLast, { false })
        // Episode 2 by title, episode 3 by overview.
        assertEquals(listOf(2, 3), matched.numbers())
        assertTrue(
            episodes.filteredAndSortedForNavigator("nonexistent", EpisodeSortOrder.FirstToLast, { false }).isEmpty(),
        )
    }

    @Test
    fun `navigator key distinguishes season episode and id`() {
        assertEquals("1:2:ep2", episodes[1].navigatorKey())
    }

    @Test
    fun `highlight marks every case insensitive match`() {
        val highlighted = highlightEpisodeMatches("Storm after storm", "storm", SpanStyle())
        assertEquals("Storm after storm", highlighted.text)
        assertEquals(
            listOf(0 to 5, 12 to 17),
            highlighted.spanStyles.map { it.start to it.end },
        )
    }

    @Test
    fun `highlight is a no-op for blank and numeric queries`() {
        assertTrue(highlightEpisodeMatches("Pilot", null, SpanStyle()).spanStyles.isEmpty())
        assertTrue(highlightEpisodeMatches("Pilot", "  ", SpanStyle()).spanStyles.isEmpty())
        // Numeric queries mean "go to episode N", not a text search.
        assertTrue(highlightEpisodeMatches("Episode 3", "3", SpanStyle()).spanStyles.isEmpty())
    }

    @Test
    fun `numeric query does not match digits in title or overview`() {
        val withDigits = listOf(
            episode(1, "Chapter 3", overview = "Part 3 of the saga"),
            episode(3, "Calm"),
        )
        val matched = withDigits.filteredAndSortedForNavigator("3", EpisodeSortOrder.FirstToLast, { false })
        assertEquals(listOf(3), matched.numbers())
    }

    @Test
    fun `text query folds diacritics`() {
        val accented = listOf(
            episode(1, "Café Über Alles"),
            episode(2, "Plain"),
        )
        assertEquals(
            listOf(1),
            accented.filteredAndSortedForNavigator("cafe uber", EpisodeSortOrder.FirstToLast, { false }).numbers(),
        )
        assertEquals("cafe uber", foldForEpisodeSearch("Café Über"))
    }

    @Test
    fun `shown episodes memo hits until an input identity changes`() {
        val state = EpisodeNavigatorState()
        val progress = mapOf<String, Int>()
        val first = state.shownEpisodes(episodes, progress, emptySet<String>(), null, { false })
        // Same identities: identical list instance, no re-filter.
        val second = state.shownEpisodes(episodes, progress, emptySet<String>(), null, { false })
        // watchedRef differs by identity above, so this is a recompute;
        // with stable refs it must hit.
        val watched = emptySet<String>()
        val third = state.shownEpisodes(episodes, progress, watched, null, { false })
        val fourth = state.shownEpisodes(episodes, progress, watched, null, { false })
        assertTrue(third === fourth)
        assertEquals(first.numbers(), second.numbers())
        state.debouncedQuery = "storm"
        val filtered = state.shownEpisodes(episodes, progress, watched, null, { false })
        assertEquals(listOf(2, 3), filtered.numbers())
    }

    @Test
    fun `clear query clears the debounced query too`() {
        val state = EpisodeNavigatorState()
        state.query = "storm"
        state.debouncedQuery = "storm"
        state.clearQuery()
        assertEquals("", state.query)
        assertEquals("", state.debouncedQuery)
    }

    @Test
    fun `selecting a different season clears query and highlight but reselecting does not`() {
        val state = EpisodeNavigatorState()
        state.selectSeason(1)
        state.query = "storm"
        state.highlightedEpisodeKey = episodes[1].navigatorKey()

        state.selectSeason(1)
        assertEquals("storm", state.query)
        assertEquals(episodes[1].navigatorKey(), state.highlightedEpisodeKey)

        state.selectSeason(2)
        assertEquals(2, state.selectedSeason)
        assertEquals("", state.query)
        assertEquals(null, state.highlightedEpisodeKey)
    }
}
