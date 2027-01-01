package com.pennywiseai.tracker.presentation.transactions

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.editPartsEnteredPair
import com.pennywiseai.tracker.data.database.rules.isPairedTransferLeg
import com.pennywiseai.tracker.data.events.MascotMoment
import com.pennywiseai.tracker.data.events.MascotMoments
import com.pennywiseai.tracker.data.ledger.BalanceDiscrepancy
import com.pennywiseai.tracker.data.ledger.MissingAccounts
import com.pennywiseai.tracker.data.ledger.resolvedCurrency
import com.pennywiseai.tracker.data.mapper.withTransferAccount
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.receipt.ReceiptFiles
import com.pennywiseai.tracker.data.receipt.ReceiptManager
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.AddForPick
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.CreditChoice
import com.pennywiseai.tracker.data.repository.LoanRepository
import com.pennywiseai.tracker.data.repository.MerchantAliasRepository
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.UnusedCredit
import com.pennywiseai.tracker.data.repository.keepReimbursement
import com.pennywiseai.tracker.data.repository.mappingFits
import com.pennywiseai.tracker.domain.loan.LoanCurrencyRules
import com.pennywiseai.tracker.domain.loan.LoanOverflow
import com.pennywiseai.tracker.domain.loan.LoanOverflowPrompt
import com.pennywiseai.tracker.domain.model.effectiveProfileId
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.domain.usecase.DeleteTransactionUseCase
import com.pennywiseai.tracker.domain.usecase.LearnCategoryUseCase
import com.pennywiseai.tracker.presentation.add.message
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.ui.components.SplitItem
import com.pennywiseai.tracker.ui.components.pickerDefault
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.SmsReportUrlBuilder
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDateTime
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class TransactionDetailViewModel @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val merchantMappingRepository: MerchantMappingRepository,
    private val merchantAliasRepository: MerchantAliasRepository,
    private val categoryRepository: CategoryRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val loanRepository: LoanRepository,
    private val budgetGroupRepository: BudgetGroupRepository,
    private val transactionGroupRepository: TransactionGroupRepository,
    private val tagRepository: TagRepository,
    private val currencyConversionService: CurrencyConversionService,
    private val userPreferencesRepository: CurrencyPreferences,
    private val receiptManager: ReceiptManager,
    private val deleteTransactionUseCase: DeleteTransactionUseCase,
    private val ruleRepository: com.pennywiseai.tracker.domain.repository.RuleRepository,
    private val detectBalanceDiscrepancy: com.pennywiseai.tracker.domain.usecase.DetectBalanceDiscrepancyUseCase,
    private val goalRepository: com.pennywiseai.tracker.data.repository.GoalRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val mascotMoments: MascotMoments,
    private val ruleEngine: RuleEngine = RuleEngine(),
) : ViewModel() {

    private val _transaction = MutableStateFlow<TransactionEntity?>(null)
    val transaction: StateFlow<TransactionEntity?> = _transaction.asStateFlow()

    /**
     * Whether the open row has money back linked to a live row (#1525). A link to a row in
     * the trash counts nowhere and can't be unlinked from here, so it hides nothing.
     * Such a row can't also be a loan, split, saving or refund with a budget impact, so
     * those choices are hidden rather than refused.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val hasMoneyBack: StateFlow<Boolean> = _transaction
        .map { it?.let { t -> Triple(t.id, t.refundedTotal, t.refundLinkedTotal) } }
        .distinctUntilChanged()
        .mapLatest { key ->
            key != null && transactionRepository.moneyBackLinkSides(key.first).let { it.asPurchase || it.asRefund }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _primaryCurrency = MutableStateFlow("INR")
    val primaryCurrency: StateFlow<String> = _primaryCurrency.asStateFlow()

    private val _convertedAmount = MutableStateFlow<BigDecimal?>(null)
    val convertedAmount: StateFlow<BigDecimal?> = _convertedAmount.asStateFlow()

    private val _accountProfileId = MutableStateFlow<Long?>(null)
    val accountProfileId: StateFlow<Long?> = _accountProfileId.asStateFlow()

    // The reported balance is in the account's currency, which can differ from the
    // transaction's (e.g. a USD card purchase on an INR account).
    private val _accountCurrency = MutableStateFlow<String?>(null)
    val accountCurrency: StateFlow<String?> = _accountCurrency.asStateFlow()

    private val _isEditMode = MutableStateFlow(false)
    val isEditMode: StateFlow<Boolean> = _isEditMode.asStateFlow()

    private val _editableTransaction = MutableStateFlow<TransactionEntity?>(null)
    val editableTransaction: StateFlow<TransactionEntity?> = _editableTransaction.asStateFlow()

    // Tags ----------------------------------------------------------------
    // Read-only set of tag names on the currently loaded transaction.
    val transactionTags: StateFlow<List<String>> = _transaction
        .flatMapLatest { tx ->
            if (tx == null) flowOf(emptyList())
            else tagRepository.observeTagNamesForTransaction(tx.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Names of the rules that ran on this transaction (#1643). */
    val appliedRules: StateFlow<List<String>> = _transaction
        .flatMapLatest { tx ->
            if (tx == null) flowOf(emptyList())
            else ruleRepository.observeRuleNamesForTransaction(tx.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // All known tag names, for autocomplete in the editor.
    val allTagNames: StateFlow<List<String>> = tagRepository.observeAllTagNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Working copy of tags while in edit mode (persisted on save).
    private val _editableTags = MutableStateFlow<List<String>>(emptyList())
    val editableTags: StateFlow<List<String>> = _editableTags.asStateFlow()

    private val _isSaving = MutableStateFlow(false)
    val isSaving: StateFlow<Boolean> = _isSaving.asStateFlow()

    private val _saveSuccess = MutableStateFlow(false)
    val saveSuccess: StateFlow<Boolean> = _saveSuccess.asStateFlow()

    private val _errorMessage = MutableStateFlow<UiText?>(null)
    val errorMessage: StateFlow<UiText?> = _errorMessage.asStateFlow()

    private val _applyToAllFromMerchant = MutableStateFlow(false)
    val applyToAllFromMerchant: StateFlow<Boolean> = _applyToAllFromMerchant.asStateFlow()

    // #752: "apply these tags to future transactions from this merchant" — saved
    // as a rule (MERCHANT = name → ADD_TAG …) so the SMS paths handle it.
    private val _applyTagsToAllFromMerchant = MutableStateFlow(false)
    val applyTagsToAllFromMerchant: StateFlow<Boolean> = _applyTagsToAllFromMerchant.asStateFlow()

    private val _updateExistingTransactions = MutableStateFlow(false)
    val updateExistingTransactions: StateFlow<Boolean> = _updateExistingTransactions.asStateFlow()

    // Display alias for this merchant (#583). Empty = no alias / cleared.
    private val _merchantAlias = MutableStateFlow("")
    val merchantAlias: StateFlow<String> = _merchantAlias.asStateFlow()
    // The alias that was loaded when edit mode opened, so save can tell
    // "set/changed" from "cleared" from "untouched".
    private var _originalMerchantAlias: String = ""

    // Alias to render in the detail header for the loaded transaction's merchant
    // (#583). Resolved here (the detail screen sits outside the merchant-display
    // CompositionLocal provider) and reactive so it updates right after a save.
    val currentMerchantAlias: StateFlow<String?> =
        combine(
            _transaction,
            merchantAliasRepository.getAllAliases()
        ) { txn, aliases ->
            val raw = txn?.merchantName ?: return@combine null
            aliases.firstOrNull { it.merchantName == raw }?.alias?.takeIf { it.isNotBlank() }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _existingTransactionCount = MutableStateFlow(0)

    private val _showDeleteDialog = MutableStateFlow(false)
    val showDeleteDialog: StateFlow<Boolean> = _showDeleteDialog.asStateFlow()

    private val _isDeleting = MutableStateFlow(false)
    val isDeleting: StateFlow<Boolean> = _isDeleting.asStateFlow()

    private val _deleteSuccess = MutableStateFlow(false)
    val deleteSuccess: StateFlow<Boolean> = _deleteSuccess.asStateFlow()
    val existingTransactionCount: StateFlow<Int> = _existingTransactionCount.asStateFlow()

    // Budget impact state (for INCOME transactions only)
    private val _budgetImpactType = MutableStateFlow<BudgetImpactType?>(null)
    val budgetImpactType: StateFlow<BudgetImpactType?> = _budgetImpactType.asStateFlow()

    private val _budgetCategory = MutableStateFlow<String?>(null)
    val budgetCategory: StateFlow<String?> = _budgetCategory.asStateFlow()

    val activeBudgetCategories: StateFlow<List<String>> = budgetGroupRepository.getActiveGroups()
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

    // Transaction group state
    val availableGroups: StateFlow<List<TransactionGroupEntity>> = transactionGroupRepository.getAllGroups()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val currentGroup: StateFlow<TransactionGroupEntity?> = _transaction
        .flatMapLatest { tx ->
            val groupId = tx?.groupId ?: return@flatMapLatest kotlinx.coroutines.flow.flowOf(null)
            transactionGroupRepository.getAllGroups().map { groups -> groups.firstOrNull { it.id == groupId } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _showGroupSheet = MutableStateFlow(false)
    val showGroupSheet: StateFlow<Boolean> = _showGroupSheet.asStateFlow()

    fun showGroupSheet() { _showGroupSheet.value = true }
    fun hideGroupSheet() { _showGroupSheet.value = false }

    fun addToGroup(groupId: Long) {
        viewModelScope.launch {
            val txId = _transaction.value?.id ?: return@launch
            transactionGroupRepository.addTransactionToGroup(txId, groupId)
            _showGroupSheet.value = false
        }
    }

    fun removeFromGroup() {
        viewModelScope.launch {
            val txId = _transaction.value?.id ?: return@launch
            transactionGroupRepository.removeTransactionFromGroup(txId)
        }
    }

    fun createGroupAndAdd(name: String, note: String?) {
        viewModelScope.launch {
            val txId = _transaction.value?.id ?: return@launch
            transactionGroupRepository.createGroupWithTransaction(name, note, txId)
            _showGroupSheet.value = false
        }
    }

    /**
     * One-tap toggle for "exclude from analytics" (#451). Persists immediately —
     * the transaction stays in history and counts toward the account balance, but
     * spending trends, averages, category/budget breakdowns and AI summaries
     * ignore it.
     */
    fun setExcludedFromAnalytics(excluded: Boolean) {
        viewModelScope.launch {
            val txn = _transaction.value ?: return@launch
            if (txn.excludedFromAnalytics == excluded) return@launch
            transactionRepository.setExcludedFromAnalytics(txn.id, excluded)
            _transaction.value = transactionRepository.getTransactionById(txn.id)
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    /** Counts this card bill in budgets for all spending, or leaves it out again (#1888). */
    fun setCountsCardBill(counts: Boolean) {
        viewModelScope.launch {
            val txn = _transaction.value ?: return@launch
            transactionRepository.setCountsCardBill(txn.id, counts)
            _transaction.value = transactionRepository.getTransactionById(txn.id)
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    /**
     * The category picked from the detail screen's Category chip, while the screen
     * offers to remember it for this merchant ("Remember"); null when it isn't.
     * Offered only after the user picks one there, and only when the merchant's
     * learned category differs, so it never nags about a choice already saved.
     * Bound to the transaction, merchant and category that made it: once an edit
     * changes any of them, the offer is gone instead of remembering the wrong pair.
     */
    private data class RuleOffer(val transactionId: Long, val merchant: String, val category: String)
    private val _ruleSuggestion = MutableStateFlow<RuleOffer?>(null)
    private fun TransactionEntity?.matches(offer: RuleOffer?): Boolean =
        this != null && offer != null && id == offer.transactionId &&
            merchantName == offer.merchant && category == offer.category
    val ruleSuggestion: StateFlow<String?> = combine(_ruleSuggestion, _transaction) { offer, txn ->
        offer?.category?.takeIf { txn.matches(offer) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** A one-off confirmation for the snackbar ("Got it, I'll remember"); cleared once shown. */
    private val _notice = MutableStateFlow<UiText?>(null)
    val notice: StateFlow<UiText?> = _notice.asStateFlow()

    fun clearNotice() {
        _notice.value = null
    }

    /**
     * Sets this transaction's category from the read-only view, without the editor.
     * Writes only the category, like the list's swipe-to-change, then offers to
     * remember the pick for the merchant's future SMS.
     */
    fun quickUpdateCategory(category: String) {
        viewModelScope.launch {
            val txn = _transaction.value ?: return@launch
            if (txn.category == category) return@launch
            // Publish first: an edit opened while the write is in flight must copy the new
            // category, or its full-row save would put the old one back.
            _transaction.value = txn.copy(category = category)
            try {
                transactionRepository.updateCategory(txn.id, category)
            } catch (e: Exception) {
                if (_transaction.value?.id == txn.id && _transaction.value?.category == category) _transaction.value = txn
                android.util.Log.e("TransactionDetailVM", "Changing the category failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_update_category_failed)
                return@launch
            }
            // The write is in: a follow-up failing mustn't undo it on screen.
            runCatching {
                _transaction.value = transactionRepository.getTransactionById(txn.id)
                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                _ruleSuggestion.value = null
                val merchant = txn.merchantName
                if (!LearnCategoryUseCase.isPlaceholderMerchant(merchant) &&
                    !com.pennywiseai.tracker.ui.components.cards.isUnsortedCategory(category) &&
                    category != merchantMappingRepository.getCategoryForMerchant(merchant)
                ) {
                    _ruleSuggestion.value = RuleOffer(txn.id, merchant, category)
                }
            }.onFailure { android.util.Log.w("TransactionDetailVM", "After category change", it) }
        }
    }

    /** "Remember": a merchant mapping, so future SMS from this merchant land in the suggested category. */
    fun acceptRuleSuggestion() {
        val offer = _ruleSuggestion.value?.takeIf { _transaction.value.matches(it) } ?: return
        _ruleSuggestion.value = null
        viewModelScope.launch {
            try {
                merchantMappingRepository.setMapping(offer.merchant, offer.category)
                _notice.value = UiText.Res(R.string.txn_detail_remember_saved)
            } catch (e: Exception) {
                if (_transaction.value.matches(offer)) _ruleSuggestion.compareAndSet(null, offer)
                android.util.Log.e("TransactionDetailVM", "Changing the category failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_update_category_failed)
            }
        }
    }

    fun dismissRuleSuggestion() {
        _ruleSuggestion.value = null
    }

    // Split-related state
    private val _splits = MutableStateFlow<List<SplitItem>>(emptyList())
    val splits: StateFlow<List<SplitItem>> = _splits.asStateFlow()

    private val _originalSplits = MutableStateFlow<List<SplitItem>>(emptyList())

    private val _showSplitEditor = MutableStateFlow(false)
    val showSplitEditor: StateFlow<Boolean> = _showSplitEditor.asStateFlow()

    // Bank-reported balance vs. what the ledger predicts (#734/#135); null = consistent.
    private val _balanceDiscrepancy = MutableStateFlow<com.pennywiseai.tracker.data.ledger.BalanceDiscrepancy?>(null)
    val balanceDiscrepancy: StateFlow<com.pennywiseai.tracker.data.ledger.BalanceDiscrepancy?> = _balanceDiscrepancy.asStateFlow()
    private val _isAddingAdjustment = MutableStateFlow(false)
    val isAddingAdjustment: StateFlow<Boolean> = _isAddingAdjustment.asStateFlow()

    // Whether splits are *saved* for this transaction; null until loaded. Draft
    // edits (removeSplits) don't touch it, so a cancelled edit can't leave it wrong.
    private val _hasSplits = MutableStateFlow<Boolean?>(null)
    val hasSplits: StateFlow<Boolean?> = _hasSplits.asStateFlow()

    // Category names by recent use, most first — the picker's "Most used" (#1058).
    val mostUsedCategories: StateFlow<List<String>> = transactionRepository.observeRecentCategoryUsage()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Categories should be based on transaction type
    val categories: StateFlow<List<CategoryEntity>> = combine(
        _editableTransaction,
        _transaction
    ) { editable, original ->
        val transaction = editable ?: original
        transaction?.transactionType == TransactionType.INCOME
    }.flatMapLatest { isIncome ->
        // Picker: hidden categories are excluded from selection (#736).
        if (isIncome) {
            categoryRepository.getVisibleIncomeCategories()
        } else {
            categoryRepository.getVisibleExpenseCategories()
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    // Available accounts for linking (excluding hidden accounts)
    val availableAccounts = accountBalanceRepository.getAllLatestBalances()
        .map { balances ->
            val hiddenAccounts = ignoredAccountsStore.keys()
            balances
                .filter { balance ->
                    val key = "${balance.bankName}_${balance.accountLast4}"
                    !hiddenAccounts.contains(key)
                }
                .map { balance ->
                    AccountInfo(
                        bankName = balance.bankName,
                        accountLast4 = balance.accountLast4,
                        displayName = balance.displayLabel,
                        isCreditCard = balance.isCreditCard,
                        investmentCurrency = balance.currency.takeIf { balance.isInvestment },
                        manualCurrency = balance.currency.takeIf { balance.sourceType == AccountBalanceRepository.SOURCE_MANUAL }
                    )
                }
                .distinctBy { "${it.bankName}_${it.accountLast4}" }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    data class AccountInfo(
        val bankName: String,
        val accountLast4: String,
        val displayName: String,
        val isCreditCard: Boolean,
        // The account's currency when its balance is derived from its rows (a manual account),
        // which count only rows in this currency; null for a bank-stated balance.
        val manualCurrency: String? = null,
        // Set only on an investment account (#1799): the currency it's kept in.
        val investmentCurrency: String? = null
    )

    fun loadTransaction(transactionId: Long) {
        viewModelScope.launch {
            val transaction = transactionRepository.getTransactionById(transactionId)
            // Deleted meanwhile (elsewhere, or before the screen was restored): close as a
            // delete does. An open edit stays: its save reports the row is gone (#1629).
            if ((transaction == null || transaction.isDeleted) && !_isEditMode.value) {
                // This screen's own delete closes it itself, once its follow-up work is done.
                if (!_isDeleting.value) _deleteSuccess.value = true
                return@launch
            }
            if (_transaction.value?.id != transactionId) _hasSplits.value = null
            _transaction.value = transaction
            transaction?.let {
                // Splits are a live Flow that never completes: collected on its own
                // job, or nothing below would ever run for a split transaction —
                // its loan chip came back as "Mark as loan" (#1032).
                splitsJob?.cancel()
                splitsJob = viewModelScope.launch { loadSplits(transactionId) }
                // Follow the row so changes made elsewhere show up (#1484). A deleted
                // row emits null and closes the screen. An open edit has its own copy, and
                // this screen's own delete closes it itself once its follow-up work is done.
                rowJob?.cancel()
                rowJob = viewModelScope.launch {
                    transactionRepository.observeTransaction(transactionId).collect { row ->
                        if (row == null && !_isEditMode.value && !_isDeleting.value) _deleteSuccess.value = true
                        if (row != null && row != _transaction.value) {
                            // Another account's discrepancy must not pair with this row while it recomputes.
                            val current = _transaction.value
                            if (current?.bankName != row.bankName || current?.accountNumber != row.accountNumber) {
                                _balanceDiscrepancy.value = null
                            }
                            _transaction.value = row
                            refreshDerivedState(row, keepBudgetPicks = _isEditMode.value)
                        }
                    }
                }
                refreshDerivedState(it, keepBudgetPicks = false)
            }
        }
    }

    /**
     * What the screen derives from [it] beyond the row itself: currency conversion, receipt,
     * loan, budget impact, account and balance check. Run on load and when the observed row
     * changes; [keepBudgetPicks] leaves the budget picks alone while an edit is open.
     */
    private suspend fun refreshDerivedState(it: TransactionEntity, keepBudgetPicks: Boolean) {
        determinePrimaryCurrency(it)
        calculateConvertedAmount(it)
        loadReceiptUri(it)
        // Clear stale loan state when the (re)loaded transaction has no
        // loan — e.g. the loan was deleted elsewhere and we reload on
        // resume (#444). Otherwise the loan chip would persist.
        val loanId = it.loanId
        if (loanId != null) loadLoan(loanId) else _loan.value = null
        if (!keepBudgetPicks) {
            _budgetImpactType.value = it.budgetImpactType
            _budgetCategory.value = it.budgetCategory
        }
        loadAccountProfileId(it)
        _balanceDiscrepancy.value = runCatching { detectBalanceDiscrepancy.execute(it) }.getOrNull()
    }

    // Every visible category of both types: the adjustment sheet's picker
    // filters by the adjustment's own type, which can differ from this one's.
    val adjustmentCategories: StateFlow<List<CategoryEntity>> = categoryRepository.getVisibleCategories()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * Records the untracked amount behind a balance mismatch as a manual
     * transaction dated just before this one, on the same account (#734).
     * No balance row is written: the bank's reported balance already includes
     * it, so the ledger must not move — the adjustment only explains the gap.
     *
     * [merchant] is what the user typed in the sheet (blank → "Balance
     * adjustment"); [pickedCategory] is null when they left the picker alone,
     * in which case the merchant's mapping (if it fits the type) or the
     * sheet's default is used.
     */
    fun addBalanceAdjustment(merchant: String, pickedCategory: String?) {
        val tx = _transaction.value ?: return
        val d = _balanceDiscrepancy.value ?: return
        // One adjustment per tap-burst: the flag disables the button, and the
        // deterministic hash makes a racing second insert a no-op (IGNORE).
        if (!_isAddingAdjustment.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch {
            try {
                val type = balanceAdjustmentType(d)
                val name = merchant.trim()
                val category = pickedCategory
                    ?: name.takeIf { it.isNotEmpty() }
                        ?.let { merchantMappingRepository.getCategoryForMerchant(it) }
                        ?.takeIf { mappingFits(categoryRepository.getCategoryByName(it)?.isIncome, type) }
                    ?: categoryRepository.getVisibleCategories().first().balanceAdjustmentDefaultCategory(type)
                transactionRepository.insertTransaction(balanceAdjustment(tx, d, name, category), joinTrip = false)
                _balanceDiscrepancy.value = detectBalanceDiscrepancy.execute(tx)
                if (_balanceDiscrepancy.value == null) {
                    com.pennywiseai.tracker.receiver.SmsBroadcastReceiver.cancelBalanceDiscrepancyNotification(context, tx)
                }
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Adding the adjustment failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_add_adjustment_failed)
            } finally {
                _isAddingAdjustment.value = false
            }
        }
    }

    private suspend fun loadAccountProfileId(transaction: TransactionEntity) {
        _accountCurrency.value = null
        val bankName = transaction.bankName ?: return
        val accountLast4 = transaction.accountNumber ?: return
        val balance = accountBalanceRepository.getLatestBalance(bankName, accountLast4)
        // A linked card's purchase has its account's profile.
        val key = IgnoredAccountsStore.keyFor(bankName, accountLast4)
        _accountProfileId.value = accountBalanceRepository.profileAccountKeys().first()
            .entries.firstOrNull { (_, keys) -> key in keys }?.key
        _accountCurrency.value = balance?.let {
            it.resolvedCurrency
        }
    }

    private var splitsJob: kotlinx.coroutines.Job? = null
    private var rowJob: kotlinx.coroutines.Job? = null

    private suspend fun loadSplits(transactionId: Long) {
        val hasSplits = transactionRepository.hasSplits(transactionId)
        _hasSplits.value = hasSplits

        if (hasSplits) {
            transactionRepository.getSplitsForTransaction(transactionId)
                .collect { splitEntities ->
                    val splitItems = splitEntities.map { entity ->
                        SplitItem(
                            id = entity.id,
                            category = entity.category,
                            amount = entity.amount
                        )
                    }
                    _splits.value = splitItems
                    _originalSplits.value = splitItems
                    _showSplitEditor.value = true
                }
        } else {
            _splits.value = emptyList()
            _originalSplits.value = emptyList()
            _showSplitEditor.value = false
        }
    }

    private suspend fun determinePrimaryCurrency(transaction: TransactionEntity) {
        val isUnified = userPreferencesRepository.unifiedCurrencyMode.first()
        val primaryCurrency = if (isUnified) {
            userPreferencesRepository.displayCurrency.first()
        } else {
            val bankName = transaction.bankName
            if (!bankName.isNullOrEmpty()) {
                com.pennywiseai.tracker.utils.CurrencyFormatter.getBankBaseCurrency(bankName)
            } else {
                transaction.currency.takeIf { it.isNotEmpty() } ?: "INR"
            }
        }
        _primaryCurrency.value = primaryCurrency
    }

    private suspend fun calculateConvertedAmount(transaction: TransactionEntity) {
        val primaryCurrency = _primaryCurrency.value
        if (transaction.currency.isNotEmpty() && !transaction.currency.equals(primaryCurrency, ignoreCase = true)) {
            // Convert to the primary currency; null when no rate exists, so the
            // detail screen shows no "≈" line rather than a misleading face
            // value (#670).
            _convertedAmount.value = currencyConversionService.convertAmountOrNull(
                amount = transaction.amount,
                fromCurrency = transaction.currency,
                toCurrency = primaryCurrency
            )
        } else {
            // No conversion needed if currencies are the same
            _convertedAmount.value = null
        }
    }

    /** The row and tags as they were when the edit opened: only what differs from them is the user's change. */
    private var editStart: TransactionEntity? = null
    private var editStartTags: List<String>? = null

    fun enterEditMode() {
        editStart = _transaction.value
        _editableTransaction.value = _transaction.value?.copy()
        amountTextInvalid = false
        _amountRefusals.value = 0
        editStartTags = null
        // A cancelled edit can leave these on an unsaved pick (e.g. the Refund answer).
        _budgetImpactType.value = _transaction.value?.budgetImpactType
        _budgetCategory.value = _transaction.value?.budgetCategory
        _isEditMode.value = true
        _errorMessage.value = null
        cancelReceiptCheck()
        _pendingReceiptUri.value = null
        _receiptRemoved.value = false
        _receiptError.value = null

        // Seed the editable tag list from the persisted tags.
        _transaction.value?.let { txn ->
            viewModelScope.launch {
                val tags = tagRepository.getTagNamesForTransaction(txn.id)
                _editableTags.value = tags
                editStartTags = tags
            }
        }

        // Restore split state from original splits
        if (_hasSplits.value == true) {
            _splits.value = _originalSplits.value
            _showSplitEditor.value = true
        }

        // Load count of other transactions from same merchant + any saved alias
        _transaction.value?.let { txn ->
            refreshExistingTransactionCount(txn.transactionType)
            viewModelScope.launch {
                val alias = merchantAliasRepository.getAliasForMerchant(txn.merchantName) ?: ""
                _originalMerchantAlias = alias
                _merchantAlias.value = alias
            }
        }
    }

    fun exitEditMode() {
        _editableTransaction.value = null
        editStart = null
        editStartTags = null
        _isEditMode.value = false
        _editableTags.value = emptyList()
        _errorMessage.value = null
        _applyToAllFromMerchant.value = false
        _applyTagsToAllFromMerchant.value = false
        _updateExistingTransactions.value = false
        _existingTransactionCount.value = 0
        _merchantAlias.value = ""
        _originalMerchantAlias = ""
        cancelReceiptCheck()
        _pendingReceiptUri.value = null
        _receiptRemoved.value = false
        _receiptError.value = null

        // Reset split state to original values
        _splits.value = _originalSplits.value
        _showSplitEditor.value = _hasSplits.value == true
    }

    fun toggleApplyToAllFromMerchant() {
        _applyToAllFromMerchant.value = !_applyToAllFromMerchant.value
    }

    fun toggleApplyTagsToAllFromMerchant() {
        _applyTagsToAllFromMerchant.value = !_applyTagsToAllFromMerchant.value
    }

    /**
     * Ensures a rule tagging future transactions from [merchantName]. The rule
     * has a stable id derived from the merchant (not its editable name), so a
     * user's own rule can't be clobbered; an existing rule only gains the
     * missing ADD_TAG actions — its conditions, other actions and active flag
     * are left as the user set them.
     */
    private suspend fun upsertMerchantTagRule(merchantName: String, tags: List<String>) {
        if (tags.isEmpty()) return
        val ruleId = "merchant-tags:" + merchantName.trim().lowercase()
        val existing = ruleRepository.getRuleById(ruleId)
        if (existing == null) {
            ruleRepository.insertRule(
                TransactionRule(
                    id = ruleId,
                    name = "Tags for $merchantName",
                    description = "Created from a transaction: tag everything from $merchantName",
                    conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.EQUALS, merchantName)),
                    actions = tags.map { RuleAction(TransactionField.TAGS, ActionType.ADD_TAG, it) }
                )
            )
            return
        }
        val already = existing.actions
            .filter { it.field == TransactionField.TAGS && it.actionType == ActionType.ADD_TAG }
            .map { it.value.lowercase() }
            .toSet()
        val missing = tags.filter { it.lowercase() !in already }
            .map { RuleAction(TransactionField.TAGS, ActionType.ADD_TAG, it) }
        if (missing.isNotEmpty()) {
            ruleRepository.updateRule(
                existing.copy(actions = existing.actions + missing, updatedAt = System.currentTimeMillis())
            )
        }
    }

    fun updateMerchantAlias(alias: String) {
        _merchantAlias.value = alias
    }

    fun toggleUpdateExistingTransactions() {
        _updateExistingTransactions.value = !_updateExistingTransactions.value
    }

    fun updateMerchantName(name: String) {
        _editableTransaction.update { current ->
            current?.copy(merchantName = name)
        }
        validateMerchantName(name)
    }

    // True while the amount field's text is empty or not a positive amount: the editor then
    // still holds the last valid amount, which Save must not write behind the field's back.
    private var amountTextInvalid = false

    // Counts the saves refused over the amount text; 0 while there is nothing to show under the field.
    private val _amountRefusals = MutableStateFlow(0)
    val amountRefusals: StateFlow<Int> = _amountRefusals.asStateFlow()

    fun updateAmount(amountStr: String) {
        val amount = amountStr.toBigDecimalOrNull()
        amountTextInvalid = amount == null || amount <= BigDecimal.ZERO
        if (!amountTextInvalid) _amountRefusals.value = 0
        if (amount != null && amount > BigDecimal.ZERO) {
            _editableTransaction.update { current ->
                current?.copy(amount = amount)
            }
            _errorMessage.value = null
        } else if (amountStr.isNotEmpty()) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_amount_positive_number)
        }
    }

    private var existingCountJob: Job? = null

    /**
     * "Update N existing" counts the rows Save would move, which follow the
     * edited type, so it is recounted whenever the type changes.
     */
    private fun refreshExistingTransactionCount(type: TransactionType) {
        val txn = _transaction.value ?: return
        existingCountJob?.cancel()
        existingCountJob = viewModelScope.launch {
            _existingTransactionCount.value = transactionRepository.countRecategorizableForMerchant(
                txn.merchantName, LearnCategoryUseCase.sameKind(type), txn.id
            )
        }
    }

    fun updateTransactionType(type: TransactionType) {
        refreshExistingTransactionCount(type)
        if (type != TransactionType.INCOME) {
            _budgetImpactType.value = null
            _budgetCategory.value = null
            _editableTransaction.update { current ->
                // The row takes the resolved account with its new leg, so picking another source
                // moves both. One that has legs already matches them as typed.
                val newLeg = type == TransactionType.TRANSFER && current?.fromAccount == null && current?.toAccount == null
                val before = if (newLeg) current?.let { withResolvedAccount(it) } else current
                before?.copy(transactionType = type, budgetImpactType = null, budgetCategory = null)
                    ?.withKnownTransferLeg(before)
            }
        } else {
            _editableTransaction.update { current ->
                current?.copy(transactionType = type)
            }
        }
    }

    fun updateCategory(category: String) {
        _editableTransaction.update { current ->
            current?.copy(category = category.ifEmpty { "Others" })
        }
    }

    /*
     * Creates a category on the fly from the transaction edit flow (#584) and
     * selects it. If a category with the same name already exists it is reused
     * rather than duplicated, so the action is safe to repeat.
     *
     * The new category's income/expense type is derived from the transaction
     * being edited, not from any user toggle: the category picker is filtered by
     * transaction type, so a mismatched category would be created, selected, and
     * then immediately vanish from the list (leaving a blank chip). The dialog
     * hides the type selector for this reason (lockType), and this is the safety
     * net that guarantees consistency.
     */
    /**
     * @param onResult invoked with `true` once the category is created/reused and
     * selected, or `false` if it failed (e.g. same-name type conflict). The caller
     * uses this to keep the add-category dialog open on failure so the user's typed
     * name/color aren't lost and they can correct them in place.
     */
    fun createAndSelectCategory(name: String, color: String, icon: String? = null, parentId: Long? = null, onResult: (Boolean) -> Unit = {}) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) { onResult(false); return }
        val isIncome = (_editableTransaction.value ?: _transaction.value)
            ?.transactionType == TransactionType.INCOME
        viewModelScope.launch {
            try {
                when (val added = categoryRepository.addForPick(trimmed, color, isIncome, icon, parentId)) {
                    // Selecting one of the other type would filter it out of the picker and
                    // blank the chip. Surface it instead of silently misbehaving.
                    is AddForPick.OtherType -> {
                        _errorMessage.value = UiText.Res(
                            if (added.isIncome) R.string.txn_detail_error_category_exists_income
                            else R.string.txn_detail_error_category_exists_expense,
                            listOf(trimmed)
                        )
                        onResult(false)
                        return@launch
                    }
                    AddForPick.OtherParent -> {
                        _errorMessage.value = UiText.Res(R.string.txn_detail_error_category_exists_other_parent, listOf(trimmed))
                        onResult(false)
                        return@launch
                    }
                    AddForPick.Ready -> Unit
                }
                updateCategory(trimmed)
                onResult(true)
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Creating the category failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_create_category_failed)
                onResult(false)
            }
        }
    }

    fun updateDateTime(dateTime: LocalDateTime) {
        _editableTransaction.update { current ->
            current?.copy(dateTime = dateTime)
        }
    }

    fun updateDescription(description: String?) {
        _editableTransaction.update { current ->
            current?.copy(description = if (description.isNullOrEmpty()) null else description)
        }
    }

    // Raw while typing; [normalizeReference] trims it on save. Never touches smsSender.
    fun updateReference(reference: String) {
        _editableTransaction.update { it?.copy(reference = reference) }
    }

    fun addTag(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        _editableTags.update { current ->
            if (current.any { it.equals(trimmed, ignoreCase = true) }) current
            else current + trimmed
        }
    }

    fun removeTag(name: String) {
        _editableTags.update { current ->
            current.filterNot { it.equals(name, ignoreCase = true) }
        }
    }

    fun updateRecurringStatus(isRecurring: Boolean) {
        _editableTransaction.update { current ->
            current?.copy(isRecurring = isRecurring)
        }
    }

    /** A typed number says nothing of its bank, so one picked from the list before it goes; see [resolvedBankName]. */
    fun updateAccountNumber(accountNumber: String?) {
        _editableTransaction.update { current ->
            current?.copy(
                accountNumber = if (accountNumber.isNullOrEmpty()) null else accountNumber,
                bankName = (editStart ?: current).bankName
            )
        }
    }

    /**
     * The user picked an account from the dropdown. The account is keyed by
     * (bankName, accountLast4), so selecting "HDFC ••1234" must update BOTH
     * fields — otherwise a transaction that started on a different bank keeps
     * its stale bankName and the balance lookup misses (#566, #570). The suffix
     * is kept even when blank: a Cash account added without a number is
     * ("Cash", ""), and treating "" as "no account" dropped it on save (#913).
     */
    fun selectAccount(account: String, bankName: String) {
        _editableTransaction.update { it?.copy(accountNumber = account, bankName = bankName) }
    }

    fun updateFromAccount(account: String?, bankName: String? = null) =
        updateTransferAccount(account, bankName, incoming = false)

    fun updateToAccount(account: String?, bankName: String? = null) =
        updateTransferAccount(account, bankName, incoming = true)

    /**
     * The investment account an Investment row went into (#1799): the row becomes the transfer
     * from its own account into it, which totals still count as invested.
     */
    fun investInto(account: AccountInfo) {
        updateTransactionType(TransactionType.TRANSFER)
        updateToAccount(account.accountLast4, account.bankName)
    }

    private fun updateTransferAccount(account: String?, bankName: String?, incoming: Boolean) {
        _editableTransaction.update { current ->
            current?.withTransferAccount(account, bankName, incoming)
        }
    }

    fun updateProfileId(profileId: Long?) {
        _editableTransaction.update { current ->
            current?.copy(profileId = profileId)
        }
    }

    fun updateBudgetImpactType(type: BudgetImpactType?) {
        _budgetImpactType.value = type
        // Extra budget only applies to budgeted categories; drop a refund-only pick on switch.
        val kept = when {
            type == null -> null
            type == BudgetImpactType.ADD_TO_LIMIT && _budgetCategory.value !in activeBudgetCategories.value -> null
            else -> _budgetCategory.value
        }
        _budgetCategory.value = kept
        _editableTransaction.update { it?.copy(budgetImpactType = type, budgetCategory = kept) }
    }

    fun updateBudgetCategory(category: String?) {
        _budgetCategory.value = category
        _editableTransaction.update { it?.copy(budgetCategory = category) }
    }

    fun updateCurrency(currency: String) {
        _editableTransaction.update { current ->
            current?.copy(currency = currency)
        }
        // Recalculate converted amount when currency changes
        _editableTransaction.value?.let { recalculateConvertedAmount(it) }
    }

    // ========== Split Management Methods ==========

    /**
     * Enables split mode for the current transaction.
     * Creates two initial splits: one with the current category and half the amount,
     * and another with "Others" and the remaining amount.
     */
    fun enableSplitMode() {
        val transaction = _editableTransaction.value ?: _transaction.value ?: return

        // Splits are for spends: account expenses and credit-card purchases (#750).
        if (transaction.transactionType !in SPLITTABLE_TYPES) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_splits_unavailable)
            return
        }

        val currentCategory = transaction.category
        val totalAmount = transaction.amount
        val halfAmount = totalAmount.divide(BigDecimal(2), MinorUnits.digits(transaction.currency), java.math.RoundingMode.HALF_UP)
        val remainingAmount = totalAmount - halfAmount

        val initialSplits = listOf(
            SplitItem(id = 0, category = currentCategory, amount = halfAmount),
            SplitItem(id = 0, category = "Others", amount = remainingAmount)
        )

        _splits.value = initialSplits
        _showSplitEditor.value = true
    }

    /**
     * Updates the splits list.
     */
    fun updateSplits(newSplits: List<SplitItem>) {
        _splits.value = newSplits
    }

    /**
     * Removes all splits from the transaction, reverting to single category.
     */
    fun removeSplits() {
        _splits.value = emptyList()
        _showSplitEditor.value = false
    }

    /**
     * Validates that splits sum equals the transaction total (within tolerance).
     * @return true if splits are valid, false otherwise
     */
    fun validateSplits(): Boolean {
        val transaction = _editableTransaction.value ?: _transaction.value ?: return true
        val currentSplits = _splits.value

        if (currentSplits.isEmpty()) return true

        // Minimum 2 splits required
        if (currentSplits.size < 2) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_splits_min)
            return false
        }

        // All splits must have positive amounts
        if (currentSplits.any { it.amount <= BigDecimal.ZERO }) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_splits_positive)
            return false
        }

        // Splits must sum to transaction total (within 0.01 tolerance)
        val splitsTotal = currentSplits.fold(BigDecimal.ZERO) { acc, split -> acc + split.amount }
        val difference = (transaction.amount - splitsTotal).abs()
        val tolerance = BigDecimal("0.01")

        if (difference > tolerance) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_splits_total)
            return false
        }

        return true
    }

    /**
     * The live partner leg of [before], when [after] changed only its amount to one the partner
     * should follow: both rows are still transfers of the same pair, and both legs held the same
     * amount in the same currency before the edit. A partner whose amount other rows must add up
     * to (category splits, split-bill shares, a loan link: what the edit screen enforces for the
     * opened row) stays as it is.
     */
    private suspend fun pairPartnerBefore(before: TransactionEntity, after: TransactionEntity): TransactionEntity? {
        if (!before.isPairedTransferLeg || !after.isPairedTransferLeg || after.transferPairId != before.transferPairId) return null
        if (before.amount.compareTo(after.amount) == 0 || before.currency != after.currency) return null
        val partner = transactionRepository.getPairPartner(before) ?: return null
        val same = partner.isPairedTransferLeg && partner.currency == before.currency &&
            partner.amount.compareTo(before.amount) == 0
        val bound = partner.lentSharesTotal != null || partner.loanId != null || transactionRepository.hasSplits(partner.id)
        return partner.takeIf { same && !bound }
    }

    fun saveChanges() {
        val toSave = _editableTransaction.value ?: return
        if (_checkingReceipt.value) return

        // Validate before saving
        if (toSave.merchantName.isBlank()) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_merchant_required)
            return
        }

        if (amountTextInvalid) {
            // Shown under the amount field (a snackbar hides behind the keyboard, and
            // the same message is not shown twice).
            _amountRefusals.value += 1
            return
        }

        if (toSave.amount <= BigDecimal.ZERO) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_amount_positive)
            return
        }

        // Validate splits if present
        if (_showSplitEditor.value && _splits.value.isNotEmpty()) {
            if (!validateSplits()) {
                return
            }
        }

        // Only what this edit changed is checked against the stored row: an untouched field
        // keeps the stored value on save, even if it was changed elsewhere meanwhile (#1484).
        val original = _transaction.value
        val opened = editStart ?: original
        val splitsTotal = if (_showSplitEditor.value && _splits.value.isNotEmpty()) {
            _splits.value.fold(BigDecimal.ZERO) { acc, split -> acc + split.amount }
        } else null

        viewModelScope.launch {
            // An early answer, before the receipt is saved; the save transaction decides again.
            val persisted = original?.let { transactionRepository.getTransactionById(it.id) }
            val preview = persisted?.let { mergeEditOntoFresh(opened ?: it, toSave, it) } ?: toSave
            saveRefusal(persisted ?: original, preview, splitsTotal)?.let {
                _errorMessage.value = it
                return@launch
            }
            _isSaving.value = true
            try {
                // Handle receipt changes. The new file is saved first, so a failed one
                // leaves the old receipt in place and the edit open. The old file is
                // only deleted once the whole save has gone through (see below).
                val pendingUri = _pendingReceiptUri.value
                val savedReceiptPath = pendingUri?.let { uri ->
                    receiptManager.saveReceipt(uri) ?: run {
                        _receiptError.value = UiText.Res(R.string.add_receipt_save_failed)
                        return@launch
                    }
                }
                val newReceiptPath = when {
                    pendingUri != null -> savedReceiptPath
                    _receiptRemoved.value -> null
                    else -> toSave.receiptPath
                }

                // Reconcile the bank with the selected account so the balance
                // lookup keys on the right (bankName, accountLast4) pair — even
                // if the account number was hand-typed rather than picked from
                // the dropdown (which already sets both). Only override when
                // exactly one known account matches the last-4: don't guess when
                // the same last-4 exists on multiple banks, or when it's a
                // novel/unknown number. Clearing (accountNumber == null) keeps
                // the existing bank untouched. Belt-and-braces with the picker's
                // selectAccount so no edit path can desync (#566, #570).
                // Only an edit to the account pair applies the resolved bank; otherwise the pair
                // reads as untouched, so a bank inferred here can't override one changed elsewhere.
                val accountEdited = opened == null || toSave.accountNumber != opened.accountNumber ||
                    toSave.bankName != opened.bankName
                val edited = if (accountEdited) withResolvedAccount(toSave, opened) else toSave
                // Fields this session didn't change keep what the database holds now (#1484):
                // the row may have been edited elsewhere while the screen was open.
                // Loan linkage (loanId / loanContribution) is owned by mark-as-loan
                // and unmark, never the edit form. The editable copy was snapshotted
                // when edit mode opened, so if the transaction was linked to a loan
                // in between, saving `toSave` would clobber that link — the loan would
                // still count the txn but the txn would show "Mark as loan" again
                // (#688). Carry the current persisted values through the save.
                // Also owned by the split sheet (#346): lentSharesTotal.
                // Untouched, the receipt stays as stored now: it may have been replaced elsewhere.
                val receiptChanged = pendingUri != null || _receiptRemoved.value
                fun build(fresh: TransactionEntity?): TransactionEntity {
                    val merged = if (fresh != null) {
                        mergeEditOntoFresh(editStart ?: original ?: fresh, edited, fresh)
                    } else {
                        edited
                    }
                    val currentPersisted = fresh ?: _transaction.value
                    return merged.copy(
                        // Keep the user's casing: "IRCTC" stays "IRCTC" (#876).
                        merchantName = merged.merchantName.trim(),
                        reference = normalizeReference(merged.reference),
                        receiptPath = if (receiptChanged || fresh == null) newReceiptPath else fresh.receiptPath,
                        loanId = if (currentPersisted != null) currentPersisted.loanId else toSave.loanId,
                        loanContribution = if (currentPersisted != null) currentPersisted.loanContribution else toSave.loanContribution,
                        loanCredit = if (currentPersisted != null) currentPersisted.loanCredit else toSave.loanCredit,
                        lentSharesTotal = if (fresh != null) fresh.lentSharesTotal else toSave.lentSharesTotal
                    )
                }

                var freshRow = persisted
                var rowGone = false
                var normalizedTransaction = build(persisted)
                persistReceiptChange(
                    oldPath = toSave.receiptPath,
                    newPath = newReceiptPath,
                    deleteReceipt = receiptManager::deleteReceipt
                ) {
                    // One database transaction: the read, the merge, the write and the
                    // balance reflection, so a change landing meanwhile can't be written
                    // over, and the row and the balance can't part ways (#1484). Any throw
                    // rolls it all back.
                    accountBalanceRepository.inTransaction {
                        freshRow = original?.let { transactionRepository.getTransactionById(it.id) }
                        normalizedTransaction = build(freshRow)
                        // A row removed meanwhile has nothing to write or move.
                        if (original != null && freshRow == null) {
                            rowGone = true
                            return@inTransaction
                        }
                        saveRefusal(freshRow, normalizedTransaction, splitsTotal)?.let { throw SaveRefusedException(it) }
                        val before = freshRow ?: _transaction.value
                        // A row deleted meanwhile already gave its effect back to the account:
                        // the edit is kept on it for a restore, and moves no balance.
                        val live = freshRow?.isDeleted != true
                        // A paired leg's amount edit carries to its partner when the two matched (#1531).
                        // Read here, inside the transaction, so a partner changed meanwhile is judged as stored.
                        // One entered between two currencies has its own amount, and follows the date instead.
                        val entered = before?.takeIf { live && it.dateTime != normalizedTransaction.dateTime }
                            ?.let { transactionRepository.getRowEnteredWith(it) }
                        val partnerBefore = entered ?: if (live && before != null) pairPartnerBefore(before, normalizedTransaction) else null
                        val partnerAfter = if (entered != null) {
                            entered.copy(dateTime = normalizedTransaction.dateTime)
                        } else {
                            partnerBefore?.copy(amount = normalizedTransaction.amount)
                        }
                        if (live) accountBalanceRepository.pinManualOpenings(before, normalizedTransaction, partnerBefore, partnerAfter)
                        transactionRepository.updateTransaction(normalizedTransaction)
                        partnerAfter?.let { transactionRepository.updateTransaction(it) }
                        // Reflect the edit on account balances (#636): SMS-account shifts and
                        // manual-account recomputes, owned by the repository.
                        if (live) accountBalanceRepository.reflectTransactionEdit(before, normalizedTransaction)
                        if (partnerBefore != null && partnerAfter != null) {
                            accountBalanceRepository.reflectTransactionEdit(partnerBefore, partnerAfter)
                        }
                    }
                }

                if (rowGone) {
                    // Nothing was written: drop the receipt just saved, close the edit,
                    // and close the screen as a delete does: the row it shows is gone (#1629).
                    savedReceiptPath?.let(receiptManager::deleteReceipt)
                    exitEditMode()
                    _errorMessage.value = UiText.Res(R.string.txn_detail_error_gone)
                    _deleteSuccess.value = true
                    return@launch
                }

                // Persist what this session did to the tags (create-or-select handled in repo):
                // the tags it added and removed, so a tag set elsewhere meanwhile stays.
                editStartTags?.let { startTags ->
                    val editedTags = _editableTags.value
                    val added = editedTags.filter { tag -> startTags.none { it.equals(tag, ignoreCase = true) } }
                    val removed = startTags.filter { tag -> editedTags.none { it.equals(tag, ignoreCase = true) } }
                    if (added.isNotEmpty() || removed.isNotEmpty()) {
                        tagRepository.applyTagChanges(normalizedTransaction.id, added, removed)
                    }
                }

                // Save or remove splits
                val currentSplits = _splits.value
                if (_showSplitEditor.value && currentSplits.isNotEmpty()) {
                    // Convert SplitItems to entities and save
                    val splitEntities = currentSplits.map { item ->
                        TransactionSplitEntity(
                            id = item.id,
                            transactionId = normalizedTransaction.id,
                            category = item.category,
                            amount = item.amount
                        )
                    }
                    transactionRepository.saveSplits(normalizedTransaction.id, splitEntities)
                    _hasSplits.value = true
                    _originalSplits.value = currentSplits
                } else if (_originalSplits.value.isNotEmpty()) {
                    // Splits were removed, delete them from database
                    transactionRepository.removeSplits(normalizedTransaction.id)
                    _hasSplits.value = false
                    _originalSplits.value = emptyList()
                }

                // The merchant-wide writes below key on the merchant as it was
                // before this edit: future SMS still arrive under that name.
                val merchantKey = merchantKeyForApply(original?.merchantName, normalizedTransaction.merchantName)

                // Save merchant mapping if checkbox is checked
                if (_applyToAllFromMerchant.value) {
                    merchantMappingRepository.setMapping(merchantKey, normalizedTransaction.category)
                }

                // #752: persist the tags for future transactions from this merchant.
                // The transaction is already saved at this point, so a rule failure
                // is reported on its own rather than failing the whole save.
                var ruleError: UiText? = null
                if (_applyTagsToAllFromMerchant.value) {
                    try {
                        upsertMerchantTagRule(merchantKey, _editableTags.value)
                    } catch (e: Exception) {
                        android.util.Log.e("TransactionDetailVM", "Saving the tag rule failed", e)
                        ruleError = UiText.Res(R.string.txn_detail_error_tag_rule_failed)
                    }
                }

                // Update existing transactions if checkbox is checked
                if (_updateExistingTransactions.value) {
                    transactionRepository.updateCategoryForMerchant(
                        merchantKey,
                        LearnCategoryUseCase.sameKind(normalizedTransaction.transactionType),
                        normalizedTransaction.id,
                        normalizedTransaction.category
                    )
                }

                // Persist the merchant display alias (#583), keyed on the saved
                // merchant name so it applies to every transaction from it. Only an
                // edit to the alias field writes anything: renaming *this*
                // transaction's merchant must not move or delete the alias other
                // transactions from the old merchant still use.
                val newMerchantName = normalizedTransaction.merchantName
                val originalMerchantName = _transaction.value?.merchantName
                val write = aliasWriteOnSave(
                    originalMerchantName, newMerchantName, _originalMerchantAlias, _merchantAlias.value,
                    existingAliasForMerchant = merchantAliasRepository.getAliasForMerchant(newMerchantName)
                )
                when (write) {
                    is AliasWrite.Set -> merchantAliasRepository.setAlias(write.merchant, write.alias)
                    is AliasWrite.Remove -> merchantAliasRepository.removeAlias(write.merchant)
                    null -> Unit
                }
                // Whatever is stored for the saved merchant is now the truth.
                val trimmedAlias = merchantAliasRepository.getAliasForMerchant(newMerchantName) ?: ""

                // Only now: a step above that failed leaves the edit open on the old
                // receipt, and a cancel would show a deleted file.
                discardReplacedReceipt(
                    if (receiptChanged) freshRow?.receiptPath ?: toSave.receiptPath else newReceiptPath,
                    newReceiptPath,
                    receiptManager::deleteReceipt
                )
                // The repository kept or dropped the reimbursement columns (#1389); show what it wrote.
                // What it counts as was worked out by the save, from the account it names.
                val counted = transactionRepository.getTransactionById(normalizedTransaction.id)
                _transaction.value = keepReimbursement(freshRow, normalizedTransaction).let {
                    if (counted == null) it else it.copy(
                        countsAsSpending = counted.countsAsSpending, countsAsInvestment = counted.countsAsInvestment
                    )
                }
                loadReceiptUri(normalizedTransaction)
                _pendingReceiptUri.value = null
                _receiptRemoved.value = false
                _saveSuccess.value = true
                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                _isEditMode.value = false
                _editableTransaction.value = null
                editStart = null
                editStartTags = null
                // Surfaces the partial failure (#752) instead of a clean "updated".
                _errorMessage.value = ruleError
                _applyToAllFromMerchant.value = false
                _applyTagsToAllFromMerchant.value = false
                _updateExistingTransactions.value = false
                _existingTransactionCount.value = 0
                _merchantAlias.value = trimmedAlias
                _originalMerchantAlias = trimmedAlias
                _budgetImpactType.value = normalizedTransaction.budgetImpactType
                _budgetCategory.value = normalizedTransaction.budgetCategory
            } catch (e: SaveRefusedException) {
                _errorMessage.value = e.error
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Saving the transaction failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_save_failed)
            } finally {
                _isSaving.value = false
            }
        }
    }

    private val _reread = MutableStateFlow<Reread?>(null)
    val reread: StateFlow<Reread?> = _reread.asStateFlow()

    /** Reads the row's message with today's parsers and the user's rules, and shows what would change. Nothing is saved yet. */
    fun rereadMessage() {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            val read = withContext(Dispatchers.Default) { runCatching { txn.readAgain() }.getOrNull() }
            val fresh = read?.let { asSavedToday(it) }?.let {
                // "UPI Payment" or no shop at all says nothing about the one the row has, unless a rule named it.
                if (LearnCategoryUseCase.isPlaceholderMerchant(it.merchantName)) it.copy(merchantName = txn.merchantName) else it
            }
            // A split's parts are spending categories: they can't follow the row to another kind.
            val typeLocked = fresh != null && txn.categoryGoesWith(fresh.transactionType) && transactionRepository.hasSplits(txn.id)
            // Edit was opened meanwhile: nothing could be applied over it.
            if (_isEditMode.value) return@launch
            _reread.value = Reread(fresh, fresh?.let(txn::changesIn).orEmpty() - setOfNotNull(RereadField.TYPE.takeIf { typeLocked }))
        }
    }

    /** The merchant's learned category, then the user's rules, in the order a new message gets them. */
    private suspend fun asSavedToday(read: TransactionEntity): TransactionEntity {
        val learned = merchantMappingRepository.getCategoryForMerchant(read.merchantName)
            ?.takeIf { mappingFits(categoryRepository.getCategoryByName(it)?.isIncome, read.transactionType) }
        val mapped = if (learned != null) read.copy(category = learned) else read
        val rules = ruleRepository.getActiveRulesByType(mapped.transactionType)
        return ruleEngine.evaluateRules(mapped, mapped.smsBody, rules, ruleRepository.getMerchantAliases()).first
    }

    fun dismissReread() {
        _reread.value = null
    }

    /** Saves the [ticked] changes as an edit, so the balance, the checks and the refusals are the edit's own. */
    fun applyReread(ticked: Set<RereadField>) {
        val fresh = _reread.value?.fresh ?: return
        _reread.value = null
        // The row may have changed under the dialog.
        val picked = ticked intersect _transaction.value?.changesIn(fresh).orEmpty()
        if (_isEditMode.value || picked.isEmpty()) return
        enterEditMode()
        if (RereadField.MERCHANT in picked) updateMerchantName(fresh.merchantName)
        if (RereadField.AMOUNT in picked) {
            updateAmount(fresh.amount.toPlainString())
            updateCurrency(fresh.currency)
        }
        if (RereadField.TYPE in picked) {
            if (_transaction.value?.categoryGoesWith(fresh.transactionType) == true) updateCategory(fresh.category)
            updateTransactionType(fresh.transactionType)
        }
        saveChanges()
    }

    fun cancelEdit() {
        exitEditMode()
        // A currency tried in the editor moved the "≈" line; put back the saved row's.
        _transaction.value?.let { recalculateConvertedAmount(it) }
    }

    // One lookup at a time, so a slower earlier one can't land over a newer one.
    private var convertedAmountJob: Job? = null

    private fun recalculateConvertedAmount(transaction: TransactionEntity) {
        convertedAmountJob?.cancel()
        convertedAmountJob = viewModelScope.launch { calculateConvertedAmount(transaction) }
    }

    /**
     * The error for the first rule that stops [merged] being written over [fresh] (the row as
     * stored, null if unknown), or null. One place for every save rule, run early on a preview
     * and again inside the save transaction on the row about to be written. [splitsTotal] is
     * the split editor's sum, if it is in use.
     */
    private suspend fun saveRefusal(fresh: TransactionEntity?, merged: TransactionEntity, splitsTotal: BigDecimal?): UiText? {
        fun res(id: Int) = UiText.Res(id)
        if (splitsTotal != null && (merged.amount - splitsTotal).abs() > BigDecimal("0.01")) return res(R.string.txn_detail_error_splits_total)
        // A loan's amounts are all in its own currency: unlink it before changing the currency.
        if (blocksLoanCurrencyChange(fresh, merged.currency)) return res(R.string.txn_detail_error_loan_currency_locked)
        if (fresh == null) return if (merged.isSelfTransfer()) res(R.string.txn_detail_error_same_accounts) else null
        // Its money direction too: retyping a linked row would turn principal into repayment (#876).
        if (com.pennywiseai.tracker.domain.loan.LoanMath.blocksTypeChange(fresh.loanId, fresh.transactionType, merged.transactionType)) {
            return res(R.string.txn_detail_error_loan_type_locked)
        }
        if (fresh.editPartsEnteredPair(merged)) return res(R.string.txn_detail_error_entered_pair_locked)
        // A transfer with neither leg would undo the old effect and apply nothing.
        if (transferWithoutLegs(fresh, merged)) return res(R.string.txn_detail_error_transfer_accounts)
        if (merged.isSelfTransfer()) return res(R.string.txn_detail_error_same_accounts)
        // A split bill's shares (#346) are in its currency, on a row of its type, and within its amount.
        fresh.lentSharesTotal?.let { shares ->
            if (!fresh.currency.equals(merged.currency, ignoreCase = true)) return res(R.string.split_error_currency_locked)
            if (merged.transactionType != fresh.transactionType) return res(R.string.split_error_type_locked)
            if (merged.amount < shares) return res(R.string.split_error_amount_below_shares)
        }
        // Money back (#1525) stays on a row that can still hold it.
        if (com.pennywiseai.tracker.data.database.rules.MoneyBack.editBreaksLinks(fresh, merged, transactionRepository.moneyBackLinkSides(fresh.id))) {
            return res(R.string.money_back_error_unlink_first)
        }
        // Goal contributions keep their share in the transaction's currency (#914).
        if (merged.currency != fresh.currency && goalRepository.observeContributionsForTransaction(fresh.id).first().isNotEmpty()) {
            return res(R.string.goal_currency_locked_by_goal)
        }
        return null
    }

    /** [txn]'s bank as the edit form shows it and Save stores it; see [bankFor]. */
    fun resolvedBankName(txn: TransactionEntity, opened: TransactionEntity? = editStart): String? =
        availableAccounts.value.bankFor(txn.accountNumber, txn.bankName, opened)

    /** [txn] on the listed account its field shows, so a full number typed out moves that account's balance. */
    internal fun withResolvedAccount(txn: TransactionEntity, opened: TransactionEntity? = editStart): TransactionEntity {
        val bank = resolvedBankName(txn, opened)
        val account = availableAccounts.value.matchFor(txn.accountNumber, bank)
        return txn.copy(bankName = bank, accountNumber = account?.accountLast4 ?: txn.accountNumber)
    }

    /**
     * "Between my accounts" (#1050). If the other leg already arrived (same amount the
     * other way, on another account, within the hour) the two are paired, so the money
     * isn't counted twice. Otherwise the editor opens as a transfer with this row's leg
     * filled in, for the user to pick the other account and save.
     * The match is shown for the user to confirm before both rows change.
     */
    fun answerOwnTransfer() {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            try {
                findOwnTransferPartner(txn)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Saving the transaction failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_save_failed)
            }
        }
    }

    /** The other leg found for "Between my accounts", waiting for the user to confirm it. */
    private val _proposedTransferPartner = MutableStateFlow<TransactionEntity?>(null)
    val proposedTransferPartner: StateFlow<TransactionEntity?> = _proposedTransferPartner.asStateFlow()

    // A same-amount row nearby may be unrelated income, so it's shown before both rows change.
    private suspend fun findOwnTransferPartner(txn: TransactionEntity) {
        val partner = lookUpTransferPartner(txn)
        if (partner == null) editAsTransfer() else _proposedTransferPartner.value = partner
    }

    private suspend fun lookUpTransferPartner(txn: TransactionEntity): TransactionEntity? {
        val window = java.time.Duration.ofMinutes(60)
        return ownTransferPartner(
            txn,
            transactionRepository.getTransactionsBetweenDatesList(txn.dateTime.minus(window), txn.dateTime.plus(window)),
            accountBalanceRepository.profileAccountKeys().first(),
            transactionRepository.observeSplitsForActiveTransactions().first().mapTo(HashSet()) { it.transactionId },
            transactionRepository.getMoneyBackLinkedIds()
        )
    }

    private fun editAsTransfer() {
        enterEditMode()
        updateTransactionType(TransactionType.TRANSFER)
    }

    /** No: it isn't the other leg. Open the editor to pick the accounts instead. */
    fun declineTransferPartner() {
        _proposedTransferPartner.value = null
        editAsTransfer()
    }

    fun dismissTransferPartner() {
        _proposedTransferPartner.value = null
    }

    fun confirmTransferPartner() {
        val txnId = _transaction.value?.id ?: return
        val proposed = _proposedTransferPartner.value ?: return
        _proposedTransferPartner.value = null
        viewModelScope.launch {
            try {
                // Both rows as they are now: a scan may have corrected either while the
                // dialog was open. Pair only if the same row still matches; else ask again.
                val txn = transactionRepository.getTransactionById(txnId) ?: return@launch
                val partner = lookUpTransferPartner(txn)
                when {
                    partner?.id == proposed.id -> pairAsTransfer(txn, partner)
                    partner != null -> _proposedTransferPartner.value = partner
                    else -> editAsTransfer()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Saving the transaction failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_save_failed)
            }
        }
    }

    private suspend fun pairAsTransfer(txn: TransactionEntity, partner: TransactionEntity) {
        val (expense, income) = if (txn.transactionType == TransactionType.EXPENSE) txn to partner else partner to txn
        if (!transactionRepository.markAsTransferPair(expense, income)) {
            _errorMessage.value = UiText.Res(R.string.money_back_error_unlink_first)
            return
        }
        loadTransaction(txn.id)
        com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        _saveSuccess.value = true
    }

    /** The accounts to pick from for a payment whose message named none (#801), its bank's first. */
    data class AccountQuestion(
        val accounts: List<AccountInfo>,
        /** The bank's only account, which later messages with no number can be put on too; null when that would be a guess. */
        val rememberable: AccountInfo?
    )

    private val bankAccountMerges by lazy { BankAccountMergeStore(context) }

    val accountQuestion: StateFlow<AccountQuestion?> =
        combine(_transaction, availableAccounts, accountBalanceRepository.getAllLatestBalances()) { txn, listed, all ->
            txn?.let { accountQuestionFor(it, listed, all) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** The user's answer: moves the payment onto [account], its balance included, as an edit would. */
    fun assignAccount(account: AccountInfo, remember: Boolean) {
        val shown = _transaction.value ?: return
        viewModelScope.launch {
            try {
                val saved = BankAccountMergeStore.mutationMutex.withLock {
                    val written = accountBalanceRepository.inTransaction {
                        val fresh = transactionRepository.getTransactionById(shown.id)
                        // Answered or deleted elsewhere, or the account is gone, since the sheet opened.
                        if (fresh == null || fresh.isDeleted || !fresh.accountNumber.isNullOrBlank() ||
                            fresh.transactionType == TransactionType.TRANSFER ||
                            accountBalanceRepository.getLatestBalance(account.bankName, account.accountLast4) == null
                        ) return@inTransaction false
                        val updated = fresh.copy(
                            bankName = account.bankName,
                            accountNumber = account.accountLast4,
                            // Another bank's stated balance isn't this account's.
                            balanceAfter = fresh.balanceAfter.takeIf { account.bankName == fresh.bankName }
                        )
                        accountBalanceRepository.pinManualOpenings(fresh, updated)
                        transactionRepository.updateTransaction(updated)
                        accountBalanceRepository.reflectAccountPicked(fresh, updated)
                        true
                    }
                    if (written && remember) {
                        bankAccountMerges.rememberNumberless(account.bankName, shown.currency, account.accountLast4)
                    }
                    written
                }
                loadTransaction(shown.id)
                if (!saved) {
                    _errorMessage.value = UiText.Res(R.string.txn_detail_error_save_failed)
                    return@launch
                }
                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                _saveSuccess.value = true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Saving the account failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_save_failed)
            }
        }
    }

    /** Whether the menu offers "Not a transfer": the same check the action makes. */
    val canUnmarkTransferPair: StateFlow<Boolean> = _transaction
        .map { it != null && transactionRepository.canUnmarkTransferPair(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** "Not a transfer" (#801): both rows of the pair go back to an expense and an income. */
    fun unmarkTransferPair() {
        val txnId = _transaction.value?.id ?: return
        viewModelScope.launch {
            try {
                if (!transactionRepository.unmarkTransferPair(txnId)) {
                    _errorMessage.value = UiText.Res(R.string.txn_detail_error_save_failed)
                    return@launch
                }
                loadTransaction(txnId)
                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                _notice.value = UiText.Res(R.string.txn_detail_not_a_transfer_done)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Splitting the transfer failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_save_failed)
            }
        }
    }

    fun clearSaveSuccess() {
        _saveSuccess.value = false
    }

    private fun validateMerchantName(name: String) {
        if (name.isBlank()) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_merchant_required)
        } else {
            _errorMessage.value = null
        }
    }

    fun getReportUrl(): String {
        val txn = _transaction.value ?: return ""
        val smsBody = txn.smsBody ?: "Transaction: ${txn.merchantName} - ${txn.amount}"
        android.util.Log.d("TransactionDetailVM", "Generating report URL for transaction")
        val url = SmsReportUrlBuilder.buildUrl(context, smsBody, txn.smsSender)
        android.util.Log.d("TransactionDetailVM", "Report URL: ${url.take(200)}...")
        return url
    }

    fun showDeleteDialog() {
        _showDeleteDialog.value = true
    }

    fun hideDeleteDialog() {
        _showDeleteDialog.value = false
    }

    fun deleteTransaction() {
        viewModelScope.launch {
            _transaction.value?.let { txn ->
                _isDeleting.value = true
                _showDeleteDialog.value = false

                try {
                    txn.receiptPath?.let { receiptManager.deleteReceipt(it) }
                    deleteTransactionUseCase(txn)
                    _deleteSuccess.value = true
                    com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                } catch (e: Exception) {
                    _errorMessage.value = UiText.Res(R.string.txn_detail_error_delete)
                } finally {
                    _isDeleting.value = false
                }
            }
        }
    }

    // ========== Receipt Management ==========

    private val _receiptUri = MutableStateFlow<Uri?>(null)
    val receiptUri: StateFlow<Uri?> = _receiptUri.asStateFlow()

    private val _pendingReceiptUri = MutableStateFlow<Uri?>(null)
    val pendingReceiptUri: StateFlow<Uri?> = _pendingReceiptUri.asStateFlow()

    private val _receiptRemoved = MutableStateFlow(false)
    val receiptRemoved: StateFlow<Boolean> = _receiptRemoved.asStateFlow()

    /** An open edit that differs from how it opened: Back asks before throwing it away. */
    val hasUnsavedEdits: StateFlow<Boolean> = combine(
        _editableTransaction, _editableTags, _merchantAlias, _splits,
        combine(_pendingReceiptUri, _receiptRemoved) { picked, removed -> picked != null || removed }
    ) { edited, tags, alias, splits, receiptChanged ->
        edited != null && (edited != editStart || (editStartTags != null && tags != editStartTags) ||
            alias != _originalMerchantAlias || splits != _originalSplits.value || receiptChanged)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _showFullScreenReceipt = MutableStateFlow(false)
    val showFullScreenReceipt: StateFlow<Boolean> = _showFullScreenReceipt.asStateFlow()

    fun showFullScreenReceipt() { _showFullScreenReceipt.value = true }
    fun hideFullScreenReceipt() { _showFullScreenReceipt.value = false }

    // Shown under the receipt picker: a PDF that was turned away, or a save that failed.
    private val _receiptError = MutableStateFlow<UiText?>(null)
    val receiptError: StateFlow<UiText?> = _receiptError.asStateFlow()

    // A picked receipt is still being checked; Save waits for it.
    private val _checkingReceipt = MutableStateFlow(false)
    val checkingReceipt: StateFlow<Boolean> = _checkingReceipt.asStateFlow()

    // The check of the receipt last picked; a newer pick or a removal cancels it.
    private var receiptCheck: Job? = null

    /** Stops checking the file just picked (a provider can stall); the receipt already chosen stays. */
    fun cancelReceiptCheck() {
        receiptCheck?.cancel()
        _checkingReceipt.value = false
    }

    fun updatePendingReceiptUri(uri: Uri?) {
        cancelReceiptCheck()
        if (uri == null) {
            setPendingReceipt(null)
            return
        }
        // A PDF is checked as it's picked, so a bad one never waits until Save.
        _checkingReceipt.value = true
        _receiptError.value = null
        receiptCheck = viewModelScope.launch {
            val problem = receiptManager.checkReceipt(uri)
            if (problem == null) setPendingReceipt(uri) else _receiptError.value = problem.message()
            _checkingReceipt.value = false
        }
    }

    private fun setPendingReceipt(uri: Uri?) {
        _pendingReceiptUri.value = uri
        _receiptRemoved.value = false
        _receiptError.value = null
    }

    fun removeReceipt() {
        cancelReceiptCheck()
        _pendingReceiptUri.value = null
        _receiptRemoved.value = true
        _receiptError.value = null
    }

    /** Opens a PDF receipt in another app, which may read it until it closes. Null when there's none. */
    fun pdfReceiptViewIntent(): Intent? {
        val path = _transaction.value?.receiptPath?.takeIf { ReceiptFiles.isPdfPath(it) } ?: return null
        val uri = receiptManager.shareableUri(path) ?: return null
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, ReceiptManager.PDF_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun createCameraUri(): Uri = receiptManager.createCameraUri()

    // True when the transaction points at a receipt whose file isn't on this
    // device, e.g. restored from a backup made without photos (#839).
    private val _receiptMissing = MutableStateFlow(false)
    val receiptMissing: StateFlow<Boolean> = _receiptMissing.asStateFlow()

    private fun loadReceiptUri(transaction: TransactionEntity) {
        // Cleared first, so a receipt removed in an edit doesn't linger on screen.
        _receiptUri.value = null
        _receiptMissing.value = false
        transaction.receiptPath?.let { path ->
            // A restored backup's path is untrusted: only a file directly in receipts/ is shown.
            val file = receiptManager.storedReceiptFile(path)
            if (file != null && file.exists()) {
                _receiptUri.value = file.toUri()
            } else {
                _receiptMissing.value = true
            }
        }
    }

    // ========== Loan Management ==========

    private val _loan = MutableStateFlow<LoanEntity?>(null)
    val loan: StateFlow<LoanEntity?> = _loan.asStateFlow()

    private val _showMarkAsLoanSheet = MutableStateFlow(false)
    val showMarkAsLoanSheet: StateFlow<Boolean> = _showMarkAsLoanSheet.asStateFlow()

    val recentPersonNames: StateFlow<List<String>> = loanRepository.getRecentPersonNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _loanOverflowPrompt = MutableStateFlow<LoanOverflowPrompt?>(null)

    /** Set while a repayment that overshoots its loan waits for the user to say what the extra is. */
    val loanOverflowPrompt: StateFlow<LoanOverflowPrompt?> = _loanOverflowPrompt.asStateFlow()

    private data class PendingRepayment(val loanId: Long, val transactionId: Long, val contribution: BigDecimal, val note: String?)

    private var pendingOverflowRepayment: PendingRepayment? = null

    /** Records the waiting repayment with the user's answer for its extra. */
    fun resolveLoanOverflow(overflow: LoanOverflow) {
        val pending = pendingOverflowRepayment ?: return
        pendingOverflowRepayment = null
        _loanOverflowPrompt.value = null
        viewModelScope.launch {
            try {
                recordRepaymentOn(pending.loanId, pending.transactionId, pending.contribution, pending.note, overflow)
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Creating the loan failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_create_loan_failed)
            }
        }
    }

    /** Drops the waiting repayment: nothing is recorded. */
    fun dismissLoanOverflow() {
        pendingOverflowRepayment = null
        _loanOverflowPrompt.value = null
    }

    private suspend fun recordRepaymentOn(loanId: Long, transactionId: Long, contribution: BigDecimal, note: String?, overflow: LoanOverflow) {
        val paidOff = loanRepository.recordRepayment(loanId, transactionId, contribution, note, overflow)
        // Before the reloads: leaving the screen cancels them, and the payment is already saved.
        if (paidOff) mascotMoments.announce(MascotMoment.DebtPaidOff)
        _transaction.value = transactionRepository.getTransactionById(transactionId)
        _loan.value = loanRepository.getLoanById(loanId)
    }

    fun showMarkAsLoanSheet() { _showMarkAsLoanSheet.value = true }
    fun hideMarkAsLoanSheet() { _showMarkAsLoanSheet.value = false }

    private fun loadLoan(loanId: Long) {
        viewModelScope.launch {
            _loan.value = loanRepository.getLoanById(loanId)
        }
    }

    fun createLoanFromTransaction(
        personName: String,
        direction: LoanDirection,
        note: String?,
        loanAmount: BigDecimal? = null
    ) {
        val txn = _transaction.value ?: return
        // Clamp the user-supplied loan amount to (0, txn.amount]; fall back to the
        // full transaction amount when blank or out of range.
        val contribution = (loanAmount ?: txn.amount).let { input ->
            when {
                input <= BigDecimal.ZERO -> txn.amount
                input > txn.amount -> txn.amount
                else -> input
            }
        }
        viewModelScope.launch {
            try {
                // Check for existing loan in the OPPOSITE direction first (this is a repayment)
                val oppositeDirection = if (direction == LoanDirection.LENT) LoanDirection.BORROWED else LoanDirection.LENT
                // Only while something is still owed: an active loan left at zero (the
                // refresh never settles one, #876) would cap this payment to nothing and
                // swallow the new debt it should open.
                val oppositeLoan = loanRepository.findActiveLoanForPerson(personName, oppositeDirection, txn.currency)
                    ?.takeIf { it.remainingAmount.signum() > 0 }

                if (oppositeLoan != null) {
                    // Record as repayment on the opposite loan, threading the
                    // user-chosen partial amount so only that portion counts
                    // toward the loan's remaining balance. Paying more than is
                    // owed first asks what the extra is.
                    val extra = loanRepository.flippableOverflow(oppositeLoan.id, txn.id, contribution)
                    _showMarkAsLoanSheet.value = false
                    if (extra != null) {
                        pendingOverflowRepayment = PendingRepayment(oppositeLoan.id, txn.id, contribution, note)
                        _loanOverflowPrompt.value = LoanOverflowPrompt(oppositeLoan.personName, oppositeLoan.direction, extra, oppositeLoan.currency)
                        return@launch
                    }
                    recordRepaymentOn(oppositeLoan.id, txn.id, contribution, note, LoanOverflow.COUNT_AS_OWN)
                    return@launch
                }

                // No open loan, but they paid extra on a closed split bill: ask before using it (#1757).
                val credit = if (direction == LoanDirection.LENT) loanRepository.unusedCreditFor(personName, txn.currency, txn.id) else null
                if (credit != null) {
                    // The sheet stays open under the prompt: dismissing it keeps what was typed.
                    pendingLoan = PendingLoan(txn.id, personName, direction, note, contribution)
                    _loanCreditPrompt.value = credit
                    return@launch
                }
                lendOn(txn.id, personName, direction, note, contribution, null)
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Creating the loan failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_create_loan_failed)
            }
        }
    }

    /** Joins the person's open loan, or the one [credit] accepted, else starts one: one write in the repository. */
    private suspend fun lendOn(transactionId: Long, personName: String, direction: LoanDirection, note: String?, amount: BigDecimal, credit: CreditChoice?) {
        val txn = transactionRepository.getTransactionById(transactionId) ?: return
        val loanId = loanRepository.lendToPerson(personName, direction, amount, txn.currency, note, transactionId, credit)
        _transaction.value = transactionRepository.getTransactionById(transactionId)
        _loan.value = loanRepository.getLoanById(loanId)
        _showMarkAsLoanSheet.value = false
    }

    private data class PendingLoan(val transactionId: Long, val personName: String, val direction: LoanDirection, val note: String?, val amount: BigDecimal)

    private var pendingLoan: PendingLoan? = null

    private val _loanCreditPrompt = MutableStateFlow<UnusedCredit?>(null)

    /** "Mark as loan" found an unused part of the person's earlier payment (#1757): use it, or keep separate? */
    val loanCreditPrompt: StateFlow<UnusedCredit?> = _loanCreditPrompt.asStateFlow()

    /** Marks the waiting loan with the user's answer to [loanCreditPrompt]. */
    fun resolveLoanCredit(use: Boolean) {
        val pending = pendingLoan ?: return
        val credit = _loanCreditPrompt.value ?: return
        pendingLoan = null
        _loanCreditPrompt.value = null
        viewModelScope.launch {
            try {
                lendOn(pending.transactionId, pending.personName, pending.direction, pending.note, pending.amount, CreditChoice(credit.paymentId, use))
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Creating the loan failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_create_loan_failed)
            }
        }
    }

    /** Drops the waiting loan: nothing is marked, and the sheet is still open with its input. */
    fun dismissLoanCredit() {
        pendingLoan = null
        _loanCreditPrompt.value = null
    }

    private val _unlinkReversal = MutableStateFlow<BigDecimal?>(null)

    /**
     * What would be owed the other way once this row comes off its loan, e.g.
     * the advance's debt again after unmarking the bill that turned it around.
     * Null when unmarking leaves nothing running the other way.
     */
    val unlinkReversal: StateFlow<BigDecimal?> = _unlinkReversal.asStateFlow()

    /** Loads [unlinkReversal] for the unmark confirmation. */
    fun loadUnlinkReversal() {
        val txn = _transaction.value ?: return
        val loanId = txn.loanId ?: return
        _unlinkReversal.value = null
        viewModelScope.launch {
            _unlinkReversal.value = loanRepository.unlinkReversal(txn.id, loanId)
        }
    }

    /** Unmarks the loan; [keepReversal] keeps [unlinkReversal] as a loan the other way. */
    fun unlinkLoan(keepReversal: Boolean = false) {
        val txn = _transaction.value ?: return
        val loanId = txn.loanId ?: return
        _unlinkReversal.value = null
        viewModelScope.launch {
            try {
                loanRepository.unlinkTransaction(txn.id, loanId, keepReversal)
                _transaction.value = transactionRepository.getTransactionById(txn.id)
                _loan.value = null
            } catch (e: Exception) {
                android.util.Log.e("TransactionDetailVM", "Unlinking the loan failed", e)
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_unlink_loan_failed)
            }
        }
    }

    companion object {
        /** Types a transaction can be split across categories (#750). */
        val SPLITTABLE_TYPES = setOf(TransactionType.EXPENSE, TransactionType.CREDIT)
    }
}

