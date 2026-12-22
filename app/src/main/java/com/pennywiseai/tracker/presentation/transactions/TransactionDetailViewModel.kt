package com.pennywiseai.tracker.presentation.transactions

import com.pennywiseai.tracker.domain.security.AppAuthManager

import com.pennywiseai.tracker.data.mapper.withTransferAccount

import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.R
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.ui.components.SplitItem
import com.pennywiseai.tracker.data.receipt.ReceiptFiles
import com.pennywiseai.tracker.data.receipt.ReceiptManager
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.LoanRepository
import com.pennywiseai.tracker.data.repository.MerchantAliasRepository
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.mappingFits
import com.pennywiseai.tracker.ui.components.forTransactionType
import com.pennywiseai.tracker.ui.components.pickerDefault
import com.pennywiseai.tracker.utils.BalanceDiscrepancy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.repository.TransactionLinkRepository
import com.pennywiseai.tracker.data.repository.TransactionLocationRepository
import com.pennywiseai.tracker.data.database.entity.TransactionLocationEntity
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.data.repository.LinkedItem
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.domain.loan.LoanCurrencyRules
import com.pennywiseai.tracker.domain.usecase.DeleteTransactionUseCase
import com.pennywiseai.tracker.presentation.add.message
import com.pennywiseai.tracker.domain.security.BiometricAuthManager
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.utils.isPairedTransferLeg
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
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
    private val userPreferencesRepository: UserPreferencesRepository,
    private val receiptManager: ReceiptManager,
    private val deleteTransactionUseCase: DeleteTransactionUseCase,
    private val ruleRepository: com.pennywiseai.tracker.domain.repository.RuleRepository,
    private val detectBalanceDiscrepancy: com.pennywiseai.tracker.domain.usecase.DetectBalanceDiscrepancyUseCase,
    private val goalRepository: com.pennywiseai.tracker.data.repository.GoalRepository,
    private val transactionLinkRepository: TransactionLinkRepository,
    private val transactionLocationRepository: TransactionLocationRepository,
    private val biometricAuthManager: BiometricAuthManager,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val trackingOnlyAccountsStore: TrackingOnlyAccountsStore,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val appAuthManager: AppAuthManager,
    private val freezePeriodRepository: com.pennywiseai.tracker.data.repository.FreezePeriodRepository? = null
) : ViewModel() {
    
    private val _transaction = MutableStateFlow<TransactionEntity?>(null)
    val transaction: StateFlow<TransactionEntity?> = _transaction.asStateFlow()

    /** Names of the rules that ran on this transaction (#1816). */
    val appliedRules: StateFlow<List<String>> = _transaction
        .flatMapLatest { tx ->
            if (tx == null) flowOf(emptyList())
            else ruleRepository.observeRuleNamesForTransaction(tx.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _initialTransaction = MutableStateFlow<TransactionEntity?>(null)
    val initialTransaction: StateFlow<TransactionEntity?> = _initialTransaction.asStateFlow()

    private val _initialSplits = MutableStateFlow<List<SplitItem>?>(null)
    private val _initialTags = MutableStateFlow<List<String>?>(null)
    private val _initialReceiptUri = MutableStateFlow<Uri?>(null)
    private var initialSnapshotTaken = false

    private data class PendingTypeCategoryAutoApply(
        val sourceTransactionId: Long,
        val merchantName: String,
        val newType: TransactionType?,
        val newCategory: String,
        val fromBank: String? = null,
        val fromAccount: String? = null,
        val toBank: String? = null,
        val toAccount: String? = null,
        val shouldSetMapping: Boolean = true
    )

    private data class PendingMerchantAliasAutoApply(
        val merchantName: String,
        val alias: String
    )

    private val _pendingTypeCategoryAutoApply = MutableStateFlow<PendingTypeCategoryAutoApply?>(null)
    private val _pendingMerchantAliasAutoApply = MutableStateFlow<PendingMerchantAliasAutoApply?>(null)
    private val commitScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )



    private val _primaryCurrency = MutableStateFlow("INR")
    val primaryCurrency: StateFlow<String> = _primaryCurrency.asStateFlow()

    val transactionLocation: StateFlow<TransactionLocationEntity?> = _transaction
        .flatMapLatest { tx ->
            if (tx == null) flowOf(null)
            else transactionLocationRepository.observeLocationForTransaction(tx.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val isIncomeHiddenByDefault: StateFlow<Boolean> = userPreferencesRepository.isIncomeHiddenByDefault
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val isFrozenByPeriod: StateFlow<Boolean> = combine(
        _transaction,
        freezePeriodRepository?.observeAll() ?: flowOf(emptyList())
    ) { txn, periods ->
        txn != null && periods.any {
            it.isEnabled && !txn.dateTime.isBefore(it.startDateTime) && !txn.dateTime.isAfter(it.endDateTime)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private suspend fun ensureMutable(isDelete: Boolean = false): TransactionEntity? {
        val current = _transaction.value ?: return null
        if (transactionRepository.isTransactionFrozen(current)) {
            _errorMessage.value = UiText.Res(
                if (isDelete) R.string.freeze_period_blocked_delete_msg
                else R.string.freeze_period_blocked_edit_msg
            )
            return null
        }
        return current
    }

    fun toggleTransactionFrozen() {
        val current = _transaction.value ?: return
        if (isFrozenByPeriod.value) {
            _errorMessage.value = UiText.Res(R.string.freeze_period_covered_unfreeze_blocked)
            return
        }
        viewModelScope.launch {
            val targetFrozen = !current.isFrozen
            if (transactionRepository.setTransactionFrozen(current.id, targetFrozen)) {
                _transaction.value = current.copy(isFrozen = targetFrozen)
            } else {
                _errorMessage.value = UiText.Res(R.string.freeze_period_covered_unfreeze_blocked)
            }
        }
    }

    val linkedSummary: StateFlow<LinkedTransactionSummary?> = _transaction
        .flatMapLatest { tx ->
            if (tx == null) flowOf(null)
            else transactionLinkRepository.observeSummaryForTransaction(tx.id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val linkedItems: StateFlow<List<LinkedItem>> = _transaction
        .flatMapLatest { tx ->
            if (tx == null) flowOf(emptyList())
            else {
                val isExpense = tx.transactionType == TransactionType.EXPENSE ||
                    tx.transactionType == TransactionType.CREDIT
                transactionLinkRepository.observeDetailLinks(tx.id, isExpense)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _showLinkSheet = MutableStateFlow(false)
    val showLinkSheet: StateFlow<Boolean> = _showLinkSheet.asStateFlow()

    private val _showPickerSheet = MutableStateFlow(false)
    val showPickerSheet: StateFlow<Boolean> = _showPickerSheet.asStateFlow()

    private val _showPastCandidates = MutableStateFlow(false)
    val showPastCandidates: StateFlow<Boolean> = _showPastCandidates.asStateFlow()

    private val _candidateSearchQuery = MutableStateFlow("")
    val candidateSearchQuery: StateFlow<String> = _candidateSearchQuery.asStateFlow()

    val candidates: StateFlow<List<TransactionEntity>> = combine(
        _transaction.filterNotNull(),
        _showPastCandidates,
        _candidateSearchQuery
    ) { tx, showPast, query ->
        Triple(tx, showPast, query)
    }.flatMapLatest { (tx, showPast, query) ->
        transactionLinkRepository.observeCandidates(tx, showPast, query)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun openLinkSheet() { _showLinkSheet.value = true }
    fun closeLinkSheet() { _showLinkSheet.value = false }

    fun openPickerSheet() { _showPickerSheet.value = true }
    fun closePickerSheet() { _showPickerSheet.value = false }

    private val _showMergeDuplicatesSheet = MutableStateFlow(false)
    val showMergeDuplicatesSheet: StateFlow<Boolean> = _showMergeDuplicatesSheet.asStateFlow()

    private val _mergeSearchQuery = MutableStateFlow("")
    val mergeSearchQuery: StateFlow<String> = _mergeSearchQuery.asStateFlow()

    val mergeCandidateDuplicateCounts: StateFlow<Map<Long, Int>> =
        transactionRepository.observeDuplicateCounts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val mergeCandidates: StateFlow<List<TransactionEntity>> = combine(
        _transaction.filterNotNull(),
        transactionRepository.getAllTransactions(),
        _mergeSearchQuery
    ) { current, allWinners, query ->
        val trimmedQuery = query.trim()
        allWinners
            .filter { candidate ->
                !candidate.isDeleted &&
                    candidate.duplicateOfId == null &&
                    candidate.id != current.id &&
                    candidate.transactionType == current.transactionType &&
                    candidate.currency.equals(current.currency, ignoreCase = true) &&
                    candidate.amount.compareTo(current.amount) == 0 &&
                    (trimmedQuery.isEmpty() ||
                        candidate.merchantName.contains(trimmedQuery, ignoreCase = true) ||
                        candidate.description?.contains(trimmedQuery, ignoreCase = true) == true ||
                        candidate.bankName?.contains(trimmedQuery, ignoreCase = true) == true ||
                        candidate.reference?.contains(trimmedQuery, ignoreCase = true) == true ||
                        candidate.accountNumber?.contains(trimmedQuery, ignoreCase = true) == true)
            }
            .sortedWith(
                compareBy<TransactionEntity> { candidate ->
                    kotlin.math.abs(java.time.Duration.between(candidate.dateTime, current.dateTime).toMillis())
                }.thenByDescending { it.dateTime }
            )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun openMergeDuplicatesSheet() {
        _mergeSearchQuery.value = ""
        _showMergeDuplicatesSheet.value = true
    }

    fun closeMergeDuplicatesSheet() {
        _showMergeDuplicatesSheet.value = false
    }

    fun setMergeSearchQuery(query: String) {
        _mergeSearchQuery.value = query
    }

    fun mergeDuplicateTransaction(chosenWinnerId: Long) {
        viewModelScope.launch {
            val current = ensureMutable() ?: return@launch
            if (current.duplicateOfId != null) return@launch
            _isSaving.value = true
            try {
                val merged = transactionRepository.mergeTransactionAsDuplicate(
                    mainId = current.id,
                    chosenWinnerId = chosenWinnerId
                )
                if (merged != null) {
                    accountBalanceRepository.applyTransactionBalanceShift(
                        original = merged,
                        updated = merged.copy(duplicateOfId = current.id)
                    )
                    _showMergeDuplicatesSheet.value = false
                    loadTransaction(current.id)
                    _saveSuccess.value = true
                    com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                }
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_save, listOf(e.message ?: ""))
            } finally {
                _isSaving.value = false
            }
        }
    }

    fun toggleShowPastCandidates() {
        _showPastCandidates.update { !it }
    }

    fun setCandidateSearchQuery(query: String) {
        _candidateSearchQuery.value = query
    }

    fun unlockIncome(
        activity: androidx.fragment.app.FragmentActivity,
        onSuccess: () -> Unit = {}
    ) {
        if (AmountPrivacy.incomeUnlocked) {
            onSuccess()
            return
        }
        appAuthManager.authenticate(
            activity = activity,
            title = context.getString(R.string.income_privacy_prompt_title),
            onSuccess = {
                AmountPrivacy.incomeUnlocked = true
                onSuccess()
            },
            onError = { /* ignored */ }
        )
    }

    suspend fun getSuggestedAmounts(candidate: TransactionEntity): Pair<BigDecimal, BigDecimal> {
        val current = _transaction.value ?: return Pair(candidate.amount, candidate.amount)
        val currentSum = linkedSummary.value
        return transactionLinkRepository.calculateSuggestedAmounts(current, candidate)
    }

    fun linkTransaction(candidate: TransactionEntity, expenseAmount: BigDecimal, incomeAmount: BigDecimal) {
        viewModelScope.launch {
            val current = _transaction.value ?: return@launch
            val isCurrentExpense = current.transactionType == TransactionType.EXPENSE ||
                current.transactionType == TransactionType.CREDIT

            val expenseId = if (isCurrentExpense) current.id else candidate.id
            val incomeId = if (isCurrentExpense) candidate.id else current.id

            transactionLinkRepository.linkTransactions(
                expenseId = expenseId,
                incomeId = incomeId,
                expenseAmount = expenseAmount,
                incomeAmount = incomeAmount
            )
            _showPickerSheet.value = false
        }
    }

    fun unlinkTransaction(linkId: Long) {
        viewModelScope.launch {
            transactionLinkRepository.unlink(linkId)
        }
    }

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
    private val _tagsLoaded = MutableStateFlow(false)

    // Read-only set of tag names on the currently loaded transaction.
    val transactionTags: StateFlow<List<String>> = _transaction
        .flatMapLatest { tx ->
            if (tx == null) flowOf(emptyList())
            else tagRepository.observeTagNamesForTransaction(tx.id).onEach {
                _tagsLoaded.value = true
            }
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

    private var duplicatesJob: kotlinx.coroutines.Job? = null
    private val _duplicates = MutableStateFlow<List<TransactionEntity>>(emptyList())
    val duplicates: StateFlow<List<TransactionEntity>> = _duplicates.asStateFlow()
    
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
            val txn = ensureMutable() ?: return@launch
            if (txn.duplicateOfId != null) return@launch
            if (txn.excludedFromAnalytics == excluded) return@launch
            transactionRepository.updateTransaction(
                txn.copy(excludedFromAnalytics = excluded, updatedAt = LocalDateTime.now())
            )
            _transaction.value = transactionRepository.getTransactionById(txn.id)
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    // Split-related state
    private val _splits = MutableStateFlow<List<SplitItem>>(emptyList())
    val splits: StateFlow<List<SplitItem>> = _splits.asStateFlow()

    val canUndo: StateFlow<Boolean> = combine(
        combine(_transaction, _initialTransaction) { currentTx, initTx ->
            initTx != null && currentTx != null && initTx.id == currentTx.id &&
                currentTx.copy(updatedAt = initTx.updatedAt, createdAt = initTx.createdAt) != initTx
        },
        combine(_splits, _initialSplits) { currentSplits, initSplits ->
            initSplits != null && (
                currentSplits.size != initSplits.size ||
                currentSplits.indices.any { i ->
                    currentSplits[i].category != initSplits[i].category ||
                    currentSplits[i].amount.compareTo(initSplits[i].amount) != 0
                }
            )
        },
        combine(transactionTags, _initialTags, _tagsLoaded) { currentTags, initTags, tagsLoaded ->
            tagsLoaded && initTags != null && currentTags.sorted() != initTags.sorted()
        },
        combine(_pendingTypeCategoryAutoApply, _pendingMerchantAliasAutoApply) { pendingCat, pendingAlias ->
            pendingCat != null || pendingAlias != null
        }
    ) { txChanged, splitsChanged, tagsChanged, hasPendingAutoApply ->
        txChanged || splitsChanged || tagsChanged || hasPendingAutoApply
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _originalSplits = MutableStateFlow<List<SplitItem>>(emptyList())

    private val _showSplitEditor = MutableStateFlow(false)
    val showSplitEditor: StateFlow<Boolean> = _showSplitEditor.asStateFlow()

    // Bank-reported balance vs. what the ledger predicts (#734/#135); null = consistent.
    private val _balanceDiscrepancy = MutableStateFlow<com.pennywiseai.tracker.utils.BalanceDiscrepancy?>(null)
    val balanceDiscrepancy: StateFlow<com.pennywiseai.tracker.utils.BalanceDiscrepancy?> = _balanceDiscrepancy.asStateFlow()
    private val _isAddingAdjustment = MutableStateFlow(false)
    val isAddingAdjustment: StateFlow<Boolean> = _isAddingAdjustment.asStateFlow()

    private val _hasSplits = MutableStateFlow(false)
    val hasSplits: StateFlow<Boolean> = _hasSplits.asStateFlow()
    
    // Categories should be based on transaction type
    val categories: StateFlow<List<CategoryEntity>> = combine(
        _editableTransaction,
        _transaction
    ) { editable, original ->
        val transaction = editable ?: original
        transaction?.transactionType ?: TransactionType.EXPENSE
    }.flatMapLatest { txType ->
        // Picker: hidden categories are excluded from selection (#736).
        when (txType) {
            TransactionType.EXPENSE, TransactionType.TRANSFER, TransactionType.CREDIT ->
                categoryRepository.getVisibleExpenseCategories()
            TransactionType.INCOME ->
                categoryRepository.getVisibleIncomeCategories()
            TransactionType.INVESTMENT ->
                categoryRepository.getVisibleInvestmentCategories()
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )
    
    // Available accounts for linking (excluding hidden and tracking-only accounts)
    val availableAccounts = combine(
        accountBalanceRepository.getAllLatestBalances(),
        ignoredAccountsStore.keysFlow,
        trackingOnlyAccountsStore.keysFlow
    ) { balances, ignoredKeys, trackingOnlyKeys ->
        balances
            .filterNot { balance ->
                val key = IgnoredAccountsStore.keyFor(balance.bankName, balance.accountLast4)
                key in ignoredKeys || key in trackingOnlyKeys
            }
            .map { balance ->
                AccountInfo(
                    bankName = balance.bankName,
                    accountLast4 = balance.accountLast4,
                    displayName = balance.displayLabel,
                    isCreditCard = balance.isCreditCard
                )
            }
            .distinctBy { "${it.bankName}_${it.accountLast4}" }
    }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val allMerchants: StateFlow<List<String>> = transactionRepository.getAllMerchants()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )
    
    data class AccountInfo(
        val bankName: String,
        val accountLast4: String,
        val displayName: String,
        val isCreditCard: Boolean
    )
    
    fun loadTransaction(transactionId: Long) {
        viewModelScope.launch {
            val transaction = transactionRepository.getTransactionById(transactionId)
            val isDifferentTx = _initialTransaction.value?.id != transactionId
            if ((!initialSnapshotTaken || isDifferentTx) && transaction != null) {
                _tagsLoaded.value = false
                _initialTransaction.value = transaction
                _initialTags.value = tagRepository.getTagNamesForTransaction(transaction.id)
                val initSplitsList = if (transactionRepository.hasSplits(transaction.id)) {
                    transactionRepository.getSplitsForTransaction(transaction.id).first().map {
                        SplitItem(
                            id = it.id,
                            category = it.category,
                            amount = it.amount
                        )
                    }
                } else {
                    emptyList()
                }
                _initialSplits.value = initSplitsList
                _splits.value = initSplitsList
                initialSnapshotTaken = true
            }
            if (transaction != null) {
                _transaction.value = transaction
            }
            transaction?.let {
                determinePrimaryCurrency(it)
                calculateConvertedAmount(it)
                // Splits are a live Flow that never completes: collected on its own
                // job, or nothing below would ever run for a split transaction —
                // its loan chip came back as "Mark as loan" (#1032).
                splitsJob?.cancel()
                splitsJob = viewModelScope.launch { loadSplits(transactionId) }
                duplicatesJob?.cancel()
                if (it.duplicateOfId == null) {
                    duplicatesJob = viewModelScope.launch {
                        transactionRepository.observeDuplicatesForTransaction(it.id).collect { list ->
                            _duplicates.value = list
                        }
                    }
                } else {
                    _duplicates.value = emptyList()
                }
                loadReceiptUri(it)
                // Clear stale loan state when the (re)loaded transaction has no
                // loan — e.g. the loan was deleted elsewhere and we reload on
                // resume (#444). Otherwise the loan chip would persist.
                val loanId = it.loanId
                if (loanId != null) loadLoan(loanId) else _loan.value = null
                _budgetImpactType.value = it.budgetImpactType
                _budgetCategory.value = it.budgetCategory
                loadAccountProfileId(it)
                _balanceDiscrepancy.value = runCatching { detectBalanceDiscrepancy.execute(it) }.getOrNull()
            }
        }
    }

    // Every visible category of both types: the adjustment sheet's picker
    // filters by the adjustment's own type, which can differ from this one's.
    val adjustmentCategories: StateFlow<List<CategoryEntity>> = categoryRepository.getVisibleCategories()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allVisibleCategories: StateFlow<List<CategoryEntity>> = adjustmentCategories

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
                transactionRepository.insertTransaction(balanceAdjustment(tx, d, name, category))
                _balanceDiscrepancy.value = detectBalanceDiscrepancy.execute(tx)
                if (_balanceDiscrepancy.value == null) {
                    com.pennywiseai.tracker.receiver.SmsBroadcastReceiver.cancelBalanceDiscrepancyNotification(context, tx)
                }
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_add_adjustment, listOf(e.message.toString()))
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
        _accountProfileId.value = balance?.profileId
        _accountCurrency.value = balance?.let {
            CurrencyFormatter.resolveAccountCurrency(it.sourceType, it.currency, it.bankName)
        }
    }

    private var splitsJob: kotlinx.coroutines.Job? = null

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
                    if (_initialSplits.value == null) {
                        _initialSplits.value = splitItems
                    }
                    _showSplitEditor.value = splitItems.isNotEmpty()
                }
        } else {
            _splits.value = emptyList()
            _originalSplits.value = emptyList()
            _showSplitEditor.value = false
            if (_initialSplits.value == null) {
                _initialSplits.value = emptyList()
            }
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

    fun enterEditMode() {
        val current = _transaction.value
        if (current != null && (current.isFrozen || isFrozenByPeriod.value)) {
            _errorMessage.value = UiText.Res(R.string.freeze_period_blocked_edit_msg)
            return
        }
        _editableTransaction.value = _transaction.value?.copy()
        _isEditMode.value = true
        _errorMessage.value = null
        cancelReceiptCheck()
        _pendingReceiptUri.value = null
        _receiptRemoved.value = false
        _receiptError.value = null

        // Seed the editable tag list from the persisted tags.
        _transaction.value?.let { txn ->
            viewModelScope.launch {
                _editableTags.value = tagRepository.getTagNamesForTransaction(txn.id)
            }
        }

        // Restore split state from original splits
        if (_hasSplits.value) {
            _splits.value = _originalSplits.value
            _showSplitEditor.value = true
        }

        // Load count of other transactions from same merchant + any saved alias
        _transaction.value?.let { txn ->
            viewModelScope.launch {
                val count = transactionRepository.getOtherTransactionCountForMerchant(
                    txn.merchantName,
                    txn.id
                )
                _existingTransactionCount.value = count

                val alias = merchantAliasRepository.getAliasForMerchant(txn.merchantName) ?: ""
                _originalMerchantAlias = alias
                _merchantAlias.value = alias
            }
        }
    }
    
    fun exitEditMode() {
        _editableTransaction.value = null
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
        _showSplitEditor.value = _hasSplits.value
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
    
    fun updateAmount(amountStr: String) {
        val amount = amountStr.toBigDecimalOrNull()
        if (amount != null && amount > BigDecimal.ZERO) {
            _editableTransaction.update { current ->
                current?.copy(amount = amount)
            }
            _errorMessage.value = null
        } else if (amountStr.isNotEmpty()) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_amount_positive_number)
        }
    }
    
    fun updateTransactionType(type: TransactionType) {
        val current = _editableTransaction.value ?: return
        val currentCat = current.category
        val isSupported = when (type) {
            TransactionType.EXPENSE, TransactionType.TRANSFER, TransactionType.CREDIT ->
                currentCat !in listOf("Salary", "Income", "Mutual Funds", "Crypto", "Fixed Deposits", "Direct Stocks", "Sovereign Gold Bonds", "Corporate Bonds", "Real Estate", "F&O", "PPF/NSC/NPS")
            TransactionType.INCOME ->
                currentCat in listOf("Salary", "Income")
            TransactionType.INVESTMENT ->
                currentCat in listOf("Investments", "Mutual Funds", "Crypto", "Fixed Deposits", "Direct Stocks", "Sovereign Gold Bonds", "Corporate Bonds", "Real Estate", "F&O", "PPF/NSC/NPS")
        }
        val defaultCat = when (type) {
            TransactionType.INVESTMENT -> "Mutual Funds"
            TransactionType.INCOME -> "Income"
            TransactionType.EXPENSE, TransactionType.TRANSFER, TransactionType.CREDIT -> "Others"
        }
        val finalCat = if (isSupported) currentCat else defaultCat

        if (type != TransactionType.INCOME) {
            _budgetImpactType.value = null
            _budgetCategory.value = null
            _editableTransaction.update { tx ->
                tx?.copy(transactionType = type, category = finalCat, budgetImpactType = null, budgetCategory = null)
            }
        } else {
            _editableTransaction.update { tx ->
                tx?.copy(transactionType = type, category = finalCat)
            }
        }
    }
    
    fun updateCategory(category: String) {
        _editableTransaction.update { current ->
            current?.copy(category = category.ifEmpty { "Others" })
        }
    }

    /**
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
    fun createAndSelectCategory(name: String, color: String, icon: String? = null, parentId: Long? = null, defaultTag: String? = null, onResult: (Boolean) -> Unit = {}) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) { onResult(false); return }
        val tx = _editableTransaction.value ?: _transaction.value
        val txType = tx?.transactionType ?: TransactionType.EXPENSE
        val isIncome = txType == TransactionType.INCOME
        val isInvestment = txType == TransactionType.INVESTMENT
        viewModelScope.launch {
            try {
                val existing = categoryRepository.getCategoryByName(trimmed)
                if (existing != null && (existing.isIncome != isIncome || existing.isInvestment != isInvestment)) {
                    // A category with this name already exists but for the other
                    // type; selecting it would filter it out of the picker and
                    // blank the chip. Surface it instead of silently misbehaving.
                    _errorMessage.value = UiText.Res(
                        if (existing.isInvestment) R.string.category_investments
                        else if (existing.isIncome) R.string.txn_detail_error_category_exists_income
                        else R.string.txn_detail_error_category_exists_expense,
                        listOf(trimmed)
                    )
                    onResult(false)
                    return@launch
                }
                if (existing != null && parentId != null && existing.parentId != parentId) {
                    // Reusing it would silently drop the parent the user picked.
                    _errorMessage.value = UiText.Res(R.string.txn_detail_error_category_exists_other_parent, listOf(trimmed))
                    onResult(false)
                    return@launch
                }
                when {
                    existing == null -> categoryRepository.createCategory(trimmed, color, isIncome, isInvestment, icon, parentId, defaultTag)
                    // Re-adding a hidden category brings it back, so the selection
                    // is one the picker actually offers. The cascading toggle also
                    // restores its sub-categories / parent, like Settings does (#374).
                    existing.isHidden -> categoryRepository.toggleCategoryHidden(existing.id)
                }
                updateCategory(trimmed)
                onResult(true)
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_create_category, listOf(e.message.toString()))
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
        val isNeeds = trimmed.equals("NEEDS", ignoreCase = true)
        val isWants = trimmed.equals("WANTS", ignoreCase = true)
        val canonicalTag = if (isNeeds) "NEEDS" else if (isWants) "WANTS" else trimmed
        _editableTags.update { current ->
            var newTags = current
            if (isNeeds) {
                newTags = newTags.filterNot { it.equals("WANTS", ignoreCase = true) }
            } else if (isWants) {
                newTags = newTags.filterNot { it.equals("NEEDS", ignoreCase = true) }
            }
            if (newTags.any { it.equals(canonicalTag, ignoreCase = true) }) newTags
            else newTags + canonicalTag
        }
    }

    fun removeTag(name: String) {
        _editableTags.update { current ->
            current.filterNot { it.equals(name, ignoreCase = true) }
        }
    }

    fun setLocation(latitude: Double, longitude: Double, accuracy: Float? = null) {
        val tx = _transaction.value ?: return
        if (tx.smsBody != null) return
        viewModelScope.launch {
            transactionLocationRepository.saveLocation(tx.id, latitude, longitude, accuracy)
        }
    }

    fun getCurrentLocation(): Pair<Double, Double>? =
        transactionLocationRepository.getCurrentLocation()?.let { it.latitude to it.longitude }

    fun captureCurrentLocation() {
        val tx = _transaction.value ?: return
        if (tx.smsBody != null) return
        viewModelScope.launch {
            val loc = transactionLocationRepository.getCurrentLocation()
            if (loc != null) {
                transactionLocationRepository.saveLocation(
                    transactionId = tx.id,
                    latitude = loc.latitude,
                    longitude = loc.longitude,
                    accuracy = if (loc.hasAccuracy()) loc.accuracy else null
                )
            }
        }
    }

    fun removeLocation() {
        val tx = _transaction.value ?: return
        if (tx.smsBody != null) return
        viewModelScope.launch {
            transactionLocationRepository.deleteLocation(tx.id)
        }
    }
    
    fun updateRecurringStatus(isRecurring: Boolean) {
        _editableTransaction.update { current ->
            current?.copy(isRecurring = isRecurring)
        }
    }
    
    fun updateAccountNumber(accountNumber: String?) {
        _editableTransaction.update { current ->
            current?.copy(accountNumber = if (accountNumber.isNullOrEmpty()) null else accountNumber)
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
        _editableTransaction.value?.let { transaction ->
            viewModelScope.launch {
                calculateConvertedAmount(transaction)
            }
        }
    }

    // ========== Split Management Methods ==========

    /**
     * Enables split mode for the current transaction.
     * Creates two initial splits: one with the current category and half the amount,
     * and another with "Others" and the remaining amount.
     */
    fun enableSplitMode() {
        val transaction = _editableTransaction.value ?: _transaction.value ?: return

        if (transaction.transactionType !in SPLITTABLE_TYPES) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_splits_unavailable)
            return
        }

        val availableCats = allVisibleCategories.value.forTransactionType(transaction.transactionType).map { it.name }
        val currentCategory = transaction.category.takeIf { it in availableCats } ?: availableCats.firstOrNull() ?: ""
        val secondCategory = availableCats.firstOrNull { it != currentCategory } ?: currentCategory
        val totalAmount = transaction.amount
        val halfAmount = totalAmount.divide(BigDecimal(2), 2, java.math.RoundingMode.HALF_UP)
        val remainingAmount = totalAmount - halfAmount

        val initialSplits = listOf(
            SplitItem(id = 0, category = currentCategory, amount = halfAmount),
            SplitItem(id = 0, category = secondCategory, amount = remainingAmount)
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
        _hasSplits.value = false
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
     * Checks if the amount field should be editable.
     * Amount is locked when splits exist.
     */
    fun isAmountEditable(): Boolean {
        return !_showSplitEditor.value || _splits.value.isEmpty()
    }

    /**
     * The live partner leg of [before], when [after] changed only its amount to one the partner
     * should follow: both rows are still transfers of the same pair, and both legs held the same
     * amount in the same currency before the edit. A partner whose amount other rows must add up
     * to (category splits, split-bill shares, a loan link) stays as it is.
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

        // A loan's amounts are all in its own currency. Changing the currency of
        // a transaction linked to a loan would silently mix currencies in the
        // loan's totals, so require unlinking it first.
        val original = _transaction.value
        if (LoanCurrencyRules.blocksCurrencyChange(
                linkedLoanId = original?.loanId,
                originalCurrency = original?.currency.orEmpty(),
                editedCurrency = toSave.currency
            )
        ) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_loan_currency_locked)
            return
        }

        // Likewise its money direction: retyping a linked row between income and
        // money out would turn the loan's principal into a repayment, or back (#876).
        if (original != null && com.pennywiseai.tracker.domain.loan.LoanMath.blocksTypeChange(
                original.loanId, original.transactionType, toSave.transactionType
            )
        ) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_loan_type_locked)
            return
        }

        // Validate self-transfer for TRANSFER transactions
        if (toSave.transactionType == TransactionType.TRANSFER &&
            toSave.fromAccount != null &&
            toSave.toAccount != null &&
            toSave.fromAccount == toSave.toAccount &&
            (toSave.fromBankName == null || toSave.toBankName == null || toSave.fromBankName == toSave.toBankName)) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_same_accounts)
            return
        }

        viewModelScope.launch {
            if (original != null && transactionRepository.isTransactionFrozen(original)) {
                _errorMessage.value = UiText.Res(R.string.freeze_period_blocked_edit_msg)
                return@launch
            }
            // Goal contributions keep their share in the transaction's currency (#914).
            if (original != null && original.currency != toSave.currency &&
                goalRepository.observeContributionsForTransaction(original.id).first().isNotEmpty()
            ) {
                _errorMessage.value = UiText.Res(R.string.goal_currency_locked_by_goal)
                return@launch
            }
            // A split bill's shares (#346) are in its currency and sized to its
            // amount. Read fresh: the split may have changed since this loaded.
            val persisted = original?.let { transactionRepository.getTransactionById(it.id) }
            val sharesTotal = persisted?.lentSharesTotal
            if (persisted != null && sharesTotal != null) {
                if (!persisted.currency.equals(toSave.currency, ignoreCase = true)) {
                    _errorMessage.value = UiText.Res(R.string.txn_detail_error_loan_currency_locked)
                    return@launch
                }
                // Only an expense can be split: as income the shares would be debt with no outlay behind it.
                if (toSave.transactionType != TransactionType.EXPENSE) {
                    _errorMessage.value = UiText.Res(R.string.split_error_type_locked)
                    return@launch
                }
                if (toSave.amount < sharesTotal) {
                    _errorMessage.value = UiText.Res(R.string.split_error_amount_below_shares)
                    return@launch
                }
            }
            _isSaving.value = true
            try {
                // Handle receipt changes: save the new file first so a failed copy keeps the old receipt.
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
                val resolvedBankName = toSave.accountNumber
                    ?.let { last4 -> availableAccounts.value.filter { it.accountLast4 == last4 } }
                    ?.singleOrNull()
                    ?.bankName
                    ?: toSave.bankName

                val tagsWereEdited = _editableTags.value.sorted() != (_initialTags.value ?: emptyList()).sorted()
                var rowGone = false
                lateinit var normalizedTransaction: TransactionEntity
                val currentSplits = _splits.value
                val splitsToApply = if (_showSplitEditor.value && currentSplits.isNotEmpty()) currentSplits else emptyList()

                accountBalanceRepository.inTransaction {
                    val fresh = original?.let { transactionRepository.getTransactionById(it.id) }
                    if (original != null && (fresh == null || fresh.isDeleted)) {
                        rowGone = true
                        return@inTransaction
                    }
                    // Loan linkage (loanId / loanContribution) and split-bill lentSharesTotal are
                    // owned by their respective sheets; carry the current persisted values (#688, #346, #1499).
                    val currentPersisted = fresh ?: _transaction.value
                    normalizedTransaction = toSave.copy(
                        // Keep the user's casing: "IRCTC" stays "IRCTC" (#876).
                        merchantName = toSave.merchantName.trim(),
                        reference = normalizeReference(toSave.reference),
                        bankName = resolvedBankName,
                        receiptPath = newReceiptPath,
                        loanId = currentPersisted?.loanId ?: toSave.loanId,
                        loanContribution = currentPersisted?.loanContribution ?: toSave.loanContribution,
                        lentSharesTotal = currentPersisted?.lentSharesTotal ?: toSave.lentSharesTotal,
                        isTagReviewed = toSave.isTagReviewed || tagsWereEdited
                    )

                    val originalTxn = fresh ?: _transaction.value
                    val partner = originalTxn?.let { pairPartnerBefore(it, normalizedTransaction) }

                    // Pin opening anchors from the PRE-update snapshot for affected manual accounts (#913).
                    persistReceiptChange(
                        oldPath = toSave.receiptPath,
                        newPath = newReceiptPath,
                        deleteReceipt = receiptManager::deleteReceipt
                    ) {
                        accountBalanceRepository.pinManualOpenings(originalTxn, normalizedTransaction, partner)

                        transactionRepository.updateTransaction(normalizedTransaction)
                    }
                    val updatedPartner = partner?.copy(amount = normalizedTransaction.amount)
                    if (updatedPartner != null) {
                        transactionRepository.updateTransaction(updatedPartner)
                    }

                    // Persist the edited tag set (create-or-select handled in repo).
                    tagRepository.setTagsForTransaction(normalizedTransaction.id, _editableTags.value)
                    if (!tagsWereEdited &&
                        currentPersisted != null &&
                        !currentPersisted.category.equals(normalizedTransaction.category, ignoreCase = true)
                    ) {
                        if (normalizedTransaction.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                            transactionRepository.syncMandatoryCategoryTag(listOf(normalizedTransaction.id), normalizedTransaction.category)
                        } else if (currentPersisted.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                            transactionRepository.stripMandatoryBudgetTags(listOf(normalizedTransaction.id))
                        }
                    }

                    // Reflect the edit on account balances (#636, #1649, #1534).
                    val oldBank = originalTxn?.bankName
                    val oldAccount = originalTxn?.accountNumber
                    val newBank = normalizedTransaction.bankName
                    val newAccount = normalizedTransaction.accountNumber
                    val accountChanged = oldBank != newBank || oldAccount != newAccount

                    val balanceRelevantChange = originalTxn != null && (
                        accountChanged ||
                        originalTxn.transactionType != normalizedTransaction.transactionType ||
                        originalTxn.amount.compareTo(normalizedTransaction.amount) != 0 ||
                        originalTxn.currency != normalizedTransaction.currency ||
                        originalTxn.fromBankName != normalizedTransaction.fromBankName ||
                        originalTxn.toBankName != normalizedTransaction.toBankName ||
                        originalTxn.fromAccount != normalizedTransaction.fromAccount ||
                        originalTxn.toAccount != normalizedTransaction.toAccount
                    )
                    if (balanceRelevantChange) {
                        accountBalanceRepository.applyTransactionBalanceShift(
                            original = originalTxn,
                            updated = normalizedTransaction
                        )
                    }

                    if (newBank != null && newAccount != null) {
                        accountBalanceRepository.recomputeManualBalance(newBank, newAccount)
                    }
                    if (accountChanged && oldBank != null && oldAccount != null) {
                        accountBalanceRepository.recomputeManualBalance(oldBank, oldAccount)
                    }
                    if (partner != null && updatedPartner != null) {
                        accountBalanceRepository.applyTransactionBalanceShift(
                            original = partner,
                            updated = updatedPartner
                        )
                        val pBank = partner.bankName
                        val pAcct = partner.accountNumber
                        if (pBank != null && pAcct != null) {
                            accountBalanceRepository.recomputeManualBalance(pBank, pAcct)
                        }
                    }

                    // Save or remove splits
                    if (splitsToApply.isNotEmpty()) {
                        val splitEntities = splitsToApply.map { item ->
                            TransactionSplitEntity(
                                id = item.id,
                                transactionId = normalizedTransaction.id,
                                category = item.category,
                                amount = item.amount
                            )
                        }
                        transactionRepository.saveSplits(normalizedTransaction.id, splitEntities)
                        _hasSplits.value = true
                        _originalSplits.value = splitsToApply
                    } else if (_originalSplits.value.isNotEmpty()) {
                        transactionRepository.removeSplits(normalizedTransaction.id)
                        _hasSplits.value = false
                        _originalSplits.value = emptyList()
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
                        ruleError = UiText.Res(R.string.txn_detail_error_tag_rule, listOf(e.message.toString()))
                    }
                }

                // Update existing transactions if checkbox is checked
                if (_updateExistingTransactions.value) {
                    transactionRepository.updateCategoryForMerchant(merchantKey, normalizedTransaction.category)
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

                discardReplacedReceipt(toSave.receiptPath, newReceiptPath, receiptManager::deleteReceipt)
                _transaction.value = normalizedTransaction
                loadReceiptUri(normalizedTransaction)
                _pendingReceiptUri.value = null
                _receiptRemoved.value = false
                _saveSuccess.value = true
                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                _isEditMode.value = false
                _editableTransaction.value = null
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
                commitPendingAutoApplySuspend()
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_save, listOf(e.message.toString()))
            } finally {
                _isSaving.value = false
            }
        }
    }
    
    fun cancelEdit() {
        exitEditMode()
    }

    fun saveCategoryDirectly(newCategory: String, autoApplyToAll: Boolean = false) {
        viewModelScope.launch {
            val txn = ensureMutable() ?: return@launch
            if (_hasSplits.value) {
                transactionRepository.removeSplits(txn.id)
                _hasSplits.value = false
                _splits.value = emptyList()
            }
            transactionRepository.updateCategory(txn.id, newCategory)
            if (autoApplyToAll && txn.merchantName.isNotBlank()) {
                // Defer sibling & merchant-mapping writes until the user saves/leaves
                // so tapping UNDO leaves all other transactions untouched.
                _pendingTypeCategoryAutoApply.value = PendingTypeCategoryAutoApply(
                    sourceTransactionId = txn.id,
                    merchantName = txn.merchantName,
                    newType = null,
                    newCategory = newCategory,
                    shouldSetMapping = true
                )
            } else {
                _pendingTypeCategoryAutoApply.value = null
            }
            _transaction.value = txn.copy(category = newCategory)
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun saveDateTimeDirectly(newDateTime: LocalDateTime) {
        val pre = _transaction.value ?: return
        if (pre.dateTime == newDateTime) return
        viewModelScope.launch {
            val txn = ensureMutable() ?: return@launch
            if (transactionRepository.isTimestampFrozen(newDateTime)) {
                _errorMessage.value = UiText.Res(R.string.freeze_period_blocked_edit_msg)
                return@launch
            }
            val updated = txn.copy(dateTime = newDateTime)
            transactionRepository.updateTransaction(updated)
            txn.bankName?.let { bank ->
                txn.accountNumber?.let { acct ->
                    accountBalanceRepository.ensureManualOpening(bank, acct)
                    accountBalanceRepository.recomputeManualBalance(bank, acct)
                }
            }
            _transaction.value = updated
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun saveDescriptionDirectly(newDescription: String) {
        val pre = _transaction.value ?: return
        val trimmed = newDescription.trim().ifEmpty { null }
        if (pre.description == trimmed) return
        viewModelScope.launch {
            val txn = ensureMutable() ?: return@launch
            val updated = txn.copy(description = trimmed)
            transactionRepository.updateTransaction(updated)
            _transaction.value = updated
        }
    }

    fun saveReferenceDirectly(newReference: String) {
        val pre = _transaction.value ?: return
        val normalized = normalizeReference(newReference.trim().ifEmpty { null })
        if (pre.reference == normalized) return
        viewModelScope.launch {
            val txn = ensureMutable() ?: return@launch
            val updated = txn.copy(reference = normalized)
            transactionRepository.updateTransaction(updated)
            _transaction.value = updated
        }
    }

    fun saveAccountDirectly(bankName: String?, accountNumber: String?) {
        viewModelScope.launch {
            val txn = ensureMutable() ?: return@launch
            val updated = txn.copy(bankName = bankName, accountNumber = accountNumber)
            transactionRepository.updateTransaction(updated)
            accountBalanceRepository.applyTransactionBalanceShift(original = txn, updated = updated)
            bankName?.let { b ->
                accountNumber?.let { a ->
                    accountBalanceRepository.ensureManualOpening(b, a)
                    accountBalanceRepository.recomputeManualBalance(b, a)
                }
            }
            _transaction.value = updated
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun saveAmountDirectly(newAmount: BigDecimal, newCurrency: String) {
        val pre = _transaction.value ?: return
        if (newAmount <= BigDecimal.ZERO) return
        if (LoanCurrencyRules.blocksCurrencyChange(pre.loanId, pre.currency, newCurrency)) {
            _errorMessage.value = UiText.Res(R.string.txn_detail_error_loan_currency_locked)
            return
        }
        viewModelScope.launch {
            val txn = ensureMutable() ?: return@launch
            val clampedReimbursable = txn.reimbursableAmount?.let { existing ->
                if (existing > newAmount) newAmount else existing
            }
            val updated = txn.copy(
                amount = newAmount,
                currency = newCurrency,
                reimbursableAmount = clampedReimbursable
            )
            transactionRepository.updateTransaction(updated)
            accountBalanceRepository.applyTransactionBalanceShift(original = txn, updated = updated)
            txn.bankName?.let { b ->
                txn.accountNumber?.let { a ->
                    accountBalanceRepository.ensureManualOpening(b, a)
                    accountBalanceRepository.recomputeManualBalance(b, a)
                }
            }
            _transaction.value = updated
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun saveMerchantDirectly(newName: String, alias: String?, applyToAll: Boolean = false) {
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return
        viewModelScope.launch {
            val txn = ensureMutable() ?: return@launch
            val updated = txn.copy(merchantName = trimmed)
            transactionRepository.updateTransaction(updated)
            if (applyToAll) {
                _pendingMerchantAliasAutoApply.value = PendingMerchantAliasAutoApply(
                    merchantName = trimmed,
                    alias = (alias ?: "").trim()
                )
            } else {
                _pendingMerchantAliasAutoApply.value = null
                if (!alias.isNullOrBlank()) {
                    merchantAliasRepository.setAlias(trimmed, alias.trim())
                }
            }
            _transaction.value = updated
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }
    
    fun undoChanges() {
        val initTx = _initialTransaction.value ?: return
        viewModelScope.launch {
            ensureMutable() ?: return@launch
            _pendingTypeCategoryAutoApply.value = null
            _pendingMerchantAliasAutoApply.value = null
            val currentTx = _transaction.value
            transactionRepository.updateTransaction(initTx)
            if (currentTx != null && currentTx.id == initTx.id) {
                accountBalanceRepository.applyTransactionBalanceShift(original = currentTx, updated = initTx)
            }
            _transaction.value = initTx
            determinePrimaryCurrency(initTx)
            calculateConvertedAmount(initTx)
            _budgetImpactType.value = initTx.budgetImpactType
            initTx.bankName?.let { bank ->
                initTx.accountNumber?.let { acct ->
                    accountBalanceRepository.ensureManualOpening(bank, acct)
                    accountBalanceRepository.recomputeManualBalance(bank, acct)
                }
            }
            val initTags = _initialTags.value
            if (initTags != null) {
                tagRepository.setTagsForTransaction(initTx.id, initTags)
            }
            val initSplits = _initialSplits.value
            if (initSplits != null) {
                if (initSplits.isEmpty()) {
                    transactionRepository.removeSplits(initTx.id)
                    _hasSplits.value = false
                    _splits.value = emptyList()
                    _originalSplits.value = emptyList()
                    _showSplitEditor.value = false
                } else {
                    val entities = initSplits.map { split ->
                        TransactionSplitEntity(
                            id = split.id,
                            transactionId = initTx.id,
                            amount = split.amount,
                            category = split.category
                        )
                    }
                    transactionRepository.saveSplits(initTx.id, entities)
                    _hasSplits.value = true
                    _splits.value = initSplits
                    _originalSplits.value = initSplits
                    _showSplitEditor.value = false
                }
            }
            val initReceipt = _initialReceiptUri.value
            if (initReceipt != _receiptUri.value) {
                if (initReceipt == null) {
                    _transaction.value?.receiptPath?.let { receiptManager.deleteReceipt(it) }
                    _receiptUri.value = null
                } else {
                    _receiptUri.value = initReceipt
                }
            }
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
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
    
    fun showDeleteDialog() {
        _showDeleteDialog.value = true
    }
    
    fun hideDeleteDialog() {
        _showDeleteDialog.value = false
    }
    
    fun deleteTransaction() {
        viewModelScope.launch {
            val txn = ensureMutable(isDelete = true) ?: run {
                _showDeleteDialog.value = false
                return@launch
            }
            _isDeleting.value = true
            _showDeleteDialog.value = false

            try {
                _pendingTypeCategoryAutoApply.value = null
                _pendingMerchantAliasAutoApply.value = null
                deleteTransactionUseCase(txn)
                txn.receiptPath?.let { receiptManager.deleteReceipt(it) }
                _deleteSuccess.value = true
                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_delete)
            } finally {
                _isDeleting.value = false
            }
        }
    }

    fun deleteWinnerAndAllDuplicates() {
        viewModelScope.launch {
            val txn = ensureMutable(isDelete = true) ?: run {
                _showDeleteDialog.value = false
                return@launch
            }
            _isDeleting.value = true
            _showDeleteDialog.value = false
            try {
                _pendingTypeCategoryAutoApply.value = null
                _pendingMerchantAliasAutoApply.value = null
                deleteTransactionUseCase.deleteWinnerAndAllDuplicates(txn)
                txn.receiptPath?.let { receiptManager.deleteReceipt(it) }
                _deleteSuccess.value = true
                com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_delete)
            } finally {
                _isDeleting.value = false
            }
        }
    }

    fun deleteWinnerAndPromoteNext() {
        viewModelScope.launch {
            val txn = ensureMutable(isDelete = true) ?: run {
                _showDeleteDialog.value = false
                return@launch
            }
            _isDeleting.value = true
            _showDeleteDialog.value = false
            try {
                _pendingTypeCategoryAutoApply.value = null
                _pendingMerchantAliasAutoApply.value = null
                deleteTransactionUseCase.deleteWinnerAndPromoteNext(txn)
                val stillActive = transactionRepository.getTransactionById(txn.id)?.isDeleted == false
                if (stillActive) {
                    _errorMessage.value = UiText.Res(R.string.freeze_period_blocked_delete_msg)
                } else {
                    txn.receiptPath?.let { receiptManager.deleteReceipt(it) }
                    _deleteSuccess.value = true
                    com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                }
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_delete)
            } finally {
                _isDeleting.value = false
            }
        }
    }

    fun promoteAsMain() {
        viewModelScope.launch {
            val current = ensureMutable() ?: return@launch
            if (current.duplicateOfId == null) return@launch
            _isSaving.value = true
            try {
                val promotion = transactionRepository.promoteDuplicateToWinner(current.id)
                if (promotion == null) {
                    _errorMessage.value = UiText.Res(R.string.freeze_period_blocked_edit_msg)
                } else {
                    accountBalanceRepository.applyTransactionBalanceShift(
                        original = promotion.oldWinner,
                        updated = promotion.newWinner
                    )
                    loadTransaction(promotion.newWinner.id)
                    _saveSuccess.value = true
                    com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                }
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_save, listOf(e.message ?: ""))
            } finally {
                _isSaving.value = false
            }
        }
    }

    fun markAsNonDuplicate() {
        viewModelScope.launch {
            val current = ensureMutable() ?: return@launch
            if (current.duplicateOfId == null) return@launch
            _isSaving.value = true
            try {
                val unlinked = transactionRepository.unlinkDuplicateToRealTransaction(current.id)
                if (unlinked == null) {
                    _errorMessage.value = UiText.Res(R.string.freeze_period_blocked_edit_msg)
                } else {
                    accountBalanceRepository.applyTransactionBalanceShift(
                        original = null,
                        updated = unlinked
                    )
                    loadTransaction(unlinked.id)
                    _saveSuccess.value = true
                    com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
                }
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_save, listOf(e.message ?: ""))
            } finally {
                _isSaving.value = false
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

    private val _showFullScreenReceipt = MutableStateFlow(false)
    val showFullScreenReceipt: StateFlow<Boolean> = _showFullScreenReceipt.asStateFlow()

    // Shown under the receipt picker: a PDF that was turned away, or a save that failed.
    private val _receiptError = MutableStateFlow<UiText?>(null)
    val receiptError: StateFlow<UiText?> = _receiptError.asStateFlow()

    // A picked receipt is still being checked; Save waits for it.
    private val _checkingReceipt = MutableStateFlow(false)
    val checkingReceipt: StateFlow<Boolean> = _checkingReceipt.asStateFlow()

    private var receiptCheck: kotlinx.coroutines.Job? = null

    /** Stops checking the file just picked (a provider can stall); the receipt already chosen stays. */
    fun cancelReceiptCheck() {
        receiptCheck?.cancel()
        _checkingReceipt.value = false
    }

    fun showFullScreenReceipt() { _showFullScreenReceipt.value = true }
    fun hideFullScreenReceipt() { _showFullScreenReceipt.value = false }

    fun updatePendingReceiptUri(uri: Uri?) {
        cancelReceiptCheck()
        if (uri == null) {
            setPendingReceipt(null)
            return
        }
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
                val uri = file.toUri()
                _receiptUri.value = uri
                if (_initialReceiptUri.value == null) {
                    _initialReceiptUri.value = uri
                }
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
                    // toward the loan's remaining balance.
                    loanRepository.recordRepayment(oppositeLoan.id, txn.id, contribution, note)
                    _transaction.value = transactionRepository.getTransactionById(txn.id)
                    _loan.value = loanRepository.getLoanById(oppositeLoan.id)
                    _showMarkAsLoanSheet.value = false
                    return@launch
                }

                // Check if an active loan already exists for this person + same direction
                val existingLoan = loanRepository.findActiveLoanForPerson(personName, direction, txn.currency)
                val loanId = if (existingLoan != null) {
                    // Merge into existing loan with the user-chosen contribution.
                    loanRepository.addToExistingLoan(existingLoan.id, contribution, txn.id, note)
                    existingLoan.id
                } else {
                    // Create new loan; principal = user-chosen contribution.
                    loanRepository.createLoan(
                        personName = personName,
                        direction = direction,
                        amount = contribution,
                        currency = txn.currency,
                        note = note,
                        sourceTransactionId = txn.id
                    )
                }
                _transaction.value = transactionRepository.getTransactionById(txn.id)
                _loan.value = loanRepository.getLoanById(loanId)
                _showMarkAsLoanSheet.value = false
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_create_loan, listOf(e.message.toString()))
            }
        }
    }

    fun unlinkLoan() {
        val txn = _transaction.value ?: return
        val loanId = txn.loanId ?: return
        viewModelScope.launch {
            try {
                loanRepository.unlinkTransaction(txn.id, loanId)
                _transaction.value = transactionRepository.getTransactionById(txn.id)
                _loan.value = null
            } catch (e: Exception) {
                _errorMessage.value = UiText.Res(R.string.txn_detail_error_unlink_loan, listOf(e.message.toString()))
            }
        }
    }


    fun saveTransactionTypeDirectly(
        newType: TransactionType,
        fromBank: String? = null,
        fromAccount: String? = null,
        toBank: String? = null,
        toAccount: String? = null
    ) {
        val txn = _transaction.value ?: return
        if (txn.transactionType == newType && newType != TransactionType.TRANSFER) return
        viewModelScope.launch {
            val updated = if (newType == TransactionType.TRANSFER) {
                txn.copy(
                    transactionType = newType,
                    fromBankName = fromBank,
                    fromAccount = fromAccount,
                    toBankName = toBank,
                    toAccount = toAccount
                )
            } else {
                txn.copy(
                    transactionType = newType,
                    fromBankName = null,
                    fromAccount = null,
                    toBankName = null,
                    toAccount = null
                )
            }
            transactionRepository.updateTransaction(updated)
            accountBalanceRepository.applyTransactionBalanceShift(original = txn, updated = updated)
            _transaction.value = updated
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun changeTypeWithCategory(
        newType: TransactionType,
        newCategory: String,
        fromBank: String? = null,
        fromAccount: String? = null,
        toBank: String? = null,
        toAccount: String? = null,
        autoApplyToAll: Boolean = false
    ) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            if (_hasSplits.value) {
                transactionRepository.removeSplits(txn.id)
                _hasSplits.value = false
                _splits.value = emptyList()
                _originalSplits.value = emptyList()
                _showSplitEditor.value = false
            }
            val updated = if (newType == TransactionType.TRANSFER) {
                txn.copy(
                    transactionType = newType,
                    category = newCategory,
                    fromBankName = fromBank,
                    fromAccount = fromAccount,
                    toBankName = toBank,
                    toAccount = toAccount
                )
            } else {
                txn.copy(
                    transactionType = newType,
                    category = newCategory,
                    fromBankName = null,
                    fromAccount = null,
                    toBankName = null,
                    toAccount = null
                )
            }
            transactionRepository.updateTransaction(updated)
            accountBalanceRepository.applyTransactionBalanceShift(original = txn, updated = updated)
            if (newType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                transactionRepository.syncMandatoryCategoryTag(listOf(txn.id), newCategory)
            } else {
                transactionRepository.stripMandatoryBudgetTags(listOf(txn.id))
            }

            if (autoApplyToAll && txn.merchantName.isNotBlank()) {
                val visibleCategories = categories.value.ifEmpty {
                    categoryRepository.getVisibleCategories().first()
                }
                val targetCatEntity = visibleCategories.firstOrNull { it.name.equals(newCategory, ignoreCase = true) }
                val shouldSetMapping = targetCatEntity != null &&
                    targetCatEntity.isIncome == (newType == TransactionType.INCOME)
                // Stage sibling & mapping updates until the user leaves/saves this transaction,
                // so tapping UNDO reverts everything without corrupting sibling rows.
                _pendingTypeCategoryAutoApply.value = PendingTypeCategoryAutoApply(
                    sourceTransactionId = txn.id,
                    merchantName = txn.merchantName,
                    newType = newType,
                    newCategory = newCategory,
                    fromBank = fromBank,
                    fromAccount = fromAccount,
                    toBank = toBank,
                    toAccount = toAccount,
                    shouldSetMapping = shouldSetMapping
                )
            } else {
                _pendingTypeCategoryAutoApply.value = null
            }

            _transaction.value = updated
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    /**
     * Commits any staged merchant-wide auto-apply changes and invokes [onComplete].
     */
    fun commitPendingAutoApplyAndNavigate(onComplete: () -> Unit) {
        val hasPending = _pendingTypeCategoryAutoApply.value != null ||
            _pendingMerchantAliasAutoApply.value != null
        if (!hasPending) {
            onComplete()
            return
        }
        viewModelScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                commitPendingAutoApplySuspend()
            }
            onComplete()
        }
    }

    /**
     * Launches staged auto-apply commit in a non-cancellable scope when leaving the screen.
     */
    fun commitPendingAutoApplyInBackground() {
        if (_pendingTypeCategoryAutoApply.value == null && _pendingMerchantAliasAutoApply.value == null) {
            return
        }
        commitScope.launch {
            commitPendingAutoApplySuspend()
        }
    }

    override fun onCleared() {
        commitPendingAutoApplyInBackground()
        super.onCleared()
    }

    internal suspend fun commitPendingAutoApplySuspend() {
        val pendingTypeCat = _pendingTypeCategoryAutoApply.value
        if (pendingTypeCat != null && _pendingTypeCategoryAutoApply.compareAndSet(pendingTypeCat, null)) {
            val merchantKey = pendingTypeCat.merchantName.lowercase().trim()
            if (pendingTypeCat.shouldSetMapping && merchantKey.isNotEmpty()) {
                merchantMappingRepository.setMapping(merchantKey, pendingTypeCat.newCategory)
            }
            val newType = pendingTypeCat.newType
            if (newType == null) {
                val siblings = transactionRepository.getActiveTransactionsForMerchant(pendingTypeCat.merchantName)
                    .filter { it.id != pendingTypeCat.sourceTransactionId }
                for (sibling in siblings) {
                    transactionRepository.removeSplits(sibling.id)
                    transactionRepository.updateCategory(sibling.id, pendingTypeCat.newCategory)
                }
            } else {
                val siblings = transactionRepository.getActiveTransactionsForMerchant(pendingTypeCat.merchantName)
                    .filter { it.id != pendingTypeCat.sourceTransactionId }
                for (sibling in siblings) {
                    transactionRepository.removeSplits(sibling.id)
                    val updatedSibling = if (newType == TransactionType.TRANSFER) {
                        sibling.copy(
                            transactionType = newType,
                            category = pendingTypeCat.newCategory,
                            fromBankName = pendingTypeCat.fromBank ?: sibling.fromBankName,
                            fromAccount = pendingTypeCat.fromAccount ?: sibling.fromAccount,
                            toBankName = pendingTypeCat.toBank ?: sibling.toBankName,
                            toAccount = pendingTypeCat.toAccount ?: sibling.toAccount
                        )
                    } else {
                        sibling.copy(
                            transactionType = newType,
                            category = pendingTypeCat.newCategory,
                            fromBankName = null,
                            fromAccount = null,
                            toBankName = null,
                            toAccount = null
                        )
                    }
                    transactionRepository.updateTransaction(updatedSibling)
                    accountBalanceRepository.applyTransactionBalanceShift(original = sibling, updated = updatedSibling)
                    if (newType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                        transactionRepository.syncMandatoryCategoryTag(listOf(sibling.id), pendingTypeCat.newCategory)
                    } else {
                        transactionRepository.stripMandatoryBudgetTags(listOf(sibling.id))
                    }
                }
            }
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }

        val pendingAlias = _pendingMerchantAliasAutoApply.value
        if (pendingAlias != null && _pendingMerchantAliasAutoApply.compareAndSet(pendingAlias, null)) {
            merchantAliasRepository.setAlias(pendingAlias.merchantName, pendingAlias.alias)
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun changeTypePreservingSplits(
        newType: TransactionType,
        fromBank: String? = null,
        fromAccount: String? = null,
        toBank: String? = null,
        toAccount: String? = null
    ) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            if (newType == TransactionType.TRANSFER && _hasSplits.value) {
                transactionRepository.removeSplits(txn.id)
                _hasSplits.value = false
                _splits.value = emptyList()
                _originalSplits.value = emptyList()
                _showSplitEditor.value = false
            }
            val updated = if (newType == TransactionType.TRANSFER) {
                txn.copy(
                    transactionType = newType,
                    fromBankName = fromBank,
                    fromAccount = fromAccount,
                    toBankName = toBank,
                    toAccount = toAccount
                )
            } else {
                txn.copy(
                    transactionType = newType,
                    fromBankName = null,
                    fromAccount = null,
                    toBankName = null,
                    toAccount = null
                )
            }
            transactionRepository.updateTransaction(updated)
            accountBalanceRepository.applyTransactionBalanceShift(original = txn, updated = updated)
            if (newType !in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                transactionRepository.stripMandatoryBudgetTags(listOf(txn.id))
            } else if (!_hasSplits.value) {
                transactionRepository.syncMandatoryCategoryTag(listOf(txn.id), updated.category)
            }
            _transaction.value = updated
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun changeTypeWithSplits(
        newType: TransactionType,
        splits: List<SplitItem>,
        defaultCategory: String,
        fromBank: String? = null,
        fromAccount: String? = null,
        toBank: String? = null,
        toAccount: String? = null
    ) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            if (splits.isEmpty()) {
                changeTypeWithCategory(
                    newType = newType,
                    newCategory = defaultCategory,
                    fromBank = fromBank,
                    fromAccount = fromAccount,
                    toBank = toBank,
                    toAccount = toAccount
                )
                return@launch
            }

            if (_hasSplits.value) {
                transactionRepository.removeSplits(txn.id)
            }

            val primaryCategory = splits.firstOrNull()?.category ?: defaultCategory
            val updated = if (newType == TransactionType.TRANSFER) {
                txn.copy(
                    transactionType = newType,
                    category = primaryCategory,
                    fromBankName = fromBank,
                    fromAccount = fromAccount,
                    toBankName = toBank,
                    toAccount = toAccount
                )
            } else {
                txn.copy(
                    transactionType = newType,
                    category = primaryCategory,
                    fromBankName = null,
                    fromAccount = null,
                    toBankName = null,
                    toAccount = null
                )
            }
            transactionRepository.updateTransaction(updated)
            accountBalanceRepository.applyTransactionBalanceShift(original = txn, updated = updated)
            _transaction.value = updated

            val entities = splits.map {
                TransactionSplitEntity(
                    transactionId = updated.id,
                    category = it.category,
                    amount = it.amount
                )
            }
            transactionRepository.saveSplits(updated.id, entities)
            _splits.value = splits
            _originalSplits.value = splits
            _hasSplits.value = true
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun saveSplitsDirectly(splits: List<com.pennywiseai.tracker.ui.components.SplitItem>) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            if (splits.isEmpty()) {
                transactionRepository.removeSplits(txn.id)
                _hasSplits.value = false
                _splits.value = emptyList()
                _originalSplits.value = emptyList()
                _showSplitEditor.value = false
            } else {
                val entities = splits.map {
                    TransactionSplitEntity(
                        id = it.id,
                        transactionId = txn.id,
                        category = it.category,
                        amount = it.amount
                    )
                }
                transactionRepository.saveSplits(txn.id, entities)
                _hasSplits.value = true
                _splits.value = splits
                _originalSplits.value = splits
                _showSplitEditor.value = false
            }
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun saveTagsDirectly(tags: List<String>) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            tagRepository.setTagsForTransaction(txn.id, tags)
            if (!txn.isTagReviewed && tags.any { it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true) }) {
                transactionRepository.markTagsReviewed(listOf(txn.id))
                _transaction.value = txn.copy(isTagReviewed = true)
            }
        }
    }

    fun saveClassificationDirectly(isBusiness: Boolean) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            val newProfileId = if (isBusiness) ProfileEntity.BUSINESS_ID else null
            val updated = txn.copy(profileId = newProfileId)
            transactionRepository.updateTransaction(updated)
            _transaction.value = updated
        }
    }

    fun saveRecurringDirectly(isRecurring: Boolean) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            val updated = txn.copy(isRecurring = isRecurring)
            transactionRepository.updateTransaction(updated)
            _transaction.value = updated
        }
    }

    /** Saves or updates reimbursable tracking metadata (allowed on frozen transactions). */
    fun saveReimbursable(amount: BigDecimal, dueAt: LocalDateTime, remind: Boolean) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            transactionRepository.updateReimbursable(txn.id, amount, dueAt, remind)
            com.pennywiseai.tracker.worker.ReimbursableReminderWorker.schedule(context, txn.id, dueAt, remind)
            _transaction.value = txn.copy(
                reimbursableAmount = amount,
                reimbursableDueAt = dueAt,
                reimbursableRemind = remind
            )
        }
    }

    /** Clears reimbursable tracking metadata from the transaction. */
    fun removeReimbursable() {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            transactionRepository.updateReimbursable(txn.id, null, null, false)
            com.pennywiseai.tracker.worker.ReimbursableReminderWorker.cancel(context, txn.id)
            _transaction.value = txn.copy(
                reimbursableAmount = null,
                reimbursableDueAt = null,
                reimbursableRemind = false
            )
        }
    }

    fun saveTransferAccountsDirectly(
        fromBank: String?,
        fromAccount: String?,
        toBank: String?,
        toAccount: String?
    ) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            val updated = txn.copy(
                fromBankName = fromBank,
                fromAccount = fromAccount,
                toBankName = toBank,
                toAccount = toAccount
            )
            transactionRepository.updateTransaction(updated)
            _transaction.value = updated
            com.pennywiseai.tracker.widget.WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun saveBudgetImpactDirectly(newType: BudgetImpactType?, newCategory: String?) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            val updated = txn.copy(
                budgetImpactType = newType,
                budgetCategory = newCategory
            )
            transactionRepository.updateTransaction(updated)
            _transaction.value = updated
        }
    }

    fun saveReceiptDirectly(uri: Uri) {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            _receiptError.value = null
            _checkingReceipt.value = true
            val problem = try {
                receiptManager.checkReceipt(uri)
            } finally {
                _checkingReceipt.value = false
            }
            if (problem != null) {
                _receiptError.value = problem.message()
                return@launch
            }
            val newPath = receiptManager.saveReceipt(uri)
            if (newPath == null) {
                _receiptError.value = UiText.Res(R.string.add_receipt_save_failed)
                return@launch
            }
            val updated = txn.copy(receiptPath = newPath)
            persistReceiptChange(txn.receiptPath, newPath, receiptManager::deleteReceipt) {
                transactionRepository.updateTransaction(updated)
            }
            discardReplacedReceipt(txn.receiptPath, newPath, receiptManager::deleteReceipt)
            _transaction.value = updated
            loadReceiptUri(updated)
        }
    }

    fun removeReceiptDirectly() {
        val txn = _transaction.value ?: return
        viewModelScope.launch {
            val updated = txn.copy(receiptPath = null)
            transactionRepository.updateTransaction(updated)
            discardReplacedReceipt(txn.receiptPath, null, receiptManager::deleteReceipt)
            _transaction.value = updated
            _receiptUri.value = null
            _receiptError.value = null
        }
    }

    companion object {
        /** Types a transaction can be split across categories. */
        val SPLITTABLE_TYPES = TransactionType.entries.toSet()
    }
}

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