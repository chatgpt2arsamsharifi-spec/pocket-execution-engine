package com.pocketexecutionengine.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant

class GitHubAccessTokenProviderTest {
    private class FakeCredentials(
        var value: GitHubOAuthCredentials?
    ) : GitHubCredentialRepository {
        var saves = 0

        override fun readCredentials(): GitHubOAuthCredentials? = value

        override fun saveCredentials(credentials: GitHubOAuthCredentials) {
            value = credentials
            saves += 1
        }
    }

    private class FakeOAuthTransport(
        private val responseBody: String
    ) : GitHubOAuthTransport {
        var calls = 0
        var lastBody: String? = null

        override fun postForm(url: String, encodedBody: String): GitHubHttpResponse {
            calls += 1
            lastBody = encodedBody
            return GitHubHttpResponse(200, responseBody)
        }
    }

    @Test
    fun returnsUnexpiredAccessTokenWithoutRefreshing() {
        val credentials = FakeCredentials(
            GitHubOAuthCredentials(
                "access-current",
                "refresh-current",
                Instant.parse("2026-12-10T20:00:00Z"),
                Instant.parse("2027-06-10T20:00:00Z")
            )
        )
        val transport = FakeOAuthTransport("""{"access_token":"access-new"}""")
        val provider = GitHubAccessTokenProvider(
            { "public-client-id" },
            credentials,
            GitHubAppDeviceFlowClient(transport),
            { Instant.parse("2026-12-10T19:00:00Z") }
        )

        assertEquals("access-current", provider())
        assertEquals(0, transport.calls)
        assertEquals(0, credentials.saves)
    }

    @Test
    fun refreshesExpiringTokenAndPersistsRotatedCredentials() {
        val credentials = FakeCredentials(
            GitHubOAuthCredentials(
                "access-old",
                "refresh-old",
                Instant.parse("2026-12-10T19:00:30Z"),
                Instant.parse("2027-06-10T20:00:00Z")
            )
        )
        val transport = FakeOAuthTransport(
            """{"access_token":"access-new","refresh_token":"refresh-new","expires_in":3600,"refresh_token_expires_in":15552000}"""
        )
        val provider = GitHubAccessTokenProvider(
            { "public-client-id" },
            credentials,
            GitHubAppDeviceFlowClient(transport),
            { Instant.parse("2026-12-10T19:00:00Z") }
        )

        assertEquals("access-new", provider())
        assertEquals(1, transport.calls)
        assertEquals(1, credentials.saves)
        assertEquals("refresh-new", credentials.value?.refreshToken)
        assertEquals(true, transport.lastBody?.contains("refresh_token=refresh-old"))
    }

    @Test
    fun rejectsExpiredRefreshTokenWithoutNetworkCall() {
        val credentials = FakeCredentials(
            GitHubOAuthCredentials(
                "access-old",
                "refresh-old",
                Instant.parse("2026-12-10T18:00:00Z"),
                Instant.parse("2026-12-10T18:30:00Z")
            )
        )
        val transport = FakeOAuthTransport("""{"access_token":"should-not-be-used"}""")
        val provider = GitHubAccessTokenProvider(
            { "public-client-id" },
            credentials,
            GitHubAppDeviceFlowClient(transport),
            { Instant.parse("2026-12-10T19:00:00Z") }
        )

        assertThrows(IllegalStateException::class.java) { provider() }
        assertEquals(0, transport.calls)
    }

    @Test
    fun rejectsMissingCredentials() {
        val provider = GitHubAccessTokenProvider(
            { "public-client-id" },
            FakeCredentials(null),
            GitHubAppDeviceFlowClient(FakeOAuthTransport("{}")),
            { Instant.parse("2026-12-10T19:00:00Z") }
        )

        assertThrows(IllegalStateException::class.java) { provider() }
    }
}