/**
 * The merchant "apply to all from X" writes key on: the name the transaction
 * had before this edit, which is what the parser gives future SMS. Renaming
 * the merchant in the same edit must not move the mapping, the tag rule or
 * "update existing" to a name no SMS carries.
 */
internal fun merchantKeyForApply(originalMerchant: String?, savedMerchant: String): String =
    originalMerchant ?: savedMerchant

/** A typed reference number as stored: trimmed, and null when blank (#996). */
internal fun normalizeReference(raw: String?): String? = raw?.trim()?.ifEmpty { null }

/**
 * Runs [persist], which writes a row whose receipt goes from [oldPath] to [newPath].
 * If it fails, the just-saved new file is deleted and the old one kept. The old file
 * is left for [discardReplacedReceipt] once the whole save is done. A cancellation
 * deletes nothing: the write may already have committed, and an orphaned file is
 * harmless where a dangling path is not.
 */
internal suspend fun persistReceiptChange(
    oldPath: String?,
    newPath: String?,
    deleteReceipt: (String) -> Unit,
    persist: suspend () -> Unit
) {
    try {
        persist()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        if (newPath != null && newPath != oldPath) deleteReceipt(newPath)
        throw e
    }
}

/** Deletes the receipt a finished save replaced or removed; called after every step of the save. */
internal fun discardReplacedReceipt(oldPath: String?, newPath: String?, deleteReceipt: (String) -> Unit) {
    if (oldPath != null && oldPath != newPath) deleteReceipt(oldPath)
}

