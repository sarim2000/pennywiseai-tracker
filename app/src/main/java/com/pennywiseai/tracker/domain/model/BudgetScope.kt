package com.pennywiseai.tracker.domain.model

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CardEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import kotlinx.serialization.Serializable

/**
 * Where a budget counts spending from (#1750, #1695): everywhere (both null), one profile, or
 * some accounts and cards, by their `"${bankName}_${accountLast4}"` keys. No keys at all counts
 * nothing: a limited budget never widens to every account.
 */
@Serializable
data class BudgetScope(val profileId: Long? = null, val accountKeys: Set<String>? = null) {
    val isLimited: Boolean get() = profileId != null || accountKeys != null

    /**
     * For a restore, with this phone's id for the profile. One that didn't come back leaves the
     * budget counting nothing, and saying so, rather than every account or a stranger's profile.
     */
    fun remapped(resolveProfileId: (Long?) -> Long?): BudgetScope = when (profileId) {
        null -> this
        else -> resolveProfileId(profileId)?.let { copy(profileId = it) } ?: BudgetScope(accountKeys = accountKeys.orEmpty())
    }
}

/** An account or card a budget can be limited to. */
data class BudgetAccount(val key: String, val label: String, val deleted: Boolean = false, val ignored: Boolean = false)

/** What a limited budget covers, for its card: its [accounts], or its profile ([profile] null: it's gone). */
data class BudgetScopeName(val profile: ProfileEntity? = null, val accounts: List<BudgetAccount>? = null)

/** What [BudgetScope]s are matched and named against. */
class BudgetScopes(
    private val cards: List<CardEntity> = emptyList(),
    private val balances: List<AccountBalanceEntity> = emptyList(),
    private val ignoredKeys: Set<String> = emptySet(),
    val profiles: List<ProfileEntity> = emptyList(),
) {
    /**
     * Whether [scope] counts a transaction. A row is its account's as ignoring one reads it
     * ([IgnoredAccountsStore]): a linked debit card's rows are the bank account's, and a row with
     * no account number is its wallet's. A transfer counted as spending is the account's it left,
     * whichever side it's filed under.
     */
    fun matcher(scope: BudgetScope): (TransactionEntity) -> Boolean {
        fun withCards(keys: Set<String>) = IgnoredAccountsStore.withLinkedCards(keys, cards, balances)
        if (scope.accountKeys != null) {
            val keys = withCards(scope.accountKeys)
            return { tx -> tx.paidFrom().let { (bank, account) -> IgnoredAccountsStore.isIgnored(keys, bank, account) } }
        }
        if (scope.profileId == null) return { true }
        val profileKeys = buildProfileAccountKeys(balances).mapValues { withCards(it.value) }
        return { tx ->
            val (bank, account) = tx.paidFrom()
            tx.copy(bankName = bank, accountNumber = account?.takeIf { it.isNotBlank() } ?: AccountBalanceEntity.WALLET_ACCOUNT_MARKER)
                .effectiveProfileId(profileKeys) == scope.profileId
        }
    }

    private fun TransactionEntity.paidFrom(): Pair<String?, String?> =
        if ((countsAsSpending || countsAsInvestment) && fromBankName != null && fromAccount != null) fromBankName to fromAccount
        else bankName to accountNumber

    /** What a card or row says [scope] covers; null when it covers everything. */
    fun name(scope: BudgetScope): BudgetScopeName? = when {
        scope.accountKeys != null -> BudgetScopeName(accounts = scope.accountKeys.map(::account).sortedBy { it.label })
        scope.profileId != null -> BudgetScopeName(profile = profiles.firstOrNull { it.id == scope.profileId })
        else -> null
    }

    /**
     * What the budget editor offers: every account, and the debit cards no account here covers: a
     * card linked to none, or whose account now has another bank name, which no longer finds it.
     * An ignored or deleted one is offered only while [chosen], so it can be taken off.
     */
    fun accounts(chosen: Set<String>): List<BudgetAccount> {
        val accountKeys = balances.map { IgnoredAccountsStore.keyFor(it.bankName, it.accountLast4) }.toSet()
        val uncoveredCards = cards.filter { card ->
            card.isActive && card.accountLast4?.let { IgnoredAccountsStore.keyFor(card.bankName, it) in accountKeys } != true
        }
        return (accountKeys + uncoveredCards.map { IgnoredAccountsStore.keyFor(it.bankName, it.cardLast4) } + chosen).distinct().map(::account)
            .filter { it.key in chosen || !it.ignored }
            .sortedBy { it.label.lowercase() }
    }

    private fun account(key: String): BudgetAccount {
        val balance = balances.firstOrNull { IgnoredAccountsStore.keyFor(it.bankName, it.accountLast4) == key }
        val card = cards.firstOrNull { IgnoredAccountsStore.keyFor(it.bankName, it.cardLast4) == key }
        return BudgetAccount(
            key = key,
            label = balance?.displayLabel
                ?: AccountBalanceEntity.accountLabel(key.substringBeforeLast('_'), key.substringAfterLast('_')),
            deleted = balance == null && card == null,
            ignored = key in ignoredKeys,
        )
    }
}
