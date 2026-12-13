package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import java.math.BigDecimal
import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BeancountAccountResolver @Inject constructor(
    private val accountBalanceDao: AccountBalanceDao
) {
    data class ResolvedAccount(
        val bankName: String,
        val accountLast4: String?,
        val isCreditCard: Boolean,
        val accountType: String
    )

    /**
     * Resolves a Beancount account path (e.g. `Assets:Bank:HDFC:1234` or `Liabilities:CreditCard:SBI:5678`)
     * against existing accounts in `account_balances`. If not found, dynamically provisions a new account!
     */
    suspend fun resolveAccount(
        accountPath: String,
        currency: String = "INR",
        initialBalance: BigDecimal? = null,
        createIfMissing: Boolean = true
    ): ResolvedAccount {
        val segments = accountPath.split(":")
        val isCreditCard = accountPath.startsWith("Liabilities:CreditCard", ignoreCase = true)
        val isLoan = accountPath.startsWith("Liabilities:Loan", ignoreCase = true)
        val isCash = accountPath.startsWith("Assets:Cash", ignoreCase = true)

        val bankName: String
        val last4: String?

        if (isCash) {
            bankName = "Cash"
            last4 = AccountBalanceEntity.WALLET_ACCOUNT_MARKER
        } else if (segments.size >= 4) {
            // e.g. Assets:Bank:HDFC:1234
            bankName = segments[2].trim()
            last4 = segments[3].trim()
        } else if (segments.size == 3) {
            // e.g. Assets:Bank:HDFC
            bankName = segments[2].trim()
            last4 = null
        } else {
            bankName = if (segments.isNotEmpty()) segments.last().trim() else "General"
            last4 = null
        }

        val accountType = when {
            isCreditCard -> "CREDIT"
            isLoan -> AccountBalanceEntity.LOAN_TYPE
            isCash -> "CASH"
            else -> "SAVINGS"
        }

        val allLatest = accountBalanceDao.getAllLatestBalancesOnce()
        val existing = allLatest.firstOrNull { acc ->
            val bankMatches = acc.bankName.equals(bankName, ignoreCase = true) ||
                (acc.alias != null && acc.alias.equals(bankName, ignoreCase = true))
            val last4Matches = if (last4 != null) acc.accountLast4 == last4 else true
            bankMatches && last4Matches
        }

        if (existing != null) {
            return ResolvedAccount(
                bankName = existing.bankName,
                accountLast4 = existing.accountLast4.takeIf { it.isNotBlank() && it != AccountBalanceEntity.WALLET_ACCOUNT_MARKER },
                isCreditCard = existing.isCreditCard,
                accountType = existing.accountType ?: accountType
            )
        }

        // Auto-provision new account in database
        val newAccount = AccountBalanceEntity(
            id = 0,
            bankName = bankName,
            accountLast4 = last4 ?: "",
            balance = initialBalance ?: BigDecimal.ZERO,
            timestamp = LocalDateTime.now(),
            isCreditCard = isCreditCard,
            sourceType = "BEANCOUNT_IMPORT",
            accountType = accountType,
            currency = currency
        )
        if (createIfMissing) {
            accountBalanceDao.insertBalance(newAccount)
        }

        return ResolvedAccount(
            bankName = bankName,
            accountLast4 = last4,
            isCreditCard = isCreditCard,
            accountType = accountType
        )
    }
}
