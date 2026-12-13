package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.pennywiseai.tracker.data.webhook.WebhookSyncReason
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

@Entity(tableName = "webhook_profiles")
@Serializable
data class WebhookProfileEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val url: String = "",
    @ColumnInfo(defaultValue = "1") val enabled: Boolean = true,
    @ColumnInfo(name = "range_preset") val rangePreset: WebhookRangePreset = WebhookRangePreset.SINCE_LAST_SUCCESS,
    @Contextual @ColumnInfo(name = "custom_start") val customStart: LocalDateTime? = null,
    @Contextual @ColumnInfo(name = "custom_end") val customEnd: LocalDateTime? = null,
    @ColumnInfo(name = "data_types", defaultValue = "SUMMARY,TRANSACTIONS,BUDGETS,ACCOUNTS,SUBSCRIPTIONS")
    val dataTypes: String = "SUMMARY,TRANSACTIONS,BUDGETS,ACCOUNTS,SUBSCRIPTIONS",
    @ColumnInfo(name = "headers_json", defaultValue = "[]") val headersJson: String = "[]",
    @ColumnInfo(name = "currency", defaultValue = "INR") val currency: String = "INR",
    @ColumnInfo(name = "last_error") val lastError: String? = null,
    @ColumnInfo(name = "consecutive_failures", defaultValue = "0") val consecutiveFailures: Int = 0,
    @Contextual @ColumnInfo(name = "last_synced_at") val lastSyncedAt: LocalDateTime? = null,
    @Contextual @ColumnInfo(name = "created_at") val createdAt: LocalDateTime = LocalDateTime.now(),
    @Contextual @ColumnInfo(name = "updated_at") val updatedAt: LocalDateTime = LocalDateTime.now()
)

@Entity(
    tableName = "webhook_logs",
    foreignKeys = [ForeignKey(entity = WebhookProfileEntity::class, parentColumns = ["id"], childColumns = ["profile_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("profile_id"), Index("created_at")]
)
data class WebhookLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "profile_id") val profileId: String,
    @ColumnInfo(name = "profile_name") val profileName: String,
    @ColumnInfo(name = "sync_reason") val syncReason: WebhookSyncReason,
    val status: WebhookLogStatus,
    val message: String,
    @ColumnInfo(name = "http_status") val httpStatus: Int? = null,
    @ColumnInfo(name = "batch_count", defaultValue = "0") val batchCount: Int = 0,
    @ColumnInfo(name = "created_at") val createdAt: LocalDateTime = LocalDateTime.now()
)

@Entity(
    tableName = "webhook_cursors",
    primaryKeys = ["profile_id", "data_type"],
    foreignKeys = [ForeignKey(entity = WebhookProfileEntity::class, parentColumns = ["id"], childColumns = ["profile_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("profile_id")]
)
data class WebhookCursorEntity(
    @ColumnInfo(name = "profile_id") val profileId: String,
    @ColumnInfo(name = "data_type") val dataType: WebhookDataType,
    @ColumnInfo(name = "last_success_at") val lastSuccessAt: LocalDateTime? = null,
    @ColumnInfo(name = "last_range_end") val lastRangeEnd: LocalDateTime? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: LocalDateTime = LocalDateTime.now()
)

@Entity(
    tableName = "webhook_delivered_transactions",
    primaryKeys = ["profile_id", "transaction_id"],
    foreignKeys = [ForeignKey(entity = WebhookProfileEntity::class, parentColumns = ["id"], childColumns = ["profile_id"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("profile_id")]
)
data class WebhookDeliveredTransactionEntity(
    @ColumnInfo(name = "profile_id") val profileId: String,
    @ColumnInfo(name = "transaction_id") val transactionId: Long
)

enum class WebhookDataType { SUMMARY, TRANSACTIONS, BUDGETS, ACCOUNTS, SUBSCRIPTIONS }
enum class WebhookLogStatus { SUCCESS, FAILURE }
@Serializable
enum class WebhookRangePreset { SINCE_LAST_SUCCESS, TODAY, CURRENT_WEEK, CURRENT_MONTH, PREVIOUS_MONTH, LAST_30_DAYS, CUSTOM }
