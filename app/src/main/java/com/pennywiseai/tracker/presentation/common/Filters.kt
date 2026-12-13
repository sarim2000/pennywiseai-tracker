package com.pennywiseai.tracker.presentation.common

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.utils.DateRangeUtils
import java.time.LocalDate
import java.time.YearMonth

enum class TimePeriod(@StringRes val labelRes: Int) {
    THIS_MONTH(R.string.filter_period_this_month),
    LAST_MONTH(R.string.filter_period_last_month),
    CURRENT_FY(R.string.filter_period_current_fy),
    LAST_FY(R.string.filter_period_last_fy),
    ALL(R.string.filter_period_all_time),
    CUSTOM(R.string.filter_period_custom_range);

    /**
     * True for the two "month" periods, which resolve against the user's budget
     * cycle rather than the calendar month. See [getCycleAwareDateRange].
     */
    val followsBudgetCycle: Boolean
        get() = this == THIS_MONTH || this == LAST_MONTH
}

enum class TransactionTypeFilter(@StringRes val labelRes: Int) {
    ALL(R.string.filter_type_all),
    INCOME(R.string.filter_type_income),
    EXPENSE(R.string.filter_type_expense),
    CREDIT(R.string.filter_type_credit),
    /** Expense + credit-card spend together (#898). Analytics-only, see [inTransactionsList]. */
    SPENDING(R.string.filter_type_spending),
    TRANSFER(R.string.filter_type_transfer),
    INVESTMENT(R.string.filter_type_investment);

    /** The transaction types this filter shows; null means every type. */
    val transactionTypes: Set<TransactionType>?
        get() = when (this) {
            ALL -> null
            INCOME -> setOf(TransactionType.INCOME)
            EXPENSE -> setOf(TransactionType.EXPENSE)
            CREDIT -> setOf(TransactionType.CREDIT)
            SPENDING -> setOf(TransactionType.EXPENSE, TransactionType.CREDIT)
            TRANSFER -> setOf(TransactionType.TRANSFER)
            INVESTMENT -> setOf(TransactionType.INVESTMENT)
        }

    /** Spend views that net refunds (INCOME + DEDUCT_SPENT) off their totals (#629). */
    val netsRefunds: Boolean
        get() = this == EXPENSE || this == SPENDING

    /**
     * Offered in the Transactions screen's type menu. SPENDING is an Analytics
     * view (#898); the list already shows expense and credit totals side by side.
     */
    val inTransactionsList: Boolean
        get() = this != SPENDING
}

/**
 * Checks whether [category] belongs to / is valid for [type].
 * Categories marked isInvestment belong to INVESTMENT.
 * Categories marked isIncome belong to INCOME.
 * Categories not marked income or investment belong to EXPENSE, CREDIT, SPENDING.
 * "Others" or ALL allows all categories.
 */
fun isCategoryCompatibleWithType(category: CategoryEntity, type: TransactionTypeFilter): Boolean =
    when (type) {
        TransactionTypeFilter.ALL -> true
        TransactionTypeFilter.EXPENSE, TransactionTypeFilter.CREDIT, TransactionTypeFilter.SPENDING ->
            !category.isIncome && !category.isInvestment
        TransactionTypeFilter.INCOME -> category.isIncome && !category.isInvestment
        TransactionTypeFilter.INVESTMENT -> category.isInvestment
        TransactionTypeFilter.TRANSFER -> true
    }

fun isCategoryNameCompatibleWithType(
    categoryName: String,
    categoryMap: Map<String, CategoryEntity>,
    type: TransactionTypeFilter
): Boolean {
    if (type == TransactionTypeFilter.ALL || categoryName.equals("Others", ignoreCase = true) || categoryName.isBlank()) return true
    val entity = categoryMap[categoryName] ?: return true
    return isCategoryCompatibleWithType(entity, type)
}

