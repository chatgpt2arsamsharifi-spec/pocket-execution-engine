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

        store.saveAccessToken(token)

        assertEquals(token, store.readAccessToken())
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
