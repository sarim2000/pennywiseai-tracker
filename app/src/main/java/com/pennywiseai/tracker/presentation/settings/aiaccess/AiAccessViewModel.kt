package com.pennywiseai.tracker.presentation.settings.aiaccess

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.aiaccess.AiProposalStore
import com.pennywiseai.tracker.aiaccess.AiRelayClient
import com.pennywiseai.tracker.aiaccess.AiSessionService
import com.pennywiseai.tracker.aiaccess.AiSessionState
import com.pennywiseai.tracker.aiaccess.AiWriteAccess
import com.pennywiseai.tracker.aiaccess.AiWriteMode
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.billing.EntitlementGate
import com.pennywiseai.tracker.widget.WidgetRefresher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class RelayErrorDialog(
    @StringRes val messageRes: Int,
    val detail: String? = null,
)

data class AiAccessUiState(
    val pairingCode: String? = null,
    val pairingExpiresAtMillis: Long = 0,
    val connections: List<AiRelayClient.Connection> = emptyList(),
    val loadingConnections: Boolean = false,
    val busy: Boolean = false,
    @StringRes val message: Int? = null,
    val messageDetail: String? = null,
    val messageIsError: Boolean = false,
    val errorDialog: RelayErrorDialog? = null,
)

@HiltViewModel
class AiAccessViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val relay: AiRelayClient,
    sessionState: AiSessionState,
    entitlementGate: EntitlementGate,
    private val writeAccess: AiWriteAccess,
    private val proposalStore: AiProposalStore,
) : ViewModel() {

    val isProEntitled: StateFlow<Boolean> = entitlementGate.isProEntitled
    val session = sessionState.session
    val relayUrl: StateFlow<String> = relay.relayUrl
    val writeMode: StateFlow<AiWriteMode> = writeAccess.mode
    val proposals = proposalStore.proposals

    private val _state = MutableStateFlow(AiAccessUiState())
    val state: StateFlow<AiAccessUiState> = _state.asStateFlow()

    init { refreshConnections() }

    fun startSession(minutes: Int) = AiSessionService.start(context, minutes)
    fun extendSession() = AiSessionService.extend(context)
    fun stopSession() = AiSessionService.stop(context)

    fun setWriteMode(mode: AiWriteMode) {
        if (writeAccess.mode.value == mode) return
        writeAccess.setMode(mode)
        if (session.value != null) {
            AiSessionService.reconnect(context)
        }
    }

    fun approveProposal(operationId: String) = viewModelScope.launch {
        proposalStore.approve(operationId)
        WidgetRefresher.refreshTransactionWidgets(context)
    }

    fun rejectProposal(operationId: String) = viewModelScope.launch {
        proposalStore.reject(operationId)
    }

    fun clearResolvedProposals() = proposalStore.clearCompleted()

    fun newPairingCode() = work {
        val code = relay.newPairingCode()
        _state.update {
            it.copy(pairingCode = code.code, pairingExpiresAtMillis = System.currentTimeMillis() + code.expiresIn * 1000L)
        }
        // The phone only answers while a session runs, so the first connection needs one.
        // Best effort: a refused start (app backgrounded mid-fetch) mustn't hide the code behind an error.
        if (session.value == null) runCatching { startSession(30) }
    }

    fun refreshConnections(showDialogOnError: Boolean = false) = viewModelScope.launch {
        _state.update { it.copy(loadingConnections = true) }
        runCatching { relay.connections() }
            .onSuccess { list ->
                _state.update {
                    // A new connection means the shown code was just used; it can't work again.
                    val used = list.size > it.connections.size && it.pairingCode != null
                    it.copy(connections = list, loadingConnections = false, pairingCode = if (used) null else it.pairingCode)
                }
            }
            .onFailure { err ->
                val detail = formatError(err)
                _state.update {
                    it.copy(
                        loadingConnections = false,
                        message = R.string.ai_access_offline,
                        messageDetail = detail,
                        messageIsError = true,
                        errorDialog = if (showDialogOnError) RelayErrorDialog(R.string.ai_access_offline, detail) else it.errorDialog,
                    )
                }
            }
    }

    fun revoke(id: String) = work {
        relay.revoke(id)
        _state.update { s -> s.copy(connections = s.connections.filterNot { it.id == id }, message = R.string.ai_access_disconnected, messageIsError = false) }
    }

    fun disconnectEverything() = work {
        AiSessionService.stop(context)
        relay.reset()
        _state.value = AiAccessUiState(message = R.string.ai_access_all_disconnected)
    }

    /** Switches to a self-hosted relay (or back) and tests /healthz to surface errors clearly. */
    fun setRelayUrl(url: String): Boolean {
        val normalized = AiRelayClient.normalizeRelayUrl(url)
        if (normalized == null) {
            _state.update {
                it.copy(
                    message = R.string.ai_access_relay_invalid,
                    messageDetail = null,
                    messageIsError = true
                )
            }
            return false
        }
        relay.setRelayUrl(normalized)
        _state.value = AiAccessUiState(busy = true, message = R.string.ai_access_relay_saved)
        viewModelScope.launch {
            runCatching { relay.probeRelay(normalized) }
                .onSuccess {
                    _state.update { it.copy(busy = false, message = R.string.ai_access_relay_saved, messageDetail = null, messageIsError = false) }
                    refreshConnections()
                }
                .onFailure { err ->
                    val detail = formatError(err)
                    _state.update {
                        it.copy(
                            busy = false,
                            message = R.string.ai_access_offline,
                            messageDetail = detail,
                            messageIsError = true,
                            errorDialog = RelayErrorDialog(R.string.ai_access_offline, detail),
                        )
                    }
                }
        }
        return true
    }

    fun clearMessage() = _state.update { it.copy(message = null, messageDetail = null) }

    fun dismissErrorDialog() = _state.update { it.copy(errorDialog = null) }

    private fun work(block: suspend () -> Unit) = viewModelScope.launch {
        _state.update { it.copy(busy = true, message = null, messageDetail = null, errorDialog = null) }
        runCatching { block() }.onFailure { err ->
            val detail = formatError(err)
            _state.update {
                it.copy(
                    message = R.string.ai_access_offline,
                    messageDetail = detail,
                    messageIsError = true,
                    errorDialog = RelayErrorDialog(R.string.ai_access_offline, detail),
                )
            }
        }
        _state.update { it.copy(busy = false) }
    }

    private fun formatError(err: Throwable): String {
        return when (err) {
            is AiRelayClient.RelayException -> err.message ?: "HTTP ${err.statusCode ?: "error"}"
            else -> {
                val cls = err::class.simpleName ?: "Error"
                val msg = err.message?.trim().orEmpty()
                if (msg.isNotEmpty()) "$cls: $msg" else cls
            }
        }
    }
}
