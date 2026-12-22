package com.nuvio.app.features.settings

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.app.core.diagnostics.SentryConfig
import java.io.File

internal actual object SentrySettingsPlatform {
    // Blank DSN (self-built/fork): hide the row instead of showing a
    // toggle that does nothing, matching desktop (sentry-final C6).
    actual val crashReportsSupported: Boolean = SentryConfig.DSN.isNotBlank()
    actual val usesDesktopCopy: Boolean = false
}

internal actual object SentrySettingsStorage {
    private const val preferencesName = "nuvio_sentry_settings"
    private const val enabledKey = "enabled"

    private var preferences: SharedPreferences? = null
    private var appContext: Context? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
        preferences = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    }

    // Opt-out tombstone in filesDir (swarm3/sentry.md C2): sign-out used
    // to delete the nuvio_sentry_settings preferences, erasing the opt-out
    // and silently re-enrolling the next account (default is on). The
    // cleaner no longer deletes that store; the tombstone stays as
    // belt-and-braces. Only an explicit re-enable removes it.
    private fun optOutTombstone(): File? =
        appContext?.let { File(it.filesDir, "sentry-opted-out") }

    actual fun loadEnabled(): Boolean? {
        if (optOutTombstone()?.exists() == true) return false
        return preferences?.let { prefs ->
            if (prefs.contains(enabledKey)) prefs.getBoolean(enabledKey, true) else null
        }
    }

    actual fun saveEnabled(enabled: Boolean) {
        preferences
            ?.edit()
            ?.putBoolean(enabledKey, enabled)
            ?.apply()
        runCatching {
            val tombstone = optOutTombstone() ?: return
            if (enabled) tombstone.delete() else tombstone.writeText("1")
        }
    }
}
