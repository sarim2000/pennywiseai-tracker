package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.ledger.resolvedCurrency
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import java.time.LocalDate
import javax.inject.Inject

/** Net worth in the active profile's scope, with the accounts it counts. */
data class NetWorthSnapshot(
    val accounts: List<AccountBalanceEntity>,
    val totals: List<NetWorthTotal>,
    /** The active profile; null for all of them. */
    val profileId: Long? = null,
    /** The profiles with an account to count, for switching. */
    val profileIds: Set<Long> = emptySet(),
)

/** Net worth day by day per currency, and the profile it counts. */
data class NetWorthHistory(val profileId: Long?, val byCurrency: Map<String, List<NetWorthDay>>)

/**
 * Loads net worth for the active profile, leaving out ignored accounts. Every change to
 * a balance or a transaction rewrites balance rows, so following those keeps it current.
 */
class NetWorthLoader @Inject constructor(
    private val accountBalanceRepository: AccountBalanceRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val transactionRepository: TransactionRepository,
) {
    fun observe(): Flow<NetWorthSnapshot> = combine(
        accountBalanceRepository.getAllLatestBalances(),
        ignoredAccountsStore.keysFlow,
        userPreferencesRepository.selectedProfileId,
    ) { balances, ignored, profileId ->
        val accounts = netWorthAccounts(balances, ignored, profileId)
        NetWorthSnapshot(
            accounts, NetWorth.totals(accounts), profileId,
            profileIds = netWorthAccounts(balances, ignored, profileId = null).mapTo(HashSet()) { it.profileId }
        )
    }

    /** Net worth day by day per currency, from every stored balance row; see [NetWorth.history]. */
    fun observeHistory(): Flow<NetWorthHistory> = combine(
        accountBalanceRepository.getAllBalances(),
        accountBalanceRepository.getAllLatestBalances(),
        // A manual account's past balances are derived from its transactions.
        transactionRepository.getAllTransactions(),
        ignoredAccountsStore.keysFlow,
        userPreferencesRepository.selectedProfileId,
    ) { rows, balances, transactions, ignored, profileId ->
        NetWorthHistory(profileId, NetWorth.history(rows, netWorthAccounts(balances, ignored, profileId), transactions, LocalDate.now()))
    }.flowOn(Dispatchers.Default)
}

/**
 * The accounts net worth counts, each as its newest row from [rows] (latest rows or the whole
 * history): ignored accounts and other profiles' left out, the currency resolved.
 */
internal fun netWorthAccounts(
    rows: List<AccountBalanceEntity>,
    ignored: Set<String>,
    profileId: Long?,
): List<AccountBalanceEntity> = rows
    // Two rows can share an account's newest timestamp; count the account once, by its newer row.
    .sortedWith(compareByDescending<AccountBalanceEntity> { it.timestamp }.thenByDescending { it.id })
    .distinctBy { it.bankName to it.accountLast4 }
    .filter {
        !IgnoredAccountsStore.isIgnored(ignored, it.bankName, it.accountLast4) &&
            (profileId == null || it.profileId == profileId)
    }
    // The currency Manage Accounts shows: an older SMS-tracked account can be stored as INR.
    .map { it.copy(currency = it.resolvedCurrency) }
