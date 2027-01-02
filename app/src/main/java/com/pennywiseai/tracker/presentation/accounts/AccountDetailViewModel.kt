package com.pennywiseai.tracker.presentation.accounts

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.CardRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.spending.CardBillStatus
import com.pennywiseai.tracker.domain.spending.CardBills
import com.pennywiseai.tracker.domain.spending.CardBillsLoader
import com.pennywiseai.tracker.ui.components.BalancePoint
import com.pennywiseai.tracker.utils.CurrencyFormatter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import javax.inject.Inject

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AccountDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val transactionRepository: TransactionRepository,
    private val accountBalanceRepository: AccountBalanceRepository,
    private val cardRepository: CardRepository,
    private val currencyConversionService: CurrencyConversionService,
    private val userPreferencesRepository: CurrencyPreferences,
    private val cardBillsLoader: CardBillsLoader,
    private val subscriptionRepository: SubscriptionRepository,
) : ViewModel() {

    private val bankName: String = savedStateHandle.get<String>("bankName") ?: ""
    private val accountLast4: String = savedStateHandle.get<String>("accountLast4") ?: ""

    private val _uiState = MutableStateFlow(AccountDetailUiState())
    val uiState: StateFlow<AccountDetailUiState> = _uiState.asStateFlow()

    private val _today = MutableStateFlow(LocalDate.now())

    /** Today, moved on by [refreshDate]: a card's bill and a loan's EMI depend on the date as well as their rows. */
    val today: StateFlow<LocalDate> = _today.asStateFlow()

    private val _selectedDateRange = MutableStateFlow(DateRange.LAST_30_DAYS)
    val selectedDateRange: StateFlow<DateRange> = _selectedDateRange.asStateFlow()

    /** Split counts by transaction id, so a row's badge can say it's split rather than unsorted. */
    val splitCounts: StateFlow<Map<Long, Int>> = flow { emitAll(transactionRepository.observeSplitCounts()) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    init {
        loadAccountData()
        observeTransactions()
        observeBalanceHistory()
        observeBalanceChartData()
        observeCardBill()
        observeLoanEmi()
    }

    /** A credit card's bill, as Safe to spend sees it; null for any other account. */
    private fun observeCardBill() {
        viewModelScope.launch {
            combine(accountBalanceRepository.getLatestBalanceFlow(bankName, accountLast4), today, ::Pair)
                .flatMapLatest { (card, day) ->
                    if (card?.isCreditCard != true) flowOf(null)
                    else cardBillsLoader.observe(listOf(card), day).map { it.single() }
                }
                .collect { status -> _uiState.update { it.copy(cardBill = status) } }
        }
    }

    /** A loan's EMIs and the bills that could be one; null for any other account. */
    private fun observeLoanEmi() {
        viewModelScope.launch {
            combine(
                accountBalanceRepository.getLatestBalanceFlow(bankName, accountLast4),
                subscriptionRepository.getAllSubscriptions()
            ) { account, bills ->
                if (account?.isLoan == true) LoanEmi.of(bills, IgnoredAccountsStore.keyFor(bankName, accountLast4)) else null
            }.collect { emi -> _uiState.update { it.copy(loanEmi = emi) } }
        }
    }

    /** Links the bill [id] to this loan as its EMI; null unlinks it. */
    fun linkEmi(id: Long?) {
        viewModelScope.launch {
            subscriptionRepository.linkToLoan(IgnoredAccountsStore.keyFor(bankName, accountLast4), id)
        }
    }

    /**
     * Saves the card's due day and last statement amount; nulls clear them. The
     * amount is dated now, so it counts as the latest statement's, unless it's the
     * current bill unchanged, or left blank on a paid or older bill: then the
     * entered bill stays as it was ([CardBills.toSave]).
     */
    fun setCardBill(dueDay: Int?, amount: BigDecimal?) {
        val (billAmount, asOf) = CardBills.toSave(_uiState.value.cardBill, dueDay, amount, LocalDateTime.now())
        writeCardBill(dueDay, billAmount, asOf)
    }

    /** Clears the card's due day and bill, whatever state the bill is in. */
    fun clearCardBill() = writeCardBill(null, null, null)

    /** Called when the screen resumes: a statement may have closed since. */
    fun refreshDate() {
        _today.value = LocalDate.now()
    }

    /** "Update value" on an investment account; see [AccountBalanceRepository.updateInvestment]. */
    fun updateInvestment(value: BigDecimal, invested: BigDecimal?) {
        viewModelScope.launch {
            accountBalanceRepository.updateInvestment(bankName, accountLast4, value, invested)
        }
    }

    private fun writeCardBill(dueDay: Int?, amount: BigDecimal?, asOf: LocalDateTime?) {
        viewModelScope.launch {
            accountBalanceRepository.setCardBill(bankName, accountLast4, dueDay, amount, asOf)
        }
    }

    private fun loadAccountData() {
        _uiState.update { it.copy(
            bankName = bankName,
            accountLast4 = accountLast4,
            isLoading = true
        ) }
    }

    /** The account's rows and its linked cards' own, as the Transactions list's account filter shows them. */
    private fun accountTransactions(): Flow<List<TransactionEntity>> = combine(
        cardRepository.getAllCards(),
        accountBalanceRepository.getAllLatestBalances(),
        IgnoredAccountsStore.Companion::linkedCardAccounts,
    ).map { cardAccounts ->
        val key = IgnoredAccountsStore.keyFor(bankName, accountLast4)
        cardAccounts.filterValues { it == key }.keys.map { it.substringAfterLast('_') }.toSet()
    }.distinctUntilChanged().flatMapLatest { cards ->
        val own = transactionRepository.getTransactionsByAccount(bankName, accountLast4)
        cards.fold(own) { rows, card ->
            rows.combine(transactionRepository.getTransactionsByAccount(bankName, card)) { all, cardRows ->
                // The card's query also returns the bank's rows with no account, already in the
                // list, and other banks' transfers naming the card's digits.
                (all + cardRows.filter { it.bankName == bankName && it.accountNumber == card }).distinctBy { it.id }.sortedByDescending { it.dateTime }
            }
        }
    }

    private fun observeTransactions() {
        viewModelScope.launch {
            combine(
                selectedDateRange,
                accountTransactions(),
                userPreferencesRepository.unifiedCurrencyMode,
                userPreferencesRepository.displayCurrency,
                // Include the balance flow so editing the account's currency (which writes
                // a new balance row, not a transaction) re-emits and updates the displayed
                // currency live, even while this screen is already open.
                accountBalanceRepository.getLatestBalanceFlow(bankName, accountLast4)
            ) { dateRange, allTransactions, isUnified, displayCurrency, latestBalance ->
                val (startDate, endDate) = getDateRangeValues(dateRange)

                val filteredTransactions = if (dateRange == DateRange.ALL_TIME) {
                    allTransactions
                } else {
                    allTransactions.filter { transaction ->
                        transaction.dateTime.isAfter(startDate) &&
                            transaction.dateTime.isBefore(endDate)
                    }
                }

                // Use display currency when unified, otherwise account's primary currency
                val targetCurrency = if (isUnified) displayCurrency else primaryCurrencyForAccount(latestBalance)
                val hasMultipleCurrencies = filteredTransactions
                    .map { it.currency }
                    .distinct()
                    .size > 1

                // Refresh exchange rates if we have multiple currencies
                if (hasMultipleCurrencies || isUnified) {
                    val accountCurrencies = filteredTransactions.map { it.currency }.distinct()
                    currencyConversionService.refreshExchangeRatesForAccount(accountCurrencies)
                }

                // Calculate total income and expenses with currency conversion
                var totalIncome = BigDecimal.ZERO
                var totalExpenses = BigDecimal.ZERO

                filteredTransactions.forEach { transaction ->
                    val convertedAmount = if (transaction.currency != targetCurrency) {
                        // Skip unconvertible rather than counting face value (#670).
                        currencyConversionService.convertAmountOrNull(
                            amount = transaction.amount,
                            fromCurrency = transaction.currency,
                            toCurrency = targetCurrency
                        ) ?: return@forEach
                    } else {
                        transaction.amount
                    }

                    when (transaction.transactionType) {
                        com.pennywiseai.tracker.data.database.entity.TransactionType.INCOME -> totalIncome += convertedAmount
                        com.pennywiseai.tracker.data.database.entity.TransactionType.EXPENSE -> totalExpenses += convertedAmount
                        else -> { /* TRANSFER, INVESTMENT, CREDIT are not counted as expenses */ }
                    }
                }

                // Compute billed/unbilled outstanding for credit cards with a statement day
                val billedUnbilled = latestBalance?.let { card ->
                    card.statementDay?.let { day ->
                        billedUnbilled(allTransactions, day, card.balance, primaryCurrencyForAccount(card), LocalDate.now())
                    }
                }

                _uiState.update { state ->
                    state.copy(
                        transactions = filteredTransactions,
                        totalIncome = totalIncome,
                        totalExpenses = totalExpenses,
                        netBalance = totalIncome - totalExpenses,
                        primaryCurrency = targetCurrency,
                        hasMultipleCurrencies = hasMultipleCurrencies,
                        isLoading = false,
                        billedOutstanding = billedUnbilled?.first,
                        unbilledOutstanding = billedUnbilled?.second
                    )
                }
            }.collect()
        }
    }

    private fun observeBalanceHistory() {
        viewModelScope.launch {
            accountBalanceRepository.getLatestBalanceFlow(bankName, accountLast4)
                .collect { latestBalance ->
                    // Every move of the account rewrites its balance row, so this stays in step.
                    val invested = latestBalance?.let { accountBalanceRepository.investedIn(it) }
                    _uiState.update { state ->
                        state.copy(currentBalance = latestBalance, invested = invested)
                    }
                }
        }
    }

    private fun observeBalanceChartData() {
        // Currency evidence must stay available even when its timestamp is off the plot.
        val history = accountBalanceRepository.getBalanceHistory(
            bankName,
            accountLast4,
            LocalDateTime.of(1, 1, 1, 0, 0),
            LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_999)
        )
        viewModelScope.launch {
            history.map { rows -> balanceChartPoints(rows, rows.firstOrNull(), bankName) }
                .combine(selectedDateRange) { points, dateRange ->
                    val (_, endDate) = getDateRangeValues(dateRange)
                    val chartStartDate = when (dateRange) {
                        DateRange.LAST_7_DAYS -> endDate.minusDays(14)
                        DateRange.LAST_30_DAYS -> endDate.minusMonths(2)
                        DateRange.LAST_3_MONTHS -> endDate.minusMonths(4)
                        DateRange.LAST_6_MONTHS -> endDate.minusMonths(8)
                        DateRange.LAST_YEAR -> endDate.minusMonths(15)
                        DateRange.ALL_TIME -> LocalDateTime.of(2000, 1, 1, 0, 0)
                    }
                    dateRange to points.filter { it.timestamp in chartStartDate..endDate }
                }.flowOn(Dispatchers.Default).collect { (dateRange, chartData) ->
                    _uiState.update { it.copy(balanceChartData = chartData, balanceChartRange = dateRange) }
                }
        }
    }

    fun selectDateRange(dateRange: DateRange) {
        _selectedDateRange.value = dateRange
    }

    private fun getDateRangeValues(dateRange: DateRange): Pair<LocalDateTime, LocalDateTime> {
        val endDate = LocalDateTime.now()
        val startDate = when (dateRange) {
            DateRange.LAST_7_DAYS -> endDate.minusDays(7)
            DateRange.LAST_30_DAYS -> endDate.minusDays(30)
            DateRange.LAST_3_MONTHS -> endDate.minusMonths(3)
            DateRange.LAST_6_MONTHS -> endDate.minusMonths(6)
            DateRange.LAST_YEAR -> endDate.minusYears(1)
            DateRange.ALL_TIME -> LocalDateTime.of(2000, 1, 1, 0, 0)
        }
        return startDate to endDate
    }

    // Derives the account's display currency from its latest balance row. Pure function
    // of the flowed balance so the caller stays reactive to currency edits.
    private fun primaryCurrencyForAccount(latestBalance: AccountBalanceEntity?): String {
        return CurrencyFormatter.resolveAccountCurrency(
            sourceType = latestBalance?.sourceType,
            storedCurrency = latestBalance?.currency ?: "INR",
            bankName = bankName,
            currencyChosen = latestBalance?.currencyChosen == true
        )
    }
}

