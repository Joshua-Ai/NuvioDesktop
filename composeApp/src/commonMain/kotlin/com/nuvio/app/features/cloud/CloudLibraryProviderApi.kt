package com.nuvio.app.features.cloud

import com.nuvio.app.features.debrid.DebridProvider
import com.nuvio.app.features.debrid.DebridProviders
import com.nuvio.app.features.debrid.DebridServiceCredential

/** Items plus an optional partial-result warning (see WebDAV crawl). */
internal data class CloudLibraryListResult(
    val items: List<CloudLibraryItem>,
    val warningMessage: String? = null,
)

internal interface CloudLibraryProviderApi {
    val provider: DebridProvider

    fun handles(providerId: String): Boolean = provider.id == providerId

    suspend fun listItems(apiKey: String): Result<List<CloudLibraryItem>>

    suspend fun listItems(credential: DebridServiceCredential): Result<List<CloudLibraryItem>> =
        listItems(credential.apiKey)

    /**
     * Like [listItems] but lets a provider report a partial result.
     * A warning means the items must not be cached as a complete,
     * fresh library.
     */
    suspend fun listItemsResult(
        credential: DebridServiceCredential,
    ): Result<CloudLibraryListResult> =
        listItems(credential).map { items -> CloudLibraryListResult(items) }

    suspend fun resolvePlayback(
        apiKey: String,
        item: CloudLibraryItem,
        file: CloudLibraryFile,
    ): CloudLibraryPlaybackResult
}

internal object CloudLibraryProviderApis {
    private val registered = listOf(
        TorboxCloudLibraryProviderApi(),
        PremiumizeCloudLibraryProviderApi(),
        WebDavCloudLibraryProviderApi(),
    )

    fun all(): List<CloudLibraryProviderApi> = registered

    fun apiFor(providerId: String?): CloudLibraryProviderApi? {
        val normalized = DebridProviders.byId(providerId)?.id ?: return null
        return registered.firstOrNull { it.provider.id == normalized }
    }
}
