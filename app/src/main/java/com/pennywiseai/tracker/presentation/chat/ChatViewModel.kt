package com.pennywiseai.tracker.presentation.chat

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.pennywiseai.tracker.data.manager.ModelDownloader
import com.pennywiseai.tracker.data.database.entity.ChatMessage
import com.pennywiseai.tracker.data.repository.LlmRepository
import com.pennywiseai.tracker.data.repository.ModelRepository
import com.pennywiseai.tracker.data.repository.ModelState
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.ui.components.canRunAiModel
import com.pennywiseai.tracker.utils.TokenUtils
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ChatViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val llmRepository: LlmRepository,
    private val modelRepository: ModelRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val addTransactionUseCase: com.pennywiseai.tracker.domain.usecase.AddTransactionUseCase,
    private val deleteTransactionUseCase: com.pennywiseai.tracker.domain.usecase.DeleteTransactionUseCase,
    private val transactionRepository: com.pennywiseai.tracker.data.repository.TransactionRepository,
    private val modelDownloader: ModelDownloader,
    private val appAuthManager: com.pennywiseai.tracker.domain.security.AppAuthManager,
    private val demoModeManager: com.pennywiseai.tracker.data.demo.DemoModeManager
) : ViewModel() {

    val isIncomeHiddenByDefault: StateFlow<Boolean> = userPreferencesRepository.isIncomeHiddenByDefault
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val isDemoModeActive: StateFlow<Boolean> = demoModeManager.isDemoModeActive

    fun unlockSensitiveData(
        activity: androidx.fragment.app.FragmentActivity,
        onSuccess: () -> Unit = {}
    ) {
        if (com.pennywiseai.tracker.utils.AmountPrivacy.incomeUnlocked) {
            onSuccess()
            return
        }
        appAuthManager.authenticate(
            activity = activity,
            title = context.getString(R.string.income_privacy_prompt_title),
            onSuccess = {
                com.pennywiseai.tracker.utils.AmountPrivacy.incomeUnlocked = true
                onSuccess()
            },
            onError = { /* ignored */ }
        )
    }


    val selectedModel: StateFlow<Constants.AiModelSpec> = modelRepository.selectedModel
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Constants.ModelDownload.DEFAULT_MODEL)

    val showAutoExperimentalCaution: StateFlow<Boolean> = userPreferencesRepository.isAutoChatCautionPending
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun dismissAutoExperimentalCaution() {
        viewModelScope.launch {
            userPreferencesRepository.markAutoChatCautionShown()
        }
    }

    val modelOptions: StateFlow<List<ChatModelOption>> = combine(
        modelRepository.modelStates,
        modelDownloader.downloads
    ) { states, downloads ->
        Constants.ModelDownload.MODELS.map { spec ->
            val state = states[spec.id] ?: ModelState.NOT_DOWNLOADED
            ChatModelOption(
                spec = spec,
                isReady = state == ModelState.READY,
                isDownloading = state == ModelState.DOWNLOADING || downloads.containsKey(spec.id)
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = Constants.ModelDownload.MODELS.map { spec ->
            ChatModelOption(spec = spec, isReady = modelRepository.isModelVerified(spec), isDownloading = false)
        }
    )

    fun selectModel(modelId: String) {
        llmRepository.clearPendingAction()
        viewModelScope.launch {
            modelRepository.selectModel(modelId)
            modelRepository.refreshAllModelStates()
        }
    }

    val downloadProgress: StateFlow<Int> = modelDownloader.progress
        .map { (it.downloadedBytes * 100 / it.totalBytes.coerceAtLeast(1)).toInt() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val downloadedMB: StateFlow<Long> = modelDownloader.progress
        .map { it.downloadedBytes / BYTES_PER_MB }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    val totalMB: StateFlow<Long> = modelDownloader.progress
        .map { it.totalBytes / BYTES_PER_MB }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Constants.ModelDownload.DEFAULT_MODEL.sizeMb)

    
    private val _contextMessage = MutableStateFlow<ChatMessage?>(null)
    
    val messages: StateFlow<List<ChatMessage>> = combine(
        llmRepository.getAllMessages(),
        _contextMessage
    ) { dbMessages, contextMsg ->
        if (dbMessages.isEmpty() && contextMsg != null) {
            // Show context message only when chat is empty
            listOf(contextMsg)
        } else {
            // Show actual chat messages
            dbMessages
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )
    
    val modelState: StateFlow<ModelState> = modelRepository.modelState
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = when {
                modelRepository.isModelVerified() -> ModelState.READY
                modelRepository.isModelDownloaded() -> ModelState.LOADING // present, pending re-verify
                else -> ModelState.NOT_DOWNLOADED
            }
        )
    
    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()
    
    private val _currentResponse = MutableStateFlow("")
    val currentResponse: StateFlow<String> = _currentResponse.asStateFlow()
    
    val isDeveloperModeEnabled = userPreferencesRepository.isDeveloperModeEnabled
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = false
        )
    
    // Get all messages including system for accurate token count
    private val allMessagesIncludingSystem = llmRepository.getAllMessagesIncludingSystem()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )
    
    // Chat statistics for developer mode
    val chatStats = allMessagesIncludingSystem.combine(currentResponse) { allMsgs, current ->
        // Calculate system prompt tokens separately
        val systemPromptText = allMsgs.filter { it.isSystemPrompt }.joinToString(" ") { it.message }
        val systemPromptTokens = if (systemPromptText.isNotEmpty()) {
            TokenUtils.estimateTokens(systemPromptText)
        } else {
            0
        }
        
        // Calculate total tokens
        val allText = allMsgs.joinToString(" ") { it.message } + " " + current
        val totalChars = allText.length
        val estimatedTokens = TokenUtils.estimateTokens(allText)
        val maxTokens = TokenUtils.CHAT_TOKEN_BUDGET
        
        // Count only visible messages for UI
        val visibleCount = allMsgs.count { !it.isSystemPrompt }
        
        ChatStats(
            messageCount = visibleCount,
            totalCharacters = totalChars,
            estimatedTokens = estimatedTokens,
            systemPromptTokens = systemPromptTokens,
            maxTokens = maxTokens,
            contextUsagePercent = TokenUtils.calculateContextUsagePercent(estimatedTokens, maxTokens)
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ChatStats()
    )
    
    init {
        // Load initial context message for display
        viewModelScope.launch {
            loadContextMessage()
        }

        // Resume an in-progress download, or (when idle) resolve + re-verify the model.
        checkAndResumeDownload()

        viewModelScope.launch {
            modelRepository.modelState.first { it == ModelState.READY }
            if (!isPrivacyLockedNow()) {
                runCatching { llmRepository.warmUp() }
                    .onFailure {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        else android.util.Log.w(LlmRepository.TIMING, "Warm-up failed (${it.javaClass.simpleName})")
                    }
            }
        }

        viewModelScope.launch {
            modelDownloader.progress.map { it.failure }.distinctUntilChanged().collect { failure ->
                val message = when (failure) {
                    ModelDownloader.Failure.NO_SPACE -> R.string.chat_error_no_storage
                    ModelDownloader.Failure.NETWORK -> R.string.chat_error_download_failed
                    ModelDownloader.Failure.ROAMING -> R.string.chat_error_download_roaming
                    null -> return@collect
                }
                _uiState.value = _uiState.value.copy(error = UiText.Res(message))
            }
        }
    }
    
    private suspend fun loadContextMessage() {
        val contextMessage = llmRepository.getFormattedContextForDisplay()
        _contextMessage.value = ChatMessage(
            message = contextMessage,
            isUser = false,
            isSystemPrompt = false
        )
    }
    
    // Transaction the model proposed; shown as a confirm card (#170). Nothing
    // is written until the user taps Add.
    val pendingAction: StateFlow<com.pennywiseai.tracker.data.model.PendingChatAction?> = llmRepository.pendingAction

    private val _isConfirming = MutableStateFlow(false)
    val isConfirming: StateFlow<Boolean> = _isConfirming.asStateFlow()

    fun dismissPendingAction() = llmRepository.clearPendingAction()

    /** A card belongs to the conversation that produced it: leaving the screen drops it. */
    override fun onCleared() {
        llmRepository.clearPendingAction()
        super.onCleared()
    }

    private suspend fun isPrivacyLockedNow(): Boolean =
        com.pennywiseai.tracker.utils.AmountPrivacy.shouldMaskIncome(
            userPreferencesRepository.isIncomeHiddenByDefault.first()
        )

    fun confirmPendingAction() {
        val action = pendingAction.value ?: return
        // One write per card: the flag disables the buttons, and a racing second
        // tap returns here before it can launch a second write.
        if (!_isConfirming.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                if (isPrivacyLockedNow()) return@launch
                when (action) {
                    is com.pennywiseai.tracker.data.model.PendingChatAction.Delete -> {
                        if (transactionRepository.isTransactionFrozen(action.transaction)) {
                            llmRepository.clearPendingAction()
                            llmRepository.appendAssistantMessage(context.getString(R.string.freeze_period_blocked_delete_msg))
                            return@launch
                        }
                        val t = action.transaction
                        deleteTransactionUseCase(t)
                        llmRepository.completePendingAction(
                            context.getString(R.string.chat_done_deleted, llmRepository.amountLine(t.amount, t.currency, t.transactionType, t.merchantName))
                        )
                    }
                    is com.pennywiseai.tracker.data.model.PendingChatAction.Update -> {
                        if (transactionRepository.isTransactionFrozen(action.transaction)) {
                            llmRepository.clearPendingAction()
                            llmRepository.appendAssistantMessage(context.getString(R.string.freeze_period_blocked_edit_msg))
                            return@launch
                        }
                        action.newCategory?.let { transactionRepository.updateCategory(action.transaction.id, it) }
                        action.newMerchant?.let { m ->
                            val current = transactionRepository.getTransactionById(action.transaction.id) ?: action.transaction
                            transactionRepository.updateTransaction(current.copy(merchantName = m, updatedAt = java.time.LocalDateTime.now()))
                        }
                        val t = action.transaction
                        val line = llmRepository.amountLine(t.amount, t.currency, t.transactionType, action.newMerchant ?: t.merchantName)
                        llmRepository.completePendingAction(
                            context.getString(R.string.chat_done_updated, line + (action.newCategory?.let { " → $it" } ?: ""))
                        )
                    }
                    is com.pennywiseai.tracker.data.model.PendingChatAction.Add -> {
                        val draft = action.draft
                        addTransactionUseCase.execute(
                            amount = draft.amount,
                            merchant = draft.merchant,
                            category = draft.category,
                            type = draft.type,
                            date = draft.date.atTime(java.time.LocalTime.now()),
                            notes = "Added from chat: \"${draft.sourceText}\"",
                            bankName = draft.bankName,
                            accountLast4 = draft.accountLast4,
                            currency = draft.currency
                        )
                        llmRepository.completePendingAction(
                            context.getString(
                                R.string.chat_done_added,
                                llmRepository.amountLine(draft.amount, draft.currency, draft.type, draft.merchant),
                                draft.category
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(error = UiText.Res(R.string.chat_error_apply_failed, listOf(e.message.orEmpty())))
            } finally {
                _isConfirming.value = false
            }
        }
    }

    // The reply being written, so clearing the chat can stop it instead of leaving it behind.
    private var sendJob: kotlinx.coroutines.Job? = null

    fun sendMessage(message: String) {
        // A write in flight must finish first: its outcome is what the model hears next.
        if (message.isBlank() || _uiState.value.isLoading || _isConfirming.value) return
        // A new message supersedes any card still waiting from the last one.
        llmRepository.clearPendingAction()

        sendJob = viewModelScope.launch {
            if (isPrivacyLockedNow()) return@launch
            _uiState.value = _uiState.value.copy(
                isLoading = true,
                error = null
            )
            _currentResponse.value = ""
            
            try {
                // Use streaming for better UX
                llmRepository.sendMessageStream(message)
                    .catch { error ->
                        val errorMessage = sendErrorText(error, R.string.chat_error_generate_failed)
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            error = errorMessage
                        )
                    }
                    .collect { partialResponse ->
                        _currentResponse.value += partialResponse
                    }
                
                _uiState.value = _uiState.value.copy(isLoading = false)
                _currentResponse.value = ""
            } catch (e: Exception) {
                val errorMessage = sendErrorText(e, R.string.chat_error_send_failed)
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = errorMessage
                )
                _currentResponse.value = ""
            }
        }
    }
    
    fun clearChat() {
        if (_isConfirming.value) return
        sendJob?.cancel()
        llmRepository.clearPendingAction()
        viewModelScope.launch {
            llmRepository.deleteAllMessages()
            _uiState.value = _uiState.value.copy(
                error = null
            )
            // Reload context message after clearing chat
            loadContextMessage()
        }
    }
    
    // The checks match LlmRepository's own (untranslated) exception messages.
    private fun sendErrorText(error: Throwable, @androidx.annotation.StringRes fallback: Int): UiText? = when {
        error is kotlinx.coroutines.CancellationException -> null
        LlmRepository.MESSAGE_TOO_LONG in error.message.orEmpty() -> UiText.Res(R.string.chat_error_message_too_long)
        LlmRepository.INTEGRITY_FAILED in error.message.orEmpty() -> UiText.Res(R.string.chat_error_integrity_failed)
        error.message?.contains("memory is full") == true -> UiText.Res(R.string.chat_error_memory_full)
        error.message?.contains("downloading") == true -> UiText.Res(R.string.chat_error_model_downloading)
        error.message?.contains("not downloaded") == true -> UiText.Res(R.string.chat_error_model_not_downloaded)
        fallback == R.string.chat_error_generate_failed && !canRunAiModel() ->
            // A model reply on a 32-bit install: the reason, and the way to get the storage
            // back. Quick actions don't use the model and keep their own message.
            UiText.Res(R.string.chat_error_model_unsupported)
        else -> error.message?.let { UiText.Plain(it) } ?: UiText.Res(fallback)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    fun startModelDownload() = modelDownloader.start()

    fun checkAndResumeDownload() {
        viewModelScope.launch {
            modelRepository.syncSelectedModel()
            if (modelDownloader.isRunning ||
                modelDownloader.adoptLegacyDownload() ||
                modelDownloader.resumeIfInterrupted()
            ) return@launch
            // No download to resume → resolve the model state, re-verifying a
            // present-but-unverified file before it is shown as READY.
            modelRepository.refreshAllModelStates()
        }
    }

    fun cancelDownload() = modelDownloader.cancel()

    private companion object {
        const val BYTES_PER_MB = 1024L * 1024L
    }
}

data class ChatUiState(
    val isLoading: Boolean = false,
    val error: UiText? = null
)

data class ChatModelOption(
    val spec: Constants.AiModelSpec,
    val isReady: Boolean,
    val isDownloading: Boolean
)

data class ChatStats(
    val messageCount: Int = 0,
    val totalCharacters: Int = 0,
    val estimatedTokens: Int = 0,
    val systemPromptTokens: Int = 0,
    val maxTokens: Int = TokenUtils.CHAT_TOKEN_BUDGET,
    val contextUsagePercent: Int = 0
)