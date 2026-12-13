package com.pennywiseai.tracker.data.repository

import android.util.Log
import com.pennywiseai.tracker.data.database.dao.ChatDao
import com.pennywiseai.tracker.data.database.entity.ChatMessage
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.model.ChatContext
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.domain.service.LlmService
import com.pennywiseai.shared.domain.mapping.SharedCategoryMapping
import com.pennywiseai.tracker.data.model.TransactionDraft
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.model.TransactionFinder
import com.pennywiseai.tracker.data.model.PendingChatAction
import com.pennywiseai.tracker.data.service.PennyWiseTools
import com.pennywiseai.tracker.domain.service.LlmEvent
import com.pennywiseai.tracker.data.demo.DemoDataStore
import com.pennywiseai.tracker.data.demo.DemoModeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.TokenUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LlmRepository @Inject constructor(
    private val llmService: LlmService,
    private val chatDao: ChatDao,
    private val modelRepository: ModelRepository,
    private val aiContextRepository: AiContextRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val categoryRepository: CategoryRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val transactionRepository: TransactionRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val demoModeManager: DemoModeManager? = null,
    private val demoDataStore: DemoDataStore? = null
) {

    init {
        demoModeManager?.let { dmm ->
            CoroutineScope(Dispatchers.Default).launch {
                dmm.isDemoModeActive.collect {
                    llmService.closeConversation()
                }
            }
        }
    }

    private suspend fun insertChatMessage(message: ChatMessage) {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.addDemoChatMessage(message)
        } else {
            chatDao.insertMessage(message)
        }
    }

    private suspend fun getAllMessagesForContext(): List<ChatMessage> {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.demoChatMessages.value
        }
        return chatDao.getAllMessagesForContext()
    }

    // A transaction the model proposed via the add_transaction tool (#170),
    // waiting for the user's confirmation on the chat screen. Never auto-saved.
    private val _pendingAction = MutableStateFlow<PendingChatAction?>(null)
    val pendingAction: StateFlow<PendingChatAction?> = _pendingAction.asStateFlow()

    fun clearPendingAction() { _pendingAction.value = null }

    /** Adds an assistant line to the history (e.g. "Added ₹120 at Starbucks"). */
    suspend fun appendAssistantMessage(text: String) {
        insertChatMessage(ChatMessage(message = text, isUser = false))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getAllMessages(): Flow<List<ChatMessage>> {
        val dmm = demoModeManager ?: return chatDao.getAllMessages()
        val dds = demoDataStore ?: return chatDao.getAllMessages()
        return dmm.isDemoModeActive.flatMapLatest { isDemo ->
            if (isDemo) {
                dds.demoChatMessages.map { list -> list.filter { !it.isSystemPrompt } }
            } else {
                chatDao.getAllMessages()
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun getAllMessagesIncludingSystem(): Flow<List<ChatMessage>> {
        val dmm = demoModeManager ?: return chatDao.getAllMessagesIncludingSystem()
        val dds = demoDataStore ?: return chatDao.getAllMessagesIncludingSystem()
        return dmm.isDemoModeActive.flatMapLatest { isDemo ->
            if (isDemo) {
                dds.demoChatMessages
            } else {
                chatDao.getAllMessagesIncludingSystem()
            }
        }
    }

    suspend fun sendMessage(userMessage: String): Result<String> {
        val userChatMessage = ChatMessage(
            message = userMessage,
            isUser = true
        )
        insertChatMessage(userChatMessage)

        ensureConversation(pending = userChatMessage)

        // Use synchronous collection for non-streaming path
        val responseBuilder = StringBuilder()
        try {
            llmService.sendMessage(userMessage).collect { partial ->
                responseBuilder.append(partial)
            }
        } catch (e: Exception) {
            return Result.failure(e)
        }

        val response = responseBuilder.toString()
        val aiChatMessage = ChatMessage(
            message = response,
            isUser = false
        )
        insertChatMessage(aiChatMessage)

        return Result.success(response)
    }

    fun sendMessageStream(userMessage: String): Flow<String> = flow {
        val existingMessages = getAllMessagesForContext()
        val isNewChat = existingMessages.isEmpty()

        // If new chat, add system prompt first. Always rebuilt: a cached one
        // carries a stale date, figures and lists — and, when oversized, used to
        // block every new chat until something refreshed the cache (#959).
        if (isNewChat) {
            val systemPrompt = buildSystemPrompt(aiContextRepository.getChatContext())
            userPreferencesRepository.updateSystemPrompt(systemPrompt)

            val systemMessage = ChatMessage(
                message = systemPrompt,
                isUser = false,
                isSystemPrompt = true
            )
            insertChatMessage(systemMessage)
            Log.d(TAG, "System prompt added to new chat")
        }

        // Estimate tokens from all messages
        val currentMessages = getAllMessagesForContext()
        if (!TokenUtils.fitsChatBudget(currentMessages.map { it.message }, userMessage)) {
            throw Exception("Chat memory is full. Please clear the chat to continue.")
        }

        // Save user message
        val userChatMessage = ChatMessage(
            message = userMessage,
            isUser = true
        )
        Log.d(TAG, "Saving user message (${userMessage.length} chars)")
        insertChatMessage(userChatMessage)

        // Check if model is downloading
        val currentModelState = modelRepository.modelState.first()
        if (currentModelState == ModelState.DOWNLOADING) {
            throw Exception("Model is currently downloading. Please wait for download to complete.")
        }

        // Ensure engine is initialized and conversation is active
        ensureConversation(pending = userChatMessage)

        Log.d(TAG, "=== SENDING TO LLM ===")
        Log.d(TAG, "Total messages in context: ${currentMessages.size}")

        // Stream response — LiteRT-LM conversation manages history internally.
        // Tool calls are handed to us (never auto-run, #170): a lookup is
        // answered from the DB, a proposed transaction becomes a confirm card.
        val responseBuilder = StringBuilder()
        val toolCalls = mutableListOf<LlmEvent.ToolCall>()

        llmService.sendMessageEvents(userMessage)
            .collect { event ->
                when (event) {
                    is LlmEvent.Text -> { responseBuilder.append(event.delta); emit(event.delta) }
                    is LlmEvent.ToolCall -> toolCalls.add(event)
                }
            }
        for (call in toolCalls) {
            val line = handleToolCall(call, userMessage) ?: continue
            if (responseBuilder.isNotEmpty()) { responseBuilder.append("\n"); emit("\n") }
            responseBuilder.append(line); emit(line)
        }
        // A small model sometimes narrates a change instead of calling the tool.
        // Nothing happened — say so, or the user walks away believing it did.
        if (toolCalls.isEmpty() && CLAIMS_A_CHANGE.containsMatchIn(responseBuilder)) {
            val note = "\n(Nothing was changed — I can only add, update or delete through a confirmation card. Try: \"change the tea to Groceries\" or \"delete the tea from today\".)"
            responseBuilder.append(note); emit(note)
        }

        // Save the complete AI response
        val finalResponse = responseBuilder.toString()
        Log.d(TAG, "Saving AI response (${finalResponse.length} chars)")
        val aiMessage = ChatMessage(
            message = finalResponse,
            isUser = false
        )
        insertChatMessage(aiMessage)
        Log.d(TAG, "AI response saved")
    }

    /** [pending] is the message about to be sent: saved already, so kept out of the replayed history. */
    private suspend fun ensureConversation(pending: ChatMessage) {
        modelRepository.syncSelectedModel()
        val selectedModel = modelRepository.getSelectedModel()
        val modelFile = modelRepository.getModelFile(selectedModel)

        // Initialize engine if needed (or switch engine if the active model changed).
        if (!llmService.isInitializedFor(modelFile.absolutePath)) {
            if (!modelRepository.isModelDownloaded(selectedModel)) {
                throw Exception("Model not downloaded. Please download from Settings.")
            }

            val initResult = llmService.initialize(
                modelPath = modelFile.absolutePath,
                useQwenTemplate = selectedModel.useQwenTemplate,
                disableThinking = selectedModel.disableThinking
            )
            if (initResult.isFailure) {
                throw initResult.exceptionOrNull() ?: Exception("Failed to initialize LLM")
            }
        }

        // Create conversation if needed, replaying history from Room DB
        if (!llmService.hasActiveConversation()) {
            val allMessages = getAllMessagesForContext()

            // Extract system prompt
            val systemPrompt = allMessages
                .firstOrNull { it.isSystemPrompt }
                ?.message ?: run {
                    val chatContext = aiContextRepository.getChatContext()
                    buildSystemPrompt(chatContext)
                }

            // Build history (excluding system prompt, and the message being sent —
            // replaying it too would put it in front of the model twice)
            val history = allMessages
                .filter { !it.isSystemPrompt && it.id != pending.id }
                .map { it.message to it.isUser }

            val result = llmService.createConversation(systemPrompt, history, withTools = true)
            if (result.isFailure) {
                throw result.exceptionOrNull() ?: Exception("Failed to create conversation")
            }
            Log.d(TAG, "Conversation created with ${history.size} history messages")
        }
    }

    suspend fun deleteAllMessages() {
        llmService.closeConversation()
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.clearDemoChatMessages()
        } else {
            chatDao.deleteAllMessages()
        }
    }

    suspend fun deleteOldMessages(beforeTimestamp: Long) {
        // Conversation needs to be recreated after history changes
        llmService.closeConversation()
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            demoDataStore.clearDemoChatMessages()
        } else {
            chatDao.deleteMessagesBefore(beforeTimestamp)
        }
    }

    suspend fun getMessageCount(): Int {
        if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
            return demoDataStore.demoChatMessages.value.size
        }
        return chatDao.getMessageCount()
    }

    /**
     * Resolves one tool call into a line for the chat. Returns null when there's
     * nothing to say (the transaction card carries its own text).
     */
    private suspend fun handleToolCall(call: LlmEvent.ToolCall, userMessage: String): String? {
        if (com.pennywiseai.tracker.BuildConfig.DEBUG) Log.d(TAG, "tool call ${call.name} ${call.arguments.keys}")
        return handleToolCallInner(call, userMessage)
    }

    /** LiteRT-LM snake_cases parameter names (daysAgo → days_ago); accept either. */
    private fun Map<String, Any?>.arg(camel: String): Any? =
        this[camel] ?: this[camel.replace(Regex("([A-Z])")) { "_" + it.value.lowercase() }]

    /** Category the user named, tolerant of "Food", "food and dining", "FOOD & DINING". */
    private fun matchCategory(wanted: String, categories: List<com.pennywiseai.tracker.data.database.entity.CategoryEntity>): String? {
        val norm = { x: String -> x.lowercase().replace("&", "and").replace(Regex("[^a-z0-9]+"), " ").trim() }
        val w = norm(wanted); if (w.isEmpty()) return null
        return categories.firstOrNull { norm(it.name) == w }?.name
            ?: categories.firstOrNull { norm(it.name).startsWith(w) || w.startsWith(norm(it.name)) }?.name
            ?: categories.firstOrNull { norm(it.name).split(" ").first() == w.split(" ").first() }?.name
    }

    private suspend fun handleToolCallInner(call: LlmEvent.ToolCall, userMessage: String): String? = when (call.name) {
        PennyWiseTools.ADD_TRANSACTION -> {
            val draft = TransactionDraft.fromToolArgs(
                args = call.arguments,
                sourceText = userMessage,
                categories = categoryRepository.getVisibleCategories().first(),
                accounts = accountBalanceRepository.getAllLatestBalancesOnce(),
                fallbackCategory = { merchant ->
                    com.pennywiseai.tracker.data.mapper.BuiltinCategoryNames.current(SharedCategoryMapping.getCategory(merchant))
                }
            )
            if (draft == null) {
                "I couldn't work out the amount. Try something like \"coffee 120 at Starbucks\"."
            } else {
                _pendingAction.value = PendingChatAction.Add(draft)
                val currency = userPreferencesRepository.baseCurrency.first()
                "Here's what I'll add — confirm below:\n${CurrencyFormatter.formatCurrency(draft.amount, currency, maskIfHidden = false)} " +
                    "${if (draft.type == TransactionType.INCOME) "from" else "at"} ${draft.merchant} · ${draft.category} · ${draft.accountLabel}"
            }
        }
        PennyWiseTools.DELETE_TRANSACTION, PennyWiseTools.UPDATE_TRANSACTION -> {
            val match = findTransaction(call.arguments)
            val target = match?.transaction
            // Say so when the day or amount had to be dropped to find it.
            val closest = if (match?.loosened == true) "I couldn't find an exact match — this is the closest one. " else ""
            if (target == null) {
                "I couldn't find a matching transaction in the last 30 days. Try the merchant name and amount."
            } else if (call.name == PennyWiseTools.DELETE_TRANSACTION) {
                _pendingAction.value = PendingChatAction.Delete(target)
                "${closest}Delete this one? Confirm below:\n${describe(target)}"
            } else {
                val newCategory = (call.arguments.arg("newCategory") as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { wanted ->
                    matchCategory(wanted, categoryRepository.getVisibleCategories().first())
                }?.takeIf { it != target.category }
                val newMerchant = (call.arguments.arg("newMerchant") as? String)?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals(target.merchantName, ignoreCase = true) }
                if (newCategory == null && newMerchant == null) {
                    "What should I change it to? Say a category from your list or a new merchant name."
                } else {
                    _pendingAction.value = PendingChatAction.Update(target, newCategory, newMerchant)
                    "${closest}Update this one? Confirm below:\n${describe(target)} → " +
                        listOfNotNull(newMerchant?.let { "merchant $it" }, newCategory?.let { "category $it" }).joinToString(", ")
                }
            }
        }
        PennyWiseTools.MONTH_SUMMARY -> {
            val m = aiContextRepository.getChatContext().monthSummary
            val currency = userPreferencesRepository.baseCurrency.first()
            val creditPart = if (!m.countCreditCardAsExpense && m.totalCredit > BigDecimal.ZERO) {
                ", ${CurrencyFormatter.formatCurrency(m.totalCredit, currency, maskIfHidden = false)} credit"
            } else ""
            val investPart = if (m.totalInvestment > BigDecimal.ZERO) ", ${CurrencyFormatter.formatCurrency(m.totalInvestment, currency, maskIfHidden = false)} invested" else ""
            "This month: ${CurrencyFormatter.formatCurrency(m.totalExpense, currency, maskIfHidden = false)} spent$creditPart, " +
                "${CurrencyFormatter.formatCurrency(m.totalIncome, currency, maskIfHidden = false)} received$investPart, ${m.transactionCount} transactions."
        }
        PennyWiseTools.INVESTMENT_SUMMARY -> {
            val m = aiContextRepository.getChatContext().monthSummary
            val currency = userPreferencesRepository.baseCurrency.first()
            "This month: ${CurrencyFormatter.formatCurrency(m.totalInvestment, currency, maskIfHidden = false)} invested."
        }
        PennyWiseTools.SPENDING_BY_CATEGORY -> {
            val category = (call.arguments["category"] as? String)?.trim().orEmpty()
            val currency = userPreferencesRepository.baseCurrency.first()
            val spend = aiContextRepository.getCategorySpending(category)
            if (spend == null) "Nothing spent on $category this month."
            else "${CurrencyFormatter.formatCurrency(spend.amount, currency, maskIfHidden = false)} on ${spend.category} this month across ${spend.transactionCount} transactions."
        }
        else -> null
    }

    private suspend fun findTransaction(args: Map<String, Any?>): TransactionFinder.Match? {
        val words = (args["merchant"] as? String).orEmpty()
        val amount = (args["amount"] as? Number)?.toDouble()?.takeIf { it > 0 }?.let { BigDecimal.valueOf(it) }
        val daysAgo = (args.arg("daysAgo") as? Number)?.toInt()?.takeIf { it >= 0 }
        val now = java.time.LocalDateTime.now()
        val recent = transactionRepository.getTransactionsBetweenDates(now.minusDays(30), now).first()
        return TransactionFinder.findWithFallback(recent, words, amount, daysAgo)
    }

    /** An existing row is shown in ITS currency, never relabelled with the base one. */
    private fun describe(tx: TransactionEntity): String =
        "${CurrencyFormatter.formatCurrency(tx.amount, tx.currency, maskIfHidden = false)} ${if (tx.transactionType == TransactionType.INCOME) "from" else "at"} ${tx.merchantName} · ${tx.category} · " +
            tx.dateTime.format(java.time.format.DateTimeFormatter.ofPattern("d MMM"))

    /**
     * Thin system prompt (#170): who the assistant is, the month at a glance,
     * the user's categories and accounts, and how to use the tools. The old
     * prompt embedded recent transactions, which a 1.5B model tends to parrot
     * back into tool arguments.
     */
    private suspend fun buildSystemPrompt(context: ChatContext): String {
        val monthSummary = context.monthSummary
        val currency = userPreferencesRepository.baseCurrency.first()
        val categories = categoryRepository.getVisibleCategories().first()
        val ignored = ignoredAccountsStore.keys()
        val accounts = accountBalanceRepository.getAllLatestBalancesOnce()
            .filter { IgnoredAccountsStore.keyFor(it.bankName, it.accountLast4) !in ignored }
            .map { it.alias ?: "${it.bankName} ${it.accountLast4}" }
        val investmentCategories = categories.filter { it.isInvestment }.map { it.name }
        val creditPart = if (!monthSummary.countCreditCardAsExpense && monthSummary.totalCredit > BigDecimal.ZERO) {
            ", ${CurrencyFormatter.formatCurrency(monthSummary.totalCredit, currency, maskIfHidden = false)} credit"
        } else ""
        val investPart = if (monthSummary.totalInvestment > BigDecimal.ZERO) ", ${CurrencyFormatter.formatCurrency(monthSummary.totalInvestment, currency, maskIfHidden = false)} invested" else ""
        return composeSystemPrompt(
            currentDate = context.currentDate.toString(),
            monthLine = "${CurrencyFormatter.formatCurrency(monthSummary.totalExpense, currency, maskIfHidden = false)} spent$creditPart, " +
                "${CurrencyFormatter.formatCurrency(monthSummary.totalIncome, currency, maskIfHidden = false)} income$investPart, ${monthSummary.transactionCount} transactions",
            expenseCategories = categories.filter { !it.isIncome && !it.isInvestment }.map { it.name },
            incomeCategories = categories.filter { it.isIncome && !it.isInvestment }.map { it.name },
            accounts = accounts,
            investmentCategories = investmentCategories
        )
    }

    suspend fun updateSystemPrompt() {
        val chatContext = aiContextRepository.getChatContext()
        val newPrompt = buildSystemPrompt(chatContext)
        userPreferencesRepository.updateSystemPrompt(newPrompt)
        // Close conversation so it gets recreated with updated prompt
        llmService.closeConversation()
        Log.d(TAG, "System prompt updated with latest financial data")
    }

    suspend fun getFormattedContextForDisplay(): String {
        return """
        Hi! I'm PennyWise AI.

        I can help you record, organize, and query your transactions on-device:

        • Add: "Spent 250 on groceries at Walmart from Chase" or "Got 45000 salary into HDFC"
        • Check totals: "How much did I spend this month?" or "How much on Dining this month?"
        • Investments: "How much did I invest this month?"
        • Edit & Delete: "Change the Walmart from today to Groceries" or "Delete the coffee from today"
        """.trimIndent()
    }

    companion object {
        /**
         * The system prompt from already-gathered data. Each list is capped so the
         * prompt stays a bounded slice of [TokenUtils.CHAT_TOKEN_BUDGET] however
         * many categories or accounts the user has — a fresh chat must always fit
         * (#959). The tools still match any category or account the user names.
         */
        internal fun composeSystemPrompt(
            currentDate: String,
            monthLine: String,
            expenseCategories: List<String>,
            incomeCategories: List<String>,
            accounts: List<String>,
            investmentCategories: List<String> = emptyList()
        ): String = """
            You are PennyWise AI, a friendly assistant inside an expense tracker. Today is $currentDate.
            This month so far: $monthLine.

            When the user tells you about money they spent, paid, bought or received, call addTransaction. Use EXPENSE unless they clearly received money.
            When the user asks how much they spent on something, call spendingByCategory; when they ask how much they invested, call investmentSummary; for this month's overall totals call monthSummary (the figures below are only a snapshot from when this chat started).
            If the user refers to something already recorded — "the tea from today", "that uber", "change", "should be", "was actually", "delete", "remove" — call updateTransaction or deleteTransaction with the words they used to identify it. Never call addTransaction for those.
            Otherwise answer briefly and helpfully. Never invent transactions or figures, and never say you added, changed or deleted anything yourself — only the tools do that, and the user confirms each one.

            Expense categories: ${promptList(expenseCategories, MAX_EXPENSE_CATEGORY_CHARS)}
            Income categories: ${promptList(incomeCategories, MAX_INCOME_CATEGORY_CHARS)}
            ${if (investmentCategories.isNotEmpty()) "Investment categories: ${promptList(investmentCategories, MAX_INVESTMENT_CATEGORY_CHARS)}\n            " else ""}Accounts: ${promptList(accounts, MAX_ACCOUNT_CHARS).ifEmpty { "none yet" }}

            Plain text only: no markdown, asterisks or backticks.
            """.trimIndent()

        /** Names joined in order until [maxChars]; the rest are counted, not listed. */
        internal fun promptList(names: List<String>, maxChars: Int): String {
            var used = 0
            val shown = names.takeWhile { used += it.length + 2; used <= maxChars }
            val more = names.size - shown.size
            return (shown + listOfNotNull(if (more > 0) "and $more more" else null)).joinToString(", ")
        }

        // ~2,000 chars (~500 tokens) of lists at most; default categories fit with room to spare.
        private const val MAX_EXPENSE_CATEGORY_CHARS = 1200
        private const val MAX_INCOME_CATEGORY_CHARS = 400
        private const val MAX_INVESTMENT_CATEGORY_CHARS = 400
        private const val MAX_ACCOUNT_CHARS = 500
        private val CLAIMS_A_CHANGE = Regex("\\b(I(?:'ve| have)?|has been|have been|is now|was) (added|updated|changed|deleted|removed|recorded)\\b", RegexOption.IGNORE_CASE)
        private const val TAG = "LlmRepository"
    }
}
