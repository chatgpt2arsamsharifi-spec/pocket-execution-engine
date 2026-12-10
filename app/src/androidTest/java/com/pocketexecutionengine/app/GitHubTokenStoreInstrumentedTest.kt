package com.pocketexecutionengine.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GitHubTokenStoreInstrumentedTest {
    private lateinit var context: Context
    private lateinit var store: GitHubTokenStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        store = GitHubTokenStore(context)
        store.clear()
    }

    @After
    fun tearDown() {
        store.clear()
    }

    @Test
    fun roundTripsTokenWithoutWritingPlaintextToPreferences() {
        val token = "ghu_test_token_that_must_never_be_stored_in_plaintext"

        val credentials = GitHubOAuthCredentials(
            accessToken = token,
            refreshToken = "ghr_test_refresh_token",
            accessTokenExpiresAt = java.time.Instant.parse("2026-12-10T18:00:00Z"),
            refreshTokenExpiresAt = java.time.Instant.parse("2027-06-10T18:00:00Z")
        )
        store.saveCredentials(credentials)

        assertEquals(token, store.readAccessToken())
        assertEquals("ghr_test_refresh_token", store.readCredentials()?.refreshToken)
        assertEquals(credentials.accessTokenExpiresAt, store.readCredentials()?.accessTokenExpiresAt)
        val persistedValues = context
            .getSharedPreferences("pee_github_credentials", Context.MODE_PRIVATE)
            .all.values
            .filterIsInstance<String>()
        assertFalse(persistedValues.any { it.contains(token) })
        assertFalse(persistedValues.isEmpty())
    }

    @Test
    fun clearRemovesStoredToken() {
        store.saveAccessToken("ghu_test_token_for_clear")

        store.clear()

        assertNull(store.readAccessToken())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankToken() {
        store.saveAccessToken("  ")
    }
}