internal sealed class AliasWrite {
    data class Set(val merchant: String, val alias: String) : AliasWrite()
    data class Remove(val merchant: String) : AliasWrite()
}

/**
 * The alias change a save should make, or null for none. An edited alias field
 * is written under the saved merchant. A renamed merchant on one transaction
 * leaves every existing alias where it is (the old merchant's other
 * transactions still use it); a merchant that was only re-cased on save keeps
 * its alias under the new spelling.
 */
internal fun aliasWriteOnSave(
    originalMerchant: String?,
    merchant: String,
    originalAlias: String,
    editedAlias: String,
    existingAliasForMerchant: String? = null
): AliasWrite? {
    val edited = editedAlias.trim()
    val recasedOnly = originalMerchant != null && originalMerchant != merchant &&
        originalMerchant.equals(merchant, ignoreCase = true)
    return when {
        edited != originalAlias.trim() -> if (edited.isEmpty()) AliasWrite.Remove(merchant) else AliasWrite.Set(merchant, edited)
        // Same merchant, only re-cased on save: give the new spelling the alias too
        // (the old key stays for its other, still all-caps, transactions).
        // ...unless that spelling already has its own alias, which its other
        // transactions use: never overwrite it.
        recasedOnly && edited.isNotEmpty() && existingAliasForMerchant.isNullOrBlank() -> AliasWrite.Set(merchant, edited)
        else -> null
    }
}

