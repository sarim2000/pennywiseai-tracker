package com.pennywiseai.tracker.data.mapper

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.shared.domain.mapping.SharedCategoryMapping
import com.pennywiseai.tracker.core.Constants
import com.pennywiseai.tracker.data.database.entity.BuiltinCategoryNames
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Maps ParsedTransaction from parser-core to TransactionEntity
 */
fun ParsedTransaction.toEntity(): TransactionEntity {
    val dateTime = LocalDateTime.ofInstant(
        Instant.ofEpochMilli(timestamp),
        ZoneId.systemDefault()
    )

    // Normalize merchant name to proper case
    val normalizedMerchant = merchant?.let { normalizeMerchantName(it) }

    // Map TransactionType from parser-core to database entity
    val entityType = when (type) {
        com.pennywiseai.parser.core.TransactionType.INCOME -> TransactionType.INCOME
        com.pennywiseai.parser.core.TransactionType.EXPENSE -> TransactionType.EXPENSE
        com.pennywiseai.parser.core.TransactionType.CREDIT -> TransactionType.CREDIT
        com.pennywiseai.parser.core.TransactionType.TRANSFER -> TransactionType.TRANSFER
        com.pennywiseai.parser.core.TransactionType.INVESTMENT -> TransactionType.INVESTMENT
        com.pennywiseai.parser.core.TransactionType.BALANCE_UPDATE -> TransactionType.EXPENSE
    }

    // The side that is this SMS's own account carries its bank, so another bank's account
    // with the same last 4 is never taken for it (#1742). When both sides carry the same
    // digits nothing is stamped: which one is the SMS's own isn't known.
    val ownBank = bankName.takeIf { fromAccount != toAccount }

    return TransactionEntity(
        id = 0, // Auto-generated
        amount = amount,
        merchantName = normalizedMerchant ?: "Unknown Merchant",
        category = determineCategory(merchant, entityType),
        transactionType = entityType,
        dateTime = dateTime,
        description = null,
        smsBody = smsBody,
        bankName = bankName,
        smsSender = sender,
        accountNumber = accountLast4,
        balanceAfter = balance,
        transactionHash = transactionHash?.takeIf { it.isNotBlank() } ?: generateTransactionId(),
        isRecurring = false, // Will be determined later
        createdAt = LocalDateTime.now(),
        updatedAt = LocalDateTime.now(),
        currency = currency,
        fromAccount = fromAccount,
        toAccount = toAccount,
        fromBankName = ownBank?.takeIf { fromAccount != null && fromAccount == accountLast4 },
        toBankName = ownBank?.takeIf { toAccount != null && toAccount == accountLast4 },
        reference = reference
    )
}

/** Account-resolution facts stay separate from rule-selected financial values. */
internal data class DeferredBalanceInput(
    val account: ParsedTransaction,
    val type: com.pennywiseai.parser.core.TransactionType,
    val amount: java.math.BigDecimal
) {
    fun forSavedTransaction(resolvedAccount: ParsedTransaction, saved: TransactionEntity): ParsedTransaction? =
        resolvedAccount.forDeferredBalance(saved)?.copy(type = type, amount = amount)
}

/** Capture rule-selected identity before a balance update leaves the save lock. */
internal fun ParsedTransaction.atEnqueuedAccount(
    resolvedInput: ParsedTransaction,
    saved: TransactionEntity
): DeferredBalanceInput? {
    if (saved.currency != currency) return null
    val account = if (isFromCard) {
        // A transaction rule does not change the issuing bank or the card binding.
        this
    } else {
        val selectedBank = saved.bankName ?: return null
        val sameAccount = selectedBank == resolvedInput.bankName &&
            saved.accountNumber == resolvedInput.accountLast4
        copy(
            bankName = selectedBank,
            // Retain the original mask and type for later confirmed alias changes.
            accountLast4 = if (sameAccount) accountLast4 else saved.accountNumber,
            balance = if (sameAccount) balance else null
        )
    }
    val selectedType = if (saved.transactionType == type.toEntityType()) type
    else com.pennywiseai.parser.core.TransactionType.valueOf(saved.transactionType.name)
    return DeferredBalanceInput(account, selectedType, saved.amount)
}

/** Whether a rule moved this non-card SMS row off the account the SMS ([parsed]) reports on. */
internal fun TransactionEntity.isMovedFrom(parsed: ParsedTransaction): Boolean =
    !parsed.isFromCard && (bankName != parsed.bankName || accountNumber != parsed.accountLast4)

/**
 * A rule's account move only counts when that account is tracked (has a balance row):
 * a merged or deleted one would otherwise come back with a balance built from zero while
 * the SMS's own account misses the update. An untracked target leaves the row where the
 * SMS put it.
 */
internal suspend fun TransactionEntity.keptOnTrackedAccount(
    parsed: ParsedTransaction,
    isTracked: suspend (bankName: String, accountLast4: String) -> Boolean
): TransactionEntity {
    if (!isMovedFrom(parsed)) return this
    val bank = bankName
    val account = accountNumber
    if (bank != null && account != null && isTracked(bank, account)) return this
    // The side [toEntity] stamped, if it moved with the row, goes back to the SMS account.
    // Known from [parsed], not from the moved row, whose digits may now match the other side.
    val ownFrom = parsed.fromAccount != null && parsed.fromAccount == parsed.accountLast4 &&
        parsed.fromAccount != parsed.toAccount
    val ownTo = parsed.toAccount != null && parsed.toAccount == parsed.accountLast4 &&
        parsed.fromAccount != parsed.toAccount
    val restored = copy(bankName = parsed.bankName, accountNumber = parsed.accountLast4)
    return when {
        ownFrom && fromBankName == bank && fromAccount == account ->
            restored.copy(fromBankName = parsed.bankName, fromAccount = parsed.fromAccount)
        ownTo && toBankName == bank && toAccount == account ->
            restored.copy(toBankName = parsed.bankName, toAccount = parsed.toAccount)
        else -> restored
    }
}

