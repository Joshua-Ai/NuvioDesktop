package com.nuvio.app.core.diagnostics

// No Sentry SDK on iOS: nothing in memory to clear.
internal actual object SentryAccountState {
    actual fun clearForAccountChange() = Unit

    actual fun clearBreadcrumbs() = Unit
}
