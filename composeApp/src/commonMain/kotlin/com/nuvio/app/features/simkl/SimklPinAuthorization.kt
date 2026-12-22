package com.nuvio.app.features.simkl

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class SimklPinResponse(
    val result: String? = null,
    val message: String? = null,
    @SerialName("device_code") val deviceCode: String? = null,
    @SerialName("user_code") val userCode: String? = null,
    @SerialName("verification_uri") val verificationUri: String? = null,
    @SerialName("verification_url") val verificationUrl: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    val interval: Int? = null,
    @SerialName("access_token") val accessToken: String? = null,
)

internal data class SimklPendingPinAuthorization(
    val userCode: String,
    val verificationUrl: String,
    val intervalSeconds: Int,
    val expiresAtEpochMs: Long,
)

internal sealed interface SimklPinPollResult {
    data class Authorized(val accessToken: String) : SimklPinPollResult
    data object Pending : SimklPinPollResult
    data object Gone : SimklPinPollResult
    data object Failed : SimklPinPollResult
}

internal fun SimklPinResponse.toPendingAuthorization(
    nowEpochMs: Long,
): SimklPendingPinAuthorization? {
    if (!result.equals("OK", ignoreCase = true)) return null
    val code = userCode?.trim()?.takeIf(String::isNotEmpty) ?: return null
    val url = verificationUri?.trim()?.takeIf(String::isNotEmpty)
        ?: verificationUrl?.trim()?.takeIf(String::isNotEmpty)
        ?: return null
    val lifetimeSeconds = expiresIn?.coerceAtLeast(1L) ?: 900L
    return SimklPendingPinAuthorization(
        userCode = code,
        verificationUrl = url,
        intervalSeconds = interval?.coerceAtLeast(1) ?: 5,
        expiresAtEpochMs = nowEpochMs + lifetimeSeconds * 1_000L,
    )
}

internal fun SimklPinResponse.toPollResult(): SimklPinPollResult = when {
    !deviceCode.isNullOrBlank() -> SimklPinPollResult.Gone
    result.equals("OK", ignoreCase = true) && !accessToken.isNullOrBlank() ->
        SimklPinPollResult.Authorized(accessToken.trim())
    result.equals("KO", ignoreCase = true) -> SimklPinPollResult.Pending
    else -> SimklPinPollResult.Failed
}

internal fun isSimklPinAuthorizationExpired(
    expiresAtEpochMs: Long?,
    nowEpochMs: Long,
): Boolean = expiresAtEpochMs == null || nowEpochMs >= expiresAtEpochMs

/** How the current grant was obtained; persisted so a restored session keeps its origin. */
enum class SimklAuthenticationMethod(val storageValue: String) {
    BROWSER_REDIRECT("browser_redirect"),
    DEVICE_CODE("device_code"),
    ;

    companion object {
        fun fromStorageValue(value: String?): SimklAuthenticationMethod =
            entries.firstOrNull { it.storageValue.equals(value, ignoreCase = true) } ?: BROWSER_REDIRECT
    }
}

internal const val SIMKL_GRANT_AUTHORIZATION_CODE = "authorization_code"
internal const val SIMKL_GRANT_REFRESH_TOKEN = "refresh_token"

/**
 * Request body for the token endpoint. Simkl accepts JSON as long as every value is a plain
 * string, so only the fields relevant to the grant are populated and nulls are omitted.
 */
@Serializable
internal data class SimklTokenRequest(
    @SerialName("grant_type") val grantType: String,
    @SerialName("client_id") val clientId: String,
    val code: String? = null,
    @SerialName("redirect_uri") val redirectUri: String? = null,
    @SerialName("code_verifier") val codeVerifier: String? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
)

/** Shared success response of a token grant (RFC 6749 section 5.1). */
@Serializable
internal data class SimklTokenResponse(
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("token_type") val tokenType: String? = null,
    val scope: String? = null,
    @SerialName("expires_in") val expiresIn: Long? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
)

/** Request body for `POST /oauth2/revoke` (RFC 7009). */
@Serializable
internal data class SimklRevokeRequest(
    val token: String,
    @SerialName("client_id") val clientId: String,
)

/**
 * Whether a token-refresh failure means the grant is gone for good (revoked or expired refresh
 * token, or a client that is not registered for AUTH V2). Anything else is transient and must not
 * throw away the stored refresh token.
 */
internal fun isSimklDefinitiveTokenRejection(status: Int?, errorCode: String?): Boolean =
    status == 401 || errorCode in setOf("invalid_grant", "invalid_client", "unauthorized_client")
