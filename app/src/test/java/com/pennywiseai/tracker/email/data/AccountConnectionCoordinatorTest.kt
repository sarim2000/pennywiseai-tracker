package com.pennywiseai.tracker.email.data

import com.pennywiseai.tracker.backup.cloud.googledrive.GoogleDriveOAuthManager
import com.pennywiseai.tracker.email.client.ImapClient
import com.pennywiseai.tracker.email.client.ImapFolderStatus
import com.pennywiseai.tracker.email.model.ConnectionMode
import com.pennywiseai.tracker.email.model.EmailSyncStrategy
import com.pennywiseai.tracker.email.model.ImapConfigSnapshot
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountConnectionCoordinatorTest {

    private fun setupStore(): EmailPreferencesStore {
        val store = mockk<EmailPreferencesStore>(relaxed = true)
        every { store.connectionModeFlow } returns flowOf(ConnectionMode.NONE)
        every { store.imapConfigFlow } returns flowOf(ImapConfigSnapshot())
        coEvery { store.getImapConfig() } returns ImapConfigSnapshot()
        coEvery { store.getSyncStrategy() } returns EmailSyncStrategy.DIRECT_POLLING
        coEvery { store.getConnectionMode() } returns ConnectionMode.NONE
        return store
    }

    @Test
    fun `connectImap saves IMAP while preserving active Google OAuth session`() = runBlocking {
        val oauth = mockk<GoogleDriveOAuthManager>(relaxed = true) {
            every { isConnectedFlow } returns flowOf(true)
            every { accountEmailFlow } returns flowOf("drive@gmail.com")
            every { hasGmailScopeFlow } returns flowOf(true)
        }
        val store = setupStore()
        val imapClient = mockk<ImapClient>()
        coEvery { imapClient.verifyCredentials("imap.gmail.com", 993, "mail@gmail.com", "app-pw") } returns
            Result.success(ImapFolderStatus(uidValidity = 10L, uidNext = 2L))

        val coordinator = AccountConnectionCoordinator(oauth, store, imapClient)
        val res = coordinator.connectImap("mail@gmail.com", "app-pw", "imap.gmail.com", 993)

        assertTrue(res.isSuccess)
        coVerify(exactly = 0) { oauth.disconnect() }
        coVerify(exactly = 1) { store.saveImapCredentials("mail@gmail.com", "app-pw", "imap.gmail.com", 993) }
        coVerify(exactly = 1) { store.setConnectionMode(ConnectionMode.IMAP_APP_PASSWORD) }
    }

    @Test
    fun `failed IMAP verification does not disconnect existing OAuth`() = runBlocking {
        val oauth = mockk<GoogleDriveOAuthManager>(relaxed = true) {
            every { isConnectedFlow } returns flowOf(true)
            every { accountEmailFlow } returns flowOf("u@gmail.com")
            every { hasGmailScopeFlow } returns flowOf(true)
        }
        val store = setupStore()
        val imapClient = mockk<ImapClient>()
        coEvery { imapClient.verifyCredentials(any(), any(), any(), any()) } returns
            Result.failure(IllegalStateException("Invalid credentials"))

        val coordinator = AccountConnectionCoordinator(oauth, store, imapClient)
        val res = coordinator.connectImap("u@gmail.com", "wrong", "imap.gmail.com", 993)

        assertTrue(res.isFailure)
        coVerify(exactly = 0) { oauth.disconnect() }
        coVerify(exactly = 0) { store.setConnectionMode(ConnectionMode.IMAP_APP_PASSWORD) }
    }

    @Test
    fun `onGoogleOAuthConnected preserves existing IMAP credentials and IMAP_IDLE strategy`() = runBlocking {
        val oauth = mockk<GoogleDriveOAuthManager>(relaxed = true) {
            every { isConnectedFlow } returns flowOf(true)
            every { accountEmailFlow } returns flowOf("drive@gmail.com")
            every { hasGmailScopeFlow } returns flowOf(true)
            coEvery { hasGmailScope() } returns true
        }
        val store = setupStore()
        coEvery { store.getImapConfig() } returns ImapConfigSnapshot(
            email = "alerts@fastmail.com",
            host = "imap.fastmail.com",
            port = 993,
            hasPassword = true
        )
        coEvery { store.getSyncStrategy() } returns EmailSyncStrategy.IMAP_IDLE
        val imapClient = mockk<ImapClient>()

        val coordinator = AccountConnectionCoordinator(oauth, store, imapClient)
        coordinator.onGoogleOAuthConnected()

        coVerify(exactly = 0) { store.clearImapCredentials() }
        coVerify(exactly = 0) { store.setSyncStrategy(EmailSyncStrategy.DIRECT_POLLING) }
        coVerify(exactly = 0) { store.setConnectionMode(ConnectionMode.GOOGLE_OAUTH) }
    }

    @Test
    fun `disconnecting Google OAuth preserves IMAP mode when IMAP is configured`() = runBlocking {
        val oauth = mockk<GoogleDriveOAuthManager>(relaxed = true)
        val store = setupStore()
        coEvery { store.getImapConfig() } returns ImapConfigSnapshot(
            email = "alerts@fastmail.com",
            hasPassword = true
        )
        val imapClient = mockk<ImapClient>()

        val coordinator = AccountConnectionCoordinator(oauth, store, imapClient)
        coordinator.disconnectGoogleOAuth()

        coVerify(exactly = 1) { oauth.disconnect() }
        coVerify(exactly = 1) { store.setConnectionMode(ConnectionMode.IMAP_APP_PASSWORD) }
    }
}