/**
 * Resolve the currency from the full account history before filtering to the chart window.
 * A manual edit can set a currency outside the parser's markets, and subsequent balance
 * writers carry it forward. A stored currency outside those markets needs a matching edit
 * or unambiguous account evidence.
 */
internal fun balanceChartPoints(
    history: List<AccountBalanceEntity>,
    latest: AccountBalanceEntity?,
    bankName: String
): List<BalancePoint> {
    if (latest == null) return emptyList()
    val parser = BankParserFactory.getParserByName(bankName)
    val bankCurrencies = parser?.getAccountCurrencies().orEmpty()
    val chartHistory = history.filter { it.timestamp <= latest.timestamp }
    val evidence = chartHistory + latest
    val manualRows = evidence.filter { it.sourceType == "MANUAL" }.sortedBy { it.timestamp }

    fun anchorOf(row: AccountBalanceEntity): AccountBalanceEntity? {
        val index = manualRows.binarySearchBy(row.timestamp) { it.timestamp }
        return manualRows.getOrNull(if (index < 0) -index - 2 else index)
    }

    fun statedCurrency(row: AccountBalanceEntity): String? = row.currency.takeIf { currency ->
        parser == null || row.currencyChosen || currency in bankCurrencies || anchorOf(row)?.currency == currency
    }

    // An edit supplies evidence for later snapshots. It cannot relabel earlier balances.
    val currenciesByAnchor = evidence.groupBy { anchorOf(it)?.timestamp }
        .mapValues { (_, rows) -> rows.mapNotNull(::statedCurrency).toSet() }

    fun currencyOf(row: AccountBalanceEntity): String? {
        statedCurrency(row)?.let { return it }
        val stated = currenciesByAnchor[anchorOf(row)?.timestamp].orEmpty()
        return stated.singleOrNull() ?: bankCurrencies.singleOrNull()?.takeIf { stated.isEmpty() }
    }

    val accountCurrency = currencyOf(latest) ?: return emptyList()
    return chartHistory.filter { currencyOf(it) == accountCurrency }.map { row ->
        BalancePoint(timestamp = row.timestamp, balance = row.balance, currency = accountCurrency)
    }
}

