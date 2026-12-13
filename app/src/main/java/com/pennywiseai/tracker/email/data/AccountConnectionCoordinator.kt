package com.pennywiseai.tracker.email.data

import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager
import com.pennywiseai.tracker.email.client.ImapClient
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

data class ActiveConnectionSummary(
    val mode: ConnectionMode,
    val accountEmail: String?,
    val hasGmailScope: Boolean,
    val isDriveAvailable: Boolean,
    val isOAuthConnected: Boolean = mode == ConnectionMode.GOOGLE_OAUTH,
    val oauthEmail: String? = if (mode == ConnectionMode.GOOGLE_OAUTH) accountEmail else null,
    val isImapConnected: Boolean = mode == ConnectionMode.IMAP_APP_PASSWORD,
    val imapEmail: String? = if (mode == ConnectionMode.IMAP_APP_PASSWORD) accountEmail else null
)

/**
 * Manages Google OAuth 2.0 (Drive / Gmail API) and IMAP + App Password connections
 * independently so both can stay enabled at the same time (e.g. one Google account
 * for Drive backups and a separate mailbox via IMAP for bank alerts).
 */
@Singleton
class AccountConnectionCoordinator @Inject constructor(
    private val oAuthManager: GoogleDriveOAuthManager,
    private val emailPreferencesStore: EmailPreferencesStore,
    private val imapClient: ImapClient
) {
    val activeConnectionFlow: Flow<ActiveConnectionSummary> = combine(
        emailPreferencesStore.connectionModeFlow,
        oAuthManager.isConnectedFlow,
        oAuthManager.accountEmailFlow,
        oAuthManager.hasGmailScopeFlow,
        emailPreferencesStore.imapConfigFlow
    ) { storedMode, oauthConnected, oauthEmail, hasGmailScope, imapConfig ->
        val imapConnected = imapConfig.hasPassword && imapConfig.email.isNotBlank()
        val imapEmail = imapConfig.email.ifBlank { null }
        val effectiveMode = when {
            imapConnected && oauthConnected ->
                if (storedMode == ConnectionMode.GOOGLE_OAUTH) ConnectionMode.GOOGLE_OAUTH
                else ConnectionMode.IMAP_APP_PASSWORD
            imapConnected -> ConnectionMode.IMAP_APP_PASSWORD
            oauthConnected -> ConnectionMode.GOOGLE_OAUTH
            storedMode == ConnectionMode.IMAP_APP_PASSWORD -> ConnectionMode.IMAP_APP_PASSWORD
            else -> ConnectionMode.NONE
        }
        ActiveConnectionSummary(
            mode = effectiveMode,
            accountEmail = when (effectiveMode) {
                ConnectionMode.GOOGLE_OAUTH -> oauthEmail ?: imapEmail
                ConnectionMode.IMAP_APP_PASSWORD -> imapEmail ?: oauthEmail
                ConnectionMode.NONE -> null
            },
            hasGmailScope = hasGmailScope,
            isDriveAvailable = oauthConnected,
            isOAuthConnected = oauthConnected,
            oauthEmail = oauthEmail,
            isImapConnected = imapConnected,
            imapEmail = imapEmail
        )
    }

    /**
     * Called after OAuth browser flow succeeds. Preserves any existing IMAP credentials
     * so Google OAuth (e.g. for Drive) and IMAP email tracking can both stay active.
     */
    suspend fun onGoogleOAuthConnected() {
        val imap = emailPreferencesStore.getImapConfig()
        val hasImap = imap.hasPassword && imap.email.isNotBlank()
        if (!hasImap) {
            emailPreferencesStore.setConnectionMode(ConnectionMode.GOOGLE_OAUTH)
        }
        if (hasImap || oAuthManager.hasGmailScope()) {
            emailPreferencesStore.setEmailTrackingEnabled(true)
        }
    }

    /**
     * Validates IMAP credentials over TLS and saves them while preserving any active
     * Google OAuth session (e.g. Drive backups or secondary Gmail sync).
     */
    suspend fun connectImap(
        email: String,
        plainPassword: String?,
        host: String,
        port: Int
    ): Result<Unit> {
        val trimmedEmail = email.trim()
        if (trimmedEmail.isBlank()) {
            return Result.failure(IllegalArgumentException("Email address is required"))
        }
        val effectivePassword = plainPassword?.takeIf { it.isNotEmpty() }
            ?: emailPreferencesStore.readImapPassword()
            ?: return Result.failure(IllegalArgumentException("App Password is required"))

        val cleanHost = host.trim().ifBlank { com.pennywiseai.tracker.email.model.ImapConfigSnapshot.DEFAULT_IMAP_HOST }
        val cleanPort = port.takeIf { it in 1..65535 } ?: com.pennywiseai.tracker.email.model.ImapConfigSnapshot.DEFAULT_IMAP_PORT

        val verifyResult = imapClient.verifyCredentials(cleanHost, cleanPort, trimmedEmail, effectivePassword)
        if (verifyResult.isFailure) {
            return Result.failure(verifyResult.exceptionOrNull() ?: IllegalStateException("IMAP verification failed"))
        }

        val previousConfig = emailPreferencesStore.getImapConfig()
        val mailboxChanged = !previousConfig.email.equals(trimmedEmail, ignoreCase = true) ||
            !previousConfig.host.equals(cleanHost, ignoreCase = true) ||
            previousConfig.port != cleanPort

        if (mailboxChanged) {
            emailPreferencesStore.setImapCursor(null, null)
        }
        emailPreferencesStore.saveImapCredentials(
            email = trimmedEmail,
            plainPassword = effectivePassword,
            host = cleanHost,
            port = cleanPort
        )
        emailPreferencesStore.setConnectionMode(ConnectionMode.IMAP_APP_PASSWORD)
        emailPreferencesStore.setEmailTrackingEnabled(true)
        return Result.success(Unit)
    }

    suspend fun disconnectGoogleOAuth() {
        oAuthManager.disconnect()
        emailPreferencesStore.setGmailHistoryId(null)
        val imap = emailPreferencesStore.getImapConfig()
        val hasImap = imap.hasPassword && imap.email.isNotBlank()
        emailPreferencesStore.setConnectionMode(
            if (hasImap) ConnectionMode.IMAP_APP_PASSWORD else ConnectionMode.NONE
        )
    }

    suspend fun disconnectImap() {
        emailPreferencesStore.clearImapCredentials()
        if (emailPreferencesStore.getSyncStrategy() == EmailSyncStrategy.IMAP_IDLE) {
            emailPreferencesStore.setSyncStrategy(EmailSyncStrategy.DIRECT_POLLING)
        }
        val oauthConnected = oAuthManager.isConnected()
        emailPreferencesStore.setConnectionMode(
            if (oauthConnected) ConnectionMode.GOOGLE_OAUTH else ConnectionMode.NONE
        )
    }

    suspend fun disconnectAll() {
        oAuthManager.disconnect()
        emailPreferencesStore.clearAll()
    }
}