/** A shortfall is money that left untracked; a surplus is money that came in. */
internal fun balanceAdjustmentType(d: BalanceDiscrepancy): TransactionType =
    if (d.delta.signum() < 0) TransactionType.EXPENSE else TransactionType.INCOME

/** The adjustment sheet's default category: Others for an expense, Income for income. */
internal fun List<CategoryEntity>.balanceAdjustmentDefaultCategory(type: TransactionType): String =
    if (type == TransactionType.INCOME) pickerDefault("Income", isIncome = true)
    else pickerDefault("Others", isIncome = false)

/** The manual transaction that explains [d]'s gap, reported on [tx] (#734). */
internal fun balanceAdjustment(
    tx: TransactionEntity,
    d: BalanceDiscrepancy,
    merchant: String,
    category: String
): TransactionEntity {
    val delta = d.delta
    // Just before the reporting transaction, but never at/before the
    // snapshot the detector starts from — or it would fall outside the
    // window and the mismatch would never clear.
    val since = d.since
    val at = tx.dateTime.minusSeconds(1).let { if (since != null && !it.isAfter(since)) tx.dateTime else it }
    return TransactionEntity(
        amount = delta.abs(),
        merchantName = merchant.trim().ifEmpty { "Balance adjustment" },
        category = category,
        transactionType = balanceAdjustmentType(d),
        dateTime = at,
        description = "Untracked amount so the app matches the bank's reported balance of " +
            CurrencyFormatter.formatCurrency(d.reported, d.currency, maskIfHidden = false), // stored text
        smsBody = null,
        bankName = tx.bankName,
        smsSender = null,
        accountNumber = tx.accountNumber,
        balanceAfter = null,
        transactionHash = "manual_balance_adjustment_${tx.id}",
        currency = d.currency
    )
}

