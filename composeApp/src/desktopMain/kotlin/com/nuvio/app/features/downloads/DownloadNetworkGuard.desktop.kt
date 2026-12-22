package com.nuvio.app.features.downloads

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Desktop has no metered/mobile-data distinction for downloads: the network
 * is always allowed and the Wi-Fi-only setting is not offered.
 */
internal actual object DownloadNetworkGuard {
    private val _transportState = MutableStateFlow(true)
    actual val transportState: StateFlow<Boolean> = _transportState.asStateFlow()

    actual fun isOnWifi(): Boolean = true
}
