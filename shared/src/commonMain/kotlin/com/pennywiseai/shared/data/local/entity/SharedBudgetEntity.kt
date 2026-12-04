package com.pennywiseai.shared.data.local.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

@Entity(tableName = "shared_budgets")
data class SharedBudgetEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "limit_minor")
    val limitMinor: Long,
    @ColumnInfo(name = "period_type")
    val periodType: String,
    @ColumnInfo(name = "start_epoch_millis")
    val startEpochMillis: Long,
    @ColumnInfo(name = "end_epoch_millis")
    val endEpochMillis: Long,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean = true,
    @ColumnInfo(name = "group_type")
    val groupType: String,
    @ColumnInfo(name = "currency")
    val currency: String = "INR",
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    /** ISO weekday for weekly, 1–31 or -1 for monthly, null for a fixed window. */
    @ColumnInfo(name = "repeat_anchor", defaultValue = "NULL")
    val repeatAnchor: Int? = null,
    /** The first period has no carry. Null keeps rollover off. */
    @ColumnInfo(name = "rollover_since_epoch_millis", defaultValue = "NULL")
    val rolloverSinceEpochMillis: Long? = null,
    @ColumnInfo(name = "weekend_region", defaultValue = "''")
    val weekendRegion: String = ""
)
