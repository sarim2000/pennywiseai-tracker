package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.decimal.Decimal
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Entity(
    tableName = "exchange_rates",
    indices = [
        Index(value = ["from_currency", "to_currency"], unique = true),
        Index(value = ["from_currency"]),
        Index(value = ["to_currency"]),
        Index(value = ["updated_at"]),
        Index(value = ["expires_at_unix"])
    ]
)
@Serializable
data class ExchangeRateEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "from_currency")
    val fromCurrency: String,

    @ColumnInfo(name = "to_currency")
    val toCurrency: String,

    @ColumnInfo(name = "rate")
    @Contextual
    val rate: Decimal,

    @ColumnInfo(name = "provider")
    val provider: String,

    @ColumnInfo(name = "updated_at")
    @Contextual
    val updatedAt: LocalDateTime,

    @ColumnInfo(name = "updated_at_unix", defaultValue = "0")
    val updatedAtUnix: Long = 0,

    @ColumnInfo(name = "expires_at")
    @Contextual
    val expiresAt: LocalDateTime,

    @ColumnInfo(name = "expires_at_unix", defaultValue = "0")
    val expiresAtUnix: Long = 0,

    @ColumnInfo(name = "is_custom_rate", defaultValue = "0")
    val isCustomRate: Boolean = false
)