/**
 * Splits a card's [outstanding] into (billed, unbilled) for a statement closing on
 * [statementDay]. Unbilled is what was charged in [currency] since the last close;
 * payments clear the oldest debt first, so it only drops once nothing billed is left
 * (capped at [outstanding]). Billed is the rest, so the two always add up to it.
 * Charges in another currency are left out, as they are of the outstanding (#888).
 */
internal fun billedUnbilled(
    transactions: List<TransactionEntity>,
    statementDay: Int,
    outstanding: BigDecimal,
    currency: String,
    today: LocalDate
): Pair<BigDecimal, BigDecimal> {
    val day = statementDay.coerceIn(1, 28)
    val lastClose = if (today.dayOfMonth > day) today.withDayOfMonth(day) else today.minusMonths(1).withDayOfMonth(day)
    val owed = outstanding.max(BigDecimal.ZERO)
    val charged = transactions
        .filter {
            it.transactionType == com.pennywiseai.tracker.data.database.entity.TransactionType.CREDIT &&
                it.currency == currency && it.dateTime.toLocalDate().isAfter(lastClose)
        }
        .fold(BigDecimal.ZERO) { acc, tx -> acc + tx.amount }
    val unbilled = charged.min(owed)
    return (owed - unbilled) to unbilled
}

