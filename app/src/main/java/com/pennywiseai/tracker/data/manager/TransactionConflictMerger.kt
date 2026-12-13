package com.pennywiseai.tracker.data.manager

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/**
 * Merges a confirmed duplicate SMS + Email transaction pair using SMS-first precedence:
 * - SMS field values take priority across every column regardless of arrival order.
 * - Missing SMS fields are enriched from the Email transaction.
 * - Single-value fields where Email has a non-empty differing value are recorded in [TransactionEntity.description].
 */
object TransactionConflictMerger {

    private val TIME_FORMATTER = DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm")

    fun mergeSmsAndEmail(
        existing: TransactionEntity,
        incoming: TransactionEntity,
        existingIsSms: Boolean
    ): TransactionEntity {
        val smsTx = if (existingIsSms) existing else incoming
        val emailTx = if (existingIsSms) incoming else existing

        val mergedMerchant = if (isGenericMerchant(smsTx.merchantName) && !isGenericMerchant(emailTx.merchantName)) {
            emailTx.merchantName
        } else {
            smsTx.merchantName
        }

        val mergedReference = smsTx.reference?.takeIf { it.isNotBlank() } ?: emailTx.reference?.takeIf { it.isNotBlank() }
        val mergedAccount = smsTx.accountNumber?.takeIf { it.isNotBlank() } ?: emailTx.accountNumber?.takeIf { it.isNotBlank() }
        val mergedFromAccount = smsTx.fromAccount?.takeIf { it.isNotBlank() } ?: emailTx.fromAccount?.takeIf { it.isNotBlank() }
        val mergedToAccount = smsTx.toAccount?.takeIf { it.isNotBlank() } ?: emailTx.toAccount?.takeIf { it.isNotBlank() }
        val mergedBank = smsTx.bankName?.takeIf { it.isNotBlank() } ?: emailTx.bankName?.takeIf { it.isNotBlank() }
        val mergedBalance = smsTx.balanceAfter ?: emailTx.balanceAfter

        val extraNotes = mutableListOf<String>()

        if (!isGenericMerchant(smsTx.merchantName) &&
            !isGenericMerchant(emailTx.merchantName) &&
            !smsTx.merchantName.equals(emailTx.merchantName, ignoreCase = true)
        ) {
            extraNotes += "Merchant: ${emailTx.merchantName}"
        }

        if (!smsTx.reference.isNullOrBlank() &&
            !emailTx.reference.isNullOrBlank() &&
            !smsTx.reference.equals(emailTx.reference, ignoreCase = true)
        ) {
            extraNotes += "Ref: ${emailTx.reference}"
        }

        if (!smsTx.accountNumber.isNullOrBlank() &&
            !emailTx.accountNumber.isNullOrBlank() &&
            smsTx.accountNumber != emailTx.accountNumber
        ) {
            extraNotes += "A/c or Card: **${emailTx.accountNumber}"
        }

        if (!smsTx.fromAccount.isNullOrBlank() &&
            !emailTx.fromAccount.isNullOrBlank() &&
            smsTx.fromAccount != emailTx.fromAccount
        ) {
            extraNotes += "From A/c: **${emailTx.fromAccount}"
        }

        if (!smsTx.toAccount.isNullOrBlank() &&
            !emailTx.toAccount.isNullOrBlank() &&
            smsTx.toAccount != emailTx.toAccount
        ) {
            extraNotes += "To A/c: **${emailTx.toAccount}"
        }

        if (!smsTx.bankName.isNullOrBlank() &&
            !emailTx.bankName.isNullOrBlank() &&
            !smsTx.bankName.equals(emailTx.bankName, ignoreCase = true)
        ) {
            extraNotes += "Bank: ${emailTx.bankName}"
        }

        val minuteDiff = abs(Duration.between(smsTx.dateTime, emailTx.dateTime).toMinutes())
        if (minuteDiff > 1L) {
            extraNotes += "Email time: ${emailTx.dateTime.format(TIME_FORMATTER)}"
        }

        val updatedDescription = appendEmailDiffNotes(smsTx.description ?: existing.description, extraNotes)

        val preservedCategory = when {
            existing.category != "Miscellaneous" -> existing.category
            smsTx.category != "Miscellaneous" -> smsTx.category
            else -> emailTx.category
        }

        return smsTx.copy(
            id = existing.id,
            merchantName = mergedMerchant,
            category = preservedCategory,
            description = updatedDescription,
            bankName = mergedBank,
            accountNumber = mergedAccount,
            balanceAfter = mergedBalance,
            fromAccount = mergedFromAccount,
            toAccount = mergedToAccount,
            reference = mergedReference,
            budgetCategory = existing.budgetCategory ?: smsTx.budgetCategory ?: emailTx.budgetCategory,
            excludedFromAnalytics = existing.excludedFromAnalytics,
            isTagReviewed = existing.isTagReviewed || smsTx.isTagReviewed,
            loanId = existing.loanId,
            lentSharesTotal = existing.lentSharesTotal,
            createdAt = existing.createdAt,
            updatedAt = LocalDateTime.now()
        )
    }

    private fun isGenericMerchant(merchant: String?): Boolean {
        val m = merchant.orEmpty().trim()
        return m.isBlank() ||
            m.equals("Unknown", ignoreCase = true) ||
            m.equals("Unknown Merchant", ignoreCase = true)
    }

    private fun appendEmailDiffNotes(baseDescription: String?, notes: List<String>): String? {
        if (notes.isEmpty()) return baseDescription
        val noteLine = "Email details — ${notes.joinToString(" | ")}"
        val cleanBase = baseDescription?.trim().orEmpty()
        return when {
            cleanBase.isEmpty() -> noteLine
            cleanBase.contains(noteLine) -> cleanBase
            else -> "$cleanBase\n$noteLine"
        }
    }
}
