package com.pennywiseai.tracker.presentation.common

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.ledger.MissingAccounts
import com.pennywiseai.tracker.data.ledger.TransferRows
import com.pennywiseai.tracker.domain.model.BudgetCycle
import com.pennywiseai.tracker.domain.model.filterTrackedByProfile
import com.pennywiseai.tracker.domain.model.isTracked
import com.pennywiseai.tracker.utils.DateRangeUtils
import java.time.LocalDate
import java.time.YearMonth

enum class TimePeriod(@StringRes val labelRes: Int) {
    THIS_MONTH(R.string.filter_period_this_month),
    LAST_MONTH(R.string.filter_period_last_month),
    CURRENT_FY(R.string.filter_period_current_fy),
    ALL(R.string.filter_period_all_time),
    CUSTOM(R.string.filter_period_custom_range);

    /**
     * True for the two "month" periods, which resolve against the user's budget
     * cycle rather than the calendar month. See [getCycleAwareDateRange].
     */
    val followsBudgetCycle: Boolean
        get() = this == THIS_MONTH || this == LAST_MONTH
}

val TimePeriod.label: String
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
 * Filters transactions by the selected account.
 *
 * An account is identified by the key `"${bankName}_${accountNumber}"`. A
 * transaction's `accountNumber` holds the same last-4 digits as an account's
 * `accountLast4`, so this key matches [AccountOption.key] from [accountOptions].
 * A standalone transfer naming the account as its target or source is kept too,
 * though it's filed under one side only ([TransferRows.isListedUnder]),
 * as on the account's details screen.
 *
 * @param accountKey null/blank means "All accounts" (no filtering)
 */
fun filterTransactionsByAccount(
    transactions: List<TransactionEntity>,
    accountKey: String?
): List<TransactionEntity> {
    if (accountKey.isNullOrBlank()) return transactions
    return transactions.filter { tx ->
        isFiledUnder(tx, accountKey) || TransferRows.isListedUnder(tx, accountKey, transactions)
    }
}

/**
 * Whether [tx] is filed under the account [accountKey] itself, a wallet's rows (no account
 * number) and its linked cards' ([cardAccounts]) included.
 */
private fun isFiledUnder(
    tx: TransactionEntity,
    accountKey: String,
    cardAccounts: Map<String, String> = emptyMap(),
): Boolean {
    val wallet = tx.bankName != null && tx.accountNumber == null &&
        "${tx.bankName}_${AccountBalanceEntity.WALLET_ACCOUNT_MARKER}" == accountKey
    val key = "${tx.bankName}_${tx.accountNumber}"
    return key == accountKey || wallet || cardAccounts[key] == accountKey
}

/**
 * The tracked rows ([isTracked]) of the account [accountKey], as the Transactions list
 * shows them. A transfer listed under the account from its other side
 * ([TransferRows.isListedUnder]) is filed under that other account, so it is judged by
 * the viewed account instead: kept while the viewed account isn't ignored and is in
 * [profileId] (a profile set on the row itself still wins). The account's details
 * screen lists it the same way, so the two lists agree.
 *
 * A linked card's purchases are filed under the card, so [cardAccounts]
 * ([com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore.linkedCardAccounts])
 * says whose they are.
 *
 * With no account filter this is [filterTrackedByProfile] alone.
 */
fun filterTrackedTransactionsByAccount(
    transactions: List<TransactionEntity>,
    accountKey: String?,
    profileId: Long?,
    ignoredAccountKeys: Set<String>,
    profileAccountKeys: Map<Long, Set<String>>,
    cardAccounts: Map<String, String> = emptyMap(),
): List<TransactionEntity> {
    if (accountKey.isNullOrBlank()) {
        return filterTrackedByProfile(transactions, profileId, ignoredAccountKeys, profileAccountKeys)
    }
    if (accountKey == MissingAccounts.FILTER_KEY) {
        val banks = MissingAccounts.banks(profileAccountKeys.values.flatten() - ignoredAccountKeys)
        return filterTrackedByProfile(transactions, profileId, ignoredAccountKeys, profileAccountKeys)
            .filter { MissingAccounts.isMissing(it, banks) }
    }
    val accountProfile = profileAccountKeys.entries.firstOrNull { (_, keys) -> accountKey in keys }?.key
        ?: ProfileEntity.PERSONAL_ID
    val accountIgnored = accountKey in ignoredAccountKeys
    val linkedCards = if (accountIgnored) emptyMap() else cardAccounts
    // "The account already has its own row" only counts rows this profile tracks: a row the
    // filter drops must not hide the transfer too.
    val ownTracked = transactions.filter {
        isFiledUnder(it, accountKey, linkedCards) && it.isTracked(profileId, ignoredAccountKeys, profileAccountKeys)
    }
    return transactions.filter { tx ->
        if (isFiledUnder(tx, accountKey, linkedCards)) {
            tx.isTracked(profileId, ignoredAccountKeys, profileAccountKeys)
        } else {
            TransferRows.isListedUnder(tx, accountKey, ownTracked) &&
                !accountIgnored && (profileId == null || (tx.profileId ?: accountProfile) == profileId)
        }
    }
}

/**
 * [rows] without those filed under a left-out account: its own, a wallet's and its linked
 * cards' ([cardAccounts]), as "show only" would list them. A row filed under another account
 * stays, even a transfer into a left-out one. Rows with no known account always stay.
 */
fun <T> withoutAccounts(
    rows: List<T>,
    leftOut: Set<String>,
    cardAccounts: Map<String, String>,
    transactionOf: (T) -> TransactionEntity,
): List<T> =
    if (leftOut.isEmpty()) rows
    else rows.filterNot { row -> leftOut.any { isFiledUnder(transactionOf(row), it, cardAccounts) } }

/** What a filter leaving accounts out reads as: the one by name, several by number; null for none. */
@Composable
fun leftOutAccountsLabel(leftOut: Set<String>, options: List<AccountOption>): String? = when (leftOut.size) {
    0 -> null
    1 -> stringResource(
        R.string.txn_list_categories_all_except,
        options.firstOrNull { it.key in leftOut }?.label ?: leftOut.first().replace("_", " ••")
    )
    else -> pluralStringResource(R.plurals.filter_accounts_left_out, leftOut.size, leftOut.size)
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
