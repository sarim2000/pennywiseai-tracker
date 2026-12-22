package com.pennywiseai.tracker.presentation.accounts

import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import kotlinx.coroutines.sync.withLock

import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.R
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.domain.model.getAccountType
import com.pennywiseai.tracker.domain.model.toDatabaseString
import com.pennywiseai.tracker.domain.spending.CardBillStatus
import com.pennywiseai.tracker.domain.spending.CardBillsLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import com.pennywiseai.tracker.utils.CurrencyFormatter
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import javax.inject.Inject

data class ManageAccountsUiState(
    val accounts: List<AccountBalanceEntity> = emptyList(),
    val hiddenAccounts: Set<String> = emptySet(),
    val trackingOnlyAccounts: Set<String> = emptySet(),
    val balanceHistory: List<AccountBalanceEntity> = emptyList(),
    val linkedCards: Map<String, List<CardEntity>> = emptyMap(), // accountLast4 -> List of cards
    // (bankName, last4) of accounts whose balance was never set from a real figure (#982).
    val unanchoredAccounts: Set<Pair<String, String>> = emptySet(),
    val orphanedCards: List<CardEntity> = emptyList(),
    /** Where each credit card stands with its bill, for the cards' totals. */
    val cardBills: List<CardBillStatus> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: UiText? = null,
    val successMessage: UiText? = null,
    // F-Droid-only contextual support nudge after a merge (a Pro-equivalent
    // power feature); persists past the transient successMessage until dismissed.
    val showSupportNudge: Boolean = false
)

data class AccountFormState(
    val bankName: String = "",
    val accountLast4: String = "",
    val balance: String = "",
    val creditLimit: String = "",
    val accountType: AccountType = AccountType.SAVINGS,
    val currency: String = "INR",
    val isValid: Boolean = false,
    val errorMessage: UiText? = null
)

enum class AccountType {
    SAVINGS,
    CURRENT,
    CREDIT,
    CASH,
    /** Mobile wallet (PhonePe, Google Pay, UPI Lite): no card or account number needed. */
    WALLET,
    /** Bank loan account (#792): the balance is the amount still owed, like a credit card. */
    LOAN
}

/** Cash and wallets have no card or account number, so their identifier is optional. */
internal val AccountType.identifierIsOptional: Boolean
    get() = this == AccountType.CASH || this == AccountType.WALLET

/**
 * The identifier an account is saved under: what was typed, else "CASH" for cash and
 * [AccountBalanceEntity.WALLET_ACCOUNT_MARKER] for a wallet.
 */
internal fun accountIdentifier(type: AccountType, typed: String): String = when {
    typed.isNotEmpty() -> typed
    type == AccountType.CASH -> "CASH"
    type == AccountType.WALLET -> AccountBalanceEntity.WALLET_ACCOUNT_MARKER
    else -> typed
}

/**
 * The identifier to keep when switching account types: drops auto-filled defaults
 * and over-4-char identifiers when switching back to a 4-digit account type.
 */
internal fun identifierAfterTypeChange(old: AccountType, new: AccountType, id: String): String = when {
    old.identifierIsOptional && id == accountIdentifier(old, "") -> ""
    !new.identifierIsOptional && id.length > 4 -> ""
    else -> id
}

internal fun isAccountFormValid(bankName: String, last4: String, balance: String, type: AccountType): Boolean =
    bankName.isNotBlank() &&
        (type.identifierIsOptional || last4.length == 4) &&
        balance.isNotBlank() &&
        balance.toDoubleOrNull() != null

