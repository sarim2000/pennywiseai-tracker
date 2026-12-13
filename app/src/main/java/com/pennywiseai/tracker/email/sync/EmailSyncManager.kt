package com.pennywiseai.tracker.email.sync

import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager
import com.pennywiseai.tracker.email.client.EmailBridgeClient
import com.pennywiseai.tracker.email.client.GmailApiClient
import com.pennywiseai.tracker.email.client.ImapClient
import com.pennywiseai.tracker.email.data.EmailPreferencesStore
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailFetchBatch
import com.pennywiseai.tracker.email.model.EmailPreview
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import com.pennywiseai.tracker.email.model.FetchedEmail
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

data class EmailSyncOutcome(
    val success: Boolean,
    val fetchedCount: Int,
    val errorMessage: String? = null
)

/**
 * Coordinates email fetching across OAuth Gmail API, IMAPS, and Self-Hosted Email Bridge,
 * guarding concurrent sync triggers (WorkManager, app-foreground, ntfy, IMAP IDLE)
 * behind a single [Mutex].
 */
@Singleton
class EmailSyncManager @Inject constructor(
    private val preferencesStore: EmailPreferencesStore,
    private val oAuthManager: GoogleDriveOAuthManager,
    private val gmailApiClient: GmailApiClient,
    private val imapClient: ImapClient,
    private val bridgeClient: EmailBridgeClient,
    private val ingestionSink: EmailIngestionSink
) {
    private val syncMutex = Mutex()

    @Volatile
    private var lastForegroundSyncAttemptMs: Long = 0L

    internal var nowProvider: () -> Long = { System.currentTimeMillis() }

    suspend fun isEmailTrackingConfigured(): Boolean {
        if (!preferencesStore.isEmailTrackingEnabled()) return false
        val mode = preferencesStore.getConnectionMode()
        val strategy = preferencesStore.getSyncStrategy()
        val bridgeUrl = preferencesStore.getBridgeConfig().baseUrl
        val imapConfig = preferencesStore.getImapConfig()
        val hasImap = imapConfig.hasPassword && imapConfig.email.isNotBlank()
        return mode != ConnectionMode.NONE ||
            hasImap ||
            ((strategy == EmailSyncStrategy.EMAIL_BRIDGE || strategy == EmailSyncStrategy.NTFY_WAKEUP) && bridgeUrl.isNotBlank())
    }

    suspend fun rescanWithinPeriod(
        forceResync: Boolean = false,
        onProgress: suspend (processed: Int, total: Int, parsed: Int, saved: Int) -> Unit = { _, _, _, _ -> }
    ): EmailSyncOutcome = syncMutex.withLock {
        val now = nowProvider()
        val strategy = preferencesStore.getSyncStrategy()
        val mode = preferencesStore.getConnectionMode()
        val bridgeConfig = preferencesStore.getBridgeConfig()
        val sinceMillis = preferencesStore.getEmailScanPeriod().resolveStartMillis()

        val useBridge = strategy == EmailSyncStrategy.EMAIL_BRIDGE ||
            (strategy == EmailSyncStrategy.NTFY_WAKEUP && bridgeConfig.baseUrl.isNotBlank())

        if (useBridge) {
            val batchResult = if (bridgeConfig.baseUrl.isBlank()) {
                Result.failure(IllegalStateException("Email Bridge URL is not configured"))
            } else {
                val token = preferencesStore.readBridgeToken()
                bridgeClient.rescanMessages(bridgeConfig.baseUrl, token, sinceMillis) { processed, total ->
                    onProgress(processed, total, 0, 0)
                }
            }
            if (batchResult.isFailure) {
                val message = batchResult.exceptionOrNull()?.message ?: "Email rescan failed"
                preferencesStore.recordSyncOutcome(now, message, emptyList(), emptyList())
                return@withLock EmailSyncOutcome(success = false, fetchedCount = 0, errorMessage = message)
            }
            val batch = batchResult.getOrThrow()
            val accepted = if (batch.emails.isNotEmpty()) {
                ingestionSink.onEmailsFetched(batch.emails, forceResync = forceResync)
            } else 0
            batch.nextCursor?.takeIf { it.isNotBlank() }?.let { cursor ->
                preferencesStore.setBridgeCursor(cursor)
                val token = preferencesStore.readBridgeToken()
                bridgeClient.ackMessages(bridgeConfig.baseUrl, token, cursor)
            }
            val previews = batch.emails.toPreviews()
            preferencesStore.recordSyncOutcome(now, null, previews, batch.emails.map { it.externalId })
            onProgress(batch.emails.size, batch.emails.size, accepted, accepted)
            return@withLock EmailSyncOutcome(success = true, fetchedCount = batch.emails.size)
        }

        val oauthConnected = oAuthManager.isConnected()
        val hasGmailScope = oauthConnected && oAuthManager.hasGmailScope()
        val imapConfig = preferencesStore.getImapConfig()
        val imapPassword = if (imapConfig.email.isNotBlank()) preferencesStore.readImapPassword() else null
        val hasImapCreds = imapConfig.email.isNotBlank() && !imapPassword.isNullOrBlank()

        val runGmail = hasGmailScope
        val runImap = hasImapCreds
        if (!runGmail && !runImap) {
            val msg = if (mode == ConnectionMode.GOOGLE_OAUTH || oauthConnected) {
                if (!oauthConnected) "Google OAuth is not connected"
                else "Gmail permission missing. Reconnect Google OAuth or configure IMAP in Email Sync."
            } else {
                "No email account or Email Bridge configured"
            }
            preferencesStore.recordSyncOutcome(now, msg, emptyList(), emptyList())
            return@withLock EmailSyncOutcome(success = false, fetchedCount = 0, errorMessage = msg)
        }

        val gmailResult = if (runGmail) {
            gmailApiClient.rescanMessages(sinceMillis) { processed, total ->
                onProgress(processed, total, 0, 0)
            }
        } else null

        val imapResult = if (runImap) {
            imapClient.rescanMessages(imapConfig.host, imapConfig.port, imapConfig.email, imapPassword!!, sinceMillis) { processed, total ->
                onProgress(processed, total, 0, 0)
            }
        } else null

        val allEmails = buildList {
            gmailResult?.getOrNull()?.emails?.let(::addAll)
            imapResult?.getOrNull()?.emails?.let(::addAll)
        }
        val anySuccess = (gmailResult?.isSuccess == true) || (imapResult?.isSuccess == true)
        val firstError = listOfNotNull(gmailResult, imapResult)
            .firstOrNull { it.isFailure }
            ?.exceptionOrNull()
            ?.message

        if (!anySuccess) {
            val message = firstError ?: "Email rescan failed"
            preferencesStore.recordSyncOutcome(now, message, emptyList(), emptyList())
            return@withLock EmailSyncOutcome(success = false, fetchedCount = 0, errorMessage = message)
        }

        val accepted = if (allEmails.isNotEmpty()) {
            ingestionSink.onEmailsFetched(allEmails, forceResync = forceResync)
        } else 0

        gmailResult?.getOrNull()?.nextCursor?.takeIf { it.isNotBlank() }?.let {
            preferencesStore.setGmailHistoryId(it)
        }
        imapResult?.getOrNull()?.let { batch ->
            if (batch.uidValidity != null || batch.lastUid != null) {
                preferencesStore.setImapCursor(batch.uidValidity, batch.lastUid)
            }
        }

        val previews = allEmails.toPreviews()
        preferencesStore.recordSyncOutcome(
            syncedAtMillis = now,
            error = firstError,
            newPreviews = previews,
            newIds = allEmails.map { it.externalId }
        )
        onProgress(allEmails.size, allEmails.size, accepted, accepted)
        EmailSyncOutcome(success = true, fetchedCount = allEmails.size, errorMessage = firstError)
    }

    suspend fun syncOnForegroundIfDue(): EmailSyncOutcome? {
        if (!preferencesStore.isEmailTrackingEnabled()) return null
        if (!preferencesStore.isSyncOnAppOpen()) return null
        val mode = preferencesStore.getConnectionMode()
        val strategy = preferencesStore.getSyncStrategy()
        val bridgeUrl = preferencesStore.getBridgeConfig().baseUrl
        val imapConfig = preferencesStore.getImapConfig()
        val hasImap = imapConfig.hasPassword && imapConfig.email.isNotBlank()
        val hasSource = mode != ConnectionMode.NONE ||
            hasImap ||
            (strategy == EmailSyncStrategy.EMAIL_BRIDGE && bridgeUrl.isNotBlank()) ||
            (strategy == EmailSyncStrategy.NTFY_WAKEUP && bridgeUrl.isNotBlank())
        if (!hasSource) return null

        val now = nowProvider()
        if (now - lastForegroundSyncAttemptMs < FOREGROUND_COOLDOWN_MS) {
            return null
        }
        lastForegroundSyncAttemptMs = now
        return syncNow(reason = "foreground")
    }

    suspend fun syncNow(
        reason: String = "manual",
        onProgress: suspend (processed: Int, total: Int, parsed: Int, saved: Int) -> Unit = { _, _, _, _ -> }
    ): EmailSyncOutcome = syncMutex.withLock {
        val now = nowProvider()
        val strategy = preferencesStore.getSyncStrategy()
        val mode = preferencesStore.getConnectionMode()
        val bridgeConfig = preferencesStore.getBridgeConfig()

        val useBridge = strategy == EmailSyncStrategy.EMAIL_BRIDGE ||
            (strategy == EmailSyncStrategy.NTFY_WAKEUP && bridgeConfig.baseUrl.isNotBlank())

        if (useBridge) {
            val batchResult = fetchFromBridge(bridgeConfig.baseUrl)
            if (batchResult.isFailure) {
                val message = batchResult.exceptionOrNull()?.message ?: "Email sync failed ($reason)"
                preferencesStore.recordSyncOutcome(now, message, emptyList(), emptyList())
                return@withLock EmailSyncOutcome(success = false, fetchedCount = 0, errorMessage = message)
            }
            val batch = batchResult.getOrThrow()
            val seenIds = preferencesStore.getRecentFetchedIds()
            val freshEmails = batch.emails.filter { it.externalId !in seenIds }
            onProgress(freshEmails.size, freshEmails.size, 0, 0)
            val accepted = if (freshEmails.isNotEmpty()) {
                ingestionSink.onEmailsFetched(freshEmails, forceResync = false)
            } else 0
            onProgress(freshEmails.size, freshEmails.size, accepted, accepted)
            val cursor = batch.nextCursor
            if (!cursor.isNullOrBlank()) {
                preferencesStore.setBridgeCursor(cursor)
                val token = preferencesStore.readBridgeToken()
                bridgeClient.ackMessages(bridgeConfig.baseUrl, token, cursor)
            }
            preferencesStore.recordSyncOutcome(now, null, freshEmails.toPreviews(), freshEmails.map { it.externalId })
            return@withLock EmailSyncOutcome(success = true, fetchedCount = freshEmails.size)
        }

        val oauthConnected = oAuthManager.isConnected()
        val hasGmailScope = oauthConnected && oAuthManager.hasGmailScope()
        val imapConfig = preferencesStore.getImapConfig()
        val imapPassword = if (imapConfig.email.isNotBlank()) preferencesStore.readImapPassword() else null
        val hasImapCreds = imapConfig.email.isNotBlank() && !imapPassword.isNullOrBlank()

        if (!hasGmailScope && !hasImapCreds) {
            val msg = if (mode == ConnectionMode.GOOGLE_OAUTH || oauthConnected) {
                if (!oauthConnected) "Google OAuth is not connected"
                else "Gmail permission missing. Reconnect Google OAuth or configure IMAP in Email Sync."
            } else {
                "No email account or Email Bridge configured"
            }
            preferencesStore.recordSyncOutcome(now, msg, emptyList(), emptyList())
            return@withLock EmailSyncOutcome(success = false, fetchedCount = 0, errorMessage = msg)
        }

        val gmailResult = if (hasGmailScope) fetchFromGmailOAuth() else null
        val imapResult = if (hasImapCreds) fetchFromImapWith(imapConfig.host, imapConfig.port, imapConfig.email, imapPassword!!) else null

        val fetchedEmails = buildList {
            gmailResult?.getOrNull()?.emails?.let(::addAll)
            imapResult?.getOrNull()?.emails?.let(::addAll)
        }
        val anySuccess = (gmailResult?.isSuccess == true) || (imapResult?.isSuccess == true)
        val firstError = listOfNotNull(gmailResult, imapResult)
            .firstOrNull { it.isFailure }
            ?.exceptionOrNull()
            ?.message

        if (!anySuccess) {
            val message = firstError ?: "Email sync failed ($reason)"
            preferencesStore.recordSyncOutcome(now, message, emptyList(), emptyList())
            return@withLock EmailSyncOutcome(success = false, fetchedCount = 0, errorMessage = message)
        }

        val seenIds = preferencesStore.getRecentFetchedIds()
        val freshEmails = fetchedEmails.filter { it.externalId !in seenIds }
        onProgress(freshEmails.size, freshEmails.size, 0, 0)

        val accepted = if (freshEmails.isNotEmpty()) {
            ingestionSink.onEmailsFetched(freshEmails, forceResync = false)
        } else 0
        onProgress(freshEmails.size, freshEmails.size, accepted, accepted)

        gmailResult?.getOrNull()?.nextCursor?.takeIf { it.isNotBlank() }?.let {
            preferencesStore.setGmailHistoryId(it)
        }
        imapResult?.getOrNull()?.let { batch ->
            if (batch.uidValidity != null || batch.lastUid != null) {
                preferencesStore.setImapCursor(batch.uidValidity, batch.lastUid)
            }
        }

        preferencesStore.recordSyncOutcome(
            syncedAtMillis = now,
            error = firstError,
            newPreviews = freshEmails.toPreviews(),
            newIds = freshEmails.map { it.externalId }
        )

        EmailSyncOutcome(success = true, fetchedCount = freshEmails.size, errorMessage = firstError)
    }

    private fun List<FetchedEmail>.toPreviews(): List<EmailPreview> = map {
        EmailPreview(
            externalId = it.externalId,
            sourceChannel = it.sourceChannel.name,
            sender = it.sender,
            subject = it.subject,
            receivedAtMillis = it.receivedAtMillis,
            bodyCharCount = it.bodyText.length
        )
    }

    private suspend fun fetchFromGmailOAuth(): Result<EmailFetchBatch> {
        if (!oAuthManager.isConnected()) {
            return Result.failure(IllegalStateException("Google OAuth is not connected"))
        }
        if (!oAuthManager.hasGmailScope()) {
            return Result.failure(IllegalStateException("Gmail permission missing. Reconnect Google OAuth in Email Sync."))
        }
        val historyId = preferencesStore.getGmailHistoryId()
        return gmailApiClient.fetchNewMessages(historyId)
    }

    private suspend fun fetchFromImapWith(
        host: String,
        port: Int,
        email: String,
        password: String
    ): Result<EmailFetchBatch> {
        val (uidValidity, lastUid) = preferencesStore.getImapCursor()
        return imapClient.fetchNewMessages(
            host = host,
            port = port,
            email = email,
            password = password,
            lastUidValidity = uidValidity,
            lastUid = lastUid
        )
    }

    private suspend fun fetchFromBridge(baseUrl: String): Result<EmailFetchBatch> {
        if (baseUrl.isBlank()) {
            return Result.failure(IllegalStateException("Email Bridge URL is not configured"))
        }
        val token = preferencesStore.readBridgeToken()
        val cursor = preferencesStore.getBridgeCursor()
        return bridgeClient.fetchMessages(baseUrl, token, cursor)
    }

    companion object {
        private const val FOREGROUND_COOLDOWN_MS = 60_000L
    }
}
