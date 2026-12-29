package com.pennywiseai.tracker.data.preferences

import android.content.Context
import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.TransactionType
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.ledger.MissingAccounts
import kotlinx.coroutines.sync.Mutex

/** Applies only user-confirmed account aliases, scoped to the bank and currency. */
class BankAccountMergeStore(context: Context) {
    private val prefs = context.getSharedPreferences("account_prefs", Context.MODE_PRIVATE)

    fun mappings(): Map<String, String> = prefs.getStringSet("bank_account_merges", emptySet())
        .orEmpty().mapNotNull { entry ->
            val parts = entry.split(':')
            if (parts.size == 2 && validMapping(parts[0], parts[1])) parts[0] to parts[1] else null
        }.toMap()

    /**
     * "bank|currency" to "last4@when", the account the user chose for messages that name none
     * (#801) and the epoch millis they chose it at; see [withNumberlessAccount].
     */
    fun numberlessAccounts(): Map<String, String> = prefs.getStringSet("numberless_accounts", emptySet())
        .orEmpty().filter { ':' in it }.associate { it.substringBeforeLast(':') to it.substringAfterLast(':') }

    fun rememberNumberless(bank: String, currency: String, last4: String) = synchronized(writeLock) {
        writeNumberless(numberlessAccounts() + ("$bank|$currency" to "$last4@${System.currentTimeMillis()}"))
    }

    fun forgetNumberless(bank: String, last4: String) = synchronized(writeLock) {
        writeNumberless(numberlessAccounts().filterNot { (key, account) -> key.substringBeforeLast('|') == bank && numberOf(account) == last4 })
    }

    fun restoreNumberless(imported: Map<String, String>) = synchronized(writeLock) {
        writeNumberless(imported.filterKeys { '|' in it } + numberlessAccounts())
    }

    private fun writeNumberless(accounts: Map<String, String>) {
        check(prefs.edit().putStringSet("numberless_accounts", accounts.map { "${it.key}:${it.value}" }.toSet()).commit())
    }

    /** [parsed] on the account chosen for its bank's numberless messages, if any; [accounts] is every (bank, last4) known. */
    suspend fun withNumberlessAccount(
        parsed: ParsedTransaction,
        accounts: suspend () -> Collection<Pair<String, String>>
    ): ParsedTransaction {
        if (!parsed.accountLast4.isNullOrBlank()) return parsed
        val chosen = numberlessAccounts()
        if (chosen.keys.none { it.substringBeforeLast('|') == parsed.bankName }) return parsed
        return withNumberlessAccount(parsed, chosen, accounts())
    }

    fun remember(bank: String, currency: String, short: String, full: String) = synchronized(writeLock) {
        val key = mappingKey(bank, currency, short)
        require(validMapping(key, full))
        write(mappings() + (key to full))
    }

    fun restore(imported: Map<String, String>) = synchronized(writeLock) {
        // Existing decisions on this device take precedence over an imported backup.
        write(imported.filter { (key, full) -> validMapping(key, full) } + mappings())
    }

    /** Keep aliases consistent with later merges; unrelated target suffixes invalidate them. */
    fun onMerge(source: AccountBalanceEntity, target: AccountBalanceEntity) = synchronized(writeLock) {
        write(mappingsAfterMerge(mappings(), source, target))
        forgetNumberless(source.bankName, source.accountLast4)
    }

    fun forgetAccount(bank: String, suffix: String) = synchronized(writeLock) {
        write(mappings().filterNot { (key, full) ->
            val parts = key.split('|')
            parts[0] == bank && (parts[2] == suffix || full == suffix)
        })
        forgetNumberless(bank, suffix)
    }

    private fun write(mappings: Map<String, String>) {
        check(prefs.edit().putStringSet("bank_account_merges", mappings.map { "${it.key}:${it.value}" }.toSet()).commit())
    }

    fun resolve(parsed: ParsedTransaction): ParsedTransaction = resolve(parsed, mappings())

    fun resolveSuffix(bank: String, currency: String, suffix: String): String =
        resolveSuffix(bank, currency, suffix, mappings())

