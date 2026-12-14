package com.pennywiseai.tracker.email.sync

import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager
import com.pennywiseai.tracker.email.client.EmailBridgeClient
import com.pennywiseai.tracker.email.client.GmailApiClient
import com.pennywiseai.tracker.email.client.ImapClient
import com.pennywiseai.tracker.email.data.EmailPreferencesStore
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailBridgeConfigSnapshot
import com.pennywiseai.tracker.email.model.EmailFetchBatch
import com.pennywiseai.tracker.email.model.EmailScanPeriodConfig
import com.pennywiseai.tracker.email.model.EmailSourceChannel
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import com.pennywiseai.tracker.email.model.FetchedEmail
import com.pennywiseai.tracker.email.push.EmailPushReceiver
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailSyncManagerTest {

    private fun email(id: String) = FetchedEmail(
        externalId = id,
        sourceChannel = EmailSourceChannel.GMAIL_OAUTH,
        sender = "alerts@bank.test",
        subject = "Alert",
        bodyText = "Debited 100",
        receivedAtMillis = 1733400000000L
    )

    @Test
    fun `syncNow deduplicates already-seen IDs and advances cursor`() = runBlocking {
        val store = mockk<EmailPreferencesStore>(relaxed = true)
        val oauth = mockk<GoogleDriveOAuthManager>()
        val gmail = mockk<GmailApiClient>()
        val imap = mockk<ImapClient>()
        val bridge = mockk<EmailBridgeClient>()
        val sink = mockk<EmailIngestionSink>(relaxed = true)

        coEvery { store.getSyncStrategy() } returns EmailSyncStrategy.DIRECT_POLLING
        coEvery { store.getConnectionMode() } returns ConnectionMode.GOOGLE_OAUTH
        coEvery { store.getBridgeConfig() } returns EmailBridgeConfigSnapshot()
        coEvery { store.getGmailHistoryId() } returns "100"
        coEvery { store.getRecentFetchedIds() } returns setOf("gmail:old")
        coEvery { oauth.isConnected() } returns true
        coEvery { oauth.hasGmailScope() } returns true
        coEvery { gmail.fetchNewMessages("100") } returns Result.success(
            EmailFetchBatch(
                emails = listOf(email("gmail:old"), email("gmail:new")),
                nextCursor = "200"
            )
        )

        val manager = EmailSyncManager(store, oauth, gmail, imap, bridge, sink)
        val outcome = manager.syncNow("manual")

        assertTrue(outcome.success)
        assertEquals(1, outcome.fetchedCount)
        coVerify(exactly = 1) { sink.onEmailsFetchedDetailed(listOf(email("gmail:new")), forceResync = false) }
        coVerify(atLeast = 1) { store.saveEmailScanRecord(any()) }
        coVerify(exactly = 1) { store.setGmailHistoryId("200") }
    }

    @Test
    fun `foreground sync respects 60 second cooldown`() = runBlocking {
        val store = mockk<EmailPreferencesStore>(relaxed = true)
        val oauth = mockk<GoogleDriveOAuthManager>()
        val gmail = mockk<GmailApiClient>()
        val imap = mockk<ImapClient>()
        val bridge = mockk<EmailBridgeClient>()
        val sink = mockk<EmailIngestionSink>(relaxed = true)

        coEvery { store.isEmailTrackingEnabled() } returns true
        coEvery { store.isSyncOnAppOpen() } returns true
        coEvery { store.getConnectionMode() } returns ConnectionMode.NONE
        coEvery { store.getSyncStrategy() } returns EmailSyncStrategy.EMAIL_BRIDGE
        coEvery { store.getBridgeConfig() } returns EmailBridgeConfigSnapshot("https://bridge.test", true)
        coEvery { store.readBridgeToken() } returns "tok"
        coEvery { store.getBridgeCursor() } returns "c1"
        coEvery { store.getRecentFetchedIds() } returns emptySet()
        coEvery { bridge.fetchMessages("https://bridge.test", "tok", "c1") } returns Result.success(
            EmailFetchBatch(emails = emptyList(), nextCursor = "c1")
        )
        coEvery { bridge.ackMessages("https://bridge.test", "tok", "c1") } returns Result.success(Unit)

        var clock = 100_000L
        val manager = EmailSyncManager(store, oauth, gmail, imap, bridge, sink).apply {
            nowProvider = { clock }
        }

        val first = manager.syncOnForegroundIfDue()
        assertTrue(first?.success == true)

        clock += 20_000L
        val throttled = manager.syncOnForegroundIfDue()
        assertNull(throttled)

        clock += 50_000L
        val afterCooldown = manager.syncOnForegroundIfDue()
        assertTrue(afterCooldown?.success == true)
    }

    @Test
    fun `ntfy push filter validates strategy, topic, and optional shared secret`() {
        assertTrue(
            EmailPushReceiver.shouldTriggerSync(
                action = EmailPushReceiver.ACTION_NTFY_MESSAGE,
                incomingTopic = "pennywise-mail",
                incomingMessage = "new-mail token=sec123",
                strategy = EmailSyncStrategy.NTFY_WAKEUP,
                configuredTopic = "pennywise-mail",
                configuredSecret = "sec123"
            )
        )
        assertFalse(
            EmailPushReceiver.shouldTriggerSync(
                action = EmailPushReceiver.ACTION_NTFY_MESSAGE,
                incomingTopic = "wrong-topic",
                incomingMessage = "sec123",
                strategy = EmailSyncStrategy.NTFY_WAKEUP,
                configuredTopic = "pennywise-mail",
                configuredSecret = "sec123"
            )
        )
        assertFalse(
            EmailPushReceiver.shouldTriggerSync(
                action = EmailPushReceiver.ACTION_UNIFIEDPUSH_MESSAGE,
                incomingTopic = null,
                incomingMessage = "wrong-secret",
                strategy = EmailSyncStrategy.NTFY_WAKEUP,
                configuredTopic = "",
                configuredSecret = "sec123"
            )
        )
        assertFalse(
            EmailPushReceiver.shouldTriggerSync(
                action = EmailPushReceiver.ACTION_NTFY_MESSAGE,
                incomingTopic = "pennywise-mail",
                incomingMessage = "sec123",
                strategy = EmailSyncStrategy.DIRECT_POLLING,
                configuredTopic = "pennywise-mail",
                configuredSecret = "sec123"
            )
        )
    }

    @Test
    fun `rescanWithinPeriod passes resolved scan period to active transport`() = runBlocking {
        val store = mockk<EmailPreferencesStore>(relaxed = true)
        val oauth = mockk<GoogleDriveOAuthManager>()
        val gmail = mockk<GmailApiClient>()
        val imap = mockk<ImapClient>()
        val bridge = mockk<EmailBridgeClient>()
        val sink = mockk<EmailIngestionSink>(relaxed = true)

        coEvery { store.getSyncStrategy() } returns EmailSyncStrategy.DIRECT_POLLING
        coEvery { store.getConnectionMode() } returns ConnectionMode.GOOGLE_OAUTH
        coEvery { store.getBridgeConfig() } returns EmailBridgeConfigSnapshot()
        coEvery { store.getEmailScanPeriod() } returns EmailScanPeriodConfig(allTime = true)
        coEvery { oauth.isConnected() } returns true
        coEvery { oauth.hasGmailScope() } returns true
        coEvery { gmail.rescanMessages(null, any()) } returns Result.success(
            EmailFetchBatch(emails = listOf(email("gmail:r1")), nextCursor = "300", resetOccurred = true)
        )

        val manager = EmailSyncManager(store, oauth, gmail, imap, bridge, sink)
        val outcome = manager.rescanWithinPeriod()

        assertTrue(outcome.success)
        assertEquals(1, outcome.fetchedCount)
        coVerify(exactly = 1) { gmail.rescanMessages(null, any()) }
        coVerify(exactly = 1) { store.setGmailHistoryId("300") }
        assertNull(EmailScanPeriodConfig(allTime = true).resolveStartMillis())
    }

    @Test
    fun `rescanWithinPeriod forwards forceResync and isEmailTrackingConfigured respects toggle`() = runBlocking {
        val store = mockk<EmailPreferencesStore>(relaxed = true)
        val oauth = mockk<GoogleDriveOAuthManager>()
        val gmail = mockk<GmailApiClient>()
        val imap = mockk<ImapClient>()
        val bridge = mockk<EmailBridgeClient>()
        val sink = mockk<EmailIngestionSink>(relaxed = true)

        coEvery { store.isEmailTrackingEnabled() } returns false
        coEvery { store.getConnectionMode() } returns ConnectionMode.GOOGLE_OAUTH
        coEvery { store.getSyncStrategy() } returns EmailSyncStrategy.DIRECT_POLLING
        coEvery { store.getBridgeConfig() } returns EmailBridgeConfigSnapshot()
        val manager = EmailSyncManager(store, oauth, gmail, imap, bridge, sink)
        assertFalse(manager.isEmailTrackingConfigured())

        coEvery { store.isEmailTrackingEnabled() } returns true
        assertTrue(manager.isEmailTrackingConfigured())

        coEvery { store.getEmailScanPeriod() } returns EmailScanPeriodConfig(allTime = true)
        coEvery { oauth.isConnected() } returns true
        coEvery { oauth.hasGmailScope() } returns true
        coEvery { gmail.rescanMessages(null, any()) } returns Result.success(
            EmailFetchBatch(emails = listOf(email("gmail:f1")), nextCursor = "301", resetOccurred = true)
        )

        val outcome = manager.rescanWithinPeriod(forceResync = true)
        assertTrue(outcome.success)
        coVerify(exactly = 1) { sink.onEmailsFetchedDetailed(listOf(email("gmail:f1")), forceResync = true) }
    }

    @Test
    fun `syncNow fetches from both Gmail OAuth and IMAP when both are configured`() = runBlocking {
        val store = mockk<EmailPreferencesStore>(relaxed = true)
        val oauth = mockk<GoogleDriveOAuthManager>()
        val gmail = mockk<GmailApiClient>()
        val imap = mockk<ImapClient>()
        val bridge = mockk<EmailBridgeClient>()
        val sink = mockk<EmailIngestionSink>(relaxed = true)

        coEvery { store.getSyncStrategy() } returns EmailSyncStrategy.DIRECT_POLLING
        coEvery { store.getConnectionMode() } returns ConnectionMode.IMAP_APP_PASSWORD
        coEvery { store.getBridgeConfig() } returns EmailBridgeConfigSnapshot()
        coEvery { store.getGmailHistoryId() } returns "10"
        coEvery { store.getImapConfig() } returns com.pennywiseai.tracker.email.model.ImapConfigSnapshot(
            email = "alerts@bank.test",
            host = "imap.bank.test",
            port = 993,
            hasPassword = true
        )
        coEvery { store.readImapPassword() } returns "pw"
        coEvery { store.getImapCursor() } returns (1L to 20L)
        coEvery { store.getRecentFetchedIds() } returns emptySet()
        coEvery { oauth.isConnected() } returns true
        coEvery { oauth.hasGmailScope() } returns true

        val gmailMsg = email("gmail:m1")
        val imapMsg = FetchedEmail(
            externalId = "imap:m2",
            sourceChannel = EmailSourceChannel.IMAP,
            sender = "alerts@bank.test",
            subject = "Alert 2",
            bodyText = "Debited 200",
            receivedAtMillis = 1733400001000L
        )
        coEvery { gmail.fetchNewMessages("10") } returns Result.success(
            EmailFetchBatch(emails = listOf(gmailMsg), nextCursor = "11")
        )
        coEvery { imap.fetchNewMessages("imap.bank.test", 993, "alerts@bank.test", "pw", 1L, 20L) } returns Result.success(
            EmailFetchBatch(emails = listOf(imapMsg), uidValidity = 1L, lastUid = 25L)
        )

        val manager = EmailSyncManager(store, oauth, gmail, imap, bridge, sink)
        val outcome = manager.syncNow("manual")

        assertTrue(outcome.success)
        assertEquals(2, outcome.fetchedCount)
        coVerify(exactly = 1) { sink.onEmailsFetchedDetailed(listOf(gmailMsg, imapMsg), forceResync = false) }
        coVerify(exactly = 1) { store.setGmailHistoryId("11") }
        coVerify(exactly = 1) { store.setImapCursor(1L, 25L) }
    }

    @Test
    fun `rescanWithinPeriod with includeAllSenders forwards allSenders true to Gmail and IMAP`() = runBlocking {
        val store = mockk<EmailPreferencesStore>(relaxed = true)
        val oauth = mockk<GoogleDriveOAuthManager>()
        val gmail = mockk<GmailApiClient>()
        val imap = mockk<ImapClient>()
        val bridge = mockk<EmailBridgeClient>()
        val sink = mockk<EmailIngestionSink>(relaxed = true)

        coEvery { store.getSyncStrategy() } returns EmailSyncStrategy.DIRECT_POLLING
        coEvery { store.getConnectionMode() } returns ConnectionMode.GOOGLE_OAUTH
        coEvery { store.getBridgeConfig() } returns EmailBridgeConfigSnapshot()
        coEvery { store.getEmailScanPeriod() } returns EmailScanPeriodConfig(allTime = true)
        coEvery { store.getImapConfig() } returns com.pennywiseai.tracker.email.model.ImapConfigSnapshot(
            email = "alerts@bank.test",
            host = "imap.bank.test",
            port = 993,
            hasPassword = true
        )
        coEvery { store.readImapPassword() } returns "pw"
        coEvery { oauth.isConnected() } returns true
        coEvery { oauth.hasGmailScope() } returns true
        coEvery { gmail.rescanAllInboxMessages(null, any()) } returns Result.success(
            EmailFetchBatch(emails = listOf(email("gmail:all1")), nextCursor = "400", resetOccurred = true)
        )
        coEvery { imap.rescanAllInboxMessages("imap.bank.test", 993, "alerts@bank.test", "pw", null, any()) } returns Result.success(
            EmailFetchBatch(emails = emptyList(), uidValidity = 1L, lastUid = 10L, resetOccurred = true)
        )

        val manager = EmailSyncManager(store, oauth, gmail, imap, bridge, sink)
        val outcome = manager.rescanWithinPeriod(forceResync = false, includeAllSenders = true)

        assertTrue(outcome.success)
        assertEquals(1, outcome.fetchedCount)
        coVerify(exactly = 1) { gmail.rescanAllInboxMessages(null, any()) }
        coVerify(exactly = 1) { imap.rescanAllInboxMessages("imap.bank.test", 993, "alerts@bank.test", "pw", null, any()) }
    }
}
