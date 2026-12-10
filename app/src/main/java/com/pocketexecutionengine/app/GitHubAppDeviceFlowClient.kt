package com.pocketexecutionengine.app

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant

data class GitHubDeviceAuthorization(
    val deviceCode: String,
    val userCode: String,
    val verificationUri: String,
    val expiresAt: Instant,
    val intervalSeconds: Long
)

data class GitHubOAuthCredentials(
    val accessToken: String,
    val refreshToken: String?,
    val accessTokenExpiresAt: Instant?,
    val refreshTokenExpiresAt: Instant?
)

sealed class GitHubDevicePollResult {
    data class Authorized(val credentials: GitHubOAuthCredentials) : GitHubDevicePollResult()
    data object Pending : GitHubDevicePollResult()
    data class SlowDown(val nextIntervalSeconds: Long) : GitHubDevicePollResult()
    data object Expired : GitHubDevicePollResult()
    data object Denied : GitHubDevicePollResult()
    data class Failed(val code: String, val description: String?) : GitHubDevicePollResult()
}

fun interface GitHubOAuthTransport {
    fun postForm(url: String, encodedBody: String): GitHubHttpResponse
}

/**
 * GitHub App OAuth Device Flow adapter. Device Flow must be enabled in the
 * GitHub App settings. The client ID is public configuration, never a secret.
 */