    companion object {
        private val writeLock = Any()
        internal val mutationMutex = Mutex()
        // Some banks mask to the last 2 digits (#1139), others to 3 (#873). Mappings are only
        // written on a user-confirmed merge, so a 2-digit collision is never redirected implicitly.
        private val shortSuffixPattern = Regex("\\d{2,3}")
        private val fullSuffixPattern = Regex("\\d{4}")
        private val currencyPattern = Regex("[A-Z]{3}")

        fun mappingKey(bank: String, currency: String, suffix: String): String = "$bank|$currency|$suffix"

        fun isShortMaskPair(short: String, full: String): Boolean =
            short.matches(shortSuffixPattern) && full.matches(fullSuffixPattern) && full.endsWith(short)

        private fun validMapping(key: String, full: String): Boolean {
            val parts = key.split('|')
            return parts.size == 3 && parts[0].isNotBlank() && ':' !in parts[0] &&
                parts[1].matches(currencyPattern) && isShortMaskPair(parts[2], full)
        }

        fun resolveSuffix(bank: String, currency: String, suffix: String, mappings: Map<String, String>): String {
            val full = mappings[mappingKey(bank, currency, suffix)] ?: return suffix
            return if (isShortMaskPair(suffix, full)) full else suffix
        }

        fun resolve(parsed: ParsedTransaction, mappings: Map<String, String>): ParsedTransaction {
            if (parsed.isFromCard || parsed.type == TransactionType.CREDIT) return parsed
            val suffix = parsed.accountLast4 ?: return parsed
            val resolved = resolveSuffix(parsed.bankName, parsed.currency, suffix, mappings)
            // The transfer side that is this account follows it; the other side may be another bank's.
            fun side(s: String?) = if (s == suffix) resolved else s
            return parsed.copy(
                accountLast4 = resolved,
                fromAccount = side(parsed.fromAccount),
                toAccount = side(parsed.toAccount)
            )
        }

        /** The account's last 4 in a [numberlessAccounts] value. */
        fun numberOf(choice: String): String = choice.substringBeforeLast('@')

        /**
         * Only while the chosen account is still the bank's only one: with a second, the message
         * could be about either, so it is left for the user. A transfer or a card's spend isn't
         * plainly this account's, and a wallet with no number is an account of its own.
         */
        fun withNumberlessAccount(
            parsed: ParsedTransaction,
            chosen: Map<String, String>,
            accounts: Collection<Pair<String, String>>
        ): ParsedTransaction {
            if (!parsed.accountLast4.isNullOrBlank() || parsed.isMobileWallet ||
                parsed.type !in setOf(TransactionType.EXPENSE, TransactionType.INCOME, TransactionType.INVESTMENT)
            ) return parsed
            val choice = chosen["${parsed.bankName}|${parsed.currency}"] ?: return parsed
            // An earlier message stays as it is, even when a resync reads it again.
            if (parsed.timestamp < (choice.substringAfterLast('@').toLongOrNull() ?: return parsed)) return parsed
            val account = numberOf(choice)
            val atBank = accounts.filter { (bank, last4) -> bank == parsed.bankName && MissingAccounts.isPickable(last4) }
                .mapTo(HashSet()) { it.second }
            // The account's own number, not a card's.
            return if (atBank.singleOrNull() == account) parsed.copy(accountLast4 = account, isFromCard = false) else parsed
        }

        fun mappingsAfterMerge(
            mappings: Map<String, String>,
            source: AccountBalanceEntity,
            target: AccountBalanceEntity
        ): Map<String, String> {
            val updated = mappings.mapNotNull { (key, full) ->
                if (!validMapping(key, full)) return@mapNotNull null
                val parts = key.split('|')
                if (parts[0] != source.bankName || parts[1] != source.currency || full != source.accountLast4) {
                    key to full
                } else if (source.bankName == target.bankName && source.currency == target.currency &&
                    !target.isLiability && isShortMaskPair(parts[2], target.accountLast4)) {
                    key to target.accountLast4
                } else null
            }.toMap()
            return if (source.bankName == target.bankName && source.currency == target.currency &&
                !source.isLiability && !target.isLiability && isShortMaskPair(source.accountLast4, target.accountLast4)) {
                updated + (mappingKey(source.bankName, source.currency, source.accountLast4) to target.accountLast4)
            } else updated
        }

        fun duplicatePairs(accounts: List<AccountBalanceEntity>): List<Pair<AccountBalanceEntity, AccountBalanceEntity>> {
            val unique = accounts.distinctBy { Triple(it.bankName, it.currency, it.accountLast4) }
            return unique.filter { !it.isLiability && it.accountLast4.matches(shortSuffixPattern) }
                .mapNotNull { source ->
                    val targets = unique.filter { target ->
                        target.bankName == source.bankName && !target.isLiability &&
                            source.currency == target.currency && source.profileId == target.profileId &&
                            isShortMaskPair(source.accountLast4, target.accountLast4)
                    }
                    targets.singleOrNull()?.let { source to it }
                }
        }
    }
}
