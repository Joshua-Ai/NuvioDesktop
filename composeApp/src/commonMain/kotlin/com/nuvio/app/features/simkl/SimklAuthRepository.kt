package com.nuvio.app.features.simkl

import co.touchlab.kermit.Logger
import com.nuvio.app.isDesktop
import com.nuvio.app.features.tracking.TrackingAuthProvider
import com.nuvio.app.features.tracking.TrackingCapability
import com.nuvio.app.features.tracking.TrackingProviderDescriptor
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import com.nuvio.app.features.tracking.TrackingRefreshIntent
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object SimklAuthRepository : TrackingAuthProvider {
    private val log = Logger.withTag("SimklAuth")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val authorizationMutex = Mutex()
    private val refreshMutex = Mutex()

    private val _uiState = MutableStateFlow(SimklAuthUiState())
    val uiState: StateFlow<SimklAuthUiState> = _uiState.asStateFlow()

    private val _isAuthenticated = MutableStateFlow(false)
    override val isAuthenticated: StateFlow<Boolean> = _isAuthenticated.asStateFlow()

    override val descriptor = TrackingProviderDescriptor(
        id = TrackingProviderId.SIMKL,
        displayName = "Simkl",
        capabilities = setOf(
            TrackingCapability.AUTHENTICATION,
            TrackingCapability.LIBRARY_READ,
            TrackingCapability.LIBRARY_WRITE,
            TrackingCapability.WATCHED_READ,
            TrackingCapability.WATCHED_WRITE,
            TrackingCapability.PROGRESS_READ,
            TrackingCapability.PROGRESS_WRITE,
            TrackingCapability.SCROBBLE,
            TrackingCapability.RATINGS,
        ),
    )

    private var hasLoaded = false
    private var profileGeneration = 0L
    private var storedState = SimklStoredAuthState()
    private var accessToken: String? = null
    private var refreshToken: String? = null
    private var authenticationMethod = SimklAuthenticationMethod.BROWSER_REDIRECT
    private var pinPollingJob: Job? = null

    init {
        TrackingProviderRegistry.register(this)
    }

    override fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
    }

    override fun onProfileChanged() {
        loadFromDisk()
    }

    override fun clearLocalState() {
        pinPollingJob?.cancel()
        pinPollingJob = null
        hasLoaded = false
        profileGeneration += 1L
        storedState = SimklStoredAuthState()
        accessToken = null
        refreshToken = null
        authenticationMethod = SimklAuthenticationMethod.BROWSER_REDIRECT
        publish()
    }

    override fun removeStoredProfile(profileId: Int) {
        SimklAuthStorage.removeProfile(profileId)
    }

    fun snapshot(): SimklAuthUiState {
        ensureLoaded()
        return uiState.value
    }

    fun hasRequiredCredentials(): Boolean = SimklConfig.CLIENT_ID.isNotBlank()

    fun onConnectRequested(): String? {
        ensureLoaded()
        if (!hasRequiredCredentials()) {
            publish(error = SimklAuthError.MISSING_CLIENT_ID)
            return null
        }

        if (isDesktop) {
            return startPinAuthorization()
        }

        pinPollingJob?.cancel()
        pinPollingJob = null
        clearPendingAuthorization()
        authenticationMethod = SimklAuthenticationMethod.BROWSER_REDIRECT
        val material = generateSimklPkceMaterial()
        SimklAuthStorage.saveCodeVerifier(material.verifier)
        storedState = storedState.copy(
            pendingAuthorizationState = material.state,
            pendingAuthorizationStartedAtEpochMs = SimklPlatformClock.nowEpochMs(),
            authenticationMethod = authenticationMethod.storageValue,
        )
        persistMetadata()
        publish(error = null)
        return authorizationUrl(material)
    }

    /**
     * Desktop sign-in uses the Simkl PIN (device-code) flow: request a user code, show it with
     * the verification page, and poll until the user approves it there. Returns the verification
     * URL to open when a code is already pending; a fresh request completes asynchronously and
     * publishes the code through [uiState], so it returns null.
     */
    private fun startPinAuthorization(): String? {
        val existingVerificationUrl = storedState.pendingPinVerificationUrl
            ?.takeIf { storedState.hasPendingPinAuthorization }
            ?.takeUnless {
                isSimklPinAuthorizationExpired(
                    expiresAtEpochMs = storedState.pendingPinExpiresAtEpochMs,
                    nowEpochMs = SimklPlatformClock.nowEpochMs(),
                )
            }
        if (existingVerificationUrl != null) {
            publish(isLoading = false, error = null)
            startPinPollingIfNeeded()
            return existingVerificationUrl
        }

        pinPollingJob?.cancel()
        pinPollingJob = null
        clearPendingAuthorization()
        authenticationMethod = SimklAuthenticationMethod.DEVICE_CODE
        storedState = storedState.copy(authenticationMethod = authenticationMethod.storageValue)
        persistMetadata()
        publish(isLoading = true, error = null)
        val generation = profileGeneration
        scope.launch { requestPinAuthorization(generation) }
        return null
    }

    private suspend fun requestPinAuthorization(generation: Long) {
        val response = try {
            SimklApi.client.execute(
                SimklApiRequest(
                    method = SimklHttpMethod.GET,
                    path = SIMKL_PIN_PATH,
                    requiresAuthentication = false,
                    retryPolicy = SimklRetryPolicy.NEVER,
                ),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log.w { "Simkl PIN authorization request failed: ${error.message}" }
            if (profileGeneration == generation) failPinAuthorization()
            return
        }
        if (profileGeneration != generation) return

        val pending = runCatching { json.decodeFromString<SimklPinResponse>(response.body) }
            .getOrNull()
            ?.toPendingAuthorization(nowEpochMs = SimklPlatformClock.nowEpochMs())
        if (pending == null) {
            log.w { "Simkl PIN authorization response was not usable" }
            failPinAuthorization()
            return
        }

        storedState = storedState.copy(
            pendingAuthorizationState = null,
            pendingAuthorizationStartedAtEpochMs = SimklPlatformClock.nowEpochMs(),
            pendingPinUserCode = pending.userCode,
            pendingPinVerificationUrl = pending.verificationUrl,
            pendingPinIntervalSeconds = pending.intervalSeconds,
            pendingPinExpiresAtEpochMs = pending.expiresAtEpochMs,
        )
        persistMetadata()
        publish(isLoading = false, error = null)
        startPinPollingIfNeeded()
    }

    private fun startPinPollingIfNeeded() {
        if (!storedState.hasPendingPinAuthorization) return
        if (isSimklPinAuthorizationExpired(
                expiresAtEpochMs = storedState.pendingPinExpiresAtEpochMs,
                nowEpochMs = SimklPlatformClock.nowEpochMs(),
            )
        ) {
            clearPendingAuthorization()
            persistMetadata()
            publish(isLoading = false, error = SimklAuthError.AUTHORIZATION_EXPIRED)
            return
        }
        if (pinPollingJob?.isActive == true) return
        val userCode = storedState.pendingPinUserCode ?: return
        val generation = profileGeneration
        pinPollingJob = scope.launch { pollPinAuthorization(userCode, generation) }
    }

    private suspend fun pollPinAuthorization(userCode: String, generation: Long) {
        val intervalSeconds = storedState.pendingPinIntervalSeconds?.coerceAtLeast(1) ?: 5
        while (profileGeneration == generation &&
            storedState.pendingPinUserCode == userCode &&
            accessToken.isNullOrBlank()
        ) {
            if (isSimklPinAuthorizationExpired(
                    expiresAtEpochMs = storedState.pendingPinExpiresAtEpochMs,
                    nowEpochMs = SimklPlatformClock.nowEpochMs(),
                )
            ) {
                failPinAuthorization(SimklAuthError.AUTHORIZATION_EXPIRED)
                return
            }
            delay(intervalSeconds * 1_000L)
            if (profileGeneration != generation || storedState.pendingPinUserCode != userCode) return

            val response = try {
                SimklApi.client.execute(
                    SimklApiRequest(
                        method = SimklHttpMethod.GET,
                        path = "$SIMKL_PIN_PATH/${userCode.encodeURLParameter()}",
                        requiresAuthentication = false,
                        retryPolicy = SimklRetryPolicy.NEVER,
                    ),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                // A transient poll failure keeps the pending code; the next interval retries.
                log.d { "Simkl PIN poll failed: ${error.message}" }
                continue
            }
            if (profileGeneration != generation || storedState.pendingPinUserCode != userCode) return

            val result = runCatching { json.decodeFromString<SimklPinResponse>(response.body) }
                .getOrNull()
                ?.toPollResult()
                ?: SimklPinPollResult.Failed
            when (result) {
                is SimklPinPollResult.Authorized -> {
                    authorizationMutex.withLock {
                        if (profileGeneration == generation &&
                            storedState.pendingPinUserCode == userCode
                        ) {
                            applyTokens(SimklTokenResponse(accessToken = result.accessToken))
                        }
                    }
                    return
                }
                SimklPinPollResult.Pending -> Unit
                SimklPinPollResult.Gone,
                SimklPinPollResult.Failed,
                -> {
                    failPinAuthorization()
                    return
                }
            }
        }
    }

    private fun failPinAuthorization(error: SimklAuthError = SimklAuthError.TOKEN_EXCHANGE_FAILED) {
        clearPendingAuthorization()
        persistMetadata()
        publish(isLoading = false, error = error)
    }

    fun pendingAuthorizationUrl(): String? {
        ensureLoaded()
        if (isDesktop) {
            val verificationUrl = storedState.pendingPinVerificationUrl
                ?.takeIf { storedState.hasPendingPinAuthorization }
            if (verificationUrl == null) return null
            if (isSimklPinAuthorizationExpired(
                    expiresAtEpochMs = storedState.pendingPinExpiresAtEpochMs,
                    nowEpochMs = SimklPlatformClock.nowEpochMs(),
                )
            ) {
                pinPollingJob?.cancel()
                clearPendingAuthorization()
                persistMetadata()
                publish(error = SimklAuthError.AUTHORIZATION_EXPIRED)
                return null
            }
            startPinPollingIfNeeded()
            return verificationUrl
        }
        val state = storedState.pendingAuthorizationState?.takeIf(String::isNotBlank) ?: return null
        val verifier = SimklAuthStorage.loadCodeVerifier()?.takeIf(String::isNotBlank) ?: run {
            clearPendingAuthorization()
            persistMetadata()
            publish(error = SimklAuthError.AUTHORIZATION_EXPIRED)
            return null
        }
        if (isSimklAuthorizationExpired(
                startedAtEpochMs = storedState.pendingAuthorizationStartedAtEpochMs,
                nowEpochMs = SimklPlatformClock.nowEpochMs(),
            )
        ) {
            clearPendingAuthorization()
            persistMetadata()
            publish(error = SimklAuthError.AUTHORIZATION_EXPIRED)
            return null
        }
        return authorizationUrl(
            SimklPkceMaterial(
                verifier = verifier,
                challenge = SimklPkceCrypto.sha256(verifier.encodeToByteArray()).base64UrlWithoutPadding(),
                state = state,
            ),
        )
    }

    fun onCancelAuthorization() {
        ensureLoaded()
        pinPollingJob?.cancel()
        pinPollingJob = null
        profileGeneration += 1L
        clearPendingAuthorization()
        persistMetadata()
        publish(isLoading = false, error = null)
    }

    override fun handleAuthCallback(url: String): Boolean {
        ensureLoaded()
        if (isDesktop) return false
        return when (val callback = parseSimklAuthCallback(url, SimklConfig.REDIRECT_URI)) {
            SimklAuthCallback.NotSimkl -> false
            SimklAuthCallback.Invalid -> {
                clearPendingAuthorization()
                persistMetadata()
                publish(error = SimklAuthError.INVALID_CALLBACK)
                true
            }
            is SimklAuthCallback.AuthorizationCode -> {
                scope.launch { completeAuthorization(callback) }
                true
            }
        }
    }

    fun onDisconnectRequested() {
        ensureLoaded()
        // Revoking either token of an AUTH V2 grant revokes both (RFC 7009); best effort only.
        pinPollingJob?.cancel()
        pinPollingJob = null
        profileGeneration += 1L
        val tokenToRevoke = refreshToken ?: accessToken
        if (!tokenToRevoke.isNullOrBlank()) scope.launch { revokeToken(tokenToRevoke) }
        accessToken = null
        refreshToken = null
        SimklAuthStorage.saveAccessToken(null)
        SimklAuthStorage.saveRefreshToken(null)
        clearPendingAuthorization()
        storedState = SimklStoredAuthState()
        persistMetadata()
        SimklSyncRepository.clearLocalState()
        SimklRewatchConsentRepository.clear()
        publish(error = null)
    }

    /**
     * Returns a usable access token. AUTH V2 access tokens last seven days, so an expired (or
     * nearly expired) token is transparently refreshed with the stored refresh token first.
     */
    internal suspend fun authorizedAccessToken(): String? {
        ensureLoaded()
        val token = accessToken?.takeIf(String::isNotBlank)
        if (token != null && !isAccessTokenExpired()) return token
        if (token == null && refreshToken.isNullOrBlank()) return null
        return refreshAccessToken(rejectedToken = token)
    }

    /**
     * Exchanges the stored refresh token for a new access token (`grant_type=refresh_token`).
     *
     * Simkl refresh tokens do not rotate and slide for 180 days, but each refresh immediately
     * invalidates the previous access token, so refreshes are serialized and a caller holding a
     * token that was already replaced simply receives the current one.
     */
    internal suspend fun refreshAccessToken(rejectedToken: String?): String? = refreshMutex.withLock {
        ensureLoaded()
        val current = accessToken?.takeIf(String::isNotBlank)
        if (current != null && current != rejectedToken && !isAccessTokenExpired()) {
            return@withLock current
        }
        val storedRefreshToken = refreshToken?.takeIf(String::isNotBlank)
        if (storedRefreshToken == null) {
            // Legacy AUTH V1 tokens (or a lost refresh token) cannot be refreshed: re-authorize.
            invalidateCredentials(
                if (rejectedToken != null && !isAccessTokenExpired()) {
                    SimklAuthError.AUTHORIZATION_REVOKED
                } else {
                    SimklAuthError.AUTHORIZATION_EXPIRED
                },
            )
            return@withLock null
        }

        val response = try {
            SimklApi.client.execute(
                SimklApiRequest(
                    method = SimklHttpMethod.POST,
                    path = SIMKL_OAUTH2_TOKEN_PATH,
                    body = json.encodeToString(
                        SimklTokenRequest(
                            grantType = SIMKL_GRANT_REFRESH_TOKEN,
                            clientId = SimklConfig.CLIENT_ID,
                            refreshToken = storedRefreshToken,
                        ),
                    ),
                    requiresAuthentication = false,
                    retryPolicy = SimklRetryPolicy.NEVER,
                ),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: SimklApiException) {
            val status = error.status
            if (isSimklDefinitiveTokenRejection(status, error.errorCode)) {
                log.w { "Simkl token refresh rejected: HTTP $status ${error.errorCode}" }
                invalidateCredentials(SimklAuthError.AUTHORIZATION_REVOKED)
            } else {
                log.w { "Simkl token refresh failed: ${error.message}" }
                markAccessTokenStale(rejectedToken)
            }
            return@withLock null
        } catch (error: Throwable) {
            log.w { "Simkl token refresh failed: ${error.message}" }
            markAccessTokenStale(rejectedToken)
            return@withLock null
        }

        val token = parseTokenResponse(response.body)
        if (token == null) {
            log.w { "Simkl token refresh response was not usable" }
            markAccessTokenStale(rejectedToken)
            return@withLock null
        }
        storeTokens(token)
        publish(error = null)
        token.accessToken
    }

    internal fun onUnauthorizedResponse() {
        invalidateCredentials(SimklAuthError.AUTHORIZATION_REVOKED)
    }

    suspend fun refreshUserSettings(): String? {
        authorizedAccessToken() ?: return null
        return if (fetchAndStoreUserSettings()) storedState.username else null
    }

    /**
     * Returns the cached plan, refetching `/users/settings` once when it is still unknown or does
     * not prove Pro/VIP. Used to validate the rewatch setting at the moment the user enables it.
     */
    suspend fun ensurePlanLoaded(): String? {
        authorizedAccessToken() ?: return storedState.accountType
        if (isSimklRewatchPlanEligible(storedState.accountType)) return storedState.accountType
        fetchAndStoreUserSettings()
        return storedState.accountType
    }

    /**
     * Corrects the cached plan when the account says rewatches are not part of it.
     *
     * Simkl answers a stop with `rewatch_status: "pro_required"` when the account can no longer record
     * rewatches, and its guide names that answer as the moment to correct the cached plan. Without the
     * correction every rewatch decision would keep being made against a plan the account no longer has,
     * so the flag would keep going out and each rewatch would be dropped.
     *
     * Only the plan is written. The user's own setting and the sessions already on their account are
     * left alone, so an account that resubscribes finds everything as it was: a plan that does not
     * prove Pro or VIP is read again, which is where the upgrade is picked up.
     *
     * Answers whether the plan was corrected, so a caller can tell a real correction from an account
     * that was on a plan without rewatches already.
     */
    suspend fun markPlanAsFree(): Boolean {
        ensureLoaded()
        authorizedAccessToken() ?: return false
        val current = storedState
        if (!isSimklRewatchPlanEligible(current.accountType)) return false
        storedState = current.copy(accountType = SIMKL_FREE_PLAN)
        persistMetadata()
        return true
    }

    internal suspend fun synchronizeUserSettings(activityWatermark: String?) {
        authorizedAccessToken() ?: return
        when (simklSettingsRefreshAction(storedState, activityWatermark)) {
            SimklSettingsRefreshAction.NONE -> Unit
            SimklSettingsRefreshAction.RECORD_WATERMARK -> {
                storedState = storedState.copy(settingsActivityWatermark = activityWatermark)
                persistMetadata()
            }
            SimklSettingsRefreshAction.FETCH -> {
                fetchAndStoreUserSettings(activityWatermark)
            }
        }
    }

    private suspend fun completeAuthorization(callback: SimklAuthCallback.AuthorizationCode) =
        authorizationMutex.withLock {
            publish(isLoading = true, error = null)
            val expectedState = storedState.pendingAuthorizationState
            val verifier = SimklAuthStorage.loadCodeVerifier()
            val isExpired = isSimklAuthorizationExpired(
                startedAtEpochMs = storedState.pendingAuthorizationStartedAtEpochMs,
                nowEpochMs = SimklPlatformClock.nowEpochMs(),
            )
            if (expectedState.isNullOrBlank() || verifier.isNullOrBlank() || isExpired) {
                clearPendingAuthorization()
                persistMetadata()
                publish(isLoading = false, error = SimklAuthError.AUTHORIZATION_EXPIRED)
                return@withLock
            }
            if (!constantTimeEquals(callback.state, expectedState)) {
                clearPendingAuthorization()
                persistMetadata()
                publish(isLoading = false, error = SimklAuthError.INVALID_CALLBACK_STATE)
                return@withLock
            }

            val request = SimklTokenRequest(
                grantType = SIMKL_GRANT_AUTHORIZATION_CODE,
                clientId = SimklConfig.CLIENT_ID,
                code = callback.code,
                redirectUri = SimklConfig.REDIRECT_URI,
                codeVerifier = verifier,
            )
            val response = try {
                SimklApi.client.execute(
                    SimklApiRequest(
                        method = SimklHttpMethod.POST,
                        path = "/oauth/token",
                        body = json.encodeToString(request),
                        requiresAuthentication = false,
                        retryPolicy = SimklRetryPolicy.NEVER,
                    ),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                log.w { "Simkl token exchange failed: ${error.message}" }
                clearPendingAuthorization()
                persistMetadata()
                publish(isLoading = false, error = SimklAuthError.TOKEN_EXCHANGE_FAILED)
                return@withLock
            }
            val token = parseTokenResponse(response.body)
            if (token == null) {
                clearPendingAuthorization()
                persistMetadata()
                publish(isLoading = false, error = SimklAuthError.INVALID_TOKEN_RESPONSE)
                return@withLock
            }

            applyTokens(token)
        }

    private fun parseTokenResponse(body: String): SimklTokenResponse? =
        runCatching { json.decodeFromString<SimklTokenResponse>(body) }
            .getOrNull()
            ?.takeIf { it.accessToken.isNotBlank() }

    /** Persists an `/oauth2/token` response; the refresh token is kept when one isn't returned. */
    private fun storeTokens(token: SimklTokenResponse) {
        accessToken = token.accessToken
        SimklAuthStorage.saveAccessToken(token.accessToken)
        token.refreshToken?.takeIf(String::isNotBlank)?.let { newRefreshToken ->
            refreshToken = newRefreshToken
            SimklAuthStorage.saveRefreshToken(newRefreshToken)
        }
        storedState = storedState.copy(
            tokenExpiresAtEpochMs = token.expiresIn
                ?.takeIf { seconds -> seconds > 0L }
                ?.let { seconds -> SimklPlatformClock.nowEpochMs() + seconds * 1_000L },
        )
        persistMetadata()
    }

    private fun isAccessTokenExpired(): Boolean {
        val expiresAt = storedState.tokenExpiresAtEpochMs ?: return false
        return SimklPlatformClock.nowEpochMs() >= expiresAt - TOKEN_EXPIRY_SKEW_MS
    }

    /**
     * A refresh failed for a transient reason: keep the refresh token so the session survives, but
     * make sure a token the server already rejected is refreshed before it is sent again.
     */
    private fun markAccessTokenStale(rejectedToken: String?) {
        if (rejectedToken == null || rejectedToken != accessToken) return
        storedState = storedState.copy(tokenExpiresAtEpochMs = 0L)
        persistMetadata()
    }

    private suspend fun revokeToken(token: String) {
        try {
            SimklApi.client.execute(
                SimklApiRequest(
                    method = SimklHttpMethod.POST,
                    path = SIMKL_OAUTH2_REVOKE_PATH,
                    body = json.encodeToString(
                        SimklRevokeRequest(token = token, clientId = SimklConfig.CLIENT_ID),
                    ),
                    requiresAuthentication = false,
                    retryPolicy = SimklRetryPolicy.NEVER,
                ),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log.d { "Simkl token revocation failed: ${error.message}" }
        }
    }

    private suspend fun applyTokens(token: SimklTokenResponse) {
        clearPendingAuthorization()
        storeTokens(token)
        publish(isLoading = false, error = null)
        fetchAndStoreUserSettings()
        SimklSyncRepository.refreshAsync(
            intent = TrackingRefreshIntent.INVALIDATED,
            origin = SimklRefreshOrigin.AUTHORIZATION,
        )
    }

    private suspend fun fetchAndStoreUserSettings(activityWatermark: String? = null): Boolean {
        val response = try {
            SimklApi.client.execute(
                SimklApiRequest(
                    method = SimklHttpMethod.POST,
                    path = "/users/settings",
                ),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            log.w { "Failed to fetch Simkl user settings: ${error.message}" }
            return false
        }
        val settings = runCatching { json.decodeFromString<SimklUserSettingsResponse>(response.body) }
            .getOrNull() ?: return false
        storedState = storedState.copy(
            username = settings.user?.name,
            accountId = settings.account?.id,
            accountType = settings.account?.type?.takeIf(String::isNotBlank) ?: storedState.accountType,
            hasFetchedUserSettings = true,
            settingsActivityWatermark = activityWatermark ?: storedState.settingsActivityWatermark,
        )
        persistMetadata()
        publish(error = null)
        return true
    }

    private fun loadFromDisk() {
        pinPollingJob?.cancel()
        profileGeneration += 1L
        hasLoaded = true
        storedState = SimklAuthStorage.loadMetadataPayload()
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { payload ->
                runCatching { json.decodeFromString<SimklStoredAuthState>(payload) }
                    .onFailure { error -> log.w { "Failed to parse Simkl auth metadata: ${error.message}" } }
                    .getOrNull()
            }
            ?: SimklStoredAuthState()
        authenticationMethod = SimklAuthenticationMethod.fromStorageValue(storedState.authenticationMethod)
        accessToken = SimklAuthStorage.loadAccessToken()?.takeIf(String::isNotBlank)
        refreshToken = SimklAuthStorage.loadRefreshToken()?.takeIf(String::isNotBlank)
        // An expired AUTH V2 access token is refreshed on next use; without a refresh token the
        // session is over and the user has to reconnect.
        if (accessToken != null && refreshToken == null && isAccessTokenExpired()) {
            accessToken = null
            SimklAuthStorage.saveAccessToken(null)
            storedState = SimklStoredAuthState(authenticationMethod = storedState.authenticationMethod)
            persistMetadata()
        }
        val pendingExpired = when {
            storedState.hasPendingPinAuthorization -> isSimklPinAuthorizationExpired(
                expiresAtEpochMs = storedState.pendingPinExpiresAtEpochMs,
                nowEpochMs = SimklPlatformClock.nowEpochMs(),
            )
            storedState.hasPendingAuthorization -> isSimklAuthorizationExpired(
                startedAtEpochMs = storedState.pendingAuthorizationStartedAtEpochMs,
                nowEpochMs = SimklPlatformClock.nowEpochMs(),
            )
            else -> false
        }
        if (pendingExpired) {
            clearPendingAuthorization()
            persistMetadata()
        }
        publish(error = null)
        // A PIN code approved while the app was closed is picked up by resuming its poll.
        if (isDesktop) startPinPollingIfNeeded()
    }

    private fun invalidateCredentials(error: SimklAuthError) {
        pinPollingJob?.cancel()
        pinPollingJob = null
        accessToken = null
        refreshToken = null
        SimklAuthStorage.saveAccessToken(null)
        SimklAuthStorage.saveRefreshToken(null)
        clearPendingAuthorization()
        storedState = SimklStoredAuthState(authenticationMethod = storedState.authenticationMethod)
        persistMetadata()
        SimklSyncRepository.clearLocalState()
        publish(isLoading = false, error = error)
    }

    private fun clearPendingAuthorization() {
        SimklAuthStorage.saveCodeVerifier(null)
        storedState = storedState.copy(
            pendingAuthorizationState = null,
            pendingAuthorizationStartedAtEpochMs = null,
            pendingPinUserCode = null,
            pendingPinVerificationUrl = null,
            pendingPinIntervalSeconds = null,
            pendingPinExpiresAtEpochMs = null,
        )
    }

    private fun persistMetadata() {
        SimklAuthStorage.saveMetadataPayload(json.encodeToString(storedState))
    }

    private fun publish(
        isLoading: Boolean = _uiState.value.isLoading,
        error: SimklAuthError? = _uiState.value.error,
    ) {
        val authenticated = !accessToken.isNullOrBlank() || !refreshToken.isNullOrBlank()
        _isAuthenticated.value = authenticated
        _uiState.value = SimklAuthUiState(
            mode = when {
                authenticated -> SimklConnectionMode.CONNECTED
                storedState.hasPendingAuthorization -> SimklConnectionMode.AWAITING_APPROVAL
                else -> SimklConnectionMode.DISCONNECTED
            },
            credentialsConfigured = hasRequiredCredentials(),
            isLoading = isLoading,
            username = storedState.username,
            accountId = storedState.accountId,
            accountType = storedState.accountType,
            tokenExpiresAtEpochMs = storedState.tokenExpiresAtEpochMs,
            pendingAuthorizationStartedAtEpochMs = storedState.pendingAuthorizationStartedAtEpochMs,
            usesPinFlow = isDesktop,
            pendingPinUserCode = storedState.pendingPinUserCode
                ?.takeIf { storedState.hasPendingPinAuthorization },
            pendingPinVerificationUrl = storedState.pendingPinVerificationUrl
                ?.takeIf { storedState.hasPendingPinAuthorization },
            pendingPinExpiresAtEpochMs = storedState.pendingPinExpiresAtEpochMs
                ?.takeIf { storedState.hasPendingPinAuthorization },
            error = error,
        )
    }

    private fun authorizationUrl(material: SimklPkceMaterial): String =
        buildSimklAuthorizationUrl(
            clientId = SimklConfig.CLIENT_ID,
            redirectUri = SimklConfig.REDIRECT_URI,
            appName = SimklConfig.APP_NAME,
            appVersion = simklAppVersion,
            material = material,
        )

    private const val TOKEN_EXPIRY_SKEW_MS = 60_000L
}

@Serializable
private data class SimklUserSettingsResponse(
    val user: SimklUser? = null,
    val account: SimklAccount? = null,
)

@Serializable
private data class SimklUser(
    val name: String? = null,
)

@Serializable
private data class SimklAccount(
    val id: Long? = null,
    val type: String? = null,
)
