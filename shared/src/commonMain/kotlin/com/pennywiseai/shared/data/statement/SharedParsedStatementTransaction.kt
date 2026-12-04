package com.pennywiseai.shared.data.statement

import com.pennywiseai.shared.data.model.SharedTransactionType

data class SharedParsedStatementTransaction(
    val amountMinor: Long,
    val transactionType: SharedTransactionType,
    val merchant: String?,
    val reference: String?,
    val accountLast4: String?,
    val bankName: String?,
    val timestampEpochMillis: Long,
    val rawText: String,
    val currency: String = "INR",
    val category: String? = null,
    val note: String? = null,
    val balanceAfterMinor: Long? = null,
    val sourceRow: Int? = null,
    val usesLegacyPdfHash: Boolean = true,
    val preserveClassification: Boolean = false,
    /** ISO date, optionally with the wall-clock minute interpreted by this file's reader. */
    val ruleLocalTimestamp: String? = null
)
