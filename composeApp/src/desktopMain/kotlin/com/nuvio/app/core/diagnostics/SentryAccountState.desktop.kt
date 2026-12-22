package com.nuvio.app.core.diagnostics

internal actual object SentryAccountState {
    actual fun clearForAccountChange() = SentryInitializer.clearAccountState()

    actual fun clearBreadcrumbs() = SentryInitializer.clearBreadcrumbs()
}
