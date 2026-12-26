package com.pennywiseai.tracker.presentation.loans

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pennywiseai.tracker.data.currency.CurrencyConversionService
import com.pennywiseai.tracker.data.database.entity.LoanDirection
import com.pennywiseai.tracker.data.database.entity.LoanEntity
import com.pennywiseai.tracker.data.database.entity.LoanStatus
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.repository.LoanRepository
import com.pennywiseai.tracker.utils.Money
import com.pennywiseai.tracker.utils.sumConvertedByCurrency
import com.pennywiseai.tracker.widget.WidgetRefresher
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.math.BigDecimal
import javax.inject.Inject

data class LoansUiState(
    /** All loans grouped by person — what the list renders. */
    val people: List<LoanPerson> = emptyList(),
    val totalLentRemaining: Map<String, Money> = emptyMap(),
    val totalBorrowedRemaining: Map<String, Money> = emptyMap(),
    val summaryCurrency: String = "INR",
    val isLoading: Boolean = true,
    val showSettledLoans: Boolean = false
)

@HiltViewModel
class LoansViewModel @Inject constructor(
    private val loanRepository: LoanRepository,
    private val userPreferencesRepository: CurrencyPreferences,
    private val currencyConversionService: CurrencyConversionService,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(LoansUiState())
    val uiState: StateFlow<LoansUiState> = _uiState.asStateFlow()

    init {
        // Corrects active loans whose stored remainder predates #876.
        viewModelScope.launch { loanRepository.refreshActiveLoans() }
        loadLoans()
    }

    private fun loadLoans() {
        viewModelScope.launch {
            combine(
                loanRepository.getAllLoans(),
                userPreferencesRepository.unifiedCurrencyMode,
                userPreferencesRepository.displayCurrency,
                userPreferencesRepository.baseCurrency
            ) { all, isUnified, displayCurrency, baseCurrency ->
                val active = all.filter { it.status == LoanStatus.ACTIVE }
                val summaryCurrency = if (isUnified) displayCurrency else baseCurrency

                val loanCurrencies = active.map { it.currency }.distinct()
                if (isUnified && loanCurrencies.size > 1) {
                    currencyConversionService.refreshExchangeRatesForAccount((loanCurrencies + summaryCurrency).distinct())
                }

                // Native mode has no currency switcher here, so every currency shows its own figure.
                val (lent, borrowed) = loanTotals(active, summaryCurrency.takeIf { isUnified }) { amount, from, to ->
                    currencyConversionService.convertAmountOrNull(amount = amount, fromCurrency = from, toCurrency = to)
                }

                _uiState.value = LoansUiState(
                    people = groupLoansByPerson(all),
                    totalLentRemaining = lent,
                    totalBorrowedRemaining = borrowed,
                    summaryCurrency = summaryCurrency,
                    isLoading = false,
                    showSettledLoans = _uiState.value.showSettledLoans
                )
            }.collect()
        }
    }

    /** Settles every open loan with [person]; unpaid balances are forgiven, as with a single loan. */
    fun settleUp(person: LoanPerson) {
        viewModelScope.launch {
            loanRepository.settleLoans(person.activeLoans.map { it.id })
            // Forgiven balances count as spent, so the widgets' totals move (#938).
            WidgetRefresher.refreshTransactionWidgets(context)
        }
    }

    fun toggleShowSettled() {
        _uiState.value = _uiState.value.copy(showSettledLoans = !_uiState.value.showSettledLoans)
    }
}

/**
 * What [loans] still owe, as (owed to you, you owe), each per currency. With
 * [targetCurrency] every loan converts into it; one with no rate keeps its own currency.
 */
inline fun loanTotals(
    loans: List<LoanEntity>,
    targetCurrency: String?,
    convert: (amount: BigDecimal, from: String, to: String) -> BigDecimal?
): Pair<Map<String, Money>, Map<String, Money>> {
    val (lent, borrowed) = loans.partition { it.direction == LoanDirection.LENT }
    return lent.sumConvertedByCurrency(targetCurrency, { it.currency }, { it.remainingAmount }, convert) to
        borrowed.sumConvertedByCurrency(targetCurrency, { it.currency }, { it.remainingAmount }, convert)
}