/** A loan's "EMI" row: the bills [linked] to it, and the ones it [canLink], instalment plans first. */
data class LoanEmi(val linked: List<SubscriptionEntity>, val canLink: List<SubscriptionEntity>) {
    companion object {
        fun of(bills: List<SubscriptionEntity>, loanAccount: String): LoanEmi {
            val shown = bills.filter { it.direction == SubscriptionDirection.EXPENSE && it.state != SubscriptionState.HIDDEN }
            return LoanEmi(
                // Two only after their loans were merged or a backup was. A plan paid in full stays, as
                // "12 of 12 paid"; one ended early goes, as nothing more is due on it.
                linked = shown.filter {
                    it.loanAccount == loanAccount &&
                        (it.state == SubscriptionState.ACTIVE || it.totalPayments?.let { total -> it.paymentsMade >= total } == true)
                },
                canLink = shown.filter { it.state == SubscriptionState.ACTIVE }.sortedBy { it.totalPayments == null }
            )
        }
    }
}

data class AccountDetailUiState(
    val bankName: String = "",
    val accountLast4: String = "",
    val currentBalance: AccountBalanceEntity? = null,
    val balanceChartData: List<BalancePoint> = emptyList(),
    val balanceChartRange: DateRange? = null,
    val transactions: List<TransactionEntity> = emptyList(),
    val totalIncome: BigDecimal = BigDecimal.ZERO,
    val totalExpenses: BigDecimal = BigDecimal.ZERO,
    val netBalance: BigDecimal = BigDecimal.ZERO,
    val primaryCurrency: String = "INR",
    val hasMultipleCurrencies: Boolean = false,
    val isLoading: Boolean = true,
    val billedOutstanding: BigDecimal? = null,
    val unbilledOutstanding: BigDecimal? = null,
    val cardBill: CardBillStatus? = null,
    val loanEmi: LoanEmi? = null,
    /** What was put into an investment account; null for any other, or when not known. */
    val invested: BigDecimal? = null,
) {
    /**
     * The account's own currency, for its balance figures. [primaryCurrency] is the display
     * currency in unified mode, which only the converted income/expense totals are in.
     */
    val accountCurrency: String
        get() = CurrencyFormatter.resolveAccountCurrency(
            currentBalance?.sourceType, currentBalance?.currency ?: "INR", bankName, currentBalance?.currencyChosen == true
        )
}

enum class DateRange(@StringRes val labelRes: Int) {
    LAST_7_DAYS(R.string.account_detail_range_last_7_days),
    LAST_30_DAYS(R.string.account_detail_range_last_30_days),
    LAST_3_MONTHS(R.string.account_detail_range_last_3_months),
    LAST_6_MONTHS(R.string.account_detail_range_last_6_months),
    LAST_YEAR(R.string.account_detail_range_last_year),
    ALL_TIME(R.string.account_detail_range_all_time)
}