fun TransactionType.toFilter(): TransactionTypeFilter = when (this) {
    TransactionType.INCOME -> TransactionTypeFilter.INCOME
    TransactionType.EXPENSE -> TransactionTypeFilter.EXPENSE
    TransactionType.CREDIT -> TransactionTypeFilter.CREDIT
    TransactionType.TRANSFER -> TransactionTypeFilter.TRANSFER
    TransactionType.INVESTMENT -> TransactionTypeFilter.INVESTMENT
}

fun isCategoryNameCompatibleWithType(
    categoryName: String,
    categoryMap: Map<String, CategoryEntity>,
    type: TransactionType
): Boolean = isCategoryNameCompatibleWithType(categoryName, categoryMap, type.toFilter())

val TimePeriod.label: String
    @Composable @ReadOnlyComposable get() = stringResource(labelRes)

val TransactionTypeFilter.label: String
    @Composable @ReadOnlyComposable get() = stringResource(labelRes)

fun getDateRangeForPeriod(period: TimePeriod): Pair<LocalDate, LocalDate>? {
    val today = LocalDate.now()
    return when (period) {
        TimePeriod.THIS_MONTH -> {
            val start = YearMonth.now().atDay(1)
            start to today
        }
        TimePeriod.LAST_MONTH -> {
            val lastMonth = YearMonth.now().minusMonths(1)
            val start = lastMonth.atDay(1)
            val end = lastMonth.atEndOfMonth()
            start to end
        }
        TimePeriod.CURRENT_FY -> {
            // Indian Financial Year: April 1 to March 31
            val currentYear = today.year
            val currentMonth = today.monthValue
            val fyStart = if (currentMonth >= 4) {
                LocalDate.of(currentYear, 4, 1)  // Apr 1 of current year
            } else {
                LocalDate.of(currentYear - 1, 4, 1)  // Apr 1 of previous year
            }
            fyStart to today
        }
        TimePeriod.LAST_FY -> {
            // Last Financial Year: April 1 of previous FY to March 31 of current FY start
            val currentYear = today.year
            val currentMonth = today.monthValue
            val lastFyStartYear = if (currentMonth >= 4) {
                currentYear - 1
            } else {
                currentYear - 2
            }
            val fyStart = LocalDate.of(lastFyStartYear, 4, 1)
            val fyEnd = LocalDate.of(lastFyStartYear + 1, 3, 31)
            fyStart to fyEnd
        }
        TimePeriod.ALL -> {
            // Use a reasonable date range for "All Time" - 10 years back to today
            val start = today.minusYears(10)
            start to today
        }
        TimePeriod.CUSTOM -> {
            // Custom range is handled separately in ViewModel
            null
        }
    }
}

/**
 * The date range for [period], honouring the user's configured budget cycle
 * start day (e.g. 25th → 24th) for the two "month" periods.
 *
 * "This Month" already followed the cycle everywhere; "Last Month" did not, so
 * with any start day other than the 1st the two windows neither met nor
 * overlapped and the days in between were unreachable from either chip (#740).
 * Resolving both from [BudgetCycle] keeps them tiled: "Last Month" always ends
 * the day before "This Month" starts.
 *
 * With the default start day of 1 this is identical to the calendar months
 * [getDateRangeForPeriod] returns.
 */
fun getCycleAwareDateRange(
    period: TimePeriod,
    cycleStartDay: Int,
    today: LocalDate = LocalDate.now()
): Pair<LocalDate, LocalDate>? = when (period) {
    TimePeriod.THIS_MONTH -> BudgetCycle.currentCycle(today, cycleStartDay)
    TimePeriod.LAST_MONTH -> BudgetCycle.previousCycle(
        BudgetCycle.currentCycle(today, cycleStartDay),
        cycleStartDay
    )
    else -> getDateRangeForPeriod(period)
}

/**
 * Chip text for a period. A cycle-following period on a non-calendar cycle
 * shows its resolved dates ("Sep 11 - Oct 10") — a bare "This Month" made
 * the chart look truncated at the cycle boundary (#686). Otherwise [label],
 * the period's translated name.
 */
