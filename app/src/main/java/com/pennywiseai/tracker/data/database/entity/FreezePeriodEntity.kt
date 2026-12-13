package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import java.time.LocalDateTime
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

/**
 * Defines a user-configured time window during which no transaction may be
 * inserted, modified, demoted, or deleted across SMS/Email/Notification syncs
 * or in-app actions.
 */
@Entity(
    tableName = "freeze_periods",
    indices = [
        Index(value = ["start_date_time", "end_date_time"])
    ]
)
@Serializable
data class FreezePeriodEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "label", defaultValue = "''")
    val label: String = "",

    @ColumnInfo(name = "start_date_time")
    @Contextual
    val startDateTime: LocalDateTime = LocalDateTime.now(),

    @ColumnInfo(name = "end_date_time")
    @Contextual
    val endDateTime: LocalDateTime = LocalDateTime.now(),

    @ColumnInfo(name = "is_enabled", defaultValue = "1")
    val isEnabled: Boolean = true,

    @ColumnInfo(name = "created_at")
    @Contextual
    val createdAt: LocalDateTime = LocalDateTime.now(),

    @ColumnInfo(name = "updated_at")
    @Contextual
    val updatedAt: LocalDateTime = LocalDateTime.now()
)
