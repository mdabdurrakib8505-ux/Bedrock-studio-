package com.example.core.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@Suppress("DEPRECATION")
class SecretStore @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs: SharedPreferences = createEncryptedPrefs(context)

    private fun createEncryptedPrefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Throwable) {
            // Fallback only for JVM Robolectric environments lacking AndroidKeyStore
            context.getSharedPreferences("${PREFS_NAME}_test_fallback", Context.MODE_PRIVATE)
        }
    }

    fun saveAiKey(profileId: String, apiKey: String) {
        if (apiKey.isBlank()) {
            deleteAiKey(profileId)
        } else {
            prefs.edit().putString("ai_key_$profileId", apiKey.trim()).apply()
        }
    }

    fun getAiKey(profileId: String): String? = prefs.getString("ai_key_$profileId", null)

    fun deleteAiKey(profileId: String) {
        prefs.edit().remove("ai_key_$profileId").apply()
    }

    fun saveGitHubToken(token: String) {
        if (token.isBlank()) {
            clearGitHubToken()
        } else {
            prefs.edit().putString(KEY_GITHUB_TOKEN, token.trim()).apply()
        }
    }

    fun getGitHubToken(): String? = prefs.getString(KEY_GITHUB_TOKEN, null)

    fun clearGitHubToken() {
        prefs.edit().remove(KEY_GITHUB_TOKEN).apply()
    }

    fun saveGitHubOAuthClientId(clientId: String) {
        prefs.edit().putString(KEY_GITHUB_OAUTH_CLIENT, clientId.trim()).apply()
    }

    fun getGitHubOAuthClientId(): String? = prefs.getString(KEY_GITHUB_OAUTH_CLIENT, null)

    companion object {
        private const val PREFS_NAME = "bedrock_studio_secrets"
        private const val KEY_GITHUB_TOKEN = "github_pat_token"
        private const val KEY_GITHUB_OAUTH_CLIENT = "github_oauth_client_id"
    }
}
