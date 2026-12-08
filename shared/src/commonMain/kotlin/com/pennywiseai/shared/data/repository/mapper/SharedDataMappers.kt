package com.pennywiseai.shared.data.repository.mapper

import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionWithSplits
import com.pennywiseai.shared.data.model.SharedCategory
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.domain.money.LinkedMovements

internal fun SharedTransactionEntity.toDomain(): SharedTransaction =
    SharedTransaction(
        id = id,
        amountMinor = amountMinor,
        merchantName = merchantName,
        category = category,
        transactionType = SharedTransactionType.fromStorage(transactionType),
        occurredAtEpochMillis = occurredAtEpochMillis,
        note = note,
        currency = currency,
        transactionHash = transactionHash,
        reference = reference,
        bankName = bankName,
        accountLast4 = accountLast4,
        balanceAfterMinor = balanceAfterMinor,
        isDeleted = isDeleted,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        isRefund = isRefund,
        excludedFromAnalytics = excludedFromAnalytics,
        transferPairId = transferPairId,
        isTransferIn = isTransferIn,
        reimbursementStatus = reimbursementStatus,
        ruleLocalTimestamp = ruleLocalTimestamp
    )

/** A deleted row has no parts: its figures are gone with it. */
internal fun SharedTransactionWithSplits.toDomain(): SharedTransaction =
    transaction.toDomain().copy(
        splits = if (transaction.isDeleted) emptyList() else splits.sortedBy { it.id }.map { SharedTransactionSplit(it.category, it.amountMinor) },
        billShareMinor = if (transaction.isDeleted || billShareAmounts.isEmpty()) 0 else
            transaction.amountMinor - LinkedMovements.availableMinor(transaction.amountMinor, billShareAmounts),
        billRepaymentMinor = if (transaction.isDeleted) 0 else billRepaymentMinor
    )

internal fun SharedTransaction.toEntity(): SharedTransactionEntity =
    SharedTransactionEntity(
        id = id,
        amountMinor = amountMinor,
        merchantName = merchantName,
        category = category,
        transactionType = transactionType.name,
        occurredAtEpochMillis = occurredAtEpochMillis,
        note = note,
        currency = currency,
        transactionHash = transactionHash,
        reference = reference,
        bankName = bankName,
        accountLast4 = accountLast4,
        balanceAfterMinor = balanceAfterMinor,
        isDeleted = isDeleted,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        isRefund = isRefund,
        excludedFromAnalytics = excludedFromAnalytics,
        transferPairId = transferPairId,
        isTransferIn = isTransferIn,
        reimbursementStatus = reimbursementStatus,
        ruleLocalTimestamp = ruleLocalTimestamp
    )

internal fun SharedCategoryEntity.toDomain(): SharedCategory =
    SharedCategory(
        id = id,
        name = name,
        colorHex = colorHex,
        isSystem = isSystem,
        isIncome = isIncome,
        displayOrder = displayOrder,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        parentId = parentId
    )

internal fun SharedCategory.toEntity(): SharedCategoryEntity =
    SharedCategoryEntity(
        id = id,
        name = name,
        colorHex = colorHex,
        isSystem = isSystem,
        isIncome = isIncome,
        displayOrder = displayOrder,
        createdAtEpochMillis = createdAtEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        parentId = parentId
    )