/**
 * Switching a row to TRANSFER with no legs yet: the leg it already has is its own
 * account, as the source if money left it, the destination if money came in. Read
 * from the row as edited just [before] the switch, so an account picked in the editor wins.
 */
internal fun TransactionEntity.withKnownTransferLeg(before: TransactionEntity?): TransactionEntity {
    if (transactionType != TransactionType.TRANSFER || fromAccount != null || toAccount != null) return this
    if (before == null || before.transactionType == TransactionType.TRANSFER) return this
    val account = before.accountNumber ?: return this
    return if (before.transactionType == TransactionType.INCOME) {
        copy(toAccount = account, toBankName = before.bankName)
    } else {
        copy(fromAccount = account, fromBankName = before.bankName)
    }
}

/** The merged row written inside the save's transaction fails a check the edited row passed; rolls the save back. */
private class SaveRefusedException(val error: UiText) : Exception()

/** [row] is linked to a loan whose currency [editedCurrency] would change. */
private fun blocksLoanCurrencyChange(row: TransactionEntity?, editedCurrency: String): Boolean =
    LoanCurrencyRules.blocksCurrencyChange(
        linkedLoanId = row?.loanId,
        originalCurrency = row?.currency.orEmpty(),
        editedCurrency = editedCurrency
    )

