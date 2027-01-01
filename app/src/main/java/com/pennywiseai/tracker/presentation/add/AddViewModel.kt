package com.pennywiseai.tracker.presentation.add

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.parser.core.GenericTransactionExtractor
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.DefaultDispatcher
import com.pennywiseai.tracker.data.backup.backupJson
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.BuiltinCategoryNames
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.MerchantSuggestion
import com.pennywiseai.tracker.data.database.rules.MerchantSuggestions
import com.pennywiseai.tracker.data.database.rules.isPairedTransferLeg
import com.pennywiseai.tracker.data.database.rules.ledgerType
import com.pennywiseai.tracker.data.email.BankEmailSenders
import com.pennywiseai.tracker.data.events.MascotMoments
import com.pennywiseai.tracker.data.ledger.resolvedCurrency
import com.pennywiseai.tracker.data.preferences.AccountOrderStore
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.preferences.LearnedSendersStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.receipt.ReceiptExtractor
import com.pennywiseai.tracker.data.receipt.ReceiptManager
import com.pennywiseai.tracker.data.receipt.ReceiptTextRecognizer
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.AddForPick
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.UnrecognizedSmsRepository
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.domain.usecase.AddSubscriptionUseCase
import com.pennywiseai.tracker.domain.usecase.AddTransactionUseCase
import com.pennywiseai.tracker.presentation.subscriptions.billTrackedMoment
import com.pennywiseai.tracker.presentation.transactions.normalizeReference
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.ui.components.pickerDefault
import com.pennywiseai.tracker.utils.Money
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Contextual
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.inject.Inject

