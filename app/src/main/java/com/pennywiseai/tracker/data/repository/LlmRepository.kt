package com.pennywiseai.tracker.data.repository

import android.content.Context
import android.util.Log
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.dao.ChatDao
import com.pennywiseai.tracker.data.database.entity.ChatMessage
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.model.ChatContext
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.domain.service.LlmService
import com.pennywiseai.shared.domain.mapping.SharedCategoryMapping
import com.pennywiseai.tracker.data.model.ChatMessageFacts
import com.pennywiseai.tracker.data.model.TransactionDraft
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.model.TransactionFinder
import com.pennywiseai.tracker.data.model.PendingChatAction
import com.pennywiseai.tracker.data.service.PennyWiseTools
import com.pennywiseai.tracker.domain.service.LlmEvent
import com.pennywiseai.tracker.domain.service.TOOL_CALL_PARSE_FAILURE
import com.pennywiseai.tracker.domain.service.isContextFull
import com.pennywiseai.tracker.data.demo.DemoDataStore
import com.pennywiseai.tracker.data.demo.DemoModeManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.TokenUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import java.math.BigDecimal
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LlmRepository @Inject constructor(
    @ApplicationContext private val context: Context,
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

    // What became of the last card. The live conversation can't see the app's own
    // writes, so the model hears this in front of the next message; never shown or saved.
    // No amount or merchant in it: told "Added ₹90 at Tea Stall", Qwen2.5 records that again.
    private var cardOutcome: String? = null

    // One build of the live conversation at a time: the warm-up on open and a send can race.
    private val conversationLock = Mutex()

    // Saved messages a long chat dropped from the model's window, oldest first; the screen keeps
    // showing them. Guarded by conversationLock.
    private val droppedIds = mutableSetOf<String>()

    // Saved messages replayed into the live conversation. A message saved before the warm-up
    // read the chat would otherwise reach the model twice.
    private var replayedIds = emptySet<String>()

    private val _contextTokens = MutableStateFlow(0)
    /** Tokens the model's window holds, measured by LiteRT-LM (developer stats). */
    val contextTokens: StateFlow<Int> = _contextTokens.asStateFlow()

    /** Adds an assistant line to the history (e.g. "Added ₹120 at Starbucks"). */
    suspend fun appendAssistantMessage(text: String) {
        insertChatMessage(ChatMessage(message = text, isUser = false))
    }

    /** The card was cancelled, left or superseded: nothing changed, and the model hears that. */
    fun clearPendingAction() {
        if (_pendingAction.value != null) cardOutcome = "The user cancelled the last card. Nothing was changed."
        _pendingAction.value = null
    }

    /** The user's tap went through: [line] (e.g. "Added ₹120 at Starbucks") joins the chat. */
    suspend fun completePendingAction(line: String) {
        _pendingAction.value = null
        cardOutcome = "The user confirmed the last card. It is saved."
        insertChatMessage(ChatMessage(message = line, isUser = false))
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

        ensureConversation(pending = userChatMessage, incoming = userMessage)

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

        val prompt = cardOutcome?.let { "($it)\n$userMessage" } ?: userMessage

        // Ensure engine is initialized and conversation is active, with room for this turn
        ensureConversation(pending = userChatMessage, incoming = prompt)
        cardOutcome = null

        Log.d(TAG, "=== SENDING TO LLM ===")

        // Stream response — LiteRT-LM conversation manages history internally.
        // Tool calls are handed to us (never auto-run, #170): a lookup is
        // answered from the DB, a proposed transaction becomes a confirm card.
        val responseBuilder = StringBuilder()
        val toolCalls = mutableListOf<LlmEvent.ToolCall>()

        var unreadableToolCall = false
        var retried = false
        while (true) try {
            llmService.sendMessageEvents(prompt)
                .catch { e ->
                    if (e.message?.contains(TOOL_CALL_PARSE_FAILURE, ignoreCase = true) != true) throw e
                    Log.w(TAG, "The model wrote a tool call that doesn't parse")
                    unreadableToolCall = true
                }
                .collect { event ->
                    when (event) {
                        is LlmEvent.Text -> {
                            // The model can open with bare newlines before a tool call: no empty lines on top.
                            val text = if (responseBuilder.isEmpty()) event.delta.trimStart() else event.delta
                            if (text.isNotEmpty()) { responseBuilder.append(text); emit(text) }
                        }
                        is LlmEvent.ToolCall -> toolCalls.add(event)
                    }
                }
            break
        } catch (e: Exception) {
            // The history plus this message overflowed the model's window before it said
            // anything: drop the older half of what it sees, once, and ask again.
            if (retried || e is CancellationException || !e.isContextFull() ||
                responseBuilder.isNotEmpty() || toolCalls.isNotEmpty()
            ) throw e
            retried = true
            Log.w(TAG, "Context window full; retrying with the older turns dropped")
            ensureConversation(pending = userChatMessage, incoming = prompt, shrink = true)
        }
        suspend fun addLine(line: String) {
            if (responseBuilder.isNotEmpty() && !responseBuilder.endsWith("\n")) { responseBuilder.append("\n"); emit("\n") }
            responseBuilder.append(line); emit(line)
        }
        // One card at a time for now: a second proposal would replace the first unseen.
        var skippedCards = 0
        for (call in toolCalls) {
            if (call.name in CARD_TOOLS && _pendingAction.value != null) { skippedCards++; continue }
            handleToolCall(call, userMessage)?.let { addLine(it) }
        }
        if (skippedCards > 0) addLine(context.getString(R.string.chat_reply_one_card_at_a_time))
        if (unreadableToolCall) {
            // Its state after a failed turn is unknown; the next message rebuilds it from the saved chat.
            llmService.closeConversation()
        }
        // A small model sometimes narrates a change instead of calling the tool.
        // Nothing happened — say so, or the user walks away believing it did.
        if (toolCalls.isEmpty() && CLAIMS_A_CHANGE.containsMatchIn(responseBuilder)) {
            addLine(context.getString(R.string.chat_reply_nothing_changed))
        }
        // Last, so the check above doesn't take this line's "Nothing was changed" for a claim.
        // Also when the model said nothing at all, rather than leaving an empty bubble.
        if (unreadableToolCall || responseBuilder.isBlank()) addLine(context.getString(R.string.chat_reply_unreadable))

        llmService.tokenCount()?.let { _contextTokens.value = it }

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

    /** Loads the model and prefills the chat when the screen opens, while the user is still typing. */
    suspend fun warmUp() {
        if (modelRepository.modelState.first() != ModelState.READY) return
        ensureConversation(pending = null, incoming = "")
    }

    /**
     * A live conversation with room for [incoming] and its reply, built from the saved chat if
     * needed. [pending] is the message about to be sent: saved already, so kept out of the
     * replayed history. When the chat outgrows the model's window, its oldest turns leave the
     * window (not the screen) instead of the chat refusing to go on.
     */
    private suspend fun ensureConversation(
        pending: ChatMessage?,
        incoming: String,
        shrink: Boolean = false
    ) = conversationLock.withLock {
        modelRepository.syncSelectedModel()
        val selectedModel = modelRepository.getSelectedModel()
        val modelFile = modelRepository.getModelFile(selectedModel)

        // Initialize engine if needed (or switch engine if the active model changed).
        if (!llmService.isInitializedFor(modelFile.absolutePath)) {
            if (!modelRepository.isModelDownloaded(selectedModel)) {
                throw Exception("Model not downloaded. Please download from Settings.")
            }

            val t0 = System.nanoTime()
            if (!modelRepository.verifyModelIntegrity(selectedModel)) {
                modelRepository.deleteModel(selectedModel)
                throw Exception(INTEGRITY_FAILED)
            }
            val t1 = System.nanoTime()

            val initResult = llmService.initialize(
                modelPath = modelFile.absolutePath,
                useQwenTemplate = selectedModel.useQwenTemplate,
                disableThinking = selectedModel.disableThinking
            )
            if (initResult.isFailure) {
                throw initResult.exceptionOrNull() ?: Exception("Failed to initialize LLM")
            }
            Log.i(TIMING, "hash=${ms(t0, t1)}ms engine=${ms(t1)}ms")
        }

        var outgrown = shrink
        if (llmService.hasActiveConversation()) {
            val replayed = pending != null && pending.id in replayedIds
            val used = llmService.tokenCount()
            if (!replayed && used != null && TokenUtils.fitsWindow(used, incoming)) {
                _contextTokens.value = used
                return@withLock
            }
            outgrown = !replayed && used != null
            llmService.closeConversation()
        }

        // Always fresh: the row saved when the chat began carries that day's date and figures.
        val systemPrompt = buildSystemPrompt(aiContextRepository.getChatContext())
        val saved = getAllMessagesForContext().filter { !it.isSystemPrompt }
        // A trailing message that got no reply isn't replayed: it's usually the one being sent,
        // saved while the warm-up loaded the model, and replaying it would mean building twice.
        var history = saved.filter { it.id != pending?.id && it.id !in droppedIds }.dropLastWhile { it.isUser }
        // Dropped only once a conversation takes the message: a message too long for any window
        // must not cost the model the rest of the chat.
        val dropping = mutableSetOf<String>()
        fun halve() = dropOlderHalf(history).also { kept -> dropping += (history - kept.toSet()).map { it.id } }
        // The live conversation was this history and no longer fits: rebuilt whole, it wouldn't either.
        if (outgrown) history = halve()
        while (true) {
            val t0 = System.nanoTime()
            val result = llmService.createConversation(systemPrompt, history.map { it.message to it.isUser }, withTools = true)
            val failure = result.exceptionOrNull()
            // The preface is prefilled on creation, so a history longer than the window fails here.
            if (failure != null && !failure.isContextFull()) throw failure
            val used = if (failure == null) llmService.tokenCount() ?: 0 else -1
            Log.i(TIMING, "conversation=${ms(t0)}ms history=${history.size} tokens=$used")
            if (failure == null && TokenUtils.fitsWindow(used, incoming)) {
                droppedIds += dropping
                replayedIds = history.mapTo(mutableSetOf()) { it.id }
                _contextTokens.value = used
                return@withLock
            }
            // The system prompt and tools alone leave no room for this message. The next one
            // rebuilds the window as it was, without this one, which the model never saw.
            if (history.isEmpty()) {
                llmService.closeConversation()
                pending?.let { droppedIds += it.id }
                throw Exception(MESSAGE_TOO_LONG)
            }
            history = halve()
        }
    }

    // Under conversationLock: a warm-up mid-build would otherwise replay the cleared chat.
    suspend fun deleteAllMessages() {
        val asked = System.currentTimeMillis()
        conversationLock.withLock {
            llmService.closeConversation()
            if (demoModeManager?.isDemoActive == true && demoDataStore != null) {
                demoDataStore.clearDemoChatMessages()
            } else {
                chatDao.deleteMessagesBefore(asked)
            }
            cardOutcome = null
            droppedIds.clear()
            replayedIds = emptySet()
            _contextTokens.value = 0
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
        val norm = { x: String -> x.lowercase().replace("&", "and").replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim() }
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
                baseCurrency = userPreferencesRepository.baseCurrency.first(),
                noAccountLabel = context.getString(R.string.chat_account_none),
                ambiguousAccountLabel = context.getString(R.string.chat_account_ambiguous),
                fallbackCategory = { merchant ->
                    com.pennywiseai.tracker.data.mapper.BuiltinCategoryNames.current(SharedCategoryMapping.getCategory(merchant))
                }
            )
            if (draft == null) {
                context.getString(R.string.chat_reply_amount_unclear)
            } else {
                _pendingAction.value = PendingChatAction.Add(draft)
                val line = amountLine(draft.amount, draft.currency, draft.type, draft.merchant)
                context.getString(R.string.chat_reply_add, "$line · ${draft.category} · ${draft.accountLabel} · ${draft.date.format(DAY_MONTH)}")
            }
        }
        PennyWiseTools.DELETE_TRANSACTION, PennyWiseTools.UPDATE_TRANSACTION -> {
            val match = findTransaction(call.arguments, userMessage)
            val target = match?.transaction
            // Say so when the day or amount had to be dropped to find it.
            val closest = if (match?.loosened == true) context.getString(R.string.chat_reply_closest_match) + " " else ""
            if (target == null) {
                context.getString(R.string.chat_reply_not_found)
            } else if (call.name == PennyWiseTools.DELETE_TRANSACTION) {
                _pendingAction.value = PendingChatAction.Delete(target)
                closest + context.getString(R.string.chat_reply_delete, describe(target))
            } else {
                val newCategory = (call.arguments.arg("newCategory") as? String)?.trim()?.takeIf { it.isNotEmpty() }?.let { wanted ->
                    matchCategory(wanted, categoryRepository.getVisibleCategories().first())
                }?.takeIf { it != target.category }
                val newMerchant = (call.arguments.arg("newMerchant") as? String)?.trim()
                    ?.takeIf { it.isNotEmpty() && !it.equals(target.merchantName, ignoreCase = true) }
                if (newCategory == null && newMerchant == null) {
                    context.getString(R.string.chat_reply_update_what)
                } else {
                    _pendingAction.value = PendingChatAction.Update(target, newCategory, newMerchant)
                    closest + context.getString(
                        R.string.chat_reply_update,
                        describe(target),
                        listOfNotNull(
                            newMerchant?.let { context.getString(R.string.chat_action_change_merchant, it) },
                            newCategory?.let { context.getString(R.string.chat_action_change_category, it) }
                        ).joinToString(", ")
                    )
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
            val wanted = (call.arguments["category"] as? String)?.trim().orEmpty()
            // Hidden categories still hold transactions, and a row can name a category that no
            // longer exists: a read-only lookup asks the transactions before saying it's unknown.
            val category = matchCategory(wanted, categoryRepository.getAllCategories().first())
            val currency = userPreferencesRepository.baseCurrency.first()
            val spend = aiContextRepository.getCategorySpending(category ?: wanted)
            when {
                // "Nothing spent" would be a false figure for a category that doesn't exist.
                spend == null && category == null -> context.getString(R.string.chat_reply_unknown_category, wanted)
                spend == null -> context.getString(R.string.chat_reply_nothing_spent, category)
                else -> context.getString(
                    R.string.chat_reply_category_spend,
                    CurrencyFormatter.formatCurrency(spend.amount, currency, maskIfHidden = false),
                    spend.category,
                    spend.transactionCount
                )
            }
        }
        else -> null
    }

    private suspend fun findTransaction(args: Map<String, Any?>, userMessage: String): TransactionFinder.Match? {
        val words = (args["merchant"] as? String).orEmpty()
        val amount = ChatMessageFacts.parseAmount(args["amount"])
        // A day the user stated beats the model's reading of it.
        val dayStated = ChatMessageFacts.statesADay(userMessage)
        val daysAgo = if (dayStated) ChatMessageFacts.daysAgo(userMessage, args.arg("daysAgo"))
            else (args.arg("daysAgo") as? Number)?.toInt()?.takeIf { it >= 0 }
        val now = java.time.LocalDateTime.now()
        val recent = transactionRepository.getTransactionsBetweenDates(now.minusDays(30), now).first()
        return TransactionFinder.findWithFallback(recent, words, amount, daysAgo, dayStated = dayStated)
    }

    /** An existing row is shown in ITS currency, never relabelled with the base one. */
    private fun describe(tx: TransactionEntity): String =
        "${amountLine(tx.amount, tx.currency, tx.transactionType, tx.merchantName)} · ${tx.category} · ${tx.dateTime.format(DAY_MONTH)}"

    /** "₹120 at Starbucks", in the transaction's own currency. Also used for the line after a confirmed card. */
    fun amountLine(amount: BigDecimal, currency: String, type: TransactionType, merchant: String): String = context.getString(
        if (type == TransactionType.INCOME) R.string.chat_line_income else R.string.chat_line_expense,
        CurrencyFormatter.formatCurrency(amount, currency, maskIfHidden = false),
        merchant
    )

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
        Hi! I'm ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}.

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
            You are ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}, a friendly assistant inside an expense tracker. Today is $currentDate.
            This month so far: $monthLine.

            When the user tells you about money they spent, paid, bought or received, call addTransaction. Use EXPENSE unless they clearly received money.
            When the user asks how much they spent on something, call spendingByCategory; when they ask how much they invested, call investmentSummary; for this month's overall totals call monthSummary (the figures below are only a snapshot from when this chat started).
            If the user refers to something already recorded — "the tea from today", "that uber", "change", "should be", "was actually", "delete", "remove" — call updateTransaction or deleteTransaction with the words they used to identify it. Never call addTransaction for those.
            Otherwise answer briefly and helpfully. Never invent transactions or figures, and never say you added, changed or deleted anything yourself — only the tools do that, and the user confirms each one.

            Expense categories: ${promptList(expenseCategories, MAX_EXPENSE_CATEGORY_CHARS)}
            Income categories: ${promptList(incomeCategories, MAX_INCOME_CATEGORY_CHARS)}
            ${if (investmentCategories.isNotEmpty()) "Investment categories: ${promptList(investmentCategories, MAX_INVESTMENT_CATEGORY_CHARS)}\n            " else ""}Accounts: ${promptList(accounts, MAX_ACCOUNT_CHARS).ifEmpty { "none yet" }}

            Plain text only: no markdown, asterisks or backticks.
            If a message mentions several transactions, call addTransaction once for each of them.
            Every amount the user states is its own transaction: never add amounts together and never merge items.
            Leave account empty unless the user names a bank, card or cash in this message.
            """.trimIndent()

        /** The newer half of [history], from a user turn so the model never starts mid-exchange. */
        internal fun dropOlderHalf(history: List<ChatMessage>): List<ChatMessage> =
            history.drop((history.size + 1) / 2).dropWhile { !it.isUser }

        private fun ms(from: Long, to: Long = System.nanoTime()) = (to - from) / 1_000_000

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
        // The model replies in the user's language, so a false claim comes in it too.
        private val CLAIMS_A_CHANGE = Regex(
            "\\b(I(?:'ve| have)?|has been|have been|is now|was) (added|updated|changed|deleted|removed|recorded)\\b" +
                "|أضفت|اضفت|سجلت|حذفت|عدلت|غيرت|تمت? (?:إضافة|اضافة|تسجيل|حذف|تعديل|تغيير)" +
                "|जोड़ दिया|जोड़ दी|हटा दिया|हटा दी|बदल दिया|बदल दी|दर्ज कर",
            RegexOption.IGNORE_CASE
        )
        private val DAY_MONTH = java.time.format.DateTimeFormatter.ofPattern("d MMM")
        private val CARD_TOOLS = setOf(PennyWiseTools.ADD_TRANSACTION, PennyWiseTools.DELETE_TRANSACTION, PennyWiseTools.UPDATE_TRANSACTION)
        internal const val MESSAGE_TOO_LONG = "Message too long for the model"
        internal const val INTEGRITY_FAILED = "AI model failed its integrity check and was removed"
        private const val TAG = "LlmRepository"
        internal const val TIMING = "ChatTiming"
    }
}