class GitHubAppDeviceFlowClient(
    private val transport: GitHubOAuthTransport = UrlConnectionGitHubOAuthTransport
) {
    fun requestDeviceAuthorization(
        clientId: String,
        repositoryId: Long? = null
    ): GitHubDeviceAuthorization {
        validateClientId(clientId)
        require(repositoryId == null || repositoryId > 0) { "Invalid repository ID" }

        val fields = linkedMapOf("client_id" to clientId)
        repositoryId?.let { fields["repository_id"] = it.toString() }
        val response = transport.postForm(DEVICE_CODE_URL, encodeForm(fields))
        if (response.statusCode !in 200..299) {
            throw GitHubApiException(response.statusCode, response.body)
        }

        val json = JSONObject(response.body)
        val deviceCode = json.optString("device_code")
        val userCode = json.optString("user_code")
        val verificationUri = json.optString("verification_uri")
        val expiresIn = json.optLong("expires_in")
        val interval = json.optLong("interval", DEFAULT_INTERVAL_SECONDS)
        require(deviceCode.matches(Regex("[A-Fa-f0-9]{40}"))) { "GitHub returned an invalid device code" }
        require(userCode.isNotBlank() && userCode != "null") { "GitHub returned an invalid user code" }
        require(verificationUri == VERIFICATION_URI) { "GitHub returned an unexpected verification URL" }
        require(expiresIn in 1..MAX_DEVICE_CODE_LIFETIME_SECONDS) { "GitHub returned an invalid device-code lifetime" }
        require(interval in 1..MAX_POLL_INTERVAL_SECONDS) { "GitHub returned an invalid polling interval" }

        return GitHubDeviceAuthorization(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUri = verificationUri,
            expiresAt = Instant.now().plusSeconds(expiresIn),
            intervalSeconds = interval
        )
    }

    fun pollForAuthorization(
        clientId: String,
        authorization: GitHubDeviceAuthorization,
        currentIntervalSeconds: Long = authorization.intervalSeconds
    ): GitHubDevicePollResult {
        validateClientId(clientId)
        require(currentIntervalSeconds in 1..MAX_POLL_INTERVAL_SECONDS) { "Invalid polling interval" }
        if (!Instant.now().isBefore(authorization.expiresAt)) return GitHubDevicePollResult.Expired
        require(authorization.deviceCode.matches(Regex("[A-Fa-f0-9]{40}"))) {
            "Invalid device authorization state"
        }

        val response = transport.postForm(
            ACCESS_TOKEN_URL,
            encodeForm(
                linkedMapOf(
                    "client_id" to clientId,
                    "device_code" to authorization.deviceCode,
                    "grant_type" to DEVICE_GRANT_TYPE
                )
            )
        )
        val json = try {
            JSONObject(response.body)
        } catch (_: Exception) {
            return GitHubDevicePollResult.Failed(
                "invalid_response",
                "GitHub returned an unreadable authorization response"
            )
        }

        val error = json.optString("error").takeUnless { it.isBlank() || it == "null" }
        if (error != null) {
            val description = json.optString("error_description").takeUnless { it.isBlank() || it == "null" }
            return when (error) {
                "authorization_pending" -> GitHubDevicePollResult.Pending
                "slow_down" -> GitHubDevicePollResult.SlowDown(
                    (currentIntervalSeconds + SLOW_DOWN_INCREMENT_SECONDS)
                        .coerceAtMost(MAX_POLL_INTERVAL_SECONDS)
                )
                "expired_token" -> GitHubDevicePollResult.Expired
                "access_denied" -> GitHubDevicePollResult.Denied
                else -> GitHubDevicePollResult.Failed(error, description)
            }
        }

        if (response.statusCode !in 200..299) {
            return GitHubDevicePollResult.Failed(
                "http_${response.statusCode}",
                json.optString("message").takeUnless { it.isBlank() || it == "null" }
            )
        }

        val accessToken = json.optString("access_token")
        if (accessToken.isBlank() || accessToken == "null") {
            return GitHubDevicePollResult.Failed("invalid_response", "GitHub response did not contain an access token")
        }

        val now = Instant.now()
        val accessExpiresIn = json.optLong("expires_in", -1)
        val refreshExpiresIn = json.optLong("refresh_token_expires_in", -1)
        return GitHubDevicePollResult.Authorized(
            GitHubOAuthCredentials(
                accessToken = accessToken,
                refreshToken = json.optString("refresh_token").takeUnless { it.isBlank() || it == "null" },
                accessTokenExpiresAt = accessExpiresIn.takeIf { it > 0 }?.let(now::plusSeconds),
                refreshTokenExpiresAt = refreshExpiresIn.takeIf { it > 0 }?.let(now::plusSeconds)
            )
        )
    }

    fun refreshCredentials(clientId: String, refreshToken: String): GitHubOAuthCredentials {
        validateClientId(clientId)
        require(refreshToken.isNotBlank()) { "Refresh token must not be blank" }
        val response = transport.postForm(
            ACCESS_TOKEN_URL,
            encodeForm(
                linkedMapOf(
                    "client_id" to clientId,
                    "grant_type" to "refresh_token",
                    "refresh_token" to refreshToken
                )
            )
        )
        if (response.statusCode !in 200..299) {
            throw GitHubApiException(response.statusCode, response.body)
        }
        val json = JSONObject(response.body)
        val accessToken = json.optString("access_token")
        require(accessToken.isNotBlank() && accessToken != "null") {
            "GitHub refresh response did not contain an access token"
        }
        val now = Instant.now()
        val accessExpiresIn = json.optLong("expires_in", -1)
        val refreshExpiresIn = json.optLong("refresh_token_expires_in", -1)
        return GitHubOAuthCredentials(
            accessToken = accessToken,
            refreshToken = json.optString("refresh_token").takeUnless { it.isBlank() || it == "null" },
            accessTokenExpiresAt = accessExpiresIn.takeIf { it > 0 }?.let(now::plusSeconds),
            refreshTokenExpiresAt = refreshExpiresIn.takeIf { it > 0 }?.let(now::plusSeconds)
        )
    }

    private fun validateClientId(clientId: String) {
        require(clientId.matches(Regex("[A-Za-z0-9._-]{8,128}"))) {
            "Invalid GitHub App client ID"
        }
    }

    private fun encodeForm(fields: Map<String, String>): String =
        fields.entries.joinToString("&") { (key, value) ->
            "${urlEncode(key)}=${urlEncode(value)}"
        }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    companion object {
        const val VERIFICATION_URI = "https://github.com/login/device"
        private const val DEVICE_CODE_URL = "https://github.com/login/device/code"
        private const val ACCESS_TOKEN_URL = "https://github.com/login/oauth/access_token"
        private const val DEVICE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
        private const val DEFAULT_INTERVAL_SECONDS = 5L
        private const val SLOW_DOWN_INCREMENT_SECONDS = 5L
        private const val MAX_POLL_INTERVAL_SECONDS = 300L
        private const val MAX_DEVICE_CODE_LIFETIME_SECONDS = 900L
    }
}

private object UrlConnectionGitHubOAuthTransport : GitHubOAuthTransport {
    override fun postForm(url: String, encodedBody: String): GitHubHttpResponse {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            connection.outputStream.use { it.write(encodedBody.toByteArray(StandardCharsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val body = stream?.use { input ->
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { it.readText() }
            } ?: ""
            return GitHubHttpResponse(status, body)
        } finally {
            connection.disconnect()
        }
    }
}
