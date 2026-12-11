package com.pocketexecutionengine.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores GitHub credentials encrypted with an AES-256-GCM key held by Android Keystore.
 *
 * Tokens are never written to preferences in plaintext. This protects the local credential
 * copy at rest, but does not make a compromised/unlocked app process trustworthy.
 */
class GitHubTokenStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE
    )

    @Synchronized
    fun saveAccessToken(token: String) {
        saveCredentials(GitHubOAuthCredentials(token, null, null, null))
    }

    @Synchronized
    fun readAccessToken(): String? = readCredentials()?.accessToken

    @Synchronized
    fun saveCredentials(credentials: GitHubOAuthCredentials) {
        require(credentials.accessToken.isNotBlank()) { "GitHub access token must not be blank" }
        require(credentials.accessToken.length <= MAX_TOKEN_LENGTH) { "GitHub access token is unexpectedly long" }
        require(credentials.refreshToken == null || credentials.refreshToken.length <= MAX_TOKEN_LENGTH) {
            "GitHub refresh token is unexpectedly long"
        }

        val payload = JSONObject()
            .put("version", PAYLOAD_VERSION)
            .put("access_token", credentials.accessToken)
            .put("refresh_token", credentials.refreshToken ?: JSONObject.NULL)
            .put("access_token_expires_at", credentials.accessTokenExpiresAt?.toString() ?: JSONObject.NULL)
            .put("refresh_token_expires_at", credentials.refreshTokenExpiresAt?.toString() ?: JSONObject.NULL)
        saveEncryptedPayload(payload.toString())
    }

    @Synchronized
    fun readCredentials(): GitHubOAuthCredentials? {
        val payload = readEncryptedPayload() ?: return null
        val json = JSONObject(payload)
        require(json.optInt("version") == PAYLOAD_VERSION) {
            "Unsupported stored GitHub credential format"
        }
        val accessToken = json.optString("access_token")
        require(accessToken.isNotBlank() && accessToken != "null") {
            "Stored GitHub credential does not contain an access token"
        }
        return GitHubOAuthCredentials(
            accessToken = accessToken,
            refreshToken = json.optString("refresh_token").takeUnless { it.isBlank() || it == "null" },
            accessTokenExpiresAt = json.optString("access_token_expires_at")
                .takeUnless { it.isBlank() || it == "null" }?.let(Instant::parse),
            refreshTokenExpiresAt = json.optString("refresh_token_expires_at")
                .takeUnless { it.isBlank() || it == "null" }?.let(Instant::parse)
        )
    }

    @Synchronized
    fun clear() {
        check(preferences.edit().clear().commit()) {
            "Could not clear stored GitHub credentials"
        }
        val keyStore = loadKeyStore()
        if (keyStore.containsAlias(KEY_ALIAS)) {
            keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    private fun saveEncryptedPayload(payload: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(ASSOCIATED_DATA)
        val ciphertext = cipher.doFinal(payload.toByteArray(StandardCharsets.UTF_8))

        val saved = preferences.edit()
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString(KEY_CIPHERTEXT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            .commit()
        check(saved) { "Could not persist encrypted GitHub credentials" }
    }

    private fun readEncryptedPayload(): String? {
        val ivValue = preferences.getString(KEY_IV, null)
        val ciphertextValue = preferences.getString(KEY_CIPHERTEXT, null)
        if (ivValue == null && ciphertextValue == null) return null
        check(ivValue != null && ciphertextValue != null) {
            "Stored GitHub credential is incomplete"
        }

        return try {
            val iv = Base64.decode(ivValue, Base64.NO_WRAP)
            val ciphertext = Base64.decode(ciphertextValue, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getExistingKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(ASSOCIATED_DATA)
            String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        } catch (error: Exception) {
            throw IllegalStateException("Could not decrypt the stored GitHub credential", error)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = loadKeyStore()
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(KEY_SIZE_BITS)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun getExistingKey(): SecretKey =
        (loadKeyStore().getKey(KEY_ALIAS, null) as? SecretKey)
            ?: throw IllegalStateException("GitHub credential encryption key is missing")

    private fun loadKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    companion object {
        private const val PREFERENCES_NAME = "pee_github_credentials"
        private const val KEY_ALIAS = "pee_github_access_token_v1"
        private const val KEY_IV = "access_token_iv"
        private const val KEY_CIPHERTEXT = "access_token_ciphertext"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS = 256
        private const val GCM_TAG_BITS = 128
        private const val MAX_TOKEN_LENGTH = 8192
        private const val PAYLOAD_VERSION = 1
        private val ASSOCIATED_DATA = "PEE_GITHUB_TOKEN_V1".toByteArray(StandardCharsets.UTF_8)
    }
}
