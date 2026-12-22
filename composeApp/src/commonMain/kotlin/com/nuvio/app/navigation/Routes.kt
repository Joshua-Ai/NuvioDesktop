package com.nuvio.app.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
sealed interface AppRoute : NavKey {
    val title: String?
        get() = null

    val subtitle: String?
        get() = null

    /** Full-screen destinations such as the video player keep native navigation chrome hidden. */
    val hidesNavigationBar: Boolean
        get() = false

    /** Stable enough to apply Navigation 3 launchSingleTop semantics in SwiftUI. */
    val navigationIdentity: String
        get() = toString()

    /** Lets an explicitly cross-tab route select its native SwiftUI stack. */
    val preferredTabName: String?
        get() = null
}

@Serializable
sealed interface SettingsDestinationRoute : AppRoute {
    override val preferredTabName: String
        get() = "Settings"
}

@Serializable
data object TabsRoute : AppRoute

@Serializable
data class DetailRoute(
    val type: String,
    val id: String,
    override val title: String? = null,
    val episodeFocus: DetailEpisodeFocus? = null,
) : AppRoute {
    override val navigationIdentity: String
        get() = "DetailRoute($type,$id,${episodeFocus?.videoId})"
}

@Serializable
data class DetailEpisodeFocus(
    val videoId: String,
    val seasonNumber: Int?,
    val episodeNumber: Int?,
)

@Serializable
data class PersonDetailRoute(
    val personId: Int,
    val personName: String,
    val personPhoto: String? = null,
    val castAvatarTransitionKey: String? = null,
    val preferCrew: Boolean = false,
) : AppRoute {
    override val title: String
        get() = personName

    override val navigationIdentity: String
        get() = "PersonDetailRoute($personId)"
}

@Serializable
data class EntityBrowseRoute(
    val entityKind: String,
    val entityId: Int,
    val entityName: String,
    val sourceType: String = "tv",
) : AppRoute {
    override val title: String
        get() = entityName

    override val navigationIdentity: String
        get() = "EntityBrowseRoute($entityKind,$entityId,$sourceType)"
}

/** A settings leaf promoted from the former in-screen page state machine. */
@Serializable
data class SettingsPageRoute(
    val pageName: String,
    override val title: String,
) : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "SettingsPageRoute($pageName)"
}

@Serializable
data class HomescreenSettingsRoute(override val title: String = "") : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "HomescreenSettingsRoute"
}

@Serializable
data class CatalogsSettingsRoute(override val title: String = "") : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "CatalogsSettingsRoute"
}

@Serializable
data class MetaScreenSettingsRoute(override val title: String = "") : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "MetaScreenSettingsRoute"
}

@Serializable
data class ContinueWatchingSettingsRoute(override val title: String = "") : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "ContinueWatchingSettingsRoute"
}

@Serializable
data class PartyRoute(
    val code: String = "",
    override val title: String = "",
) : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "PartyRoute($code)"
}

@Serializable
data class DownloadsRoute(override val title: String = "") : AppRoute {
    override val preferredTabName: String
        get() = "Library"

    override val navigationIdentity: String
        get() = "DownloadsRoute"
}

@Serializable
data class CalendarRoute(override val title: String = "") : AppRoute {
    override val preferredTabName: String
        get() = "Library"

    override val navigationIdentity: String
        get() = "CalendarRoute"
}

@Serializable
data class DownloadShowRoute(
    val showId: String,
    override val title: String,
) : AppRoute {
    override val preferredTabName: String
        get() = "Library"

    override val navigationIdentity: String
        get() = "DownloadShowRoute($showId)"
}

@Serializable
data class AddonsSettingsRoute(override val title: String = "") : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "AddonsSettingsRoute"
}

@Serializable
data class PluginsSettingsRoute(override val title: String = "") : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "PluginsSettingsRoute"
}

@Serializable
data class AccountSettingsRoute(override val title: String = "") : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "AccountSettingsRoute"
}

@Serializable
data class SupportersContributorsSettingsRoute(override val title: String = "") : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "SupportersContributorsSettingsRoute"
}

@Serializable
data class LicensesAttributionsSettingsRoute(override val title: String = "") : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "LicensesAttributionsSettingsRoute"
}

@Serializable
data class CollectionsRoute(override val title: String = "") : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "CollectionsRoute"
}

@Serializable
data class CollectionEditorRoute(
    val collectionId: String? = null,
    override val title: String = "",
) : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "CollectionEditorRoute($collectionId)"
}

@Serializable
data class CollectionEditorPageRoute(
    val collectionId: String? = null,
    val pageName: String,
    override val title: String,
) : SettingsDestinationRoute {
    override val navigationIdentity: String
        get() = "CollectionEditorPageRoute($collectionId,$pageName)"
}

@Serializable
data class FolderDetailRoute(
    val collectionId: String,
    val folderId: String,
    override val title: String = "",
) : AppRoute {
    override val navigationIdentity: String
        get() = "FolderDetailRoute($collectionId,$folderId)"
}

@Serializable
data class StreamRoute(
    val launchId: Long,
    override val title: String = "",
) : AppRoute

@Serializable
data class CatalogRoute(
    val launchId: Long,
    override val title: String = "",
    override val subtitle: String? = null,
) : AppRoute

@Serializable
data class PlayerRoute(
    val launchId: Long,
    override val title: String = "",
) : AppRoute {
    override val hidesNavigationBar: Boolean
        get() = true
}
