package com.pennywiseai.tracker.email.sync

import com.pennywiseai.tracker.email.model.FetchedEmail
import javax.inject.Inject
import javax.inject.Singleton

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
}

/**
 * Phase 1 default sink: emails are recorded as diagnostic previews by
 * [EmailSyncManager] without running transaction parsing yet.
 */
@Singleton
class PreviewOnlyEmailSink @Inject constructor() : EmailIngestionSink {
    override suspend fun onEmailsFetched(emails: List<FetchedEmail>, forceResync: Boolean): Int = emails.size
}
