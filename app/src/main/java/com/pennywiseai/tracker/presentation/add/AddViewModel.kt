package com.pennywiseai.tracker.presentation.add

import com.pennywiseai.tracker.ui.components.pickerDefault
import com.pennywiseai.tracker.presentation.transactions.normalizeReference
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.R
import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.receipt.ReceiptExtractor
import com.pennywiseai.tracker.data.receipt.ReceiptManager
import com.pennywiseai.tracker.data.receipt.ReceiptTextRecognizer
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.domain.model.AmountInput
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.repository.LoanRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.UnrecognizedSmsRepository
import com.pennywiseai.tracker.data.preferences.LearnedSendersStore
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore
import com.pennywiseai.tracker.data.repository.TransactionLocationRepository
import com.pennywiseai.parser.core.GenericTransactionExtractor
import com.pennywiseai.tracker.domain.usecase.AddTransactionUseCase
import com.pennywiseai.tracker.domain.usecase.AddSubscriptionUseCase
import com.pennywiseai.tracker.domain.usecase.GetCategoriesUseCase
import android.util.Log
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import javax.inject.Inject

@HiltViewModel
class AddViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val addTransactionUseCase: AddTransactionUseCase,
    private val addSubscriptionUseCase: AddSubscriptionUseCase,
    private val getCategoriesUseCase: GetCategoriesUseCase,
    private val categoryRepository: CategoryRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val budgetGroupRepository: BudgetGroupRepository,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val transactionRepository: TransactionRepository,
    private val merchantMappingRepository: MerchantMappingRepository,
    private val tagRepository: TagRepository,
    private val receiptManager: ReceiptManager,
    private val receiptTextRecognizer: ReceiptTextRecognizer,
    private val unrecognizedSmsRepository: UnrecognizedSmsRepository,
    private val learnedSendersStore: LearnedSendersStore,
    private val transactionLocationRepository: TransactionLocationRepository,
    private val transactionGroupRepository: TransactionGroupRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val trackingOnlyAccountsStore: TrackingOnlyAccountsStore,
    private val loanRepository: LoanRepository,
    private val appAuthManager: com.pennywiseai.tracker.domain.security.AppAuthManager,
    private val demoModeManager: com.pennywiseai.tracker.data.demo.DemoModeManager,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    data class PendingLoan(
        val personName: String,
        val direction: LoanDirection,
        val note: String?,
        val loanAmount: BigDecimal?
    )

    data class PendingReimbursable(
        val amount: BigDecimal,
        val dueAt: LocalDateTime,
        val remind: Boolean
    )

    private val _pendingLoan = MutableStateFlow<PendingLoan?>(null)
    val pendingLoan: StateFlow<PendingLoan?> = _pendingLoan.asStateFlow()

    private val _pendingReimbursable = MutableStateFlow<PendingReimbursable?>(null)
    val pendingReimbursable: StateFlow<PendingReimbursable?> = _pendingReimbursable.asStateFlow()

    fun updatePendingReimbursable(reimbursable: PendingReimbursable?) {
        _pendingReimbursable.value = reimbursable
    }

    private val _pendingSplits = MutableStateFlow<List<com.pennywiseai.tracker.ui.components.SplitItem>>(emptyList())
    val pendingSplits: StateFlow<List<com.pennywiseai.tracker.ui.components.SplitItem>> = _pendingSplits.asStateFlow()

    fun updatePendingSplits(splits: List<com.pennywiseai.tracker.ui.components.SplitItem>) {
        _pendingSplits.value = splits
    }

    val distinctLoanPeople: StateFlow<List<String>> = loanRepository.getAllLoans()
        .map { loans -> loans.map { it.personName }.distinct() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun updatePendingLoan(loan: PendingLoan?) {
        _pendingLoan.value = loan
    }

    /** All known transaction groups for selection. */
    val availableGroups: StateFlow<List<TransactionGroupEntity>> = transactionGroupRepository.getAllGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** All known tag names for autocomplete in the add form. */
    val allTagNames: StateFlow<List<String>> = tagRepository.observeAllTagNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val isIncomeHiddenByDefault: StateFlow<Boolean> = userPreferencesRepository.isIncomeHiddenByDefault
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun unlockIncome(
        activity: androidx.fragment.app.FragmentActivity,
        onSuccess: () -> Unit = {}
    ) {
        if (com.pennywiseai.tracker.utils.AmountPrivacy.incomeUnlocked) {
            onSuccess()
            return
        }
        appAuthManager.authenticate(
            activity = activity,
            title = appContext.getString(R.string.income_privacy_prompt_title),
            onSuccess = {
                com.pennywiseai.tracker.utils.AmountPrivacy.incomeUnlocked = true
                onSuccess()
            },
            onError = { /* ignored */ }
        )
    }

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

    // A suggestion from Unrecognized SMS (#994); its SMS row is hidden once saved.
    private val draftCurrency: String? = savedStateHandle.get<String>("currency")
    private val draftType: TransactionType? = savedStateHandle.get<String>("type")
        ?.let { name -> TransactionType.entries.firstOrNull { it.name == name } }
    private val draftDateTime: LocalDateTime? = savedStateHandle.get<String>("dateTime")
        ?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
    private val unrecognizedSmsId: Long? = savedStateHandle.get<Long>("unrecognizedSmsId")
    
    // General UI State
    private val _uiState = MutableStateFlow(AddUiState())
    val uiState: StateFlow<AddUiState> = _uiState.asStateFlow()
    
    // Transaction Tab State
    private val _transactionUiState = MutableStateFlow(TransactionUiState())
    val transactionUiState: StateFlow<TransactionUiState> = _transactionUiState.asStateFlow()

    /** Merchant name suggestions filtered by what is currently typed. */
    val merchantSuggestions: StateFlow<List<String>> = combine(
        transactionRepository.getAllMerchants(),
        _transactionUiState.map { it.merchant }.distinctUntilChanged()
    ) { merchants, query ->
        val q = query.trim()
        if (q.isEmpty()) {
            emptyList()
        } else {
            merchants
                .filter { it.isNotBlank() && it.contains(q, ignoreCase = true) }
                .distinct()
                .take(8)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private suspend fun findCategoryForMerchant(merchantName: String): String? {
        val trimmed = merchantName.trim()
        if (trimmed.isEmpty()) return null
        try {
            val pastCategory = transactionRepository.getLatestCategoryForMerchant(trimmed)
            if (pastCategory != null) {
                return pastCategory
            }
        } catch (_: Exception) {}

        return merchantMappingRepository.getCategoryForMerchant(trimmed)
    }

    fun selectMerchantSuggestion(merchant: String) {
        updateTransactionMerchant(merchant)
        viewModelScope.launch {
            val category = findCategoryForMerchant(merchant)
            if (category != null) {
                _transactionUiState.update { currentState ->
                    currentState.copy(category = category, categoryError = validateCategory(category))
                }
            }
        }
    }
    
    // Subscription Tab State
    private val _subscriptionUiState = MutableStateFlow(SubscriptionUiState())
    val subscriptionUiState: StateFlow<SubscriptionUiState> = _subscriptionUiState.asStateFlow()

    // Per-type default category placeholders (see [updateTransactionType]) — treated
    // as "unset" so a learned merchant→category mapping can fill in without
    // clobbering a category the user actually chose. (#678)
    private val DEFAULT_CATEGORY_PLACEHOLDERS =
        setOf("Others", "Shopping", "Income", "Investment")

    // Tracks the in-flight merchant→category lookup so a newer merchant/type
    // change supersedes a slower earlier one instead of landing stale. (#678)
    private var merchantSuggestionJob: Job? = null
    
    
    init {
        // Load base currency and set as default for both transaction and subscription
        viewModelScope.launch {
            val baseCurrency = userPreferencesRepository.baseCurrency.first()
            _transactionUiState.update { it.copy(currency = baseCurrency) }
            _subscriptionUiState.update { it.copy(currency = baseCurrency) }

            // If launched via "Duplicate", prefill the transaction form from the
            // source. Done after the default currency so the source's currency wins.
            sourceTransactionId?.let { prefillFromTransaction(it) }
            sharedText?.let { text ->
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
                    amount = draftAmount ?: it.amount,
                    merchant = draftMerchant ?: it.merchant,
                    category = draftCategory ?: it.category,
                    currency = draftCurrency ?: it.currency,
                    date = draftDateTime ?: it.date
                )
            }
            if (draftBankName != null || draftAccountLast4 != null) {
                selectAccount(draftBankName, draftAccountLast4)
            } else if (sourceTransactionId == null) {
                val cashAccount = accountBalanceRepository.ensureDefaultCashAccount(baseCurrency)
                _transactionUiState.update { state ->
                    if (state.selectedAccount == null) state.copy(selectedAccount = cashAccount) else state
                }
            }

            // Ensure initial expense/credit transaction has category default tag
            val current = _transactionUiState.value
            if (current.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                if (!current.tags.any { it.equals("NEEDS", true) || it.equals("WANTS", true) }) {
                    val cat = categoryRepository.getCategoryByName(current.category)
                    val defTag = cat?.defaultTag ?: "WANTS"
                    _transactionUiState.update { it.copy(tags = it.tags + defTag) }
                }
            }
        }
    }

    /**
     * Loads the given transaction and copies its editable values into the
     * transaction form as a brand-new draft. The original is never modified;
     * id/hash/receipt are intentionally not copied so saving creates a new
     * transaction. The date defaults to now (template behaviour) while all
     * other fields are copied verbatim.
     */
    private suspend fun prefillFromTransaction(transactionId: Long) {
        val source = transactionRepository.getTransactionById(transactionId) ?: return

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
                budgetCategory = source.budgetCategory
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
            // From the repository, not [accounts]: init can run this before that
            // property (declared further down) exists.
            val all = accountBalanceRepository.getAllLatestBalances().first { it.isNotEmpty() }
            val matched = if (bankName != null) {
                all.firstOrNull { it.bankName == bankName && it.accountLast4 == last4 }
            } else {
                // Only the last 4 digits are known (an SMS suggestion): link only when exactly
                // one account in the entry's currency has them, so no amount lands in another currency.
                val currency = _transactionUiState.value.currency
                all.filter { it.accountLast4 == last4 && it.currency == currency }.singleOrNull()
            } ?: return@launch
            // Don't override a selection the user may have already made.
            _transactionUiState.update { state ->
                if (state.selectedAccount == null) state.copy(selectedAccount = matched) else state
            }
        }
    }

    // Categories for dropdowns
    val categories = getCategoriesUseCase.execute()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // Transaction-tab picker: income or expense categories to match the chosen
    // type (#851), hidden ones excluded (#736) — same as the edit screen.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val transactionCategories = _transactionUiState
        .map { it.transactionType }
        .distinctUntilChanged()
        .flatMapLatest { type ->
            when (type) {
                TransactionType.EXPENSE, TransactionType.TRANSFER, TransactionType.CREDIT ->
                    categoryRepository.getVisibleExpenseCategories()
                TransactionType.INCOME ->
                    categoryRepository.getVisibleIncomeCategories()
                TransactionType.INVESTMENT ->
                    categoryRepository.getVisibleInvestmentCategories()
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    // All accounts for selection in manual transaction entry (excluding ignored and hidden accounts)
    val accounts = combine(
        accountBalanceRepository.getAllLatestBalances(),
        ignoredAccountsStore.keysFlow,
        trackingOnlyAccountsStore.keysFlow
    ) { list, ignoredKeys, trackingOnlyKeys ->
        list.filterNot {
            val key = TrackingOnlyAccountsStore.keyFor(it.bankName, it.accountLast4)
            key in ignoredKeys || key in trackingOnlyKeys
        }
    }.stateIn(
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

    // Transaction Tab Functions
    fun updateSelectedAccount(account: AccountBalanceEntity?) {
        _transactionUiState.update { currentState ->
            // For a TRANSFER, the FROM account drives the entry currency so the
            // two figures can't silently disagree (we never sum across currencies).
            val currency = if (currentState.transactionType == TransactionType.TRANSFER && account != null) {
                account.currency
            } else {
                currentState.currency
            }
            currentState.copy(selectedAccount = account, currency = currency)
        }
    }

    /** The TO account for a TRANSFER (see [updateSelectedAccount] for FROM). */
    fun updateToAccount(account: AccountBalanceEntity?) {
        _transactionUiState.update { currentState ->
            currentState.copy(toAccount = account)
        }
    }

    // Transaction Tab Functions
    fun updateTransactionAmount(amount: String) {
        val current = _transactionUiState.value.amount
        val validAmount = AmountInput.normalize(amount, decimalComma = false) ?: current

        _transactionUiState.update { currentState ->
            val parsed = AmountInput.value(
                validAmount,
                com.pennywiseai.tracker.utils.CurrencyFormatter.fractionDigits(currentState.currency)
            )
            val existingReimb = _pendingReimbursable.value
            if (existingReimb != null && parsed != null && parsed.signum() > 0 && existingReimb.amount > parsed) {
                _pendingReimbursable.value = existingReimb.copy(amount = parsed)
            }
            currentState.copy(
                amount = validAmount,
                amountError = validateAmount(validAmount)
            )
        }
    }
    
    fun updateTransactionType(type: TransactionType) {
        val targetCategory = when (type) {
            TransactionType.INCOME -> "Income"
            TransactionType.EXPENSE -> if (_transactionUiState.value.transactionType == TransactionType.TRANSFER || _transactionUiState.value.category.isBlank()) "Others" else _transactionUiState.value.category
            TransactionType.INVESTMENT -> "Investment"
            TransactionType.CREDIT -> if (_transactionUiState.value.transactionType == TransactionType.TRANSFER || _transactionUiState.value.category.isBlank()) "Shopping" else _transactionUiState.value.category
            TransactionType.TRANSFER -> ""
        }
        val isExpOrCredit = type in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
        if (!isExpOrCredit) {
            _pendingReimbursable.value = null
        }

        _transactionUiState.update { currentState ->
            currentState.copy(
                transactionType = type,
                category = targetCategory,
                budgetImpactType = if (type != TransactionType.INCOME) null else currentState.budgetImpactType,
                budgetCategory = if (type != TransactionType.INCOME) null else currentState.budgetCategory,
                // The To account only applies to a transfer — drop it when leaving
                // TRANSFER so a stale selection can't silently pre-fill a later one.
                toAccount = if (type == TransactionType.TRANSFER) currentState.toAccount else null
            )
        }

        if (isExpOrCredit) {
            viewModelScope.launch {
                val cat = categoryRepository.getCategoryByName(targetCategory)
                val defTag = cat?.defaultTag ?: "WANTS"
                _transactionUiState.update { state ->
                    if (!state.tags.any { it.equals("NEEDS", true) || it.equals("WANTS", true) }) {
                        state.copy(tags = state.tags + defTag)
                    } else {
                        state
                    }
                }
            }
        }
    }
    
    fun updateTransactionMerchant(merchant: String) {
        _transactionUiState.update { currentState ->
            currentState.copy(
                merchant = merchant,
                merchantError = validateMerchant(merchant)
            )
        }
        // Suggest the category previously learned for this merchant (#678) — the
        // same mapping SMS parsing already applies. Only fills in when the user
        // hasn't chosen a specific category yet (still a per-type default), so an
        // explicit choice is never overridden.
        merchantSuggestionJob?.cancel() // supersede any slower in-flight lookup
        val name = merchant.trim()
        if (name.isEmpty()) return
        val typeAtRequest = _transactionUiState.value.transactionType
        merchantSuggestionJob = viewModelScope.launch {
            val mapped = findCategoryForMerchant(name) ?: return@launch
            _transactionUiState.update { currentState ->
                // When merchant matches what's typed, update to the most recent category
                if (currentState.merchant.trim().equals(name, ignoreCase = true) &&
                    currentState.transactionType == typeAtRequest
                ) {
                    currentState.copy(category = mapped, categoryError = validateCategory(mapped))
                } else {
                    currentState
                }
            }
        }
    }
    
    fun updateTransactionCategory(category: String) {
        _transactionUiState.update { currentState ->
            currentState.copy(
                category = category,
                categoryError = validateCategory(category)
            )
        }
        val isExpOrCredit = _transactionUiState.value.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
        if (isExpOrCredit) {
            viewModelScope.launch {
                val cat = categoryRepository.getCategoryByName(category)
                val defTag = cat?.defaultTag ?: "WANTS"
                _transactionUiState.update { state ->
                    if (!state.tags.any { it.equals("NEEDS", true) || it.equals("WANTS", true) }) {
                        state.copy(tags = state.tags + defTag)
                    } else {
                        state
                    }
                }
            }
        }
    }
    
    /**
     * "Add category" from the picker (#835): creates a category of the current
     * type and selects it. A same-name category of the other type is reported
     * on the field rather than selected, since the picker would filter it out.
     */
    fun createAndSelectCategory(name: String, color: String, icon: String?, parentId: Long? = null, defaultTag: String? = null, onDone: () -> Unit = {}) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) { onDone(); return }
        val txType = _transactionUiState.value.transactionType
        val isIncome = txType == TransactionType.INCOME
        val isInvestment = txType == TransactionType.INVESTMENT
        viewModelScope.launch {
            try {
                val existing = categoryRepository.getCategoryByName(trimmed)
                if (existing != null && (existing.isIncome != isIncome || existing.isInvestment != isInvestment)) {
                    _transactionUiState.update {
                        it.copy(
                            categoryError = UiText.Res(
                                if (existing.isInvestment) R.string.category_investments
                                else if (existing.isIncome) R.string.txn_detail_error_category_exists_income
                                else R.string.txn_detail_error_category_exists_expense,
                                listOf(trimmed)
                            )
                        )
                    }
                    return@launch
                }
                if (existing != null && parentId != null && existing.parentId != parentId) {
                    // Reusing it would silently drop the parent the user picked.
                    _transactionUiState.update {
                        it.copy(categoryError = UiText.Res(R.string.txn_detail_error_category_exists_other_parent, listOf(trimmed)))
                    }
                    return@launch
                }
                when {
                    existing == null -> categoryRepository.createCategory(trimmed, color, isIncome, isInvestment, icon, parentId, defaultTag)
                    // Re-adding a hidden category brings it back, so the selection
                    // is one the picker actually offers. The cascading toggle also
                    // restores its sub-categories / parent, like Settings does (#374).
                    existing.isHidden -> categoryRepository.toggleCategoryHidden(existing.id)
                }
                updateTransactionCategory(trimmed)
            } catch (e: Exception) {
                _transactionUiState.update {
                    it.copy(categoryError = UiText.Res(R.string.txn_detail_error_create_category, listOf(e.message.toString())))
                }
            } finally {
                onDone()
            }
        }
    }

    fun updateTransactionDate(dateMillis: Long) {
        val instant = Instant.ofEpochMilli(dateMillis)
        val localDate = instant.atZone(ZoneId.systemDefault()).toLocalDate()
        val currentTime = _transactionUiState.value.date.toLocalTime()
        val newDateTime = LocalDateTime.of(localDate, currentTime)
        
        _transactionUiState.update { currentState ->
            currentState.copy(date = newDateTime)
        }
    }
    
    fun updateTransactionTime(hour: Int, minute: Int) {
        val currentDate = _transactionUiState.value.date.toLocalDate()
        val newDateTime = currentDate.atTime(hour, minute)
        
        _transactionUiState.update { currentState ->
            currentState.copy(date = newDateTime)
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
        val isNeeds = trimmed.equals("NEEDS", ignoreCase = true)
        val isWants = trimmed.equals("WANTS", ignoreCase = true)
        val canonicalTag = if (isNeeds) "NEEDS" else if (isWants) "WANTS" else trimmed
        _transactionUiState.update { currentState ->
            var newTags = currentState.tags
            if (isNeeds) {
                newTags = newTags.filterNot { it.equals("WANTS", ignoreCase = true) }
            } else if (isWants) {
                newTags = newTags.filterNot { it.equals("NEEDS", ignoreCase = true) }
            }
            if (newTags.any { it.equals(canonicalTag, ignoreCase = true) }) {
                currentState.copy(tags = newTags)
            } else {
                currentState.copy(tags = newTags + canonicalTag)
            }
        }
    }

    fun removeTransactionTag(tag: String) {
        _transactionUiState.update { currentState ->
            currentState.copy(tags = currentState.tags.filterNot { it.equals(tag, ignoreCase = true) })
        }
    }

    fun setTransactionTags(tags: List<String>) {
        val sanitized = if (tags.any { it.equals("NEEDS", ignoreCase = true) } &&
            tags.any { it.equals("WANTS", ignoreCase = true) }) {
            tags.filterNot { it.equals("WANTS", ignoreCase = true) }
        } else {
            tags
        }
        _transactionUiState.update { it.copy(tags = sanitized) }
    }
    
    fun updateTransactionRecurring(isRecurring: Boolean) {
        _transactionUiState.update { currentState ->
            currentState.copy(isRecurring = isRecurring)
        }
    }

    fun updateTransactionCurrency(currency: String) {
        _transactionUiState.update { currentState ->
            currentState.copy(currency = currency)
        }
    }

    // The check of the receipt last picked; a newer pick or a removal cancels it.
    private var receiptCheck: Job? = null

    fun updateReceiptUri(uri: Uri?) {
        receiptCheck?.cancel()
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

    /** Stops checking the file just picked (a provider can stall); a receipt already accepted stays. */
    fun cancelReceiptCheck() {
        receiptCheck?.cancel()
        _transactionUiState.update { it.copy(checkingReceipt = false) }
    }

    private var receiptScanJob: Job? = null

    /**
     * Attaches [uri] and runs on-device Tesseract OCR (enabled on both standard and fdroid
     * flavors) to fill empty amount, merchant, currency, and date fields. User-entered fields
     * are never overwritten.
     */
    fun scanReceipt(uri: Uri) {
        receiptScanJob?.cancel()
        receiptCheck?.cancel()
        _transactionUiState.update {
            it.copy(receiptUri = uri, receiptError = null, checkingReceipt = false, scanningReceipt = true, receiptScanMessage = null)
        }
        receiptScanJob = viewModelScope.launch {
            val lines = runCatching { receiptTextRecognizer.recognize(uri) }.getOrNull()
            if (lines.isNullOrEmpty()) {
                _transactionUiState.update {
                    it.copy(
                        scanningReceipt = false,
                        receiptScanMessage = UiText.Res(R.string.add_receipt_scan_failed)
                    )
                }
                return@launch
            }
            val current = _transactionUiState.value
            val scan = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    ReceiptExtractor.extract(
                        lines = lines,
                        knownMerchants = emptyList(),
                        currency = current.currency
                    )
                }
            }.getOrNull()
            if (scan == null || scan.isEmpty) {
                android.util.Log.d("ReceiptOcr", "OCR extracted empty scan (lines=${lines.size}, formCurrency=${current.currency})")
                _transactionUiState.update {
                    it.copy(
                        scanningReceipt = false,
                        receiptScanMessage = UiText.Res(R.string.add_receipt_scan_failed)
                    )
                }
                return@launch
            }
            android.util.Log.d(
                "ReceiptOcr",
                "OCR scan lines=${lines.size} hasAmount=${scan.amount != null} hasMerchant=${scan.merchant != null} hasDate=${scan.date != null} currencies=${scan.currencies}"
            )
            var filledAny = false
            var skippedCurrency = false
            _transactionUiState.update { state ->
                val sameCurrency = scan.currency == null || scan.currency == state.currency
                val canSetCurrency = scan.currency != null && scan.currency != state.currency && state.selectedAccount == null && state.amount.isBlank()
                val nextCurrency = if (canSetCurrency) { filledAny = true; scan.currency!! } else state.currency
                val nextAmount = if (
                    (state.amount.isBlank() || state.amount == "0" || state.amount == "0.00") &&
                    scan.amount != null
                ) {
                    if (sameCurrency || canSetCurrency) {
                        filledAny = true
                        scan.amount.stripTrailingZeros().toPlainString()
                    } else {
                        skippedCurrency = true
                        state.amount
                    }
                } else state.amount
                val nextMerchant = if (state.merchant.isBlank() && !scan.merchant.isNullOrBlank()) {
                    filledAny = true
                    scan.merchant
                } else state.merchant
                val nextDate = if (scan.date != null && state.date.toLocalDate() == LocalDate.now()) {
                    filledAny = true
                    scan.date.atTime(state.date.toLocalTime())
                } else state.date
                state.copy(
                    currency = nextCurrency,
                    amount = nextAmount,
                    merchant = nextMerchant,
                    date = nextDate,
                    scanningReceipt = false,
                    receiptScanMessage = when {
                        skippedCurrency -> UiText.Res(R.string.add_receipt_scan_other_currency)
                        filledAny -> UiText.Res(R.string.add_receipt_scan_filled)
                        else -> UiText.Res(R.string.add_receipt_scan_kept)
                    }
                )
            }
        }
    }

    fun clearReceiptScanMessage() {
        _transactionUiState.update { it.copy(receiptScanMessage = null) }
    }

    fun createCameraUri(): Uri = receiptManager.createCameraUri()
    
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

    fun setLocation(latitude: Double?, longitude: Double?, accuracy: Float? = null) {
        _transactionUiState.update {
            it.copy(latitude = latitude, longitude = longitude, locationAccuracy = accuracy)
        }
    }

    fun getCurrentLocation(): Pair<Double, Double>? {
        val loc = transactionLocationRepository.getCurrentLocation()
        if (loc != null) {
            return loc.latitude to loc.longitude
        }
        try {
            val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            if (lm != null) {
                val providers = lm.getProviders(true)
                var best: android.location.Location? = null
                for (p in providers) {
                    val l = try { lm.getLastKnownLocation(p) } catch (_: SecurityException) { null } ?: continue
                    if (best == null || l.time > best.time) best = l
                }
                if (best != null) {
                    return best.latitude to best.longitude
                }
            }
        } catch (_: Exception) {}
        return null
    }

    fun captureCurrentLocation() {
        val loc = transactionLocationRepository.getCurrentLocation()
        if (loc != null) {
            setLocation(loc.latitude, loc.longitude, loc.accuracy)
        } else {
            try {
                val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
                if (lm != null) {
                    val providers = lm.getProviders(true)
                    var best: android.location.Location? = null
                    for (p in providers) {
                        val l = try { lm.getLastKnownLocation(p) } catch (_: SecurityException) { null } ?: continue
                        if (best == null || l.time > best.time) best = l
                    }
                    if (best != null) {
                        setLocation(best.latitude, best.longitude, if (best.hasAccuracy()) best.accuracy else null)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun removeLocation() {
        setLocation(null, null, null)
    }

    fun setExcludedFromAnalytics(excluded: Boolean) {
        _transactionUiState.update { it.copy(excludedFromAnalytics = excluded) }
    }

    fun selectGroup(groupId: Long?) {
        _transactionUiState.update { it.copy(selectedGroupId = groupId) }
    }

    fun createAndSelectGroup(name: String, note: String? = null, onCreated: () -> Unit = {}) {
        viewModelScope.launch {
            val groupId = transactionGroupRepository.createGroup(name, note)
            selectGroup(groupId)
            onCreated()
        }
    }

    fun saveTransaction(onSuccess: () -> Unit) {
        val state = _transactionUiState.value
        if (state.checkingReceipt) return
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
                from == null || to == null -> {
                    _transactionUiState.update { it.copy(error = UiText.Res(R.string.add_error_transfer_select_accounts)) }
                    return
                }
                from.id == to.id -> {
                    _transactionUiState.update { it.copy(error = UiText.Res(R.string.add_error_transfer_same_account)) }
                    return
                }
                from.currency != to.currency -> {
                    _transactionUiState.update { it.copy(error = UiText.Res(R.string.add_error_transfer_currency)) }
                    return
                }
            }
        }

        if (demoModeManager.isDemoActive) {
            android.widget.Toast.makeText(appContext, "Transaction not created - Demo Mode on", android.widget.Toast.LENGTH_SHORT).show()
            onSuccess()
            return
        }

        if (isTransfer) {
            val from = state.selectedAccount!!
            val to = state.toAccount!!
            saveTransferInternal(state, from, to, onSuccess)
            return
        }

        viewModelScope.launch {
            try {
                _transactionUiState.update { it.copy(isLoading = true) }

                val amount = AmountInput.value(
                    state.amount,
                    com.pennywiseai.tracker.utils.CurrencyFormatter.fractionDigits(state.currency)
                ) ?: BigDecimal(state.amount)
                val selectedAccount = state.selectedAccount

                val receiptPath = state.receiptUri?.let { uri ->
                    receiptManager.saveReceipt(uri) ?: run {
                        // Don't save it quietly without the receipt the user attached.
                        _transactionUiState.update {
                            it.copy(isLoading = false, receiptError = UiText.Res(R.string.add_receipt_save_failed))
                        }
                        return@launch
                    }
                }

                val isTrackingOnly = selectedAccount != null &&
                    trackingOnlyAccountsStore.isTrackingOnly(selectedAccount.bankName, selectedAccount.accountLast4)

                val newTxId = addTransactionUseCase.execute(
                    amount = amount,
                    merchant = state.merchant.trim(),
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
                    excludedFromAnalytics = state.excludedFromAnalytics || isTrackingOnly
                )

                if (state.merchant.isNotBlank()) {
                    merchantMappingRepository.setMapping(state.merchant.trim(), state.category)
                }

                if (newTxId != -1L) {
                    if (state.latitude != null && state.longitude != null) {
                        transactionLocationRepository.saveLocation(
                            newTxId,
                            state.latitude,
                            state.longitude,
                            state.locationAccuracy
                        )
                    } else if (userPreferencesRepository.recordTransactionLocation.first()) {
                        transactionLocationRepository.captureAndSaveCurrentLocation(newTxId)
                    }

                    if (state.selectedGroupId != null) {
                        transactionGroupRepository.addTransactionToGroup(newTxId, state.selectedGroupId)
                    }

                    val loan = _pendingLoan.value
                    if (loan != null) {
                        val contribution = (loan.loanAmount ?: amount).let { input ->
                            when {
                                input <= BigDecimal.ZERO -> amount
                                input > amount -> amount
                                else -> input
                            }
                        }
                        val oppositeDirection = if (loan.direction == LoanDirection.LENT) LoanDirection.BORROWED else LoanDirection.LENT
                        val oppositeLoan = loanRepository.findActiveLoanForPerson(loan.personName, oppositeDirection, state.currency)
                            ?.takeIf { it.remainingAmount.signum() > 0 }

                        if (oppositeLoan != null) {
                            loanRepository.recordRepayment(oppositeLoan.id, newTxId, contribution, loan.note)
                        } else {
                            val existingLoan = loanRepository.findActiveLoanForPerson(loan.personName, loan.direction, state.currency)
                            if (existingLoan != null) {
                                loanRepository.addToExistingLoan(existingLoan.id, contribution, newTxId, loan.note)
                            } else {
                                loanRepository.createLoan(
                                    personName = loan.personName,
                                    direction = loan.direction,
                                    amount = contribution,
                                    currency = state.currency,
                                    note = loan.note,
                                    sourceTransactionId = newTxId
                                )
                            }
                        }
                    }

                    val splits = _pendingSplits.value
                    if (splits.isNotEmpty()) {
                        val splitEntities = splits.map { split ->
                            com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity(
                                id = split.id,
                                transactionId = newTxId,
                                category = split.category,
                                amount = split.amount
                            )
                        }
                        transactionRepository.saveSplits(newTxId, splitEntities)
                    }

                    val pendingReimb = _pendingReimbursable.value
                    if (pendingReimb != null && state.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                        val capped = pendingReimb.amount.min(amount)
                        transactionRepository.updateReimbursable(newTxId, capped, pendingReimb.dueAt, pendingReimb.remind)
                        com.pennywiseai.tracker.worker.ReimbursableReminderWorker.schedule(
                            appContext, newTxId, pendingReimb.dueAt, pendingReimb.remind
                        )
                    }
                }

                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(appContext)
                bookedFromSuggestion(selectedAccount)

                onSuccess()
            } catch (e: Exception) {
                _transactionUiState.update { currentState ->
                    currentState.copy(
                        isLoading = false,
                        error = e.message?.let { UiText.Plain(it) } ?: UiText.Res(R.string.add_error_save_transaction)
                    )
                }
            }
        }
    }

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
            try {
                _transactionUiState.update { it.copy(isLoading = true, error = null) }

                val amount = AmountInput.value(
                    state.amount,
                    com.pennywiseai.tracker.utils.CurrencyFormatter.fractionDigits(from.currency)
                ) ?: BigDecimal(state.amount)
                val txId = addTransactionUseCase.executeTransfer(
                    amount = amount,
                    date = state.date,
                    notes = state.notes.takeIf { it.isNotBlank() },
                    reference = normalizeReference(state.reference),
                    tags = state.tags,
                    currency = from.currency,
                    fromBankName = from.bankName,
                    fromLast4 = from.accountLast4,
                    toBankName = to.bankName,
                    toLast4 = to.accountLast4
                )

                if (txId != -1L) {
                    if (state.latitude != null && state.longitude != null) {
                        transactionLocationRepository.saveLocation(
                            txId,
                            state.latitude,
                            state.longitude,
                            state.locationAccuracy
                        )
                    } else if (userPreferencesRepository.recordTransactionLocation.first()) {
                        transactionLocationRepository.captureAndSaveCurrentLocation(txId)
                    }

                    if (state.selectedGroupId != null) {
                        transactionGroupRepository.addTransactionToGroup(txId, state.selectedGroupId)
                    }

                    if (state.excludedFromAnalytics) {
                        transactionRepository.setExcludedFromAnalytics(txId, true)
                    }
                }
                // A suggestion saved as a transfer is handled too (#994).
                // The SMS speaks for one leg: the receiving account for a credit, the paying one otherwise.
                bookedFromSuggestion(if (draftType == TransactionType.INCOME) to else from)

                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(appContext)

                onSuccess()
            } catch (e: Exception) {
                _transactionUiState.update { currentState ->
                    currentState.copy(
                        isLoading = false,
                        error = e.message?.let { UiText.Plain(it) } ?: UiText.Res(R.string.add_error_save_transfer)
                    )
                }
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
            currentState.copy(
                billingCycle = cycle,
                billingCycleError = null
            )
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
        val instant = Instant.ofEpochMilli(dateMillis)
        val localDate = instant.atZone(ZoneId.systemDefault()).toLocalDate()
        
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

    fun updateSubscriptionCurrency(currency: String) {
        _subscriptionUiState.update { currentState ->
            currentState.copy(currency = currency)
        }
    }

    fun updateSubscriptionTotalPayments(count: String) {
        _subscriptionUiState.update { it.copy(totalPayments = count.filter { c -> c.isDigit() }.take(3)) }
    }

    fun updateSubscriptionPaymentsMade(count: String) {
        _subscriptionUiState.update { it.copy(paymentsMade = count.filter { c -> c.isDigit() }.take(3)) }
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
        Log.d("AddViewModel", "saveSubscription called with state: $state")
        
        // Validate all fields
        val serviceError = if (state.serviceName.isBlank()) UiText.Res(R.string.add_error_service_required) else null
        val amountError = validateAmount(state.amount)
        val categoryError = validateCategory(state.category)
        
        Log.d("AddViewModel", "Validation - serviceError: $serviceError, amountError: $amountError, categoryError: $categoryError")
        
        if (serviceError != null || amountError != null || categoryError != null || state.paymentsMadeError) {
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
            try {
                Log.d("AddViewModel", "Starting to save subscription...")
                _subscriptionUiState.update { it.copy(isLoading = true) }
                
                val amount = BigDecimal(state.amount)
                Log.d("AddViewModel", "Calling addSubscriptionUseCase.execute with: " +
                    "merchantName=${state.serviceName.trim()}, amount=$amount, " +
                    "nextPaymentDate=${state.nextPaymentDate}, billingCycle=${state.billingCycle}, " +
                    "category=${state.category}")
                
                val subscriptionId = addSubscriptionUseCase.execute(
                    merchantName = state.serviceName.trim(),
                    amount = amount,
                    nextPaymentDate = state.nextPaymentDate,
                    billingCycle = state.billingCycle,
                    category = state.category,
                    autoRenewal = false, // Not implemented yet
                    paymentReminder = false, // Not implemented yet
                    notes = state.notes.takeIf { it.isNotBlank() },
                    currency = state.currency,
                    direction = state.direction,
                    bankName = state.selectedAccount?.bankName,
                    accountLast4 = state.selectedAccount?.accountLast4,
                    totalPayments = state.endsAfter,
                    paymentsMade = state.paymentsMade.toIntOrNull() ?: 0
                )
                
                Log.d("AddViewModel", "Subscription saved successfully with ID: $subscriptionId")
                onSuccess()
            } catch (e: Exception) {
                Log.e("AddViewModel", "Error saving subscription", e)
                e.printStackTrace()
                _subscriptionUiState.update { currentState ->
                    currentState.copy(
                        isLoading = false,
                        error = e.message?.let { UiText.Plain(it) } ?: UiText.Res(R.string.add_error_save_subscription)
                    )
                }
            } finally {
                _subscriptionUiState.update { it.copy(isLoading = false) }
            }
        }
    }
    
    
    // Validation helpers
    private fun validateAmount(amount: String): UiText? {
        val digits = com.pennywiseai.tracker.utils.CurrencyFormatter.fractionDigits(_transactionUiState.value.currency)
        val parsed = AmountInput.value(amount, digits)
        return when {
            amount.isBlank() -> UiText.Res(R.string.add_error_amount_required)
            parsed == null -> UiText.Res(R.string.add_error_amount_invalid)
            parsed <= BigDecimal.ZERO -> UiText.Res(R.string.add_error_amount_positive)
            else -> null
        }
    }
    
    private fun validateMerchant(merchant: String): UiText? {
        return when {
            merchant.isBlank() -> UiText.Res(R.string.add_error_merchant_required)
            merchant.length < 2 -> UiText.Res(R.string.add_error_merchant_too_short)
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

// UI State Classes
data class AddUiState(
    val currentTab: Int = 0
)

data class TransactionUiState(
    val amount: String = "",
    val amountError: UiText? = null,
    val transactionType: TransactionType = TransactionType.EXPENSE,
    val merchant: String = "",
    val merchantError: UiText? = null,
    val category: String = "Others",
    val categoryError: UiText? = null,
    val date: LocalDateTime = LocalDateTime.now(),
    val notes: String = "",
    val reference: String = "",
    val tags: List<String> = emptyList(),
    val isRecurring: Boolean = false,
    val isLoading: Boolean = false,
    val error: UiText? = null,
    val selectedAccount: AccountBalanceEntity? = null,
    // For a TRANSFER, [selectedAccount] is the FROM account and this is the TO
    // account. Unused for all other transaction types.
    val toAccount: AccountBalanceEntity? = null,
    val currency: String = "INR",
    val receiptUri: Uri? = null,
    val receiptError: UiText? = null,
    // A picked receipt is still being checked; Save waits for it.
    val checkingReceipt: Boolean = false,
    // On-device Tesseract OCR is reading the attached receipt photo (#1492).
    val scanningReceipt: Boolean = false,
    val receiptScanMessage: UiText? = null,
    val budgetImpactType: BudgetImpactType? = null,
    val budgetCategory: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationAccuracy: Float? = null,
    val excludedFromAnalytics: Boolean = false,
    val selectedGroupId: Long? = null
) {
    val isValid: Boolean
        get() {
            val parsed = AmountInput.value(
                amount,
                com.pennywiseai.tracker.utils.CurrencyFormatter.fractionDigits(currency)
            )
            val amountOk = amount.isNotBlank() &&
                    parsed != null &&
                    parsed > BigDecimal.ZERO &&
                    amountError == null
            if (!amountOk) return false

            if (transactionType == TransactionType.TRANSFER) {
                // Transfers move money between two distinct accounts of the same
                // currency (we never sum across currencies). No merchant needed.
                val from = selectedAccount ?: return false
                val to = toAccount ?: return false
                return from.id != to.id && from.currency == to.currency
            }

            return merchant.isNotBlank() &&
                    category.isNotBlank() &&
                    merchantError == null &&
                    categoryError == null &&
                    (budgetImpactType == null || budgetCategory != null)
        }
}

data class SubscriptionUiState(
    val serviceName: String = "",
    val serviceError: UiText? = null,
    val amount: String = "",
    val amountError: UiText? = null,
    val billingCycle: String = "Monthly",
    val billingCycleError: UiText? = null,
    val nextPaymentDate: LocalDate = LocalDate.now().plusMonths(1),
    val category: String = "Subscriptions",
    val categoryError: UiText? = null,
    val notes: String = "",
    val isLoading: Boolean = false,
    val error: UiText? = null,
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
