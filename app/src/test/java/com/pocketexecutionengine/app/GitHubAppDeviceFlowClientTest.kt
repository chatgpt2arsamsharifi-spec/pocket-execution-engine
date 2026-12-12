package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class GitHubAppDeviceFlowClientTest {
    @Test
    fun requestsDeviceCodeWithOptionalRepositoryRestriction() {
        val transport = FakeTransport(
            GitHubHttpResponse(
                200,
                """{"device_code":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","user_code":"ABCD-EFGH","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}"""
            )
        )
        val client = GitHubAppDeviceFlowClient(transport)

        val authorization = client.requestDeviceAuthorization("Iv1.clientId123", 123456L)

        assertEquals("ABCD-EFGH", authorization.userCode)
        assertEquals(5L, authorization.intervalSeconds)
        assertEquals("https://github.com/login/device/code", transport.url!!)
        assertTrue(transport.body!!.contains("client_id=Iv1.clientId123"))
        assertTrue(transport.body!!.contains("repository_id=123456"))
    }

    @Test
    fun pendingAuthorizationDoesNotExposeToken() {
        val transport = FakeTransport(
            GitHubHttpResponse(200, """{"error":"authorization_pending"}""")
        )
        val result = GitHubAppDeviceFlowClient(transport)
            .pollForAuthorization("Iv1.clientId123", validAuthorization())

        assertEquals(GitHubDevicePollResult.Pending, result)
        assertTrue(transport.body!!.contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code"))
    }

    @Test
    fun slowDownIncreasesPollingIntervalByFiveSeconds() {
        val transport = FakeTransport(GitHubHttpResponse(200, """{"error":"slow_down"}"""))
        val result = GitHubAppDeviceFlowClient(transport)
            .pollForAuthorization(
                "Iv1.clientId123",
                validAuthorization(interval = 5),
                currentIntervalSeconds = 10
            )

        assertEquals(GitHubDevicePollResult.SlowDown(15), result)
    }

    @Test
    fun authorizedResponseIncludesExpiringAccessAndRefreshTokens() {
        val transport = FakeTransport(
            GitHubHttpResponse(
                200,
                """{"access_token":"ghu_access","refresh_token":"ghr_refresh","expires_in":28800,"refresh_token_expires_in":15897600,"token_type":"bearer"}"""
            )
        )
        val result = GitHubAppDeviceFlowClient(transport)
            .pollForAuthorization("Iv1.clientId123", validAuthorization())

        assertTrue(result is GitHubDevicePollResult.Authorized)
        val credentials = (result as GitHubDevicePollResult.Authorized).credentials
        assertEquals("ghu_access", credentials.accessToken)
        assertEquals("ghr_refresh", credentials.refreshToken)
        assertTrue(credentials.accessTokenExpiresAt!!.isAfter(Instant.now()))
        assertTrue(credentials.refreshTokenExpiresAt!!.isAfter(credentials.accessTokenExpiresAt!!))
    }

    @Test
    fun refreshUsesRefreshTokenGrant() {
        val transport = FakeTransport(
            GitHubHttpResponse(
                200,
                """{"access_token":"ghu_new","refresh_token":"ghr_new","expires_in":28800,"refresh_token_expires_in":15897600}"""
            )
        )
        val credentials = GitHubAppDeviceFlowClient(transport)
            .refreshCredentials("Iv1.clientId123", "ghr_old")

        assertEquals("ghu_new", credentials.accessToken)
        assertEquals("ghr_new", credentials.refreshToken)
        assertTrue(transport.body!!.contains("grant_type=refresh_token"))
        assertTrue(transport.body!!.contains("refresh_token=ghr_old"))
    }

    @Test
    fun expiredAuthorizationIsNotPolled() {
        val transport = FakeTransport(GitHubHttpResponse(200, "{}"))
        val expired = validAuthorization().copy(expiresAt = Instant.now().minusSeconds(1))

        val result = GitHubAppDeviceFlowClient(transport)
            .pollForAuthorization("Iv1.clientId123", expired)

        assertEquals(GitHubDevicePollResult.Expired, result)
        assertFalse(transport.called)
    }

    @Test
    fun rejectsUnexpectedVerificationUri() {
        val transport = FakeTransport(
            GitHubHttpResponse(
                200,
                """{"device_code":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","user_code":"ABCD-EFGH","verification_uri":"https://example.com","expires_in":900,"interval":5}"""
            )
        )

        val error = runCatching {
            GitHubAppDeviceFlowClient(transport).requestDeviceAuthorization("Iv1.clientId123")
        }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }

    private fun validAuthorization(interval: Long = 5) = GitHubDeviceAuthorization(
        deviceCode = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        userCode = "ABCD-EFGH",
        verificationUri = GitHubAppDeviceFlowClient.VERIFICATION_URI,
        expiresAt = Instant.now().plusSeconds(600),
        intervalSeconds = interval
    )

    private class FakeTransport(
        private val response: GitHubHttpResponse
    ) : GitHubOAuthTransport {
        var called = false
        var url: String? = null
        var body: String? = null

        override fun postForm(url: String, encodedBody: String): GitHubHttpResponse {
            called = true
            this.url = url
            this.body = encodedBody
            return response
        }
    }
}
