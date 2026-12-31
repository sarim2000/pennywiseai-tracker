package com.pennywiseai.tracker.presentation.accounts

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.CardType
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.ledger.MissingAccounts
import com.pennywiseai.tracker.data.preferences.AccountOrderStore
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.data.repository.moveScopedBudgets
import com.pennywiseai.tracker.domain.model.AccountType
import com.pennywiseai.tracker.domain.model.getAccountType
import com.pennywiseai.tracker.domain.model.toDatabaseString
import com.pennywiseai.tracker.domain.spending.CardBillStatus
import com.pennywiseai.tracker.domain.spending.CardBillsLoader
import com.pennywiseai.tracker.ui.UiText
import com.pennywiseai.tracker.utils.AmountPrivacy
import com.pennywiseai.tracker.utils.CurrencyFormatter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import javax.inject.Inject

data class ManageAccountsUiState(
    val accounts: List<AccountBalanceEntity> = emptyList(),
    val hiddenAccounts: Set<String> = emptySet(),
    val linkedCards: Map<String, List<CardEntity>> = emptyMap(), // accountLast4 -> List of cards
    // (bankName, last4) of accounts whose balance was never set from a real figure (#982).
    val unanchoredAccounts: Set<Pair<String, String>> = emptySet(),
    val orphanedCards: List<CardEntity> = emptyList(),
    /** Where each credit card stands with its bill, for the cards' totals. */
    val cardBills: List<CardBillStatus> = emptyList(),
    /** True until the accounts' first emission, so the empty state doesn't flash. */
    val isLoading: Boolean = true,
    val errorMessage: UiText? = null,
    val successMessage: UiText? = null,
    // F-Droid-only contextual support nudge after a merge (a Pro-equivalent
    // power feature); persists past the transient successMessage until dismissed.
    val showSupportNudge: Boolean = false,
    /** Payments with no account, by bank (#801). */
    val missingByBank: Map<String, Int> = emptyMap(),
    /** (bankName, last4) of accounts that take their bank's messages that name none. */
    val numberlessAccounts: Set<Pair<String, String>> = emptySet(),
    /** The app's one profile choice, which narrows the list; null for every profile. */
    val selectedProfileId: Long? = null
) {
    /** How many of them an account shown here could be picked for. */
    val missingAccountCount: Int
        get() = if (missingByBank.isEmpty()) 0
        else MissingAccounts.banks(accounts.map { IgnoredAccountsStore.keyFor(it.bankName, it.accountLast4) } - hiddenAccounts)
            .sumOf { missingByBank[it] ?: 0 }
}

/** Cash, wallets and investments have no card or account number, so their identifier is optional. */
internal val AccountType.identifierIsOptional: Boolean
    get() = this == AccountType.CASH || this == AccountType.WALLET || this == AccountType.INVESTMENT

/**
 * A bank account can be overdrawn, and a card paid more than its bill owes less than nothing
 * (#1988), so their balance may be entered below zero; nothing else's can.
 */
internal val AccountType.canBeNegative: Boolean
    get() = this == AccountType.SAVINGS || this == AccountType.CURRENT || this == AccountType.CREDIT

/**
 * The identifier an account is saved under: what was typed, else "CASH" for cash and the
 * marker SMS-parsed wallets already use ([AccountBalanceEntity.WALLET_ACCOUNT_MARKER]) so
 * a manual wallet named like the parser's ("PhonePe Wallet") is the same account. An
 * investment (#1799) takes the marker too: it's known by its name alone.
 */
internal fun accountIdentifier(type: AccountType, typed: String): String = when {
    typed.isNotEmpty() -> typed
    type == AccountType.CASH -> "CASH"
    type == AccountType.WALLET || type == AccountType.INVESTMENT -> AccountBalanceEntity.WALLET_ACCOUNT_MARKER
    else -> typed
}

