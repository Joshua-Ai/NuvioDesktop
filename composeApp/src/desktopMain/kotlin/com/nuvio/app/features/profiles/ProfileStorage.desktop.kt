package com.nuvio.app.features.profiles

import com.nuvio.app.core.storage.DesktopStorage

internal actual object ProfileStorage {
    // Secure store, same name as the legacy plain store: DesktopStorage
    // upgrades it in place and re-encrypts the existing payload, so
    // cached (including anonymous, local-only) profiles survive. The
    // payload carries pinEnabled flags that gate the offline PIN
    // prompt, so it must not be plain-file editable.
    private val store = DesktopStorage.secureStore("nuvio_profiles")

    actual fun loadPayload(): String? = store.getString("profiles")

    actual fun savePayload(payload: String) {
        store.putString("profiles", payload)
    }
}
