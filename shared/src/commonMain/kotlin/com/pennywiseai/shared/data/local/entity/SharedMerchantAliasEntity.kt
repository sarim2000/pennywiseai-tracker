package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

@Entity(tableName = "shared_merchant_aliases")
data class SharedMerchantAliasEntity(
    @PrimaryKey
    @ColumnInfo(name = "merchant_key")
    val merchantKey: String = "",
    @ColumnInfo(name = "merchant_name")
    val merchantName: String = "",
    val alias: String = "",
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long = 0
)
