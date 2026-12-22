package com.nuvio.app.features.shuffle

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.Serializable

@Serializable
internal data class EpisodeShuffleSettings(
    val enabled: Boolean = false,
    val includeWatched: Boolean = false
)

internal enum class ShuffleSurface { DETAIL, HOME, PLAYBACK }

internal class EpisodeShuffle {
    private data class Key(
        val profileId: Int,
        val contentId: String,
        val surface: ShuffleSurface,
        val includeWatched: Boolean
    )

    private class Session {
        var picker: RandomEpisodePicker? = null
        // Inputs the cached picker was built from. Callers re-run select()
        // on every watch-progress save during playback; rebuilding the
        // picker (filter/dedupe over all videos) each time is pure churn
        // when nothing the picker depends on changed. Progress positions
        // do not matter to it, only which episodes are completed.
        var pickerVideos: List<MetaVideo>? = null
        var pickerWatched: Set<Pair<Int, Int>>? = null
        var pickerCompleted: Set<Pair<Int, Int>>? = null
        var pickerDate: String? = null
        var selected: MetaVideo? = null
        var current: Pair<Int, Int>? = null
        var visit: Long = 0
    }

    private val sessions = linkedMapOf<Key, Session>()
    private val lock = SynchronizedObject()

    fun select(
        profileId: Int,
        contentId: String,
        videos: List<MetaVideo>,
        includeWatched: Boolean,
        watched: Set<Pair<Int, Int>> = emptySet(),
        progress: Map<Pair<Int, Int>, WatchProgressEntry> = emptyMap(),
        surface: ShuffleSurface,
        current: Pair<Int, Int>? = null,
        visit: Long = 0,
        preferredVideoId: String? = null
    ): MetaVideo? = synchronized(lock) {
        val key = Key(profileId, contentId, surface, includeWatched)
        val session = sessions.remove(key) ?: Session()
        sessions[key] = session
        while (sessions.size > 96) sessions.remove(sessions.keys.first())
        val completed = progress.filterValues { it.isEffectivelyCompleted }.keys.toSet()
        val cached = session.picker
        val picker = if (cached != null &&
            (session.pickerVideos === videos || session.pickerVideos == videos) &&
            session.pickerWatched == watched &&
            session.pickerCompleted == completed &&
            session.pickerDate == CurrentDateProvider.todayIsoDate()
        ) {
            cached
        } else {
            RandomEpisodePicker(contentId, videos, watched, progress).also {
                it.inheritHistoryFrom(cached)
                session.pickerVideos = videos
                session.pickerWatched = watched
                session.pickerCompleted = completed
                session.pickerDate = CurrentDateProvider.todayIsoDate()
            }
        }
        if (current != null && (session.picker == null || session.current != current)) picker.recordPlayed(current)
        session.picker = picker
        if (session.current != current || session.visit != visit) session.selected = null
        session.current = current
        session.visit = visit
        session.selected = session.selected?.let { picker.find(it.id, includeWatched, current) }
            ?: preferredVideoId?.let { picker.find(it, includeWatched, current) }
            ?: picker.pick(includeWatched, current, consumeSelection = surface != ShuffleSurface.PLAYBACK || current == null)
        session.selected
    }

    fun clear() = synchronized(lock) { sessions.clear() }

    fun clearProfile(profileId: Int) = synchronized(lock) {
        sessions.keys.removeAll { it.profileId == profileId }
    }

    fun clearSelection(profileId: Int, contentId: String, surface: ShuffleSurface) = synchronized(lock) {
        sessions.filterKeys {
            it.profileId == profileId && it.contentId == contentId && it.surface == surface
        }.values.forEach { it.selected = null }
    }
}
