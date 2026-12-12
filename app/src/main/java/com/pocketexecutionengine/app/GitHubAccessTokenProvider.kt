package com.pocketexecutionengine.app

import java.time.Instant

/**
 * Small persistence boundary so token refresh policy can be tested without Android APIs.
 */
interface GitHubCredentialRepository {
    fun readCredentials(): GitHubOAuthCredentials?
    fun saveCredentials(credentials: GitHubOAuthCredentials)
}

class AndroidGitHubCredentialRepository(
    private val tokenStore: GitHubTokenStore
) : GitHubCredentialRepository {
    override fun readCredentials(): GitHubOAuthCredentials? = tokenStore.readCredentials()

    override fun saveCredentials(credentials: GitHubOAuthCredentials) {
        tokenStore.saveCredentials(credentials)
    }
}

/**
 * Supplies a usable access token and rotates refresh credentials before expiry.
 * The provider never logs or exposes credential values beyond the HTTP client.
 */
class GitHubAccessTokenProvider(
    private val clientIdProvider: () -> String,
    private val credentials: GitHubCredentialRepository,
    private val deviceFlowClient: GitHubAppDeviceFlowClient = GitHubAppDeviceFlowClient(),
    private val clock: () -> Instant = { Instant.now() },
    private val refreshSkewSeconds: Long = 60
) {
    @Synchronized
    operator fun invoke(): String {
        require(refreshSkewSeconds >= 0) { "Refresh skew must not be negative" }
        val current = credentials.readCredentials()
            ?: throw IllegalStateException("GitHub is not connected on this device")
        val now = clock()
        val expiry = current.accessTokenExpiresAt
        if (expiry == null || expiry.isAfter(now.plusSeconds(refreshSkewSeconds))) {
            return current.accessToken
        }

        val refreshToken = current.refreshToken
            ?: throw IllegalStateException("GitHub access token expired and no refresh token is available")
        val refreshExpiry = current.refreshTokenExpiresAt
        if (refreshExpiry != null && !refreshExpiry.isAfter(now)) {
            throw IllegalStateException("GitHub refresh token expired. Reconnect GitHub.")
        }

        val clientId = clientIdProvider().trim()
        require(clientId.isNotBlank()) { "GitHub App Client ID is not configured" }
        val refreshed = deviceFlowClient.refreshCredentials(clientId, refreshToken)
        require(refreshed.accessToken.isNotBlank()) { "GitHub returned an empty access token" }
        val rotated = refreshed.copy(
            refreshToken = refreshed.refreshToken ?: refreshToken,
            refreshTokenExpiresAt = refreshed.refreshTokenExpiresAt ?: refreshExpiry
        )
        credentials.saveCredentials(rotated)
        return rotated.accessToken
    }
}
