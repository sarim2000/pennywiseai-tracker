package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index

/** A bank capture identity explicitly redirected by a confirmed merge within this ledger. */
@Entity(
    tableName = "shared_account_capture_aliases",
    primaryKeys = ["source_bank", "source_last4", "currency"],
    indices = [Index(value = ["target_bank", "target_last4", "currency"])]
)
data class SharedAccountCaptureAliasEntity(
    @ColumnInfo(name = "source_bank")
    val sourceBank: String,
    @ColumnInfo(name = "source_last4")
    val sourceLast4: String,
    @ColumnInfo(name = "currency")
    val currency: String,
    @ColumnInfo(name = "target_bank")
    val targetBank: String,
    @ColumnInfo(name = "target_last4")
    val targetLast4: String
) {
    fun isWellFormed(): Boolean =
        sourceBank == canonicalBank(sourceBank) && sourceBank.isNotEmpty() && sourceBank.length <= 200 &&
            targetBank.isNotBlank() && targetBank.length <= 200 && eligibleSuffix(sourceLast4) && eligibleSuffix(targetLast4) &&
            (sourceBank != canonicalBank(targetBank) || sourceLast4 != targetLast4) &&
            currency.length == 3 && currency.all { it in 'A'..'Z' }

    companion object {
        internal fun canonicalBank(name: String): String = name.trim().lowercase()

        internal fun eligibleSuffix(suffix: String): Boolean =
            suffix.length in 1..12 && suffix.all { it in '0'..'9' }
    }
}