/**
 * [before] moved to this row's account: the transfer side [toEntity] stamped as the SMS's
 * own account moves with it (#1742), or it would name neither the old account nor the new
 * one and the booking (`ownLegType` against the moved account) would move no balance. That
 * side is the one banked and numbered as the row itself, the other side naming other digits.
 * Only SMS rows:
 * a manual transfer's sides are what the user picked.
 */
internal fun TransactionEntity.withOwnLegOf(before: TransactionEntity): TransactionEntity {
    if (before.smsBody == null || before.bankName == null) return this
    fun own(bank: String?, account: String?) = bank == before.bankName && account == before.accountNumber
    // [toEntity] only stamps when the sides' digits differ, so a side is the own one only
    // while the other side still carries other digits; once a rule gives both sides the
    // same digits, which one the SMS meant is unknown and nothing moves (as before #1742).
    val ownFrom = own(before.fromBankName, before.fromAccount) && before.toAccount != before.accountNumber
    val ownTo = own(before.toBankName, before.toAccount) && before.fromAccount != before.accountNumber
    return when {
        ownFrom -> copy(fromBankName = bankName, fromAccount = accountNumber)
        ownTo -> copy(toBankName = bankName, toAccount = accountNumber)
        else -> this
    }
}

/**
 * The row to store for an SMS a rule may have moved. The SMS's balance belongs to
 * its own account, so a moved row drops it: kept, it would show as the new
 * account's balance and make that account's balance row an anchor (#982).
 */
internal fun TransactionEntity.withBalanceOf(parsed: ParsedTransaction): TransactionEntity =
    if (balanceAfter != null && isMovedFrom(parsed)) copy(balanceAfter = null) else this

/**
 * The (bank, number) of the manual account (a Cash wallet, say) a rule moved this
 * SMS row onto, or null. A manual account's balance is derived from its rows, so
 * the save pins its opening, recomputes it after the insert, and writes no SMS
 * balance onto it.
 */
internal suspend fun TransactionEntity.movedOntoManualAccount(
    parsed: ParsedTransaction,
    isManualAccount: suspend (bankName: String, accountLast4: String) -> Boolean
): Pair<String, String>? {
    if (!isMovedFrom(parsed)) return null
    val bank = bankName ?: return null
    val account = accountNumber ?: return null
    return (bank to account).takeIf { isManualAccount(bank, account) }
}

/** Route a queued bank balance to the transaction's current account after edits or merges. */
internal fun ParsedTransaction.forDeferredBalance(saved: TransactionEntity): ParsedTransaction? {
    if (saved.isDeleted || saved.currency != currency) return null
    // A card suffix identifies the card itself; its account binding is resolved separately.
    if (isFromCard) return this
    // Absolute SMS balances belong to the source account. The caller resolves
    // confirmed aliases first; a move anywhere else must not overwrite its target.
    if (bankName != saved.bankName || (accountLast4 != null && accountLast4 != saved.accountNumber)) return null
    return this
}

private const val ATM_PREFIX = "ATM - "

/**
 * Normalizes merchant name to consistent format.
 * Converts all-caps to proper case, preserves already mixed case.
 */
private fun normalizeMerchantName(name: String): String {
    val trimmed = name.trim()
    // The "ATM - " a parser puts before a withdrawal's place is ours: keep it as
    // written and normalize only the place, which came from the SMS.
    if (trimmed.startsWith(ATM_PREFIX)) return ATM_PREFIX + normalizeMerchantName(trimmed.removePrefix(ATM_PREFIX))

    // If it's all uppercase, convert to proper case
    return if (trimmed == trimmed.uppercase()) {
        trimmed.lowercase().split(" ").joinToString(" ") { word ->
            if (word.isEmpty()) word else word.substring(0, 1).uppercase() + word.substring(1)
        }
    } else {
        // Already has mixed case, keep as is
        trimmed
    }
}

/**
 * Determines the category based on merchant name and transaction type.
 * Delegates to SharedCategoryMapping (single source of truth).
 */
private fun determineCategory(merchant: String?, type: TransactionType): String {
    val merchantName = merchant ?: return "Others"
    return BuiltinCategoryNames.current(SharedCategoryMapping.determineCategory(merchantName, type.name))
}

/**
 * Extension to map parser-core TransactionType to database entity TransactionType
 */
fun com.pennywiseai.parser.core.TransactionType.toEntityType(): TransactionType {
    return when (this) {
        com.pennywiseai.parser.core.TransactionType.INCOME -> TransactionType.INCOME
        com.pennywiseai.parser.core.TransactionType.EXPENSE -> TransactionType.EXPENSE
        com.pennywiseai.parser.core.TransactionType.CREDIT -> TransactionType.CREDIT
        com.pennywiseai.parser.core.TransactionType.TRANSFER -> TransactionType.TRANSFER
        com.pennywiseai.parser.core.TransactionType.INVESTMENT -> TransactionType.INVESTMENT
        com.pennywiseai.parser.core.TransactionType.BALANCE_UPDATE -> TransactionType.EXPENSE
    }
}
