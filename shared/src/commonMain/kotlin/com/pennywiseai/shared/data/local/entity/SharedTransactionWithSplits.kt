package com.pennywiseai.shared.data.local.entity

import androidx.room3.Embedded
import androidx.room3.Relation

/** A transaction read with its split parts, both in one read. */
data class SharedTransactionWithSplits(
    @Embedded val transaction: SharedTransactionEntity,
    @Relation(parentColumns = ["id"], entityColumns = ["transaction_id"])
    val splits: List<SharedTransactionSplitEntity>
)
