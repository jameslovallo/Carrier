package com.example.data.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.credentialDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "freshrss_credentials"
)

data class FreshRssCredentials(
    val serverUrl: String = "",
    val username: String = "",
    val apiPassword: String = "",
    val authToken: String = "",
    val lastSyncMillis: Long = 0L,
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && username.isNotBlank() && apiPassword.isNotBlank()
}

/**
 * Stores FreshRSS connection details in DataStore with Android KeyStore AES/GCM encryption
 * for the API password and session auth token.
 */
class CredentialStore(private val context: Context) {

    private val keyServerUrl = stringPreferencesKey("server_url")
    private val keyUsername = stringPreferencesKey("username")
    private val keyEncryptedPassword = stringPreferencesKey("encrypted_password")
    private val keyEncryptedToken = stringPreferencesKey("encrypted_token")
    private val keyLastSync = longPreferencesKey("last_sync_millis")

    val credentialsFlow: Flow<FreshRssCredentials> = context.credentialDataStore.data.map { prefs ->
        FreshRssCredentials(
            serverUrl = prefs[keyServerUrl].orEmpty(),
            username = prefs[keyUsername].orEmpty(),
            apiPassword = decrypt(prefs[keyEncryptedPassword]),
            authToken = decrypt(prefs[keyEncryptedToken]),
            lastSyncMillis = prefs[keyLastSync] ?: 0L,
        )
    }

    val isConfiguredFlow: Flow<Boolean> = context.credentialDataStore.data.map { prefs ->
        !prefs[keyServerUrl].isNullOrBlank() &&
            !prefs[keyUsername].isNullOrBlank() &&
            !prefs[keyEncryptedPassword].isNullOrBlank()
    }

    suspend fun getCredentials(): FreshRssCredentials = credentialsFlow.first()

    suspend fun saveCredentials(
        serverUrl: String,
        username: String,
        apiPassword: String,
        authToken: String,
    ) {
        val encPassword = encrypt(apiPassword)
        val encToken = encrypt(authToken)
        context.credentialDataStore.edit { prefs ->
            prefs[keyServerUrl] = serverUrl
            prefs[keyUsername] = username
            prefs[keyEncryptedPassword] = encPassword
            prefs[keyEncryptedToken] = encToken
        }
    }

    suspend fun updateAuthToken(authToken: String) {
        val encToken = encrypt(authToken)
        context.credentialDataStore.edit { prefs ->
            prefs[keyEncryptedToken] = encToken
        }
    }

    suspend fun updateLastSync(timestampMillis: Long = System.currentTimeMillis()) {
        context.credentialDataStore.edit { prefs ->
            prefs[keyLastSync] = timestampMillis
        }
    }

    suspend fun clearCredentials() {
        context.credentialDataStore.edit { prefs ->
            prefs.remove(keyServerUrl)
            prefs.remove(keyUsername)
            prefs.remove(keyEncryptedPassword)
            prefs.remove(keyEncryptedToken)
            prefs.remove(keyLastSync)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plaintext: String): String {
        if (plaintext.isEmpty()) return ""
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val combined = ByteArray(1 + iv.size + cipherBytes.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrElse { "" }
    }

    private fun decrypt(encoded: String?): String {
        if (encoded.isNullOrBlank()) return ""
        return runCatching {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 2) return ""
            val ivSize = combined[0].toInt() and 0xFF
            if (ivSize <= 0 || combined.size <= 1 + ivSize) return ""
            val iv = combined.copyOfRange(1, 1 + ivSize)
            val cipherBytes = combined.copyOfRange(1 + ivSize, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
        }.getOrElse { "" }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "dayfeed_freshrss_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}
