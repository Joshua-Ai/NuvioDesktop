package com.nuvio.app.core.poster

enum class CustomPosterScreen(val key: String) {
    /** Home catalog rows */
    HOME("home"),
    /** Continue Watching and Upcoming sections */
    CONTINUE_WATCHING("continue_watching"),
    /** Collection / folder detail screens */
    COLLECTIONS("collections"),
    /** Library screen */
    LIBRARY("library"),
    /** Search results */
    SEARCH("search"),
    /** Detail screen (recommendations, collection items, person credits) */
    DETAILS("details");

    companion object {
        /** All screens enabled — the default state. */
        val ALL: Set<CustomPosterScreen> = entries.toSet()

        /** Stored marker for "explicitly no screens" (some stores drop empty sets). */
        const val NONE_KEY = "__none__"

        /**
         * Deserialize from stored key strings. Null = never set = [ALL];
         * empty / [NONE_KEY] = explicitly none (all screens disabled).
         */
        fun fromKeys(keys: Set<String>?): Set<CustomPosterScreen> {
            if (keys == null) return ALL
            return keys.mapNotNull { key -> entries.find { it.key == key } }.toSet()
        }

        /** Serialize to storable key strings; empty becomes the [NONE_KEY] marker. */
        fun toKeys(screens: Set<CustomPosterScreen>): Set<String> =
            if (screens.isEmpty()) setOf(NONE_KEY) else screens.map { it.key }.toSet()

        /** Normalize raw stored/synced keys so an explicit empty set survives storage. */
        fun storedKeys(keys: Set<String>?): Set<String>? =
            if (keys != null && keys.none { key -> entries.any { it.key == key } }) {
                setOf(NONE_KEY)
            } else {
                keys
            }
    }
}