/** A transfer from an account to itself, which moves no money. */
private fun TransactionEntity.isSelfTransfer(): Boolean =
    transactionType == TransactionType.TRANSFER &&
        fromAccount != null &&
        toAccount != null &&
        fromAccount == toAccount &&
        (fromBankName == null || toBankName == null || fromBankName == toBankName)

/**
 * [edited] laid over [fresh], the row as stored now (#1484): a field takes the edited
 * value only when it differs from [start], the row as the edit opened; every other field
 * keeps [fresh]'s, so a change made elsewhere meanwhile isn't written back over.
 */
internal fun mergeEditOntoFresh(start: TransactionEntity, edited: TransactionEntity, fresh: TransactionEntity): TransactionEntity {
    fun <T> pick(s: T, e: T, f: T) = if (e != s) e else f
    // An account and its bank, and a budget type and its category, only make sense together:
    // if the edit changed either half it supplies both, otherwise both stay as stored.
    val accountEdited = edited.accountNumber != start.accountNumber || edited.bankName != start.bankName
    val fromEdited = edited.fromAccount != start.fromAccount || edited.fromBankName != start.fromBankName
    val toEdited = edited.toAccount != start.toAccount || edited.toBankName != start.toBankName
    val budgetEdited = edited.budgetImpactType != start.budgetImpactType || edited.budgetCategory != start.budgetCategory
    return fresh.copy(
        merchantName = pick(start.merchantName, edited.merchantName, fresh.merchantName),
        amount = if (edited.amount.compareTo(start.amount) != 0) edited.amount else fresh.amount,
        transactionType = pick(start.transactionType, edited.transactionType, fresh.transactionType),
        category = pick(start.category, edited.category, fresh.category),
        dateTime = pick(start.dateTime, edited.dateTime, fresh.dateTime),
        description = pick(start.description, edited.description, fresh.description),
        accountNumber = if (accountEdited) edited.accountNumber else fresh.accountNumber,
        bankName = if (accountEdited) edited.bankName else fresh.bankName,
        fromAccount = if (fromEdited) edited.fromAccount else fresh.fromAccount,
        fromBankName = if (fromEdited) edited.fromBankName else fresh.fromBankName,
        toAccount = if (toEdited) edited.toAccount else fresh.toAccount,
        toBankName = if (toEdited) edited.toBankName else fresh.toBankName,
        reference = pick(start.reference, edited.reference, fresh.reference),
        isRecurring = pick(start.isRecurring, edited.isRecurring, fresh.isRecurring),
        profileId = pick(start.profileId, edited.profileId, fresh.profileId),
        budgetImpactType = if (budgetEdited) edited.budgetImpactType else fresh.budgetImpactType,
        budgetCategory = if (budgetEdited) edited.budgetCategory else fresh.budgetCategory,
        currency = pick(start.currency, edited.currency, fresh.currency),
    )
}

