package com.pennywiseai.tracker.backup.cloud.googledrive

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pennywiseai.tracker.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

private val Context.googleDriveDataStore: DataStore<Preferences> by preferencesDataStore(name = "google_drive_oauth")

@Singleton
class GoogleDriveOAuthManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient
) {
    companion object {
        val REDIRECT_URI = "${BuildConfig.APPLICATION_ID}:/oauth2redirect"
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val GMAIL_READONLY_SCOPE = "https://www.googleapis.com/auth/gmail.readonly"
        const val DEFAULT_COMBINED_SCOPES = "$DRIVE_FILE_SCOPE $GMAIL_READONLY_SCOPE"

        // Injected from local.properties via BuildConfig (empty string in public repo)
        val DEFAULT_CLIENT_ID: String = BuildConfig.GOOGLE_DRIVE_CLIENT_ID

        private val KEY_ACCESS_TOKEN = stringPreferencesKey("gdrive_access_token")
        private val KEY_REFRESH_TOKEN = stringPreferencesKey("gdrive_refresh_token")
        private val KEY_EXPIRES_AT = longPreferencesKey("gdrive_expires_at")
        private val KEY_ACCOUNT_EMAIL = stringPreferencesKey("gdrive_account_email")
        private val KEY_CODE_VERIFIER = stringPreferencesKey("gdrive_code_verifier")
        private val KEY_OAUTH_STATE = stringPreferencesKey("gdrive_oauth_state")
        private val KEY_GRANTED_SCOPES = stringPreferencesKey("gdrive_granted_scopes")
        private val KEY_CUSTOM_CLIENT_ID = stringPreferencesKey("gdrive_custom_client_id")
    }

    val isConnectedFlow: Flow<Boolean> = context.googleDriveDataStore.data.map { prefs ->
        !prefs[KEY_REFRESH_TOKEN].isNullOrBlank() || !prefs[KEY_ACCESS_TOKEN].isNullOrBlank()
    }

    val hasGmailScopeFlow: Flow<Boolean> = context.googleDriveDataStore.data.map { prefs ->
        val connected = !prefs[KEY_REFRESH_TOKEN].isNullOrBlank() || !prefs[KEY_ACCESS_TOKEN].isNullOrBlank()
        val scopes = prefs[KEY_GRANTED_SCOPES].orEmpty().split(' ').filter { it.isNotBlank() }.toSet()
        connected && GMAIL_READONLY_SCOPE in scopes
    }

    val accountEmailFlow: Flow<String?> = context.googleDriveDataStore.data.map { prefs ->
        prefs[KEY_ACCOUNT_EMAIL]
    }

    val customClientIdFlow: Flow<String?> = context.googleDriveDataStore.data.map { prefs ->
        prefs[KEY_CUSTOM_CLIENT_ID]
    }

    suspend fun getAccountEmail(): String? = accountEmailFlow.first()

    suspend fun isConnected(): Boolean = isConnectedFlow.first()

    suspend fun hasGmailScope(): Boolean = hasGmailScopeFlow.first()

    suspend fun getEffectiveClientId(): String {
        val custom = context.googleDriveDataStore.data.first()[KEY_CUSTOM_CLIENT_ID]
        return if (!custom.isNullOrBlank()) custom.trim() else DEFAULT_CLIENT_ID
    }

    suspend fun setCustomClientId(clientId: String?) {
        context.googleDriveDataStore.edit { prefs ->
            if (clientId.isNullOrBlank()) {
                prefs.remove(KEY_CUSTOM_CLIENT_ID)
            } else {
                prefs[KEY_CUSTOM_CLIENT_ID] = clientId.trim()
            }
        }
    }

    /**
     * Builds the Google OAuth2 Authorization URL using PKCE.
     * Suitable for standard browsers / Custom Tabs on all Android variants (GrapheneOS, CalyxOS, AOSP, Standard).
     */
    suspend fun createAuthorizationIntent(
        clientId: String? = null,
        scopes: String = DEFAULT_COMBINED_SCOPES
    ): Intent {
        val effectiveClientId = if (!clientId.isNullOrBlank()) clientId.trim() else getEffectiveClientId()
        if (effectiveClientId.isBlank()) {
            throw IllegalStateException("Google OAuth Client ID is not configured. Please set GOOGLE_DRIVE_CLIENT_ID in local.properties or enter a Client ID.")
        }

        val codeVerifier = generateCodeVerifier()
        val codeChallenge = generateCodeChallenge(codeVerifier)
        val oauthState = generateOAuthState()

        context.googleDriveDataStore.edit { prefs ->
            prefs[KEY_CODE_VERIFIER] = codeVerifier
            prefs[KEY_OAUTH_STATE] = oauthState
        }

        val authUri = Uri.parse("https://accounts.google.com/o/oauth2/v2/auth").buildUpon()
            .appendQueryParameter("client_id", effectiveClientId)
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", scopes)
            .appendQueryParameter("state", oauthState)
            .appendQueryParameter("code_challenge", codeChallenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .build()

        return Intent(Intent.ACTION_VIEW, authUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Handles the callback when the user redirects back to `<applicationId>:/oauth2redirect?code=...`
     */
    suspend fun handleAuthorizationCode(
        code: String,
        state: String? = null,
        clientId: String? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val prefsSnapshot = context.googleDriveDataStore.data.first()
            val expectedState = prefsSnapshot[KEY_OAUTH_STATE]
            if (!expectedState.isNullOrBlank() && state != expectedState) {
                return@withContext Result.failure(SecurityException("OAuth state mismatch"))
            }

            val effectiveClientId = if (!clientId.isNullOrBlank()) clientId.trim() else getEffectiveClientId()
            val codeVerifier = prefsSnapshot[KEY_CODE_VERIFIER]
                ?: return@withContext Result.failure(IllegalStateException("No code verifier found"))

            val requestBody = FormBody.Builder()
                .add("client_id", effectiveClientId)
                .add("code", code)
                .add("code_verifier", codeVerifier)
                .add("grant_type", "authorization_code")
                .add("redirect_uri", REDIRECT_URI)
                .build()

            val request = Request.Builder()
                .url("https://oauth2.googleapis.com/token")
                .post(requestBody)
                .build()

            val (isSuccess, responseCode, responseBody) = okHttpClient.newCall(request).execute().use { res ->
                Triple(res.isSuccessful, res.code, res.body.string())
            }

            if (!isSuccess) {
                return@withContext Result.failure(Exception("OAuth token request failed ($responseCode): $responseBody"))
            }

            val json = JSONObject(responseBody)
            val accessToken = json.getString("access_token")
            val refreshToken = json.optString("refresh_token", "")
            val expiresIn = json.optLong("expires_in", 3600L)
            val expiresAt = System.currentTimeMillis() + (expiresIn * 1000L)
            val grantedScopes = json.optString("scope", DRIVE_FILE_SCOPE)

            val email = fetchUserEmail(accessToken)

            context.googleDriveDataStore.edit { prefs ->
                prefs[KEY_ACCESS_TOKEN] = accessToken
                if (refreshToken.isNotBlank()) {
                    prefs[KEY_REFRESH_TOKEN] = refreshToken
                }
                prefs[KEY_EXPIRES_AT] = expiresAt
                prefs[KEY_GRANTED_SCOPES] = grantedScopes
                prefs.remove(KEY_OAUTH_STATE)
                prefs.remove(KEY_CODE_VERIFIER)
                if (!email.isNullOrBlank()) {
                    prefs[KEY_ACCOUNT_EMAIL] = email
                }
            }

            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Returns a valid access token, refreshing it automatically if expired (or when [forceRefresh] is true).
     */
    suspend fun getValidAccessToken(
        clientId: String? = null,
        forceRefresh: Boolean = false
    ): String? = withContext(Dispatchers.IO) {
        val prefs = context.googleDriveDataStore.data.first()
        val accessToken = prefs[KEY_ACCESS_TOKEN]
        val refreshToken = prefs[KEY_REFRESH_TOKEN]
        val expiresAt = prefs[KEY_EXPIRES_AT] ?: 0L

        // Valid if expires > 60 seconds in the future
        if (!forceRefresh && !accessToken.isNullOrBlank() && expiresAt > System.currentTimeMillis() + 60_000L) {
            return@withContext accessToken
        }

        if (refreshToken.isNullOrBlank()) {
            return@withContext null
        }

        val effectiveClientId = if (!clientId.isNullOrBlank()) clientId.trim() else getEffectiveClientId()

        // Refresh token
        try {
            val requestBody = FormBody.Builder()
                .add("client_id", effectiveClientId)
                .add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken)
                .build()

            val request = Request.Builder()
                .url("https://oauth2.googleapis.com/token")
                .post(requestBody)
                .build()

            val (isSuccess, responseBody) = okHttpClient.newCall(request).execute().use { res ->
                Pair(res.isSuccessful, res.body.string())
            }
            if (!isSuccess) return@withContext null

            val json = JSONObject(responseBody)
            val newAccessToken = json.getString("access_token")
            val expiresIn = json.optLong("expires_in", 3600L)
            val newExpiresAt = System.currentTimeMillis() + (expiresIn * 1000L)

            context.googleDriveDataStore.edit { p ->
                p[KEY_ACCESS_TOKEN] = newAccessToken
                p[KEY_EXPIRES_AT] = newExpiresAt
            }

            newAccessToken
        } catch (e: Exception) {
            null
        }
    }

    suspend fun disconnect() {
        context.googleDriveDataStore.edit { prefs ->
            prefs.remove(KEY_ACCESS_TOKEN)
            prefs.remove(KEY_REFRESH_TOKEN)
            prefs.remove(KEY_EXPIRES_AT)
            prefs.remove(KEY_ACCOUNT_EMAIL)
            prefs.remove(KEY_CODE_VERIFIER)
            prefs.remove(KEY_OAUTH_STATE)
            prefs.remove(KEY_GRANTED_SCOPES)
        }
    }

    private fun fetchUserEmail(accessToken: String): String? {
        val driveEmail = runCatching {
            val req = Request.Builder()
                .url("https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)")
                .header("Authorization", "Bearer $accessToken")
                .build()
            okHttpClient.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    val user = JSONObject(res.body.string()).optJSONObject("user")
                    user?.optString("emailAddress")?.ifBlank { null }
                } else null
            }
        }.getOrNull()
        if (!driveEmail.isNullOrBlank()) return driveEmail

        return runCatching {
            val req = Request.Builder()
                .url("https://gmail.googleapis.com/gmail/v1/users/me/profile")
                .header("Authorization", "Bearer $accessToken")
                .build()
            okHttpClient.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    JSONObject(res.body.string()).optString("emailAddress").ifBlank { null }
                } else null
            }
        }.getOrNull()
    }

    private fun generateOAuthState(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun generateCodeVerifier(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun generateCodeChallenge(verifier: String): String {
        val bytes = verifier.toByteArray(Charsets.US_ASCII)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }
}