/**
 * The identifier to keep when the type changes from [old] to [new]. A default the form
 * filled in for [old] ("CASH" / "WALLET") is dropped, so the new type gets its own at save
 * and a wallet never keeps "CASH". One too long for a 4-digit type is dropped too: that
 * field refuses any edit that leaves more than 4 characters, so it could not be shortened.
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
        balance.toDoubleOrNull() != null &&
        // Switching to another type after typing a minus mustn't save it there.
        (type.canBeNegative || !balance.startsWith("-"))

/**
 * Whether a card's [balance] shows as credit: paid more than the bill, so the bank owes the
 * difference (#1988). Never while amounts are hidden, as the label alone would give it away.
 */
internal fun showsAsCredit(balance: BigDecimal): Boolean = balance.signum() < 0 && !AmountPrivacy.hidden

/** A card's limit: blank for none, else above zero. A limit of 0 would show as no credit left. */
internal fun isCreditLimitValid(limit: String): Boolean =
    limit.isBlank() || (limit.toBigDecimalOrNull()?.signum() ?: 0) > 0

data class AccountFormState(
    val bankName: String = "",
    val accountLast4: String = "",
    val balance: String = "",
    val creditLimit: String = "",
    val invested: String = "",
    val accountType: AccountType = AccountType.SAVINGS,
    val currency: String = "INR",
    val isValid: Boolean = false,
    val errorMessage: UiText? = null
) {
    /** [isValid], what was invested is a number when typed (left blank, it's the value, #1799), and a card's limit is valid. */
    val canSave: Boolean
        get() = isValid && (accountType != AccountType.INVESTMENT || invested.isBlank() || invested.toBigDecimalOrNull() != null) &&
            (accountType != AccountType.CREDIT || isCreditLimitValid(creditLimit))
}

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
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val cardBillsLoader: CardBillsLoader,
) : ViewModel() {
    private val bankAccountMerges = BankAccountMergeStore(context)
    private val accountOrderStore = AccountOrderStore(context)

    /** The user's account order (#1395); [uiState]'s accounts are sorted by it. */
    private val accountOrder = MutableStateFlow(accountOrderStore.keys())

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

    /** Today, moved on by [refreshDate]: the cards' bills depend on the date as well as their rows. */
    private val today = MutableStateFlow(LocalDate.now())

    /** User's base currency — the default for a new manual account. */
    private var baseCurrency: String = "INR"

    init {
        // Room flows: each collector re-emits after every write, so edits never reload them.
        viewModelScope.launch {
            accountBalanceRepository.getUnanchoredAccounts()
                .collect { keys -> _uiState.update { it.copy(unanchoredAccounts = keys) } }
        }
        viewModelScope.launch {
            combine(accountBalanceRepository.getAllLatestBalances(), accountOrder, AccountOrderStore::sorted)
                .collect { accounts ->
                    _uiState.update { it.copy(accounts = accounts, isLoading = false) }
                }
        }
        loadHiddenAccounts()
        loadNumberlessAccounts()
        viewModelScope.launch {
            userPreferencesRepository.selectedProfileId
                .collect { id -> _uiState.update { it.copy(selectedProfileId = id) } }
        }
        viewModelScope.launch {
            database.transactionDao().observeMissingAccountCounts().collect { counts ->
                _uiState.update { state -> state.copy(missingByBank = counts.associate { it.bankName to it.count }) }
            }
        }
        viewModelScope.launch {
            val creditCards = _uiState.map { state -> state.accounts.filter { it.isCreditCard } }
                .distinctUntilChanged()
            combine(creditCards, today, ::Pair)
                .flatMapLatest { (cards, day) -> cardBillsLoader.observe(cards, day) }
                .collect { statuses -> _uiState.update { it.copy(cardBills = statuses) } }
        }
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
        // Set from a payment's screen, which can be open on top of this one.
        loadNumberlessAccounts()
    }

    private fun loadNumberlessAccounts() {
        val chosen = bankAccountMerges.numberlessAccounts().mapTo(HashSet()) { (key, choice) -> key.substringBeforeLast('|') to BankAccountMergeStore.numberOf(choice) }
        _uiState.update { it.copy(numberlessAccounts = chosen) }
    }

    fun selectProfile(profileId: Long?) {
        viewModelScope.launch { userPreferencesRepository.updateSelectedProfileId(profileId) }
    }

    /** Messages that name no account stop going to this one; the user is asked again. */
    fun stopNumberless(bankName: String, accountLast4: String) {
        // Not in the coroutine: leaving the screen would cancel it.
        bankAccountMerges.forgetNumberless(bankName, accountLast4)
        viewModelScope.launch {
            // Waits for a message being saved, so none lands here once the account shows as stopped.
            BankAccountMergeStore.mutationMutex.withLock { loadNumberlessAccounts() }
        }
    }

    private fun loadHiddenAccounts() {
        _uiState.update { it.copy(hiddenAccounts = ignoredAccountsStore.keys()) }
    }

    fun updateBankName(name: String) {
        _formState.update {
            it.copy(
                bankName = name,
                errorMessage = null,
                isValid = validateForm(name, it.accountLast4, it.balance, it.accountType)
            )
        }
    }

    fun updateAccountLast4(last4: String) {
        val type = _formState.value.accountType
        // Cash and wallets take any identifier (or none); the rest are the last 4 digits
        if (type.identifierIsOptional || last4.length <= 4) {
            _formState.update {
                val id = accountIdentifier(type, last4)
                it.copy(
                    accountLast4 = id,
                    errorMessage = null,
                    isValid = validateForm(it.bankName, id, it.balance, it.accountType)
                )
            }
        }
    }

    fun updateBalance(balance: String) {
        // Only allow valid numeric input; a minus is checked in the form's validity.
        if (balance.isEmpty() || balance.matches(Regex("^-?\\d*\\.?\\d*$"))) {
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

    fun updateInvested(invested: String) {
        if (invested.isEmpty() || invested.matches(Regex("^\\d*\\.?\\d*$"))) {
            _formState.update { it.copy(invested = invested) }
        }
    }

    fun updateAccountType(type: AccountType) {
        _formState.update {
            val id = identifierAfterTypeChange(it.accountType, type, it.accountLast4)
            it.copy(
                accountType = type,
                accountLast4 = id,
                errorMessage = null,
                isValid = validateForm(it.bankName, id, it.balance, type)
            )
        }
    }

    private fun validateForm(bankName: String, last4: String, balance: String, accountType: AccountType = AccountType.SAVINGS): Boolean {
        return isAccountFormValid(bankName, last4, balance, accountType)
    }

    /** Calls [onSaved] once the account is written; a duplicate shows the form's error instead. */
    fun addAccount(onSaved: () -> Unit) {
        val state = _formState.value
        if (!state.canSave) return
        _formState.update { it.copy(errorMessage = null) }

        viewModelScope.launch {
            // Check for duplicates
            val identifier = accountIdentifier(state.accountType, state.accountLast4)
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
                currencyChosen = true,
                // In the profile being shown, or it would be missing from the list it was added to.
                profileId = _uiState.value.selectedProfileId ?: ProfileEntity.PERSONAL_ID,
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
                accountBalanceRepository.seedManualAccount(
                    template,
                    BigDecimal(state.balance),
                    invested = (state.invested.toBigDecimalOrNull() ?: BigDecimal(state.balance)).takeIf { template.isInvestment }
                )
            }

            // Clear form (keep the base currency as the next default)
            _formState.value = AccountFormState(currency = baseCurrency)
            onSaved()
        }
    }

    fun updateAccountBalance(bankName: String, accountLast4: String, newBalance: BigDecimal) {
        viewModelScope.launch {
            accountBalanceRepository.setCurrentBalance(bankName, accountLast4, newBalance)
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
                    // A blank or zero limit is no limit, not one the whole balance is over.
                    creditLimit = newLimit.takeIf { it.signum() > 0 },
                    timestamp = LocalDateTime.now(),
                    isCreditCard = true,
                    // Keep the resolved currency (see updateAccountBalance) so stamping
                    // MANUAL doesn't flip an SMS-tracked non-INR card to stored INR.
                    currency = CurrencyFormatter.resolveAccountCurrency(
                        sourceType = latestBalance?.sourceType,
                        storedCurrency = latestBalance?.currency ?: "INR",
                        bankName = bankName,
                        currencyChosen = latestBalance?.currencyChosen == true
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
        val key = IgnoredAccountsStore.keyFor(bankName, accountLast4)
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

    /**
     * Saves the order dragged in the reorder sheet: [keys] first, then every other
     * account (ignored ones) where it was. Keys of deleted accounts are dropped.
     */
    fun reorderAccounts(keys: List<String>) {
        val all = _uiState.value.accounts.map { IgnoredAccountsStore.keyFor(it.bankName, it.accountLast4) }
        val order = (keys + all).distinct()
        accountOrderStore.replaceAll(order)
        accountOrder.value = order
    }

    /** Only an account kept by hand can be an investment (#1799): an SMS move can't tell money put in from gains. */
    suspend fun canBeInvestment(account: AccountBalanceEntity): Boolean =
        account.isInvestment || accountBalanceRepository.isManualAccount(account.bankName, account.accountLast4)

    fun isAccountHidden(bankName: String, accountLast4: String): Boolean {
        val key = IgnoredAccountsStore.keyFor(bankName, accountLast4)
        return _uiState.value.hiddenAccounts.contains(key)
    }

    fun linkCardToAccount(cardId: Long, accountLast4: String) {
        viewModelScope.launch {
            try {
                android.util.Log.d("ManageAccountsViewModel", "Starting to link card $cardId to account $accountLast4")

                // Get card info first to know if there's a balance to copy
                val card = cardRepository.getCardById(cardId)
                val hasBalance = card?.lastBalance != null

                // Link the card to the account
                cardRepository.linkCardToAccount(cardId, accountLast4)

                // If card had a balance, copy it to the account
                if (card != null && hasBalance) {
                    try {
                        val insertedId = accountBalanceRepository.insertBalanceUpdate(
                            bankName = card.bankName,
                            accountLast4 = accountLast4,
                            balance = card.lastBalance!!,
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
            } catch (e: Exception) {
                android.util.Log.e("ManageAccountsViewModel", "Failed to delete card", e)
                _uiState.update {
                    it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_delete_card_failed, listOf("${e.message}")))
                }
            }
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
                // One transaction: if the account can't be made, the card stays as it
                // was rather than becoming a CREDIT card that no list shows.
                // Under the SMS lock: an SMS saved between the replay reading the card's
                // transactions and its own balance write would be counted twice. The card
                // is read under it too, so an SMS that updated it while Save waited is kept.
                val (existing, saved) = BankAccountMergeStore.mutationMutex.withLock {
                    val existing = cardRepository.getCardById(cardId) ?: return@withLock null
                    existing to database.withTransaction {
                        // A credit card is its own account. The card list drops it once it
                        // isn't DEBIT, so give it that account now rather than at its next SMS.
                        // Under the card's bank before this edit: its SMS are stored there,
                        // and the parser keeps sending new ones there after a rename.
                        // Only on the switch itself: a later save of a renamed card would
                        // look under the new name and open a second, empty account.
                        // When another account already holds that bank and last 4, the card
                        // stays as it was: switching it anyway would leave it in no list.
                        if (cardType == CardType.CREDIT && existing.cardType != CardType.CREDIT &&
                            !accountBalanceRepository.ensureCreditCardAccount(
                                bankName = existing.bankName,
                                cardLast4 = existing.cardLast4,
                                cardCreatedAt = existing.createdAt
                            )
                        ) {
                            return@withTransaction false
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
                        true
                    }
                } ?: run {
                    // The card was removed from another session between the
                    // dialog opening and Save. Surface it so the user isn't
                    // left wondering why nothing happened.
                    _uiState.update {
                        it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_card_missing))
                    }
                    return@launch
                }
                if (!saved) {
                    _uiState.update {
                        it.copy(
                            errorMessage = UiText.Res(
                                R.string.manage_accounts_msg_card_account_exists,
                                listOf(existing.cardLast4, existing.bankName)
                            )
                        )
                    }
                    return@launch
                }
                _uiState.update { it.copy(successMessage = UiText.Res(R.string.manage_accounts_msg_card_updated)) }
                delay(2000)
                _uiState.update { it.copy(successMessage = null) }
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
                // Before the unlink: a budget limited to this account keeps counting its cards' rows.
                database.moveScopedBudgets(bankName, accountLast4, to = null)

                // Unlink any cards linked to this account, not to another bank's with the same last 4
                val linkedCards = _uiState.value.linkedCards[accountLast4].orEmpty().filter { it.bankName == bankName }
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
                val key = IgnoredAccountsStore.keyFor(bankName, accountLast4)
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
                if (source.isCreditCard != target.isCreditCard || source.isLoan != target.isLoan ||
                    source.isInvestment || target.isInvestment
                ) {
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
                        database.moveScopedBudgets(
                            source.bankName, source.accountLast4, to = target.bankName to target.accountLast4, merged = true
                        )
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
                        accountBalanceRepository.deleteAccount(source.bankName, source.accountLast4)
                        // The card's bill and statement day carry over when the target has none.
                        accountBalanceRepository.keepAccountFields(source, target.bankName, target.accountLast4)
                        rows
                    }

                    bankAccountMerges.onMerge(source, target)
                    movedRows
                }

                // Clear any "hidden" preference for the now-gone source.
                val key = IgnoredAccountsStore.keyFor(source.bankName, source.accountLast4)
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
                delay(3000)
                _uiState.update { it.copy(successMessage = null) }
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = UiText.Res(R.string.manage_accounts_msg_merge_failed, listOf("${e.message}"))) }
            }
        }
    }

    /** Clears [shown] once its snackbar is done; a newer error stays to be shown. */
    fun clearErrorMessage(shown: UiText) {
        _uiState.update { if (it.errorMessage == shown) it.copy(errorMessage = null) else it }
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
                    val oldKey = IgnoredAccountsStore.keyFor(oldBankName, accountLast4)
                    val newKey = IgnoredAccountsStore.keyFor(newBankName, accountLast4)
                    val hidden = _uiState.value.hiddenAccounts.toMutableSet()
                    if (hidden.contains(oldKey)) {
                        hidden.remove(oldKey)
                        hidden.add(newKey)
                        ignoredAccountsStore.replaceAll(hidden)
                        _uiState.update { it.copy(hiddenAccounts = hidden) }
                    }
                    // The renamed account keeps its place in the user's order (#1395).
                    if (oldKey in accountOrder.value) {
                        // A key left behind by a deleted account of the new name would take the place instead.
                        val order = accountOrder.value.filter { it != newKey }.map { if (it == oldKey) newKey else it }
                        accountOrderStore.replaceAll(order)
                        accountOrder.value = order
                    }
                }

                // One write: a run cut short between the type and the figures, then retried, would
                // see an investment already and leave what was invested at the old balance (#1799).
                accountBalanceRepository.inTransaction {
                    // Type change (#792): re-tags every row of the account. It takes effect
                    // for totals and future balance math at once; past transactions and
                    // past balance figures are left as they are.
                    val beforeTypeChange = accountBalanceRepository.getLatestBalance(newBankName, accountLast4)
                    if (beforeTypeChange != null && beforeTypeChange.getAccountType() != newType) {
                        accountBalanceRepository.setAccountType(newBankName, accountLast4, newType)
                    }

                    // Get existing balance to preserve profileId and other properties
                    val latestBalance = accountBalanceRepository.getLatestBalance(newBankName, accountLast4)
                    val shownCurrency = CurrencyFormatter.resolveAccountCurrency(
                        sourceType = latestBalance?.sourceType,
                        storedCurrency = latestBalance?.currency ?: "INR",
                        bankName = newBankName,
                        currencyChosen = latestBalance?.currencyChosen == true
                    )
                    val resolvedCurrency = newCurrency ?: shownCurrency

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
                        // Just made an investment: no gain yet at the balance typed, not at the old one.
                        if (newType == AccountType.INVESTMENT && beforeTypeChange?.isInvestment == false) {
                            accountBalanceRepository.updateInvestment(newBankName, accountLast4, newBalance, newBalance)
                        }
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
                    // The form starts at the currency shown; a different one is the user's pick.
                    if (resolvedCurrency != shownCurrency) {
                        accountBalanceRepository.setCurrencyChosen(newBankName, accountLast4, resolvedCurrency)
                    }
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
        // A stored limit of 0 or less is no limit (#1854): saving it blank changes nothing.
        return same(this.balance, balance) && same(this.creditLimit?.takeIf { it.signum() > 0 }, creditLimit) && this.currency == currency
    }
}