@HiltViewModel
class AddViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val addTransactionUseCase: AddTransactionUseCase,
    private val addSubscriptionUseCase: AddSubscriptionUseCase,
    private val categoryRepository: CategoryRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val budgetGroupRepository: BudgetGroupRepository,
    private val userPreferencesRepository: CurrencyPreferences,
    private val transactionRepository: TransactionRepository,
    private val merchantMappingRepository: MerchantMappingRepository,
    private val tagRepository: TagRepository,
    private val transactionGroupRepository: TransactionGroupRepository,
    private val receiptManager: ReceiptManager,
    private val receiptTextRecognizer: ReceiptTextRecognizer,
    private val unrecognizedSmsRepository: UnrecognizedSmsRepository,
    private val learnedSendersStore: LearnedSendersStore,
    private val profilePreferences: UserPreferencesRepository,
    private val mascotMoments: MascotMoments,
    private val ruleRepository: RuleRepository,
    private val ruleEngine: RuleEngine,
    private val currencyConversion: CurrencyConversionService,
    private val savedStateHandle: SavedStateHandle,
    // Reads the receipt's text off the main thread.
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {

    /** All known tag names for autocomplete in the add form. */
    val allTagNames: StateFlow<List<String>> = tagRepository.observeAllTagNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Every account in the currency it really holds: an SMS account at a non-INR bank can still
    // store the INR default. Resolved here, so the forms can compare and save plain [currency].
    private val accountsInOwnCurrency = accountBalanceRepository.getAllLatestBalances()
        .map { all -> all.map { it.copy(currency = it.resolvedCurrency) } }

    val groups: StateFlow<List<TransactionGroupEntity>> = transactionGroupRepository.getAllGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // When launched via "Duplicate", this holds the id of the source transaction
    // whose values should pre-fill the form. Null for a fresh add.
    private val sourceTransactionId: Long? = savedStateHandle.get<Long>("sourceTransactionId")

    // Text shared into the app ("Share to PennyWise"): pre-fills the amount when
    // one is clear and keeps the full text as the note.
    private val sharedText: String? = savedStateHandle.get<String>("sharedText")

    // The quick add sheet's "More details": what was typed there, account included.
    private val draftAmount: String? = savedStateHandle.get<String>("amount")
    private val draftMerchant: String? = savedStateHandle.get<String>("merchant")
    private val draftCategory: String? = savedStateHandle.get<String>("category")
    private val draftBankName: String? = savedStateHandle.get<String>("bankName")
    private val draftAccountLast4: String? = savedStateHandle.get<String>("accountLast4")

    private val draftToBankName: String? = savedStateHandle.get<String>("toBankName")
    private val draftToAccountLast4: String? = savedStateHandle.get<String>("toAccountLast4")

    // A suggestion from Unrecognized SMS (#994); its SMS row is hidden once saved.
    private val draftCurrency: String? = savedStateHandle.get<String>("currency")
    private val draftType: TransactionType? = savedStateHandle.get<String>("type")
        ?.let { name -> TransactionType.entries.firstOrNull { it.name == name } }
    private val draftDateTime: LocalDateTime? = savedStateHandle.get<String>("dateTime")
        ?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
    private val unrecognizedSmsId: Long? = savedStateHandle.get<Long>("unrecognizedSmsId")
    private val draftNote: String? = savedStateHandle.get<String>("note")

    // Transaction Tab State
    private val _transactionUiState = MutableStateFlow(TransactionUiState())
    val transactionUiState: StateFlow<TransactionUiState> = _transactionUiState.asStateFlow()

    // Subscription Tab State
    private val _subscriptionUiState = MutableStateFlow(SubscriptionUiState())
    val subscriptionUiState: StateFlow<SubscriptionUiState> = _subscriptionUiState.asStateFlow()

    // What was typed or attached in either form, as init left it (prefills included).
    private val opened = MutableStateFlow<Typed?>(null)

    /** Either form holds typing it didn't open with: Back asks before throwing it away. */
    val hasUnsavedChanges: StateFlow<Boolean> = combine(_transactionUiState, _subscriptionUiState, opened) { t, s, start ->
        start != null && typed(t, s) != start
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    // Per-type default category placeholders (see [updateTransactionType]) — treated
    // as "unset" so a learned merchant→category mapping can fill in without
    // clobbering a category the user actually chose. (#678)
    private val DEFAULT_CATEGORY_PLACEHOLDERS =
        setOf("Others", "Shopping", "Income", "Investment")

    // Tracks the in-flight merchant→category lookup so a newer merchant/type
    // change supersedes a slower earlier one instead of landing stale. (#678)
    private var merchantSuggestionJob: Job? = null

    // True once the user picked a category in this form (or it came prefilled with a real
    // one): the user's rules then leave it alone. A type change resets the category too.
    private var categoryChosen = false

    // The currency, date and category the form had before a scan changed them: a later
    // scan reads another photo, so it starts from these.
    private var beforeScan: BeforeScan? = null

    // What was last typed into the merchant field; cleared once a suggestion is picked.
    private val merchantQuery = MutableStateFlow("")

    /** Past merchants for what's typed (#1392), from the profile in view; a tap fills the field. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val merchantSuggestions: StateFlow<List<MerchantSuggestion>> = merchantQuery
        .mapLatest { typed ->
            if (typed.isBlank()) return@mapLatest emptyList()
            delay(MerchantSuggestions.DEBOUNCE_MS)
            try {
                transactionRepository.suggestMerchants(typed, profilePreferences.selectedProfileId.first())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only a hint: the form works without it.
                Log.w("AddViewModel", "Merchant suggestions failed", e)
                emptyList()
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // One save per open form; a failed or refused insert keeps the draft (see [SaveGate]).
    private val saveGate = SaveGate()

    /**
     * Loads the given transaction and copies its editable values into the
     * transaction form as a brand-new draft. The original is never modified;
     * id/hash/receipt are intentionally not copied so saving creates a new
     * transaction. The date defaults to now (template behaviour) while all
     * other fields are copied verbatim.
     */
    private suspend fun prefillFromTransaction(transactionId: Long) {
        val opened = transactionRepository.getTransactionById(transactionId) ?: return
        // The receiving half of a transfer between two currencies: copy it from the account that paid.
        val source = if (opened.isPairedTransferLeg && opened.ledgerType() == TransactionType.INCOME) {
            transactionRepository.getRowEnteredWith(opened) ?: opened
        } else {
            opened
        }

        _transactionUiState.update { currentState ->
            currentState.copy(
                amount = source.amount.stripTrailingZeros().toPlainString(),
                amountError = null,
                transactionType = source.transactionType,
                merchant = source.merchantName,
                merchantError = null,
                category = source.category,
                categoryError = null,
                date = LocalDateTime.now(),
                notes = source.description ?: "",
                tags = tagRepository.getTagNamesForTransaction(source.id),
                isRecurring = source.isRecurring,
                currency = source.currency,
                budgetImpactType = source.budgetImpactType,
                budgetCategory = source.budgetCategory,
                edited = currentState.edited + ScanField.CURRENCY,
                // Every field a scan fills now holds the copied transaction's value.
                scanned = emptySet()
            )
        }

        selectAccount(source.bankName, source.accountNumber?.takeLast(4))
    }

    /**
     * Best-effort match of an account to an existing one. `accounts` is a
     * WhileSubscribed StateFlow whose value is still empty at init time, so we
     * wait for the first non-empty emission instead of reading .value once
     * (which always returned emptyList() and left the selector blank).
     */
    private fun selectAccount(bankName: String?, last4: String?) {
        if (bankName == null && last4 == null) return
        viewModelScope.launch {
            // From the repository, not [accounts]: nothing collects that yet.
            val all = accountsInOwnCurrency.first { it.isNotEmpty() }
            // Only accounts in the entry's currency, so no amount lands in another currency.
            val currency = _transactionUiState.value.currency
            val inCurrency = all.filter { it.currency == currency }
            val matched = if (bankName != null) {
                inCurrency.firstOrNull { it.bankName == bankName && it.accountLast4 == last4 }
            } else {
                // Only the last 4 digits are known (an SMS suggestion): link only when exactly one has them.
                inCurrency.filter { it.accountLast4 == last4 }.singleOrNull()
            } ?: return@launch
            // Don't override a selection the user may have already made.
            _transactionUiState.update { state ->
                if (state.selectedAccount == null) state.copy(selectedAccount = matched) else state
            }
            _subscriptionUiState.update { state ->
                if (state.selectedAccount == null && state.currency == currency) state.copy(selectedAccount = matched) else state
            }
        }
    }

    /** The account a spoken transfer named after "to" (#1539), by its exact key and in the form's currency. */
    private fun selectToAccount(bankName: String?, last4: String?) {
        if (bankName == null || last4 == null) return
        viewModelScope.launch {
            val all = accountsInOwnCurrency.first { it.isNotEmpty() }
            _transactionUiState.update { state ->
                val matched = all.firstOrNull { it.bankName == bankName && it.accountLast4 == last4 && it.currency == state.currency }
                // Not over a pick the user may have made, nor after a switch to another type.
                if (state.transactionType == TransactionType.TRANSFER && state.toAccount == null) state.copy(toAccount = matched) else state
            }
        }
    }

    /**
     * A transaction a bank message already recorded that this draft may repeat (#1539), for a note
     * above Save. Not for a copy the user asked for with Duplicate.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val alreadyRecorded: StateFlow<TransactionEntity?> = _transactionUiState
        .map { listOf(it.amount, it.entryCurrency, it.transactionType, it.date.toLocalDate()) to it }
        .distinctUntilChanged { a, b -> a.first == b.first }
        .transformLatest { (_, state) ->
            // The last amount's note goes at once, not after the lookup.
            emit(null)
            val amount = state.amount.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }
            if (amount == null || sourceTransactionId != null) return@transformLatest
            delay(MerchantSuggestions.DEBOUNCE_MS)
            val recorded = try {
                transactionRepository.recordedFromMessage(amount, state.entryCurrency, state.transactionType, state.date.toLocalDate())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only a note: the form works without it.
                Log.w("AddViewModel", "Already recorded lookup failed", e)
                null
            }
            emit(recorded)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Category names by recent use, most first — the picker's "Most used" (#1058).
    val mostUsedCategories: StateFlow<List<String>> = transactionRepository.observeRecentCategoryUsage()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Categories for dropdowns
    val categories = categoryRepository.getAllCategories()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Transaction-tab picker: income or expense categories to match the chosen
    // type (#851), hidden ones excluded (#736) — same as the edit screen.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val transactionCategories = _transactionUiState
        .map { it.transactionType == TransactionType.INCOME }
        .distinctUntilChanged()
        .flatMapLatest { isIncome ->
            if (isIncome) categoryRepository.getVisibleIncomeCategories()
            else categoryRepository.getVisibleExpenseCategories()
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // All accounts for selection in manual transaction entry
    /** By name, unless the user has dragged their accounts into an order. */
    val accounts = accountsInOwnCurrency
        .map { AccountOrderStore.sorted(it.byName(), AccountOrderStore(appContext).keys()) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val activeBudgetCategories = budgetGroupRepository.getActiveGroups()
        .map { groups ->
            groups.map { it.categories.map { cat -> cat.categoryName } }.flatten().distinct().sorted()
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // A refund can give back to any expense category, not only budgeted ones
    // (#983) — Analytics and Home net it off whichever category it names.
    // Budget categories stay first since they're the likely pick.
    val refundCategories: StateFlow<List<String>> = combine(
        activeBudgetCategories,
        categoryRepository.getVisibleExpenseCategories()
    ) { budget, expense -> (budget + expense.map { it.name }).distinct() }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    init {
        viewModelScope.launch { suggestReceived() }
    }

    // Below the flows it reads (e.g. [categories]): viewModelScope runs on Main.immediate
    // and the base currency can arrive without suspending, so this body can run inside
    // the constructor, before any property declared after it is set.
    init {
        val draft = savedStateHandle.get<String>(DRAFT_KEY)
            ?.let { runCatching { backupJson.decodeFromString<AddDraft>(it) }.getOrNull() }
        if (draft != null) restore(draft) else prefill()
        viewModelScope.launch { keepDraft() }
    }

    /** The form as it was when Android closed the app behind it, in place of what it opened with. */
    private fun restore(draft: AddDraft) {
        _transactionUiState.value = draft.transaction
        _subscriptionUiState.value = draft.subscription
        categoryChosen = draft.categoryChosen
        beforeScan = draft.beforeScan
        opened.value = draft.opened
        // A lookup the restart cut short runs again.
        refreshCategory()
    }

    /** Keeps both forms in the saved state once they're filled in, so a restart brings them back. */
    private suspend fun keepDraft() {
        combine(_transactionUiState, _subscriptionUiState, opened.filterNotNull()) { t, s, start ->
            AddDraft(t, s, categoryChosen, beforeScan, start)
        }.collect { savedStateHandle[DRAFT_KEY] = backupJson.encodeToString(it) }
    }

    private fun prefill() {
        // Load base currency and set as default for both transaction and subscription
        viewModelScope.launch {
            val baseCurrency = userPreferencesRepository.baseCurrency.first()
            _transactionUiState.update { it.copy(currency = baseCurrency) }
            _subscriptionUiState.update { it.copy(currency = baseCurrency) }

            // If launched via "Duplicate", prefill the transaction form from the
            // source. Done after the default currency so the source's currency wins.
            sourceTransactionId?.let { prefillFromTransaction(it) }
            // A whole transaction read from the text (a copied bank email or SMS) fills the
            // form; nothing read falls back to the amount-only guess below. Reviewed, never saved.
            val read = sharedText?.let { SharedTextTransaction.read(it) }
            if (sharedText != null && read != null) {
                if (read.type != TransactionType.EXPENSE) updateTransactionType(read.type)
                _transactionUiState.update {
                    it.copy(
                        amount = read.amount.toPlainString(),
                        currency = read.currency,
                        merchant = read.merchant ?: it.merchant,
                        date = read.dateTime ?: it.date,
                        reference = read.reference ?: it.reference,
                        notes = sharedText
                    )
                }
                // Only an account whose last 4 digits match exactly one existing account in this currency.
                selectAccount(null, read.last4)
            } else sharedText?.let { text ->
                val guess = SharedTextAmount.extract(text)
                _transactionUiState.update {
                    // Only prefill an amount in the form's own currency: "$12" shared
                    // by an INR user is left for them to enter, rather than becoming
                    // 12 INR or a USD figure saved against an INR account.
                    val usable = guess?.takeIf { g -> g.currency == null || g.currency == it.currency }
                    it.copy(
                        amount = usable?.amount?.toPlainString() ?: it.amount,
                        notes = text
                    )
                }
            }
            draftType?.let { updateTransactionType(it) }
            _transactionUiState.update {
                it.copy(
                    amount = draftAmountIn(draftCurrency ?: it.currency) ?: it.amount,
                    merchant = draftMerchant ?: it.merchant,
                    category = draftCategory ?: it.category,
                    currency = draftCurrency ?: it.currency,
                    date = draftDateTime ?: it.date,
                    notes = draftNote ?: it.notes,
                    // The quick sheet always hands on its currency: only one other than the
                    // base was picked, so the base stays open for a receipt's own currency.
                    edited = it.edited + setOfNotNull(
                        ScanField.CURRENCY.takeIf { draftCurrency != null && draftCurrency != baseCurrency },
                        ScanField.DATE.takeIf { draftDateTime != null }
                    )
                )
            }
            // The same draft starts the Subscription form, so switching forms keeps what was
            // typed, income included (the direction first: it resets the category).
            if (draftType == TransactionType.INCOME) {
                updateSubscriptionDirection(com.pennywiseai.tracker.data.database.entity.SubscriptionDirection.INCOME)
            }
            _subscriptionUiState.update {
                it.copy(
                    amount = draftAmountIn(draftCurrency ?: it.currency) ?: it.amount,
                    serviceName = draftMerchant ?: it.serviceName,
                    category = draftCategory ?: it.category,
                    currency = draftCurrency ?: it.currency,
                    notes = draftNote ?: it.notes
                )
            }
            categoryChosen = sourceTransactionId != null ||
                (draftCategory != null && draftCategory !in DEFAULT_CATEGORY_PLACEHOLDERS)
            selectAccount(draftBankName, draftAccountLast4)
            selectToAccount(draftToBankName, draftToAccountLast4)
            refreshCategory()
            opened.value = typed(_transactionUiState.value, _subscriptionUiState.value)
        }
    }

    // Transaction Tab Functions
    fun updateSelectedAccount(account: AccountBalanceEntity?) {
        _transactionUiState.update { currentState ->
            // The account drives the entry currency (a balance moves by the raw amount, and
            // we never sum across currencies); a To account in another one gets its own amount.
            val currency = account?.currency ?: currentState.currency
            currentState.withoutScannedAmountIn(currency).copy(
                selectedAccount = account,
                currency = currency,
                toAccount = currentState.toAccount?.takeIf { it.id != account?.id }
            ).forNewRoute(currentState).let { if (account != null) it.userSet(ScanField.CURRENCY) else it }
        }
    }

    /** The TO account for a TRANSFER (see [updateSelectedAccount] for FROM). */
    fun updateToAccount(account: AccountBalanceEntity?) {
        _transactionUiState.update { currentState ->
            currentState.copy(toAccount = account).forNewRoute(currentState)
        }
    }

    /** What reached the To account, typed: today's rate no longer fills it in. */
    fun updateReceivedAmount(amount: String) {
        // The field reports the rate's own figure back too: that isn't typing.
        _transactionUiState.update { if (it.receivedAmount == amount) it else it.copy(receivedAmount = amount, receivedTyped = true) }
    }

    /** A received amount belongs to the two currencies it was entered for. */
    private fun TransactionUiState.forNewRoute(before: TransactionUiState) =
        if (selectedAccount?.currency == before.selectedAccount?.currency && toAccount?.currency == before.toAccount?.currency) {
            this
        } else {
            copy(receivedAmount = "", receivedTyped = false)
        }

    /** Fills in what a transfer between two currencies brings at today's rate, until the user types what their bank gave. */
    private suspend fun suggestReceived() {
        _transactionUiState
            .map { s -> if (s.crossesCurrencies && !s.receivedTyped) Triple(s.amount, s.entryCurrency, s.toAccount?.currency) else null }
            .distinctUntilChanged()
            .collectLatest { route ->
                val (typed, from, to) = route ?: return@collectLatest
                if (to == null) return@collectLatest
                // The last amount's figure goes at once: it mustn't be saved while a slow lookup runs.
                _transactionUiState.update { if (it.receivedTyped) it else it.copy(receivedAmount = "") }
                val converted = typed.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }
                    ?.let { currencyConversion.convertAmountOrNull(it, from, to) }
                    ?.takeIf { it.signum() > 0 }
                _transactionUiState.update { s ->
                    // Still the transfer this was worked out for.
                    if (s.crossesCurrencies && !s.receivedTyped && s.amount == typed && s.entryCurrency == from && s.toAccount?.currency == to) {
                        s.copy(receivedAmount = converted?.toPlainString().orEmpty())
                    } else {
                        s
                    }
                }
            }
    }

    /** An Investment entry that went into [account] (#1799) is a transfer into it, counted as invested. */
    fun investInto(account: AccountBalanceEntity) {
        updateTransactionType(TransactionType.TRANSFER)
        updateToAccount(account)
    }

    // Transaction Tab Functions
    fun updateTransactionAmount(amount: String) {
        val filtered = amount.filter { it.isDigit() || it == '.' }
        val decimalCount = filtered.count { it == '.' }
        val validAmount = if (decimalCount <= 1) filtered else _transactionUiState.value.amount

        _transactionUiState.update { currentState ->
            currentState.copy(
                amount = validAmount,
                amountError = validateAmount(validAmount)
            ).userSet(ScanField.AMOUNT)
                // Typed in the currency a scan picked: the user keeps that currency with it.
                .let { if (ScanField.CURRENCY in it.scanned) it.userSet(ScanField.CURRENCY) else it }
        }
        refreshCategory()
    }

    fun updateTransactionType(type: TransactionType) {
        categoryChosen = false
        _transactionUiState.update { currentState ->
            currentState.copy(
                transactionType = type,
                category = when (type) {
                    TransactionType.INCOME -> "Income"
                    TransactionType.EXPENSE -> "Others"
                    TransactionType.INVESTMENT -> "Investment"
                    TransactionType.CREDIT -> "Shopping"
                    else -> currentState.category
                },
                budgetImpactType = if (type != TransactionType.INCOME) null else currentState.budgetImpactType,
                budgetCategory = if (type != TransactionType.INCOME) null else currentState.budgetCategory,
                // The To account only applies to a transfer — drop it when leaving
                // TRANSFER so a stale selection can't silently pre-fill a later one.
                toAccount = if (type == TransactionType.TRANSFER) currentState.toAccount else null,
                receivedAmount = if (type == TransactionType.TRANSFER) currentState.receivedAmount else "",
                receivedTyped = type == TransactionType.TRANSFER && currentState.receivedTyped,
                // The type picked its own category: a later scan has none of its own to put back,
                // and the one the user picked before is gone, so it no longer blocks a scan's.
                scanned = currentState.scanned - ScanField.CATEGORY,
                edited = currentState.edited - ScanField.CATEGORY
            )
        }
        // A transfer has no receipt total or shop: a photo still being read fills nothing in.
        if (type == TransactionType.TRANSFER) cancelReceiptScan()
        refreshCategory()
    }

    fun updateTransactionMerchant(merchant: String) {
        merchantQuery.value = merchant
        _transactionUiState.update { currentState ->
            currentState.copy(
                merchant = merchant,
                merchantError = validateMerchant(merchant)
            ).userSet(ScanField.MERCHANT)
        }
        refreshCategory()
    }

    /**
     * Fills the category from what the form says so far: the merchant's learned category
     * (#678, only over a per-type default), then the user's rules, which have the last
     * word as on the SMS path. A category the user chose is never touched. Only the
     * category is taken from a rule; blocking, renames, tags and moves are not applied.
     * One job at a time: a newer change supersedes a slower earlier one. A category that
     * follows from what a scan filled in is the scan's ([withCategory]).
     */
    private fun refreshCategory() {
        merchantSuggestionJob?.cancel()
        val requested = _transactionUiState.value
        val name = requested.merchant.trim()
        merchantSuggestionJob = viewModelScope.launch {
            if (name.isNotEmpty()) {
                val mapped = merchantMappingRepository.getCategoryForMerchant(name)
                if (mapped != null) {
                    _transactionUiState.update { current ->
                        // Only fill when the form is still in the state we looked up for.
                        if (current.merchant.trim() == name &&
                            current.transactionType == requested.transactionType &&
                            current.category in DEFAULT_CATEGORY_PLACEHOLDERS
                        ) {
                            current.withCategory(mapped, from = setOf(ScanField.MERCHANT))
                        } else {
                            current
                        }
                    }
                }
            }
            delay(RULES_DEBOUNCE_MS)
            val state = _transactionUiState.value
            val amount = state.amount.toBigDecimalOrNull()?.takeIf { it.signum() > 0 } ?: return@launch
            // A transfer has no category to fill.
            if (categoryChosen || state.merchant.isBlank() || state.transactionType == TransactionType.TRANSFER) return@launch
            val sms = unrecognizedSmsId?.let { unrecognizedSmsRepository.getById(it) }
            // Shared text stands in for the message, so "SMS Text" rules read it too.
            val body = sms?.smsBody ?: sharedText
            val draft = TransactionEntity(
                amount = amount,
                merchantName = state.merchant.trim(),
                category = state.category,
                transactionType = state.transactionType,
                dateTime = state.date,
                smsBody = body,
                bankName = state.selectedAccount?.bankName ?: draftBankName,
                smsSender = sms?.sender,
                transactionHash = "",
                currency = state.currency
            )
            val rules = ruleRepository.getActiveRulesByType(state.transactionType)
            val ruled = ruleEngine.evaluateRules(draft, body, rules, ruleRepository.getMerchantAliases()).first.category
            if (ruled == state.category) return@launch
            _transactionUiState.update { current ->
                // Still the form we evaluated, and the user hasn't picked a category meanwhile.
                if (!categoryChosen && current.merchant == state.merchant && current.amount == state.amount &&
                    current.transactionType == state.transactionType
                ) {
                    current.withCategory(ruled, from = setOf(ScanField.MERCHANT, ScanField.AMOUNT, ScanField.DATE))
                } else {
                    current
                }
            }
        }
    }

    /**
     * The form with [category] worked out from the fields in [from]. When a scan filled one
     * of them in, the category is the scan's too: it never replaces one the user picked,
     * and a scan of another photo puts the earlier category back. Worked out from what the
     * user entered, it's no longer the scan's.
     */
    private fun TransactionUiState.withCategory(category: String, from: Set<ScanField>): TransactionUiState {
        val fromScan = from.any { it in scanned }
        if (fromScan && ScanField.CATEGORY in edited) return this
        return copy(
            category = category,
            categoryError = validateCategory(category),
            scanned = if (fromScan) scanned + ScanField.CATEGORY else scanned - ScanField.CATEGORY
        )
    }

    /** A past merchant picked under the field: fills it (and its learned category) and hides the row. */
    fun pickMerchantSuggestion(suggestion: MerchantSuggestion) {
        updateTransactionMerchant(suggestion.merchantName)
        merchantQuery.value = ""
    }

    fun updateTransactionCategory(category: String) {
        categoryChosen = true
        _transactionUiState.update { currentState ->
            currentState.copy(
                category = category,
                categoryError = validateCategory(category)
            ).userSet(ScanField.CATEGORY)
        }
    }

    /**
     * "Add category" from the picker (#835): creates a category of the current
     * type and selects it. [onDone] gets null once it's selected, or why it
     * wasn't (a same-name category of the other type, or under another parent),
     * for the still-open dialog to show while the user corrects it.
     */
    fun createAndSelectCategory(name: String, color: String, icon: String?, parentId: Long? = null, onDone: (UiText?) -> Unit = {}) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) { onDone(null); return }
        val isIncome = _transactionUiState.value.transactionType == TransactionType.INCOME
        viewModelScope.launch {
            val error = try {
                when (val added = categoryRepository.addForPick(trimmed, color, isIncome, icon, parentId)) {
                    // Selecting one of the other type would filter it out of the picker.
                    is AddForPick.OtherType -> UiText.Res(
                        if (added.isIncome) R.string.txn_detail_error_category_exists_income
                        else R.string.txn_detail_error_category_exists_expense,
                        listOf(trimmed)
                    )
                    AddForPick.OtherParent -> UiText.Res(R.string.txn_detail_error_category_exists_other_parent, listOf(trimmed))
                    AddForPick.Ready -> {
                        updateTransactionCategory(trimmed)
                        null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("AddViewModel", "Creating the category failed", e)
                UiText.Res(R.string.txn_detail_error_create_category_failed)
            }
            onDone(error)
        }
    }

    fun updateTransactionDate(dateMillis: Long) {
        // The date picker's millis are UTC midnight: read them in UTC, or west of UTC it's the day before.
        val localDate = Instant.ofEpochMilli(dateMillis).atZone(ZoneOffset.UTC).toLocalDate()
        val currentTime = _transactionUiState.value.date.toLocalTime()
        val newDateTime = LocalDateTime.of(localDate, currentTime)

        _transactionUiState.update { currentState ->
            currentState.copy(date = newDateTime).userSet(ScanField.DATE)
        }
    }

    fun updateTransactionTime(hour: Int, minute: Int) {
        val currentDate = _transactionUiState.value.date.toLocalDate()
        val newDateTime = currentDate.atTime(hour, minute)

        _transactionUiState.update { currentState ->
            currentState.copy(date = newDateTime).userSet(ScanField.DATE)
        }
    }

    fun updateTransactionNotes(notes: String) {
        _transactionUiState.update { currentState ->
            currentState.copy(notes = notes)
        }
    }

    fun updateTransactionReference(reference: String) {
        _transactionUiState.update { it.copy(reference = reference) }
    }

    fun addTransactionTag(tag: String) {
        val trimmed = tag.trim()
        if (trimmed.isEmpty()) return
        _transactionUiState.update { currentState ->
            if (currentState.tags.any { it.equals(trimmed, ignoreCase = true) }) currentState
            else currentState.copy(tags = currentState.tags + trimmed)
        }
    }

    fun removeTransactionTag(tag: String) {
        _transactionUiState.update { currentState ->
            currentState.copy(tags = currentState.tags.filterNot { it.equals(tag, ignoreCase = true) })
        }
    }

    /** Null is "Remove": the entry then stays out of a running trip too. */
    fun updateTransactionGroup(group: TransactionGroupEntity?) {
        _transactionUiState.update { it.copy(group = group, joinTrip = group != null) }
    }

    /** Puts the saved row in the chosen group, created now if it's a new one. */
    private suspend fun joinGroup(group: TransactionGroupEntity?, transactionId: Long) {
        when {
            group == null -> Unit
            group.id == 0L -> transactionGroupRepository.createGroupWithTransaction(group.name, group.note, transactionId)
            else -> transactionGroupRepository.addTransactionToGroup(transactionId, group.id)
        }
    }

    fun updateTransactionCurrency(currency: String) {
        _transactionUiState.update { currentState ->
            // An account in another currency can't take this amount: drop it rather than mix.
            currentState.withoutScannedAmountIn(currency).copy(
                currency = currency,
                selectedAccount = currentState.selectedAccount?.takeIf { it.currency == currency },
                toAccount = currentState.toAccount?.takeIf { it.currency == currency }
            ).userSet(ScanField.CURRENCY)
        }
    }

    // The check of the receipt last picked; a newer pick or a removal cancels it.
    private var receiptCheck: Job? = null

    fun updateReceiptUri(uri: Uri?) {
        receiptCheck?.cancel()
        // A removed or replaced receipt no longer speaks for the form.
        cancelReceiptScan()
        if (uri == null) {
            _transactionUiState.update { it.copy(receiptUri = null, receiptError = null, checkingReceipt = false) }
            return
        }
        // A PDF is checked as it's picked, so a bad one never waits until Save. Save
        // waits for the check, so it can't go through without the receipt.
        _transactionUiState.update { it.copy(receiptError = null, checkingReceipt = true) }
        receiptCheck = viewModelScope.launch {
            val problem = receiptManager.checkReceipt(uri)
            _transactionUiState.update {
                if (problem == null) it.copy(receiptUri = uri, receiptError = null, checkingReceipt = false)
                else it.copy(receiptError = problem.message(), checkingReceipt = false)
            }
        }
    }

    /**
     * Stops checking the file just picked (a provider can stall), and reading it if it was
     * picked to scan; a receipt already accepted stays.
     */
    fun cancelReceiptCheck() {
        receiptCheck?.cancel()
        cancelReceiptScan()
        _transactionUiState.update { it.copy(checkingReceipt = false) }
    }

    fun createCameraUri(): Uri = receiptManager.createCameraUri()

    /** False on F-Droid, which ships no OCR model: the form offers no "Scan receipt". */
    val canScanReceipts: Boolean get() = receiptTextRecognizer.isAvailable

    // The OCR of the receipt last scanned; a newer pick or a removal cancels it.
    private var receiptScan: Job? = null

    private fun cancelReceiptScan() {
        receiptScan?.cancel()
        _transactionUiState.update { it.copy(scanningReceipt = false) }
    }

    /**
     * "Scan receipt": attaches the photo like any receipt, reads it on the device, and
     * fills the amount, date and merchant it finds into the fields the user hasn't set.
     * Nothing is saved; the user checks the form and taps Save.
     */
    fun scanReceipt(uri: Uri) {
        updateReceiptUri(uri)
        val check = receiptCheck
        _transactionUiState.update { state ->
            // A field the user emptied before this scan is free for it; one emptied while it runs isn't.
            val blank = setOfNotNull(
                ScanField.AMOUNT.takeIf { state.amount.isBlank() },
                ScanField.MERCHANT.takeIf { state.merchant.isBlank() }
            )
            state.copy(scanningReceipt = true, scanMessage = null, edited = state.edited - blank)
        }
        receiptScan = viewModelScope.launch {
            val lines = async { receiptTextRecognizer.recognize(uri) }
            // Only the photo the form holds speaks for it: one that failed its check doesn't.
            check?.join()
            if (_transactionUiState.value.receiptUri != uri) {
                lines.cancel()
                _transactionUiState.update { it.copy(scanningReceipt = false) }
                return@launch
            }
            // The form holds this photo now: what the last scan read off another one goes at once.
            _transactionUiState.update { it.withoutScan(beforeScan) }
            // From the profile in view, like the suggestions under the field.
            val known = try {
                transactionRepository.getMerchantsInProfile(profilePreferences.selectedProfileId.first())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only for matching a past spelling: the scan works without it.
                Log.w("AddViewModel", "Merchants for the receipt scan failed", e)
                emptyList()
            }
            applyReceiptScan(lines.await(), known)
        }
    }

    private suspend fun applyReceiptScan(lines: List<String>?, known: List<String>) {
        // What the last scan filled in came off another photo: this one starts without it.
        val entryCurrency = _transactionUiState.value.withoutScan(beforeScan).entryCurrency
        // Off the main thread, and a receipt the extractor trips on is just unread.
        val scan = lines?.let {
            withContext(defaultDispatcher) {
                runCatching { ReceiptExtractor.extract(it, known, LocalDate.now(), currency = entryCurrency) }
                    .onFailure { e -> Log.w("AddViewModel", "Receipt text couldn't be read", e) }
                    .getOrNull()
            }
        }
        val base = _transactionUiState.value.withoutScan(beforeScan)
        // The figure was read with the decimals of a currency the form no longer has: read it again.
        if (base.entryCurrency != entryCurrency) return applyReceiptScan(lines, known)
        if (base.transactionType == TransactionType.TRANSFER) {
            _transactionUiState.update { it.copy(scanningReceipt = false) }
            return
        }
        if (scan == null || scan.isEmpty) {
            _transactionUiState.value = base.copy(scanningReceipt = false, scanMessage = UiText.Res(R.string.add_receipt_scan_failed))
            return
        }
        // The amount only lands in its own currency. The form's is kept when the receipt
        // names none, or names it; the receipt's replaces it only when it names exactly one
        // and nobody chose the form's (no pick, no account). A shared mark ("$", "Rs") that
        // isn't the form's, or another currency than the chosen one, leaves the amount out.
        val chosenCurrency = ScanField.CURRENCY in base.edited || base.selectedAccount != null
        val printed = scan.currencies
        val currency = when {
            printed.isEmpty() || base.entryCurrency in printed -> base.currency
            printed.size == 1 && !chosenCurrency -> printed.single()
            else -> null
        }
        val amountFree = ScanField.AMOUNT !in base.edited && base.amount.isBlank()
        val amount = scan.amount?.takeIf { currency != null && amountFree }
        val otherCurrency = scan.amount != null && amountFree && currency == null
        val newCurrency = currency?.takeIf { amount != null } ?: base.currency
        val merchant = scan.merchant?.takeIf { ScanField.MERCHANT !in base.edited && base.merchant.isBlank() }
        val date = scan.date?.takeIf { ScanField.DATE !in base.edited }

        val filled = setOfNotNull(
            ScanField.AMOUNT.takeIf { amount != null },
            ScanField.MERCHANT.takeIf { merchant != null },
            ScanField.CURRENCY.takeIf { newCurrency != base.currency },
            ScanField.DATE.takeIf { date != null }
        )
        beforeScan = BeforeScan(base.currency, base.date, base.category)
        _transactionUiState.value = base.copy(
            amount = amount?.toPlainString() ?: base.amount,
            amountError = if (amount != null) validateAmount(amount.toPlainString()) else base.amountError,
            currency = newCurrency,
            toAccount = base.toAccount?.takeIf { it.currency == newCurrency },
            merchant = merchant ?: base.merchant,
            merchantError = if (merchant != null) validateMerchant(merchant) else base.merchantError,
            date = date?.atTime(base.date.toLocalTime()) ?: base.date,
            scanned = filled,
            scanningReceipt = false,
            scanMessage = UiText.Res(
                when {
                    otherCurrency -> R.string.add_receipt_scan_other_currency
                    filled.isNotEmpty() -> R.string.add_receipt_scan_filled
                    else -> R.string.add_receipt_scan_kept
                }
            )
        )
        if (merchant != null) merchantQuery.value = ""
        // The shop's learned category and the user's rules, read from what the scan filled in.
        if (filled.isNotEmpty()) refreshCategory()
    }

    /** The scan's message has been shown. */
    fun scanMessageShown() {
        _transactionUiState.update { it.copy(scanMessage = null) }
    }

    fun updateBudgetImpactType(type: BudgetImpactType?) {
        _transactionUiState.update { it.copy(budgetImpactType = type, budgetCategory = keptBudgetCategory(type, it.budgetCategory)) }
    }

    // Extra budget only applies to budgeted categories; drop a refund-only pick on switch.
    private fun keptBudgetCategory(type: BudgetImpactType?, category: String?): String? = when {
        type == null -> null
        type == BudgetImpactType.ADD_TO_LIMIT && category !in activeBudgetCategories.value -> null
        else -> category
    }

    fun updateBudgetCategory(category: String?) {
        _transactionUiState.update { it.copy(budgetCategory = category) }
    }

    fun saveTransaction(onSuccess: () -> Unit) {
        val state = _transactionUiState.value
        // A receipt still being checked or read isn't the one the form's figures belong to yet.
        if (state.checkingReceipt || state.scanningReceipt) return
        val isTransfer = state.transactionType == TransactionType.TRANSFER

        val amountError = validateAmount(state.amount)
        // Transfers have no merchant/category to validate.
        val merchantError = if (isTransfer) null else validateMerchant(state.merchant)
        val categoryError = if (isTransfer) null else validateCategory(state.category)

        if (amountError != null || merchantError != null || categoryError != null) {
            _transactionUiState.update { currentState ->
                currentState.copy(
                    amountError = amountError,
                    merchantError = merchantError,
                    categoryError = categoryError
                )
            }
            return
        }

        if (isTransfer) {
            val from = state.selectedAccount
            val to = state.toAccount
            when {
                from == null || to == null ->
                    _transactionUiState.update { it.copy(error = UiText.Res(R.string.add_error_transfer_select_accounts)) }
                from.id == to.id ->
                    _transactionUiState.update { it.copy(error = UiText.Res(R.string.add_error_transfer_same_account)) }
                else -> saveTransferInternal(state, from, to, onSuccess)
            }
            return
        }

        viewModelScope.launch {
            val selectedAccount = state.selectedAccount
            var receiptSaveFailed = false
            var savedId = -1L
            val outcome = saveGate.save {
                _transactionUiState.update { it.copy(isLoading = true, error = null) }
                val amount = BigDecimal(state.amount)
                val receiptPath = state.receiptUri?.let { uri ->
                    receiptManager.saveReceipt(uri) ?: run {
                        receiptSaveFailed = true
                        _transactionUiState.update {
                            it.copy(isLoading = false, receiptError = UiText.Res(R.string.add_receipt_save_failed))
                        }
                        return@save -1L
                    }
                }
                // A row that isn't saved keeps the draft, and the retry copies the receipt
                // again: drop this copy so failed attempts don't pile up files.
                var id = -1L
                try {
                    id = addTransactionUseCase.execute(
                        amount = amount,
                        merchant = state.merchant.trim().ifEmpty { state.category },
                        category = state.category,
                        type = state.transactionType,
                        date = state.date,
                        notes = state.notes.takeIf { it.isNotBlank() },
                        reference = normalizeReference(state.reference),
                        tags = state.tags,
                        isRecurring = state.isRecurring,
                        bankName = selectedAccount?.bankName,
                        accountLast4 = selectedAccount?.accountLast4,
                        currency = state.currency,
                        receiptPath = receiptPath,
                        budgetCategory = state.budgetCategory,
                        budgetImpactType = state.budgetImpactType,
                        emailSender = suggestedByEmail(),
                        joinTrip = state.joinTrip
                    )
                } finally {
                    if (id == -1L) receiptPath?.let(receiptManager::deleteReceipt)
                }
                id.also { savedId = it }
            }
            if (receiptSaveFailed) return@launch
            onTransactionOutcome(outcome, R.string.add_error_save_transaction, onSuccess) {
                bookedFromSuggestion(selectedAccount)
                joinGroup(state.group, savedId)
            }
        }
    }

    /**
     * Closes the form only on a confirmed row. The follow-ups (widgets, alerts, the SMS
     * suggestion) run apart from it: one failing mustn't report a saved row as failed and
     * have it entered twice.
     */
    private suspend fun onTransactionOutcome(
        outcome: SaveOutcome,
        failedMessage: Int,
        onSuccess: () -> Unit,
        followUp: suspend () -> Unit
    ) {
        when (outcome) {
            SaveOutcome.Saved -> {
                runCatching {
                    followUp()
                    com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(appContext)
                    com.pennywiseai.tracker.worker.MoneyAlertWorker.enqueue(appContext)
                }.onFailure { Log.w("AddViewModel", "After-save work failed", it) }
                onSuccess()
            }
            SaveOutcome.Busy -> Unit
            else -> _transactionUiState.update { it.copy(isLoading = false, error = outcome.message(failedMessage)) }
        }
    }

    /** The sender of the email the form was filled in from, or null when it wasn't one. */
    private suspend fun suggestedByEmail(): String? =
        unrecognizedSmsId?.let { unrecognizedSmsRepository.getById(it) }?.sender?.takeIf(BankEmailSenders::isEmailSender)

    /**
     * Booked from an SMS suggestion (#994): it's no longer an unrecognized message,
     * and its sender is learned, so its next SMS is offered with this account.
     */
    private suspend fun bookedFromSuggestion(account: AccountBalanceEntity?) {
        val id = unrecognizedSmsId ?: return
        unrecognizedSmsRepository.getById(id)?.let { sms ->
            // Only digits the SMS itself names rule an account out; the pre-filled
            // ones may be the learned guess the user just corrected.
            val smsLast4 = GenericTransactionExtractor.extract(sms.sender, sms.smsBody)?.transaction?.accountLast4
            val learned = account
                ?.takeIf { smsLast4 == null || it.accountLast4 == smsLast4 }
                ?.let { LearnedSendersStore.Account(it.bankName, it.accountLast4, it.currency) }
            learnedSendersStore.learn(sms.sender, learned)
        }
        unrecognizedSmsRepository.deleteMessage(id)
    }

    private fun saveTransferInternal(
        state: TransactionUiState,
        from: AccountBalanceEntity,
        to: AccountBalanceEntity,
        onSuccess: () -> Unit
    ) {
        viewModelScope.launch {
            var savedId = -1L
            val outcome = saveGate.save {
                _transactionUiState.update { it.copy(isLoading = true, error = null) }
                addTransactionUseCase.executeTransfer(
                    amount = BigDecimal(state.amount),
                    date = state.date,
                    notes = state.notes.takeIf { it.isNotBlank() },
                    reference = normalizeReference(state.reference),
                    tags = state.tags,
                    currency = from.currency,
                    fromBankName = from.bankName,
                    fromLast4 = from.accountLast4,
                    toBankName = to.bankName,
                    toLast4 = to.accountLast4,
                    // Money into a fund counts as invested (#1799): file it there, not under Others,
                    // under the name typed while it was an Investment entry.
                    category = if (to.isInvestment && !from.isInvestment) "Investment" else "Others",
                    merchant = state.merchant.trim().takeIf { it.isNotEmpty() && to.isInvestment && !from.isInvestment } ?: "Transfer",
                    emailSender = suggestedByEmail(),
                    received = if (state.crossesCurrencies) Money(BigDecimal(state.receivedAmount), to.currency) else null
                ).also { savedId = it }
            }
            onTransactionOutcome(outcome, R.string.add_error_save_transfer, onSuccess) {
                // A suggestion saved as a transfer is handled too (#994).
                // The SMS speaks for one leg: the receiving account for a credit, the paying one otherwise.
                bookedFromSuggestion(if (draftType == TransactionType.INCOME) to else from)
                joinGroup(state.group, savedId)
            }
        }
    }

    // Subscription Tab Functions
    fun updateSubscriptionService(service: String) {
        _subscriptionUiState.update { currentState ->
            currentState.copy(
                serviceName = service,
                serviceError = if (service.isBlank()) UiText.Res(R.string.add_error_service_required) else null
            )
        }
    }

    fun updateSubscriptionAmount(amount: String) {
        val filtered = amount.filter { it.isDigit() || it == '.' }
        val decimalCount = filtered.count { it == '.' }
        val validAmount = if (decimalCount <= 1) filtered else _subscriptionUiState.value.amount

        _subscriptionUiState.update { currentState ->
            currentState.copy(
                amount = validAmount,
                amountError = validateAmount(validAmount)
            )
        }
    }

    fun updateSubscriptionBillingCycle(cycle: String) {
        _subscriptionUiState.update { currentState ->
            currentState.copy(billingCycle = cycle)
        }
    }

    /** Toggle Income / Expense for the recurring entry (#371). */
    fun updateSubscriptionDirection(
        direction: com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
    ) {
        _subscriptionUiState.update { currentState ->
            if (currentState.direction == direction) return@update currentState
            // That type's default, so an expense category can't ride along onto
            // an income subscription (#876).
            val isIncome = direction == com.pennywiseai.tracker.data.database.entity.SubscriptionDirection.INCOME
            currentState.copy(
                direction = direction,
                // Back on expense: the tab's own default, as when it opened.
                category = if (isIncome) categories.value.pickerDefault("Income", isIncome = true) else SubscriptionUiState().category,
                categoryError = null
            )
        }
    }

    fun updateSubscriptionNextPaymentDate(dateMillis: Long) {
        // The date picker's millis are UTC midnight: read them in UTC, or west of UTC it's the day before.
        val localDate = Instant.ofEpochMilli(dateMillis).atZone(ZoneOffset.UTC).toLocalDate()

        _subscriptionUiState.update { currentState ->
            currentState.copy(nextPaymentDate = localDate)
        }
    }

    fun updateSubscriptionCategory(category: String) {
        _subscriptionUiState.update { currentState ->
            currentState.copy(
                category = category,
                categoryError = validateCategory(category)
            )
        }
    }

    fun updateSubscriptionNotes(notes: String) {
        _subscriptionUiState.update { currentState ->
            currentState.copy(notes = notes)
        }
    }

    fun updateSubscriptionTotalPayments(count: String) {
        _subscriptionUiState.update { it.copy(totalPayments = count.filter { c -> c.isDigit() }.take(3)) }
    }

    fun updateSubscriptionPaymentsMade(count: String) {
        _subscriptionUiState.update { it.copy(paymentsMade = count.filter { c -> c.isDigit() }.take(3)) }
    }

    fun updateSubscriptionCurrency(currency: String) {
        _subscriptionUiState.update { currentState ->
            currentState.copy(
                currency = currency,
                selectedAccount = currentState.selectedAccount?.takeIf { it.currency == currency }
            )
        }
    }

    fun updateSubscriptionAccount(account: AccountBalanceEntity?) {
        _subscriptionUiState.update { currentState ->
            // Keep the subscription currency aligned with the chosen account so
            // the two figures the user sees can't silently disagree.
            currentState.copy(
                selectedAccount = account,
                currency = account?.currency ?: currentState.currency
            )
        }
    }

    fun saveSubscription(onSuccess: () -> Unit) {
        val state = _subscriptionUiState.value

        // Validate all fields
        val serviceError = if (state.serviceName.isBlank()) UiText.Res(R.string.add_error_service_required) else null
        val amountError = validateAmount(state.amount)
        val categoryError = validateCategory(state.category)

        if (serviceError != null || amountError != null || categoryError != null) {
            _subscriptionUiState.update { currentState ->
                currentState.copy(
                    serviceError = serviceError,
                    amountError = amountError,
                    categoryError = categoryError
                )
            }
            return
        }

        viewModelScope.launch {
            val outcome = saveGate.save {
                _subscriptionUiState.update { it.copy(isLoading = true, error = null) }
                addSubscriptionUseCase.execute(
                    merchantName = state.serviceName.trim(),
                    amount = BigDecimal(state.amount),
                    nextPaymentDate = state.nextPaymentDate,
                    billingCycle = state.billingCycle,
                    category = state.category,
                    notes = state.notes.takeIf { it.isNotBlank() },
                    currency = state.currency,
                    direction = state.direction,
                    bankName = state.selectedAccount?.bankName,
                    accountLast4 = state.selectedAccount?.accountLast4,
                    // An income has no end here: scheduled income is booked without counting.
                    totalPayments = state.endsAfter,
                    paymentsMade = state.paymentsMade.toIntOrNull() ?: 0
                )
            }
            when (outcome) {
                SaveOutcome.Saved -> {
                    billTrackedMoment(state.direction)?.let(mascotMoments::announce)
                    onSuccess()
                }
                SaveOutcome.Busy -> Unit
                else -> {
                    (outcome as? SaveOutcome.Failed)?.let { Log.e("AddViewModel", "Error saving subscription", it.error) }
                    _subscriptionUiState.update {
                        it.copy(isLoading = false, error = outcome.message(R.string.add_error_save_subscription))
                    }
                }
            }
        }
    }

    /**
     * The draft's amount, unless it's finer than [currency]'s minor units (0.004 USD, from
     * an automation app): neither the form nor a saved row could hold it exactly.
     */
    private fun draftAmountIn(currency: String): String? = draftAmount?.takeIf { amount ->
        amount.toBigDecimalOrNull()?.let { it.stripTrailingZeros().scale() <= MinorUnits.digits(currency) } ?: true
    }

    // Validation helpers
    private fun validateAmount(amount: String): UiText? {
        return when {
            amount.isBlank() -> UiText.Res(R.string.add_error_amount_required)
            amount.toDoubleOrNull() == null -> UiText.Res(R.string.add_error_amount_invalid)
            amount.toDouble() <= 0 -> UiText.Res(R.string.add_error_amount_positive)
            else -> null
        }
    }

    private fun validateMerchant(merchant: String): UiText? {
        return when {
            // Optional, like the quick add sheet: a blank merchant saves as the category name.
            merchant.isBlank() -> null
            merchant.trim().length < 2 -> UiText.Res(R.string.add_error_merchant_too_short)
            else -> null
        }
    }

    private fun validateCategory(category: String): UiText? {
        return when {
            category.isBlank() -> UiText.Res(R.string.add_error_category_required)
            else -> null
        }
    }
}

private const val RULES_DEBOUNCE_MS = 300L

/** What the form says when a save didn't land. */
private fun SaveOutcome.message(failed: Int): UiText = when (this) {
    SaveOutcome.Refused -> UiText.Res(R.string.add_error_duplicate)
    is SaveOutcome.Failed -> UiText.Res(failed).also { android.util.Log.e("AddViewModel", "Save failed", error) }
    else -> UiText.Res(failed)
}

// UI State Classes
@Serializable
data class TransactionUiState(
    val amount: String = "",
    @Transient val amountError: UiText? = null,
    val transactionType: TransactionType = TransactionType.EXPENSE,
    val merchant: String = "",
    @Transient val merchantError: UiText? = null,
    val category: String = "Others",
    @Transient val categoryError: UiText? = null,
    @Contextual val date: LocalDateTime = LocalDateTime.now(),
    val notes: String = "",
    val reference: String = "",
    val tags: List<String> = emptyList(),
    /** Where the row goes once saved; a group with no id yet is created then. */
    val group: TransactionGroupEntity? = null,
    /** Whether a running trip may take the row when no [group] is picked. */
    val joinTrip: Boolean = true,
    val isRecurring: Boolean = false,
    @Transient val isLoading: Boolean = false,
    @Transient val error: UiText? = null,
    val selectedAccount: AccountBalanceEntity? = null,
    // For a TRANSFER, [selectedAccount] is the FROM account and this is the TO
    // account. Unused for all other transaction types.
    val toAccount: AccountBalanceEntity? = null,
    /** What reached [toAccount], in its currency, when that isn't the From account's; [receivedTyped] once the user set it. */
    val receivedAmount: String = "",
    val receivedTyped: Boolean = false,
    val currency: String = "INR",
    @Serializable(with = UriSerializer::class) val receiptUri: Uri? = null,
    @Transient val receiptError: UiText? = null,
    // A picked receipt is still being checked; Save waits for it.
    @Transient val checkingReceipt: Boolean = false,
    // "Scan receipt" is reading the photo, and what it then has to say (shown once).
    @Transient val scanningReceipt: Boolean = false,
    @Transient val scanMessage: UiText? = null,
    // The fields the user (or a draft) set: a scanned receipt never replaces them.
    val edited: Set<ScanField> = emptySet(),
    // The fields holding what the last scan read: a scan of another photo may replace them.
    val scanned: Set<ScanField> = emptySet(),
    val budgetImpactType: BudgetImpactType? = null,
    val budgetCategory: String? = null
) {
    // The currency the amount is saved in: a transfer moves the FROM account's money.
    val entryCurrency: String
        get() = selectedAccount?.takeIf { transactionType == TransactionType.TRANSFER }?.currency ?: currency

    /** A transfer between two currencies: the user says what left and what arrived. */
    val crossesCurrencies: Boolean
        get() = transactionType == TransactionType.TRANSFER &&
            selectedAccount != null && toAccount != null && selectedAccount.currency != toAccount.currency

    val isValid: Boolean
        get() {
            val amountOk = amount.isNotBlank() &&
                amount.toDoubleOrNull() != null &&
                amount.toDouble() > 0 &&
                amountError == null
            if (!amountOk) return false

            if (transactionType == TransactionType.TRANSFER) {
                // Transfers move money between two distinct accounts, each by an amount in
                // its own currency. No merchant needed.
                val from = selectedAccount ?: return false
                val to = toAccount ?: return false
                return from.id != to.id && (!crossesCurrencies || (receivedAmount.toBigDecimalOrNull()?.signum() ?: 0) > 0)
            }

            return category.isNotBlank() &&
                merchantError == null &&
                categoryError == null &&
                (budgetImpactType == null || budgetCategory != null)
        }
}

@Serializable
data class SubscriptionUiState(
    val serviceName: String = "",
    @Transient val serviceError: UiText? = null,
    val amount: String = "",
    @Transient val amountError: UiText? = null,
    val billingCycle: String = "Monthly",
    @Contextual val nextPaymentDate: LocalDate = LocalDate.now().plusMonths(1),
    // The built-in by its current name, should the user have renamed it (#823).
    val category: String = BuiltinCategoryNames.current("Subscriptions"),
    @Transient val categoryError: UiText? = null,
    val notes: String = "",
    @Transient val isLoading: Boolean = false,
    @Transient val error: UiText? = null,
    val currency: String = "INR",
    /**
     * Income vs Expense (#371). Income subscriptions get phantom-created
     * on schedule (wallet top-ups etc.); expense subscriptions match
     * incoming bank-debit SMS as today.
     */
    val direction: com.pennywiseai.tracker.data.database.entity.SubscriptionDirection =
        com.pennywiseai.tracker.data.database.entity.SubscriptionDirection.EXPENSE,
    /**
     * Optional funding account (#570). When set, mark-as-paid / scheduled
     * income moves this account's balance; null keeps the subscription
     * unlinked ("Manual Entry", no balance tracking).
     */
    val selectedAccount: AccountBalanceEntity? = null,
    /** Optional "Ends after N payments" (#1061), digits only; blank recurs until stopped. */
    val totalPayments: String = "",
    /** Payments already made on a plan added part way through, digits only; blank = none. */
    val paymentsMade: String = ""
) {
    /** The plan's end, or null: blank, 0, or an income (scheduled income is booked without counting). */
    val endsAfter: Int?
        get() = totalPayments.toIntOrNull()?.takeIf {
            it > 0 && direction == com.pennywiseai.tracker.data.database.entity.SubscriptionDirection.EXPENSE
        }

    /** "Already paid" has to leave at least one payment to make. */
    val paymentsMadeError: Boolean
        get() = endsAfter?.let { (paymentsMade.toIntOrNull() ?: 0) >= it } ?: false

    val isValid: Boolean
        get() = serviceName.isNotBlank() &&
            amount.isNotBlank() &&
            amount.toDoubleOrNull() != null &&
            amount.toDouble() > 0 &&
            billingCycle.isNotBlank() &&
            category.isNotBlank() &&
            serviceError == null &&
            amountError == null &&
            categoryError == null &&
            !paymentsMadeError
}

/** The fields that hold the user's typing (or a receipt), not the ones a form fills by itself. */
private fun typed(t: TransactionUiState, s: SubscriptionUiState) = Typed(
    t.amount, t.merchant, t.notes, t.reference, t.tags, t.group, t.receiptUri,
    s.serviceName, s.amount, s.notes, s.totalPayments, s.paymentsMade
)

@Serializable
private data class Typed(
    val amount: String,
    val merchant: String,
    val notes: String,
    val reference: String,
    val tags: List<String>,
    val group: TransactionGroupEntity?,
    @Serializable(with = UriSerializer::class) val receiptUri: Uri?,
    val serviceName: String,
    val subscriptionAmount: String,
    val subscriptionNotes: String,
    val totalPayments: String,
    val paymentsMade: String,
)

/** A form field "Scan receipt" can fill. */
enum class ScanField { AMOUNT, MERCHANT, CURRENCY, DATE, CATEGORY }

/** What a scan changed, as the form had it before. */
@Serializable
private data class BeforeScan(val currency: String, @Contextual val date: LocalDateTime, val category: String)

/** Both forms as saved state keeps them. Messages and work in progress aren't in it. */
@Serializable
private data class AddDraft(
    val transaction: TransactionUiState,
    val subscription: SubscriptionUiState,
    val categoryChosen: Boolean,
    val beforeScan: BeforeScan?,
    val opened: Typed,
)

private const val DRAFT_KEY = "formDraft"

private object UriSerializer : KSerializer<Uri> {
    override val descriptor = PrimitiveSerialDescriptor("Uri", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: Uri) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): Uri = Uri.parse(decoder.decodeString())
}

/** [field] set by the user: no scan replaces it, and it no longer holds a scan's reading. */
private fun TransactionUiState.userSet(field: ScanField): TransactionUiState =
    copy(edited = edited + field, scanned = scanned - field)

/** The form about to be in [newCurrency]: a scanned amount was read in another one, so it goes. */
private fun TransactionUiState.withoutScannedAmountIn(newCurrency: String): TransactionUiState =
    if (ScanField.AMOUNT in scanned && newCurrency != currency) {
        copy(amount = "", amountError = null, scanned = scanned - ScanField.AMOUNT)
    } else {
        this
    }

/** The form without what the last scan filled in, its currency, date and category back to [before] it. */
private fun TransactionUiState.withoutScan(before: BeforeScan?): TransactionUiState {
    val amountScanned = ScanField.AMOUNT in scanned
    val merchantScanned = ScanField.MERCHANT in scanned
    val currencyBack = before?.currency?.takeIf { ScanField.CURRENCY in scanned } ?: currency
    val categoryBack = before?.category?.takeIf { ScanField.CATEGORY in scanned }
    return copy(
        amount = if (amountScanned) "" else amount,
        amountError = if (amountScanned) null else amountError,
        merchant = if (merchantScanned) "" else merchant,
        merchantError = if (merchantScanned) null else merchantError,
        currency = currencyBack,
        toAccount = toAccount?.takeIf { it.currency == currencyBack },
        date = before?.date?.takeIf { ScanField.DATE in scanned } ?: date,
        category = categoryBack ?: category,
        categoryError = if (categoryBack != null) null else categoryError,
        scanned = emptySet()
    )
}
