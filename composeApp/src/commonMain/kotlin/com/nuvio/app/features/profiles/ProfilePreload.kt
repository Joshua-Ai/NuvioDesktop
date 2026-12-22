package com.nuvio.app.features.profiles

import kotlinx.atomicfu.atomic

internal class ProfilePreload<T : Any> {
    private val entry = atomic<Pair<Int, T>?>(null)

    fun put(profileId: Int, value: T) {
        entry.value = profileId to value
    }

    fun take(profileId: Int): T? = entry.getAndSet(null)?.takeIf { it.first == profileId }?.second

    /** Drops a preloaded entry for [profileId] (profile deletion) without touching others. */
    fun evict(profileId: Int) {
        while (true) {
            val current = entry.value
            if (current?.first != profileId) return
            if (entry.compareAndSet(current, null)) return
        }
    }
}