fun TimePeriod.chipLabel(
    cycleStartDay: Int,
    customRangeLabel: String?,
    label: String,
    today: LocalDate = LocalDate.now()
): String = when {
    this == TimePeriod.CUSTOM && customRangeLabel != null -> customRangeLabel
    followsBudgetCycle && cycleStartDay != 1 ->
        DateRangeUtils.formatDateRange(getCycleAwareDateRange(this, cycleStartDay, today)) ?: label
    else -> label
}

/**
 * Filters transactions by the selected profile.
 *
 * A transaction's effective profile is:
 *   - [TransactionEntity.profileId] if explicitly set
 *   - otherwise inherited from the account it belongs to (looked up via [profileAccountKeys])
 *
 * @param selectedProfileId null means "All profiles" (no filtering)
 * @param profileAccountKeys map of profileId → set of "bankName_accountLast4" keys
 */
fun filterTransactionsByProfile(
    transactions: List<TransactionEntity>,
    selectedProfileId: Long?,
    profileAccountKeys: Map<Long, Set<String>>
): List<TransactionEntity> {
    if (selectedProfileId == null) return transactions
    return transactions.filter { tx ->
        // Explicit override > account inheritance > default Personal
        val effectiveProfileId = tx.profileId ?: run {
            if (tx.bankName != null && tx.accountNumber != null) {
                val key = "${tx.bankName}_${tx.accountNumber}"
                profileAccountKeys.entries.firstOrNull { (_, keys) -> keys.contains(key) }?.key
            } else null
        } ?: ProfileEntity.PERSONAL_ID
        effectiveProfileId == selectedProfileId
    }
}

/**
 * Builds a map of profileId → set of "bankName_accountLast4" keys from account balances.
 */
fun buildProfileAccountKeys(accounts: List<AccountBalanceEntity>): Map<Long, Set<String>> {
    return accounts.groupBy { it.profileId }
        .mapValues { (_, accs) -> accs.map { "${it.bankName}_${it.accountLast4}" }.toSet() }
}

/**
 * Filters transactions by the selected account.
 *
 * An account is identified by the key `"${bankName}_${accountNumber}"`. A
 * transaction's `accountNumber` holds the same last-4 digits as an account's
 * `accountLast4`, so this key matches [AccountOption.key] from [accountOptions].
 *
 * @param accountKey null/blank means "All accounts" (no filtering)
 */
fun filterTransactionsByAccount(
    transactions: List<TransactionEntity>,
    accountKey: String?
): List<TransactionEntity> {
    if (accountKey.isNullOrBlank()) return transactions
    return transactions.filter { tx ->
        "${tx.bankName}_${tx.accountNumber}" == accountKey
    }
}

/**
 * A pickable account option for the account filter dropdown.
 *
 * @param key the account key `"${bankName}_${accountLast4}"`
 * @param label the display label (alias if set, else "$bankName ••$accountLast4")
 */
data class AccountOption(
    val key: String,
    val label: String
)

/**
 * Builds the list of [AccountOption]s for the account picker from account balances.
 *
 * The label is [AccountBalanceEntity.displayLabel] — the user-set alias when
 * one exists, otherwise "$bankName ••$accountLast4". Deduped by key.
 */
fun accountOptions(accounts: List<AccountBalanceEntity>): List<AccountOption> {
    return accounts
        .map { account ->
            val key = "${account.bankName}_${account.accountLast4}"
            AccountOption(key = key, label = account.displayLabel)
        }
        .distinctBy { it.key }
        .sortedBy { it.label.lowercase() }
}

/**
 * Filters account balances by profile.
 *
 * @param selectedProfileId null means "All profiles" (no filtering)
 */
fun filterAccountsByProfile(
    accounts: List<AccountBalanceEntity>,
    hiddenAccounts: Set<String>,
    selectedProfileId: Long?
): List<AccountBalanceEntity> {
    return accounts.filter { account ->
        val key = "${account.bankName}_${account.accountLast4}"
        !hiddenAccounts.contains(key) &&
            (selectedProfileId == null || account.profileId == selectedProfileId)
    }
}
