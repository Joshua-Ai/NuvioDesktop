package com.nuvio.app.features.settings

import com.nuvio.app.core.diagnostics.SentryConfig
import com.nuvio.app.core.storage.DesktopStorage
import java.nio.file.Files
import java.nio.file.Path

internal actual object SentrySettingsPlatform {
    actual val crashReportsSupported: Boolean = SentryConfig.DESKTOP_DSN.isNotBlank()
    actual val usesDesktopCopy: Boolean = true
}

internal actual object SentrySettingsStorage {
    private const val enabledKey = "enabled"
    private val store = DesktopStorage.store("nuvio_sentry_settings")

    // Opt-out tombstone outside the account-wiped app-data root
    // (swarm3/sentry.md C2): sign-out wipes DesktopStorage.rootDir, which
    // used to erase the opt-out and silently re-enroll the next account
    // (default is on). The cache dir survives sign-out; only an explicit
    // re-enable removes the tombstone. Residual: wiping both app data and
    // the OS cache still resets to the default -- the durable fix is
    // preserving this store in PlatformLocalAccountDataCleaner, like the
    // subtitle device preferences.
    private fun optOutTombstone(): Path =
        DesktopStorage.cacheDir.resolve("sentry-opted-out")

    actual fun loadEnabled(): Boolean? {
        if (runCatching { Files.exists(optOutTombstone()) }.getOrDefault(false)) {
            return false
        }
        return if (store.contains(enabledKey)) store.getBoolean(enabledKey) else null
    }

    actual fun saveEnabled(enabled: Boolean) {
        store.putBoolean(enabledKey, enabled)
        runCatching {
            if (enabled) {
                Files.deleteIfExists(optOutTombstone())
            } else {
                Files.createDirectories(optOutTombstone().parent)
                Files.writeString(optOutTombstone(), "1")
            }
        }
    }
}
