package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.currentDateTime
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Entity(
    tableName = "transaction_groups",
    indices = [Index(value = ["updated_at"])]
)
@Serializable
data class TransactionGroupEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "name")
    val name: String,

    @ColumnInfo(name = "note", defaultValue = "NULL")
    val note: String? = null,

    @ColumnInfo(name = "created_at")
    @Contextual
    val createdAt: LocalDateTime = currentDateTime(),

    @ColumnInfo(name = "updated_at")
    @Contextual
    val updatedAt: LocalDateTime = currentDateTime(),

    // Trip window (#1463). Null start = an ordinary group. A null end with a
    // start means "until I stop it". See data/trip/Trips.kt for the rules.
    @ColumnInfo(name = "trip_start", defaultValue = "NULL")
    @Contextual
    val tripStart: LocalDateTime? = null,

    @ColumnInfo(name = "trip_end", defaultValue = "NULL")
    @Contextual
    val tripEnd: LocalDateTime? = null
)
