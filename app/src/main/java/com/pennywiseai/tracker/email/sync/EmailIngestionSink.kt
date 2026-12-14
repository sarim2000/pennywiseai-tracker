package com.pennywiseai.tracker.email.sync

import com.pennywiseai.tracker.domain.smsimport.SmsScanCounts
import com.pennywiseai.tracker.email.model.FetchedEmail
import javax.inject.Inject
import javax.inject.Singleton

data class EmailIngestionSummary(
    val acceptedCount: Int = 0,
    val counts: SmsScanCounts = SmsScanCounts(),
    val latestEmailTimestamp: Long? = null
)

/**
 * Extension point between Phase 1 (Email Access & Delivery) and Phase 2
 * (Email Parsing & Cross-Channel SMS Deduplication).
 */
interface EmailIngestionSink {
    /**
     * Processes newly fetched or rescanned emails and returns count accepted.
     * When [forceResync] is true, previously soft-deleted transactions matching these emails
     * are restored/re-added.
     */
    suspend fun onEmailsFetched(emails: List<FetchedEmail>, forceResync: Boolean = false): Int

    /** Rich breakdown variant reporting [EmailIngestionSummary] for Check-up stats. */
    suspend fun onEmailsFetchedDetailed(
        emails: List<FetchedEmail>,
        forceResync: Boolean = false
    ): EmailIngestionSummary = EmailIngestionSummary(
        acceptedCount = onEmailsFetched(emails, forceResync = forceResync),
        latestEmailTimestamp = emails.maxOfOrNull { it.receivedAtMillis }
    )
}

/**
 * Phase 1 default sink: emails are recorded as diagnostic previews by
 * [EmailSyncManager] without running transaction parsing yet.
 */
@Singleton
class PreviewOnlyEmailSink @Inject constructor() : EmailIngestionSink {
    override suspend fun onEmailsFetched(emails: List<FetchedEmail>, forceResync: Boolean): Int = emails.size
}
