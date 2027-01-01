package com.pennywiseai.tracker.di

import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.pennywiseai.tracker.data.email.ApiGmailSource
import com.pennywiseai.tracker.data.email.GMAIL_READONLY_SCOPE
import com.pennywiseai.tracker.data.email.GmailAuth
import com.pennywiseai.tracker.data.email.GmailAuthResult
import com.pennywiseai.tracker.data.email.GmailSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Google's on-device authorization: Play services keeps and refreshes the token. */
class PlayGmailAuth @Inject constructor(
    @ApplicationContext private val context: Context
) : GmailAuth {
    override suspend fun authorize(): GmailAuthResult {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(GMAIL_READONLY_SCOPE)))
            .build()
        val result = suspendCancellableCoroutine { cont ->
            Identity.getAuthorizationClient(context).authorize(request)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        val consent = result.pendingIntent
        if (result.hasResolution() && consent != null) return GmailAuthResult.NeedsConsent(consent)
        return result.accessToken?.let { GmailAuthResult.Token(it) } ?: GmailAuthResult.Unavailable
    }

    // Play services caches the token until it expires, even after it's revoked; clearing it makes the next authorize mint a new one.
    override suspend fun forget(token: String) = withContext(Dispatchers.IO) { GoogleAuthUtil.clearToken(context, token) }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class GmailAuthModule {
    @Binds
    abstract fun bindGmailAuth(impl: PlayGmailAuth): GmailAuth

    @Binds
    abstract fun bindGmailSource(impl: ApiGmailSource): GmailSource
}
