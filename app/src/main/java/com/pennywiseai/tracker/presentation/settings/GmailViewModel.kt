package com.pennywiseai.tracker.presentation.settings

import android.app.PendingIntent
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.email.AppPasswordResult
import com.pennywiseai.tracker.data.email.GmailAuthResult
import com.pennywiseai.tracker.data.email.GmailSync
import com.pennywiseai.tracker.worker.GmailSyncScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class GmailViewModel @Inject constructor(
    private val gmailSync: GmailSync,
    private val scheduler: GmailSyncScheduler,
    transactionRepository: com.pennywiseai.tracker.data.repository.TransactionRepository,
) : ViewModel() {
    // ponytail: debug builds only, until Google verifies the Gmail scope (Play) and the app password
    // route is tried on real mail (F-Droid). Drop the check per build then, here and in SettingsSearch.
    val isAvailable = com.pennywiseai.tracker.BuildConfig.DEBUG

    /** Connects with an app password, not a Google sign-in. */
    val usesAppPassword = gmailSync.usesAppPassword
    val enabled = gmailSync.enabled.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val progress = gmailSync.progress
    val status = gmailSync.status.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    /** Transactions read from email so far, whether this connection or an earlier one added them. */
    val emailTransactions = transactionRepository.observeEmailTransactionCount().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val customSenders = gmailSync.customSenders.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val builtInSenders = com.pennywiseai.tracker.data.email.BankEmailSenders.builtIn.toList()

    /** False if [input] isn't an address or domain. */
    suspend fun addSender(input: String): Boolean = gmailSync.addSender(input).also { if (it) scheduler.syncSoon() }

    fun removeSender(sender: String) = viewModelScope.launch { gmailSync.removeSender(sender) }

    private val consent = Channel<PendingIntent>(Channel.CONFLATED)
    /** Google's consent screen, for the page to launch. */
    val consentRequests = consent.receiveAsFlow()

    private val granted = Channel<Unit>(Channel.CONFLATED)
    /** Access granted: the page asks how far back the first check should read. */
    val rangeRequests = granted.receiveAsFlow()

    fun start(backDays: Int) = viewModelScope.launch { scheduler.connect(backDays) }

    fun checkNow() = viewModelScope.launch { scheduler.syncSoon() }

    /** Also called again after the consent screen returns OK. */
    fun connect() = viewModelScope.launch {
        when (val result = runCatching { gmailSync.authorize() }.getOrElse { Log.w(TAG, "Authorize failed", it); null }) {
            is GmailAuthResult.Token -> granted.send(Unit)
            is GmailAuthResult.NeedsConsent -> consent.send(result.intent)
            GmailAuthResult.Unavailable, null -> Unit
        }
    }

    /** Checks the app password with Gmail. Connected: reading goes on, or the page asks how far back to start. */
    suspend fun connect(address: String, password: String): AppPasswordResult {
        val (result, resumes) = gmailSync.connect(address, password)
        if (result == AppPasswordResult.CONNECTED) {
            if (resumes) scheduler.syncSoon() else granted.send(Unit)
        }
        return result
    }

    fun disconnect() = viewModelScope.launch { scheduler.disconnect() }

    private companion object {
        const val TAG = "GmailViewModel"
    }
}