data class PendingProfileReassign(
    val bankName: String,
    val accountLast4: String,
    val profileId: Long,
    val transactionCount: Int
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class ManageAccountsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val cardRepository: CardRepository,
    private val transactionRepository: com.pennywiseai.tracker.data.repository.TransactionRepository,
    private val database: com.pennywiseai.tracker.data.database.PennyWiseDatabase,
    private val userPreferencesRepository: com.pennywiseai.tracker.data.preferences.UserPreferencesRepository,
    entitlementGate: com.pennywiseai.tracker.billing.EntitlementGate,
    private val ignoredAccountsStore: com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore,
    private val trackingOnlyAccountsStore: com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore,
    private val financialBrainRealtimeEvaluator: com.pennywiseai.tracker.worker.FinancialBrainRealtimeEvaluator,
    private val cardBillsLoader: CardBillsLoader,
) : ViewModel() {
    private val bankAccountMerges = BankAccountMergeStore(context)

    /**
     * Drives the Merge-accounts action — Pro-only gate. Free users still
     * see the icon (so they discover the feature) but tapping it opens
     * the paywall instead of the merge sheet.
     */
    val isProEntitled: StateFlow<Boolean> = entitlementGate.isProEntitled
    
    // Reads/writes go through the shared store so the ingestion gate, the
    // transaction list and the backup all see the same set (#826).
    
    private val _uiState = MutableStateFlow(ManageAccountsUiState())
    val uiState: StateFlow<ManageAccountsUiState> = _uiState.asStateFlow()
    
    private val _formState = MutableStateFlow(AccountFormState())
    val formState: StateFlow<AccountFormState> = _formState.asStateFlow()

    private val _pendingProfileReassign = MutableStateFlow<PendingProfileReassign?>(null)
    val pendingProfileReassign: StateFlow<PendingProfileReassign?> = _pendingProfileReassign.asStateFlow()
    
    /** User's base currency — the default for a new manual account. */
    private var baseCurrency: String = "INR"

    private val today = MutableStateFlow(LocalDate.now())
    // Initialized before `init {}` because loadAccounts() collects `combine(..., accountOrder)`.
    private val accountOrderStore = com.pennywiseai.tracker.data.preferences.AccountOrderStore(context)
    private val accountOrder = MutableStateFlow(accountOrderStore.keys())

    init {
        // Once, not in loadAccounts(): that runs again after edits and would stack collectors.
        viewModelScope.launch {
            accountBalanceRepository.getUnanchoredAccounts()
                .collect { keys -> _uiState.update { it.copy(unanchoredAccounts = keys) } }
        }
        viewModelScope.launch {
            trackingOnlyAccountsStore.keysFlow
                .collect { keys -> _uiState.update { it.copy(trackingOnlyAccounts = keys) } }
        }
        viewModelScope.launch {
            val cards = uiState.map { it.accounts.filter { a -> a.isCreditCard } }.distinctUntilChanged()
            combine(cards, today, ::Pair)
                .flatMapLatest { (creditCards, day) -> cardBillsLoader.observe(creditCards, day) }
                .collect { statuses -> _uiState.update { it.copy(cardBills = statuses) } }
        }
        loadAccounts()
        loadHiddenAccounts()
        loadCards()
        viewModelScope.launch {
            baseCurrency = userPreferencesRepository.baseCurrency.first()
            // Seed the (still-empty) add form with the base currency.
            _formState.update { if (it.bankName.isBlank()) it.copy(currency = baseCurrency) else it }
        }
    }

    fun updateCurrency(currency: String) {
        _formState.update { it.copy(currency = currency) }
    }

    /** Called when the screen resumes: a statement may have closed since. */
    fun refreshDate() {
        today.value = LocalDate.now()
    }
    
    /** Persists the dragged account order for both Home and Accounts (#1823). */
    fun reorderAccounts(keys: List<String>) {
        accountOrderStore.replaceAll(keys)
        accountOrder.value = accountOrderStore.keys()
    }

    private fun loadAccounts() {
        viewModelScope.launch {
            combine(accountBalanceRepository.getAllLatestBalances(), accountOrder) { accounts, order ->
                com.pennywiseai.tracker.data.preferences.AccountOrderStore.sorted(accounts, order)
            }.collect { accounts ->
                _uiState.update { it.copy(accounts = accounts) }
            }
        }
    }
    
    private fun loadCards() {
        viewModelScope.launch {
            cardRepository.getAllCards().collect { allCards ->
                // Group cards by linked account
                val linkedCardsMap = mutableMapOf<String, MutableList<CardEntity>>()
                val orphaned = mutableListOf<CardEntity>()
                
                for (card in allCards) {
                    when {
                        card.cardType == CardType.DEBIT && card.accountLast4 != null -> {
                            linkedCardsMap.getOrPut(card.accountLast4) { mutableListOf() }.add(card)
                        }
                        card.cardType == CardType.DEBIT && card.accountLast4 == null -> {
                            orphaned.add(card)
                        }
                        // Credit cards are not orphaned, they're standalone
                    }
                }
                
                _uiState.update { 
                    it.copy(
                        linkedCards = linkedCardsMap,
                        orphanedCards = orphaned
                    )
                }
            }
        }
    }
    
    private fun loadHiddenAccounts() {
        _uiState.update { it.copy(hiddenAccounts = ignoredAccountsStore.keys()) }
    }
    
    fun updateBankName(name: String) {
        _formState.update {
            it.copy(
                bankName = name,
                isValid = validateForm(name, it.accountLast4, it.balance, it.accountType)
            )
        }
    }
    
    fun updateAccountLast4(last4: String) {
        val type = _formState.value.accountType
        // Cash and wallets take any identifier (or none); the rest are up to 4 digits
        if (type.identifierIsOptional || last4.length <= 4) {
            _formState.update {
                val id = accountIdentifier(type, last4)
                it.copy(
                    accountLast4 = id,
                    isValid = validateForm(it.bankName, id, it.balance, it.accountType)
                )
            }
        }
    }
    
    fun updateBalance(balance: String) {
        // Only allow valid numeric input
        if (balance.isEmpty() || balance.matches(Regex("^\\d*\\.?\\d*$"))) {
            _formState.update {
                it.copy(
                    balance = balance,
                    isValid = validateForm(it.bankName, it.accountLast4, balance, it.accountType)
                )
            }
        }
    }
    
    fun updateCreditLimit(limit: String) {
        // Only allow valid numeric input
        if (limit.isEmpty() || limit.matches(Regex("^\\d*\\.?\\d*$"))) {
            _formState.update { it.copy(creditLimit = limit) }
        }
    }
    
    fun updateAccountType(type: AccountType) {
        _formState.update {
            val id = identifierAfterTypeChange(it.accountType, type, it.accountLast4)
            it.copy(
                accountType = type,
                accountLast4 = id,
                isValid = validateForm(it.bankName, id, it.balance, type)
            )
        }
    }

    private fun validateForm(bankName: String, last4: String, balance: String, accountType: AccountType = AccountType.SAVINGS): Boolean =
        isAccountFormValid(bankName, last4, balance, accountType)

    fun addAccount() {
        val state = _formState.value
        if (!state.isValid) return

        viewModelScope.launch {
            val identifier = accountIdentifier(state.accountType, state.accountLast4)
            // Check for duplicates
            val existingAccount = accountBalanceRepository.getLatestBalance(
                state.bankName,
                identifier
            )
            
            if (existingAccount != null) {
                _formState.update { it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_account_exists)) }
                return@launch
            }
            
            // Add the account
            val creditLimit = if (state.accountType == AccountType.CREDIT && state.creditLimit.isNotBlank()) {
                BigDecimal(state.creditLimit)
            } else null
            
            val isCredit = state.accountType == AccountType.CREDIT
            val template = AccountBalanceEntity(
                bankName = state.bankName,
                accountLast4 = identifier,
                balance = BigDecimal(state.balance),
                creditLimit = creditLimit,
                timestamp = LocalDateTime.now(),
                isCreditCard = isCredit,
                accountType = state.accountType.toDatabaseString(),
                currency = state.currency,
                sourceType = "MANUAL"
            )
            if (template.isLiability) {
                // Credit cards and loans aren't recompute-managed (their balance is
                // owed, which the income-positive recompute would get backwards) —
                // single snapshot as before.
                accountBalanceRepository.insertBalance(template)
            } else {
                // Cash/regular manual account: seed an OPENING anchor + current row so
                // its balance derives from opening + Σ(transactions) going forward.
                accountBalanceRepository.seedManualAccount(template, BigDecimal(state.balance))
            }

            // Clear form (keep the base currency as the next default)
            _formState.value = AccountFormState(currency = baseCurrency)
            runCatching { financialBrainRealtimeEvaluator.evaluateAndNotifyIfNeeded() }
        }
    }
    
    fun updateAccountBalance(bankName: String, accountLast4: String, newBalance: BigDecimal) {
        viewModelScope.launch {
            accountBalanceRepository.setCurrentBalance(bankName, accountLast4, newBalance)
            runCatching { financialBrainRealtimeEvaluator.evaluateAndNotifyIfNeeded() }
        }
    }

    fun updateCreditCard(bankName: String, accountLast4: String, newBalance: BigDecimal, newLimit: BigDecimal) {
        viewModelScope.launch {
            val latestBalance = accountBalanceRepository.getLatestBalance(bankName, accountLast4)

            accountBalanceRepository.insertBalance(
                AccountBalanceEntity(
                    bankName = bankName,
                    accountLast4 = accountLast4,
                    balance = newBalance,
                    creditLimit = newLimit,
                    timestamp = LocalDateTime.now(),
                    isCreditCard = true,
                    // Keep the resolved currency (see updateAccountBalance) so stamping
                    // MANUAL doesn't flip an SMS-tracked non-INR card to stored INR.
                    currency = CurrencyFormatter.resolveAccountCurrency(
                        sourceType = latestBalance?.sourceType,
                        storedCurrency = latestBalance?.currency ?: "INR",
                        bankName = bankName
                    ),
                    accountType = latestBalance?.accountType,
                    profileId = latestBalance?.profileId ?: ProfileEntity.PERSONAL_ID,
                    alias = latestBalance?.alias,
                    lowBalanceThreshold = latestBalance?.lowBalanceThreshold,
                    sourceType = "MANUAL"
                ).withAccountFieldsOf(latestBalance)
            )
        }
    }
    
    fun setStatementDay(bankName: String, accountLast4: String, day: Int?) {
        viewModelScope.launch {
            accountBalanceRepository.updateStatementDay(bankName, accountLast4, day)
        }
    }

    fun toggleAccountVisibility(bankName: String, accountLast4: String) {
        val key = com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore.keyFor(bankName, accountLast4)
        val hidden = _uiState.value.hiddenAccounts.toMutableSet()
        
        if (hidden.contains(key)) {
            hidden.remove(key)
        } else {
            hidden.add(key)
        }
        
        ignoredAccountsStore.replaceAll(hidden)
        
        // Update UI state
        _uiState.update { it.copy(hiddenAccounts = hidden) }
    }
    
    fun isAccountHidden(bankName: String, accountLast4: String): Boolean {
        val key = "${bankName}_${accountLast4}"
        return _uiState.value.hiddenAccounts.contains(key)
    }

    fun toggleTrackingOnlyAccount(bankName: String, accountLast4: String) {
        val key = com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore.keyFor(bankName, accountLast4)
        val current = _uiState.value.trackingOnlyAccounts.toMutableSet()
        val isNowTrackingOnly = if (current.contains(key)) {
            current.remove(key)
            false
        } else {
            current.add(key)
            true
        }
        trackingOnlyAccountsStore.replaceAll(current)
        _uiState.update { it.copy(trackingOnlyAccounts = current) }
        viewModelScope.launch {
            try {
                val txns = transactionRepository.getTransactionsByAccount(bankName, accountLast4).first()
                txns.forEach { tx ->
                    transactionRepository.setExcludedFromAnalytics(tx.id, isNowTrackingOnly)
                }
            } catch (_: Exception) {}
        }
    }

    fun isTrackingOnlyAccount(bankName: String, accountLast4: String): Boolean {
        val key = com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore.keyFor(bankName, accountLast4)
        return _uiState.value.trackingOnlyAccounts.contains(key)
    }
    
    fun clearError() {
        _formState.update { it.copy(errorMessage = null) }
        _uiState.update { it.copy(errorMessage = null) }
    }
    
    fun loadBalanceHistory(bankName: String, accountLast4: String) {
        viewModelScope.launch {
            val history = accountBalanceRepository.getBalanceHistoryForAccount(bankName, accountLast4)
            _uiState.update { it.copy(balanceHistory = history) }
        }
    }
    
    fun deleteBalanceRecord(id: Long, bankName: String, accountLast4: String) {
        viewModelScope.launch {
            // Check if this is the only record
            val count = accountBalanceRepository.getBalanceCountForAccount(bankName, accountLast4)
            if (count > 1) {
                accountBalanceRepository.deleteBalanceById(id)
                // Reload history and accounts
                loadBalanceHistory(bankName, accountLast4)
                loadAccounts()
            }
        }
    }
    
    fun updateBalanceRecord(id: Long, newBalance: BigDecimal, bankName: String, accountLast4: String) {
        viewModelScope.launch {
            accountBalanceRepository.updateBalanceById(id, newBalance)
            // Reload history and accounts
            loadBalanceHistory(bankName, accountLast4)
            loadAccounts()
        }
    }
    
    fun clearBalanceHistory() {
        _uiState.update { it.copy(balanceHistory = emptyList()) }
    }
    
    fun linkCardToAccount(cardId: Long, accountLast4: String) {
        viewModelScope.launch {
            try {
                android.util.Log.d("ManageAccountsViewModel", "Starting to link card $cardId to account $accountLast4")
                
                // Get card info first to know if there's a balance to copy
                val card = cardRepository.getCardById(cardId)
                val cardBalance = card?.lastBalance
                
                // Link the card to the account
                cardRepository.linkCardToAccount(cardId, accountLast4)
                
                // If card had a balance, copy it to the account
                if (card != null && cardBalance != null) {
                    try {
                        val insertedId = accountBalanceRepository.insertBalanceUpdate(
                            bankName = card.bankName,
                            accountLast4 = accountLast4,
                            balance = cardBalance,
                            timestamp = card.lastBalanceDate ?: LocalDateTime.now(),
                            smsSource = card.lastBalanceSource,
                            sourceType = "CARD_LINK"
                        )
                        android.util.Log.d("ManageAccountsViewModel", "Balance copied to account. Insert ID: $insertedId")
                        
                        // Show success message with balance
                        val message = UiText.Res(R.string.manage_accounts_msg_card_linked_balance, listOf(CurrencyFormatter.formatCurrency(card.lastBalance, card.currency)))
                        _uiState.update { it.copy(successMessage = message) }
                    } catch (e: Exception) {
                        android.util.Log.e("ManageAccountsViewModel", "Failed to copy balance: ${e.message}", e)
                        // Still show success for linking, but note the balance issue
                        _uiState.update { it.copy(successMessage = UiText.Res(R.string.manage_accounts_msg_card_linked_balance_failed)) }
                    }
                } else {
                    // No balance to copy, just show link success
                    _uiState.update { it.copy(successMessage = UiText.Res(R.string.manage_accounts_msg_card_linked)) }
                }
                
                // Clear message after delay
                delay(3000)
                _uiState.update { it.copy(successMessage = null) }
                
                loadCards() // Reload cards to update UI
                loadAccounts() // Reload accounts to show new balance
            } catch (e: Exception) {
                android.util.Log.e("ManageAccountsViewModel", "Failed to link card", e)
                _uiState.update { 
                    it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_link_card_failed, listOf("${e.message}")))
                }
            }
        }
    }
    
    fun unlinkCard(cardId: Long) {
        viewModelScope.launch {
            cardRepository.unlinkCard(cardId)
            loadCards() // Reload cards to update UI
        }
    }
    
    fun deleteCard(cardId: Long) {
        viewModelScope.launch {
            try {
                android.util.Log.d("ManageAccountsViewModel", "Deleting card with ID: $cardId")
                cardRepository.deleteCard(cardId)
                _uiState.update { it.copy(successMessage = UiText.Res(R.string.manage_accounts_msg_card_deleted)) }
                
                // Clear message after delay
                delay(2000)
                _uiState.update { it.copy(successMessage = null) }
                
                loadCards() // Reload cards to update UI
            } catch (e: Exception) {
                android.util.Log.e("ManageAccountsViewModel", "Failed to delete card", e)
                _uiState.update { 
                    it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_delete_card_failed, listOf("${e.message}")))
                }
            }
        }
    }
    
    fun setCardActive(cardId: Long, isActive: Boolean) {
        viewModelScope.launch {
            cardRepository.setCardActive(cardId, isActive)
            loadCards() // Reload cards to update UI
        }
    }

    /**
     * Overrides the parser's auto-detected card metadata. Used when a card
     * has been wrongly classified (e.g. detected as DEBIT when it's really
     * a credit card, or filed under the wrong bank). Nickname is purely
     * cosmetic but lives on the same dialog because the user already has
     * the edit sheet open.
     *
     * Trimming + null-on-blank for nickname keeps the entity column tidy
     * (empty strings would otherwise leak through to the UI).
     */
    fun updateCardDetails(
        cardId: Long,
        bankName: String,
        cardType: CardType,
        nickname: String?
    ) {
        viewModelScope.launch {
            try {
                val existing = cardRepository.getCardById(cardId)
                if (existing == null) {
                    // The card was removed from another session between the
                    // dialog opening and Save. Surface it so the user isn't
                    // left wondering why nothing happened.
                    _uiState.update {
                        it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_card_missing))
                    }
                    return@launch
                }
                // updatedAt is stamped inside CardRepository.updateCard, so
                // we leave it alone here.
                cardRepository.updateCard(
                    existing.copy(
                        bankName = bankName.trim(),
                        cardType = cardType,
                        nickname = nickname?.trim()?.takeIf { it.isNotEmpty() }
                    )
                )
                _uiState.update { it.copy(successMessage = UiText.Res(R.string.manage_accounts_msg_card_updated)) }
                delay(2000)
                _uiState.update { it.copy(successMessage = null) }
                loadCards()
            } catch (e: Exception) {
                android.util.Log.e("ManageAccountsViewModel", "Failed to update card", e)
                _uiState.update {
                    it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_update_card_failed, listOf("${e.message}")))
                }
            }
        }
    }

    fun deleteAccount(bankName: String, accountLast4: String) {
        viewModelScope.launch {
            try {
                // Unlink any cards linked to this account
                val linkedCards = _uiState.value.linkedCards[accountLast4] ?: emptyList()
                linkedCards.forEach { card ->
                    cardRepository.unlinkCard(card.id)
                }

                // Delete all balance records for this account
                val deletedCount = BankAccountMergeStore.mutationMutex.withLock {
                    accountBalanceRepository.deleteAccount(bankName, accountLast4).also {
                        bankAccountMerges.forgetAccount(bankName, accountLast4)
                    }
                }

                // Remove from hidden accounts if present
                val key = "${bankName}_${accountLast4}"
                val hidden = _uiState.value.hiddenAccounts.toMutableSet()
                hidden.remove(key)
                ignoredAccountsStore.replaceAll(hidden)

                _uiState.update {
                    it.copy(
                        hiddenAccounts = hidden,
                        successMessage = UiText.Plural(R.plurals.manage_accounts_msg_account_deleted, deletedCount)
                    )
                }

                // Clear message after delay
                delay(3000)
                _uiState.update { it.copy(successMessage = null) }

                loadCards() // Reload cards to update UI
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_delete_account_failed, listOf("${e.message}")))
                }
            }
        }
    }

    /**
     * Number of (non-deleted) transactions currently on [bankName]/[accountLast4].
     * Used to populate the merge confirmation dialog ("Move N transactions to …").
     */
    suspend fun countTransactionsOn(bankName: String, accountLast4: String): Int =
        transactionRepository.countByAccount(bankName, accountLast4)

    /**
     * Merge [source] into [target] (#368): re-target every transaction from
     * source to target, then drop the source's balance rows. Validates first
     * that the two accounts are compatible (same currency, same `isCreditCard`)
     * and that they aren't the same account. Caller should pre-call
     * [countTransactionsOn] for the confirmation dialog.
     *
     * One-way for v1 — no undo. Run inside a single coroutine so the
     * partial-merge window is short.
     */
    fun mergeAccounts(source: AccountBalanceEntity, target: AccountBalanceEntity) {
        if (!isProEntitled.value) return
        performAccountMerge(source, target)
    }

    /** Free repair is limited to an unambiguous duplicate proposed by the shared store. */
    fun repairDuplicateAccounts(source: AccountBalanceEntity, target: AccountBalanceEntity) {
        val candidate = BankAccountMergeStore.duplicatePairs(_uiState.value.accounts).firstOrNull { (short, full) ->
            short.bankName == source.bankName && short.accountLast4 == source.accountLast4 &&
                full.bankName == target.bankName && full.accountLast4 == target.accountLast4
        } ?: return
        if (isAccountHidden(candidate.first.bankName, candidate.first.accountLast4) ||
            isAccountHidden(candidate.second.bankName, candidate.second.accountLast4)) return
        performAccountMerge(candidate.first, candidate.second)
    }

    /** Executes both the Pro merge and the separately validated free duplicate repair. */
    private fun performAccountMerge(
        source: AccountBalanceEntity,
        target: AccountBalanceEntity
    ) {
        viewModelScope.launch {
            try {
                val sameAccount = source.bankName.equals(target.bankName, ignoreCase = true) &&
                    source.accountLast4 == target.accountLast4
                if (sameAccount) {
                    _uiState.update { it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_merge_same_account)) }
                    return@launch
                }
                if (!source.currency.equals(target.currency, ignoreCase = true)) {
                    _uiState.update {
                        it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_merge_currency_mismatch, listOf(source.currency, target.currency)))
                    }
                    return@launch
                }
                if (source.isCreditCard != target.isCreditCard || source.isLoan != target.isLoan) {
                    _uiState.update {
                        it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_merge_card_mismatch))
                    }
                    return@launch
                }

                // Run the full merge under a single Room transaction so a
                // crash mid-flight can't leave partially-merged state (e.g.
                // transactions retargeted but source balances still around,
                // or vice versa). The source account effectively ceases to
                // exist after this block commits.
                val moved = BankAccountMergeStore.mutationMutex.withLock {
                    val movedRows = database.withTransaction {
                        // Self-transfer rows (#385) reference accounts via
                        // `fromAccount` / `toAccount`. Re-target any references
                        // to the source so the detail screen's From → To stays
                        // pointing at a live account.
                        transactionRepository.retargetTransferLegRefs(
                            sourceBankName = source.bankName,
                            sourceAccountLast4 = source.accountLast4,
                            targetAccountLast4 = target.accountLast4,
                            targetBankName = target.bankName
                        )
                        val rows = transactionRepository.mergeAccountTransactions(
                            sourceBankName = source.bankName,
                            sourceAccountLast4 = source.accountLast4,
                            targetBankName = target.bankName,
                            targetAccountLast4 = target.accountLast4
                        )
                        // Re-link any debit cards bound to the source so they
                        // keep working against the merged-into target. (Unlinking
                        // would silently strip the user's card→account binding.)
                        (_uiState.value.linkedCards[source.accountLast4] ?: emptyList())
                            .filter { it.bankName == source.bankName && it.currency == source.currency }
                            .forEach { card ->
                                cardRepository.linkCardToAccount(card.id, target.accountLast4)
                            }
                        // Drop the source's balance snapshots. Source's running
                        // balance was for source's standalone account, so
                        // retargeting these snapshots into the target would
                        // invent fictional history. Dropping is the only correct
                        // option; the merged transactions appear on the target
                        // without a historical balance trace.
                        accountBalanceRepository.keepAccountFields(source, target.bankName, target.accountLast4)
                        accountBalanceRepository.deleteAccount(source.bankName, source.accountLast4)
                        rows
                    }

                    bankAccountMerges.onMerge(source, target)
                    movedRows
                }

                // Clear any "hidden" preference for the now-gone source.
                val key = "${source.bankName}_${source.accountLast4}"
                val hidden = _uiState.value.hiddenAccounts.toMutableSet()
                if (hidden.remove(key)) {
                    ignoredAccountsStore.replaceAll(hidden)
                    _uiState.update { it.copy(hiddenAccounts = hidden) }
                }

                // F-Droid-only tip nudge; gate on flavor first so Play builds
                // don't silently consume the global cooldown.
                val nudge = com.pennywiseai.tracker.BuildConfig.IS_FDROID_BUILD &&
                    userPreferencesRepository.claimSupportNudge()
                _uiState.update {
                    it.copy(
                        successMessage = UiText.Plural(R.plurals.manage_accounts_msg_merged, moved, listOf(moved, AccountBalanceEntity.accountLabel(target.bankName, target.accountLast4))),
                        showSupportNudge = it.showSupportNudge || nudge
                    )
                }
                loadCards()
                delay(3000)
                _uiState.update { it.copy(successMessage = null) }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_merge_failed, listOf("${e.message}"))) }
            }
        }
    }

    fun dismissSupportNudge() {
        _uiState.update { it.copy(showSupportNudge = false) }
    }

    fun setAccountProfile(bankName: String, accountLast4: String, profileId: Long) {
        viewModelScope.launch {
            try {
                accountBalanceRepository.setAccountProfile(bankName, accountLast4, profileId)

                // Offer to move EXISTING transactions that carry an explicit, mismatched
                // profile (NULL/dynamic ones already follow the account, so they're left alone).
                val count = transactionRepository.countExplicitProfileMismatchForAccount(
                    bankName,
                    accountLast4,
                    profileId
                )
                if (count > 0) {
                    _pendingProfileReassign.value = PendingProfileReassign(
                        bankName = bankName,
                        accountLast4 = accountLast4,
                        profileId = profileId,
                        transactionCount = count
                    )
                }
            } catch (e: Exception) {
                android.util.Log.e("ManageAccountsViewModel", "Failed to set account profile", e)
                _uiState.update { it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_update_profile_failed, listOf("${e.message}"))) }
            }
        }
    }

    /**
     * Sets (or clears) the friendly display name for an account. A blank
     * alias is stored as NULL so the UI falls back to the bank/last-4 format.
     */
    fun setAccountAlias(bankName: String, accountLast4: String, alias: String?) {
        viewModelScope.launch {
            try {
                val normalized = alias?.trim()?.takeIf { it.isNotEmpty() }
                accountBalanceRepository.setAccountAlias(bankName, accountLast4, normalized)
            } catch (e: Exception) {
                android.util.Log.e("ManageAccountsViewModel", "Failed to set account alias", e)
                _uiState.update { it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_rename_failed, listOf("${e.message}"))) }
            }
        }
    }

    /** Sets (or clears, with null) the per-account low-balance alert threshold. */
    fun setLowBalanceThreshold(bankName: String, accountLast4: String, threshold: java.math.BigDecimal?) {
        viewModelScope.launch {
            try {
                accountBalanceRepository.setLowBalanceThreshold(bankName, accountLast4, threshold)
            } catch (e: Exception) {
                android.util.Log.e("ManageAccountsViewModel", "Failed to set low-balance threshold", e)
                _uiState.update { it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_set_alert_failed, listOf("${e.message}"))) }
            }
        }
    }

    fun applyPendingProfileReassign() {
        val p = _pendingProfileReassign.value ?: return
        viewModelScope.launch {
            try {
                transactionRepository.setProfileForAccountTransactions(p.bankName, p.accountLast4, p.profileId)
            } catch (e: Exception) {
                android.util.Log.e("ManageAccountsViewModel", "Failed to reassign account transactions", e)
                _uiState.update { it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_move_failed, listOf("${e.message}"))) }
            } finally {
                // Always clear the prompt so the dialog can't get stuck open if
                // the update throws.
                _pendingProfileReassign.value = null
            }
        }
    }

    fun dismissPendingProfileReassign() {
        _pendingProfileReassign.value = null
    }

    fun editAccount(
        oldBankName: String,
        accountLast4: String,
        newBankName: String,
        newBalance: BigDecimal,
        newCreditLimit: BigDecimal?,
        newType: AccountType,
        newCurrency: String? = null
    ) {
        viewModelScope.launch {
            try {
                // Update bank name if changed
                if (newBankName != oldBankName) {
                    BankAccountMergeStore.mutationMutex.withLock {
                        accountBalanceRepository.updateAccountBankName(oldBankName, accountLast4, newBankName)
                        bankAccountMerges.forgetAccount(oldBankName, accountLast4)
                    }

                    // Update hidden accounts preference if bank name changed
                    val oldKey = "${oldBankName}_${accountLast4}"
                    val newKey = "${newBankName}_${accountLast4}"
                    val hidden = _uiState.value.hiddenAccounts.toMutableSet()
                    if (hidden.contains(oldKey)) {
                        hidden.remove(oldKey)
                        hidden.add(newKey)
                        ignoredAccountsStore.replaceAll(hidden)
                        _uiState.update { it.copy(hiddenAccounts = hidden) }
                    }
                }

                // Type change (#792): re-tags every row of the account. It takes effect
                // for totals and future balance math at once; past transactions and
                // past balance figures are left as they are.
                val beforeTypeChange = accountBalanceRepository.getLatestBalance(newBankName, accountLast4)
                if (beforeTypeChange != null && beforeTypeChange.getAccountType() != newType) {
                    accountBalanceRepository.setAccountType(newBankName, accountLast4, newType)
                }

                // Get existing balance to preserve profileId and other properties
                val latestBalance = accountBalanceRepository.getLatestBalance(newBankName, accountLast4)
                val resolvedCurrency = newCurrency ?: CurrencyFormatter.resolveAccountCurrency(
                    sourceType = latestBalance?.sourceType,
                    storedCurrency = latestBalance?.currency ?: "INR",
                    bankName = newBankName
                )

                if (latestBalance?.isLiability != true && accountBalanceRepository.isManualAccount(newBankName, accountLast4)) {
                    // Manual/cash account: balance is derived. Atomically update the
                    // currency on its anchor rows and back-solve the opening from the
                    // typed balance (option b) instead of inserting a snapshot the next
                    // recompute would overwrite.
                    accountBalanceRepository.updateManualBalanceAndCurrency(
                        bankName = newBankName,
                        accountLast4 = accountLast4,
                        currency = resolvedCurrency,
                        targetBalance = newBalance
                    )
                } else if (latestBalance == null || !latestBalance.matches(newBalance, newCreditLimit, resolvedCurrency)) {
                    // Insert new balance record with updated values. Skipped when only the
                    // name or type changed: a MANUAL row would make an SMS account look
                    // manual (losing "Update Balance") and, surviving a force resync,
                    // become the starting balance for every rebuilt SMS. The type itself
                    // survives a resync through OptimizedSmsReaderWorker's snapshot.
                    accountBalanceRepository.insertBalance(
                        AccountBalanceEntity(
                            bankName = newBankName,
                            accountLast4 = accountLast4,
                            balance = newBalance,
                            creditLimit = newCreditLimit,
                            timestamp = LocalDateTime.now(),
                            isCreditCard = newType == AccountType.CREDIT,
                            // Honor an explicit currency edit; otherwise resolve so stamping
                            // MANUAL doesn't flip an SMS-tracked non-INR account to stored INR.
                            currency = resolvedCurrency,
                            accountType = latestBalance?.accountType,
                            profileId = latestBalance?.profileId ?: ProfileEntity.PERSONAL_ID,
                            alias = latestBalance?.alias,
                            lowBalanceThreshold = latestBalance?.lowBalanceThreshold,
                            sourceType = "MANUAL"
                        ).withAccountFieldsOf(latestBalance)
                    )
                }

                _uiState.update {
                    it.copy(successMessage = UiText.Res(R.string.manage_accounts_msg_account_updated))
                }

                // Clear message after delay
                delay(3000)
                _uiState.update { it.copy(successMessage = null) }

            } catch (e: Exception) {
                _uiState.update {
                    it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_update_account_failed, listOf("${e.message}")))
                }
            }
        }
    }

    /** True when [this] row already holds these values, so an edit needs no new balance row. */
    private fun AccountBalanceEntity.matches(balance: BigDecimal, creditLimit: BigDecimal?, currency: String): Boolean {
        fun same(a: BigDecimal?, b: BigDecimal?) = if (a == null || b == null) a == b else a.compareTo(b) == 0
        return same(this.balance, balance) && same(this.creditLimit, creditLimit) && this.currency == currency
    }
}