/** [updated] turned [original] into a standalone transfer that moves no account. */
internal fun transferWithoutLegs(original: TransactionEntity, updated: TransactionEntity): Boolean =
    original.transactionType != TransactionType.TRANSFER &&
        updated.transactionType == TransactionType.TRANSFER &&
        updated.transferPairId == null &&
        updated.fromAccount == null && updated.toAccount == null

/**
 * The other leg of [txn] among [nearby] rows, if it arrived: the self-transfer match on
 * the same profile (a Business income an hour later isn't a Personal transfer's other
 * leg), not already answered.
 */
internal fun ownTransferPartner(
    txn: TransactionEntity,
    nearby: List<TransactionEntity>,
    profileAccountKeys: Map<Long, Set<String>>,
    categorySplitIds: Set<Long> = emptySet(),
    moneyBackIds: Set<Long> = emptySet()
): TransactionEntity? {
    // Rows already answered (a loan, a split bill, a refund, money back, a split across
    // categories) are dropped before matching, so a nearer one can't take the match or be
    // turned into a transfer. [moneyBackIds] counts links to deleted rows, which the totals skip.
    val candidates = com.pennywiseai.tracker.domain.model.filterTransactionsByProfile(
        nearby.filter {
            it.id == txn.id || (
                it.loanId == null && it.lentSharesTotal == null &&
                    it.budgetImpactType == null && it.refundedTotal == null && it.refundLinkedTotal == null &&
                    it.id !in categorySplitIds && it.id !in moneyBackIds
                )
        },
        txn.effectiveProfileId(profileAccountKeys),
        profileAccountKeys
    )
    // Matched against this row directly: in a list-wide pairing another equal expense
    // could claim this row's credit first, leaving the real leg unoffered.
    val wanted = when (txn.transactionType) {
        TransactionType.EXPENSE -> TransactionType.INCOME
        TransactionType.INCOME -> TransactionType.EXPENSE
        else -> return null
    }
    val acct = txn.accountNumber?.takeIf { it.isNotBlank() }?.let { "${txn.bankName.orEmpty()}|$it" }
    return candidates
        .filter { it.id != txn.id && it.transactionType == wanted && it.transferPairId == null }
        .filter { it.currency == txn.currency && it.amount.compareTo(txn.amount) == 0 }
        .filter { other ->
            val otherAcct = other.accountNumber?.takeIf { it.isNotBlank() }?.let { "${other.bankName.orEmpty()}|$it" }
            acct == null || otherAcct == null || acct != otherAcct
        }
        .map { it to kotlin.math.abs(java.time.Duration.between(txn.dateTime, it.dateTime).toMinutes()) }
        .filter { (_, minutes) -> minutes <= 60 }
        .minByOrNull { (_, minutes) -> minutes }
        ?.first
}

/**
 * The question to ask about [txn], or null when its message named an account or there is no
 * [listed] account at its bank to pick. [all] also has the ignored accounts, which still make
 * a remembered choice a guess.
 */
internal fun accountQuestionFor(
    txn: TransactionEntity,
    listed: List<TransactionDetailViewModel.AccountInfo>,
    all: List<AccountBalanceEntity>
): TransactionDetailViewModel.AccountQuestion? {
    val pickable = listed.filter { MissingAccounts.isPickable(it.accountLast4) }
    if (!MissingAccounts.isMissing(txn, MissingAccounts.banks(listed.map { "${it.bankName}_${it.accountLast4}" }))) return null
    val (atBank, others) = pickable.partition { it.bankName == txn.bankName }
    val only = all.filter { it.bankName == txn.bankName && MissingAccounts.isPickable(it.accountLast4) }.singleOrNull()
        ?.takeIf { !it.isLiability && it.resolvedCurrency == txn.currency && txn.transactionType != TransactionType.CREDIT }
    return TransactionDetailViewModel.AccountQuestion(
        accounts = atBank + others,
        rememberable = only?.let { o -> atBank.find { it.accountLast4 == o.accountLast4 } }
    )
}
