package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedAccountItem
import com.pennywiseai.shared.SharedCardItem
import com.pennywiseai.shared.SharedLoanItem

/** A credit card's reported balance, listed beside the net worth but never counted in it. */
data class NetWorthCard(
    val bankName: String,
    val last4: String,
    val balanceMinor: Long,
    val currency: String,
)

/**
 * One currency's net worth: [totalMinor] is [accounts]' balances plus what [loans] still
 * owe the user, minus what the user still owes on them. [cards] sit beside it uncounted: a
 * card's stored balance may be what's owed or the limit still available (a bank message
 * can report either), and a wrong sign is worse than leaving it out.
 */
data class NetWorthSection(
    val currency: String,
    val accounts: List<SharedAccountItem>,
    val loans: List<SharedLoanItem>,
    val cards: List<NetWorthCard>,
    val totalMinor: Long,
) {
    /** False when only cards are in this currency, so there is no figure to show. */
    val hasTotal: Boolean get() = accounts.isNotEmpty() || loans.isNotEmpty()
}

/** What the user has minus what they owe, one section per currency, never added across them. */
object NetWorth {

    /**
     * Sections in first-seen order (accounts, then loans, then cards). Accounts that aren't
     * credit cards count; unsettled loans count by what's left. An account with the same bank
     * and last 4 as a credit card row is that card (a card SMS can create it before it's marked
     * credit), so it's listed, not counted. Credit cards are listed once: a card row that is
     * the same card as a credit-card account is dropped, as are debit cards (their money is the
     * linked account), inactive cards and cards with no balance.
     */
    fun sections(
        accounts: List<SharedAccountItem>,
        cards: List<SharedCardItem>,
        loans: List<SharedLoanItem>,
    ): List<NetWorthSection> {
        val creditCardRows = cards.filter { it.cardType.equals("CREDIT", ignoreCase = true) }
        val (creditAccounts, counted) = accounts.partition { account ->
            account.isCreditCard ||
                creditCardRows.any { it.bankName == account.bankName && it.cardLast4 == account.accountLast4 }
        }
        val openLoans = loans.filter { !it.isSettled && it.remainingMinor > 0 }
        val cardLines = creditAccounts.map { NetWorthCard(it.bankName, it.accountLast4, it.balanceMinor, it.currency) } +
            cards.mapNotNull { card ->
                val balance = card.lastBalanceMinor ?: return@mapNotNull null
                if (!card.isActive || !card.cardType.equals("CREDIT", ignoreCase = true)) return@mapNotNull null
                val listed = creditAccounts.any { it.bankName == card.bankName && it.accountLast4 == card.cardLast4 }
                if (listed) null else NetWorthCard(card.bankName, card.cardLast4, balance, card.currency)
            }

        val order = (counted.map { it.currency } + openLoans.map { it.currency } + cardLines.map { it.currency })
            .map { it.uppercase() }
            .distinct()
        return order.map { currency ->
            val sectionAccounts = counted.filter { it.currency.equals(currency, ignoreCase = true) }
            val sectionLoans = openLoans.filter { it.currency.equals(currency, ignoreCase = true) }
            NetWorthSection(
                currency = currency,
                accounts = sectionAccounts,
                loans = sectionLoans,
                cards = cardLines.filter { it.currency.equals(currency, ignoreCase = true) },
                totalMinor = sectionAccounts.sumOf { it.balanceMinor } + sectionLoans.sumOf { signedLoanMinor(it) },
            )
        }
    }

    /** What's left on [loan], positive when it's owed to the user and negative when they owe it. */
    fun signedLoanMinor(loan: SharedLoanItem): Long = if (loan.isLent) loan.remainingMinor else -loan.remainingMinor
}
