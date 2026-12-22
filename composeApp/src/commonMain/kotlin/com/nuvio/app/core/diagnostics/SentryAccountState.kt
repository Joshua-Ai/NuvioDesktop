package com.nuvio.app.core.diagnostics

/**
 * In-memory Sentry state that must not cross account or privacy boundaries
 * (sentry-final C2/C3). The SDK is not available to commonMain, so the
 * platform initializers implement this; iOS has no Sentry SDK.
 */
internal expect object SentryAccountState {
    /**
     * Sign-out/profile wipe: drop scope (breadcrumbs, extras, tags, user),
     * queued envelopes and any persisted early-crash buffer, so the next
     * account's first crash cannot carry the previous account's state.
     * The enabled/opt-out preference itself is a device setting and is
     * deliberately not touched here.
     */
    fun clearForAccountChange()

    /** Entering private viewing: drop breadcrumbs recorded before it. */
    fun clearBreadcrumbs()
}
