package com.pennywiseai.tracker.data.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.currentDateTime
import com.pennywiseai.core.decimal.Decimal
import com.pennywiseai.core.decimal.Decimals
import kotlinx.serialization.Contextual
import kotlinx.serialization.Serializable

/**
 * Money that came back for a purchase (#1525): [amount] of the incoming transaction
 * [refundId] pays back purchase [purchaseId], in their shared currency. A purchase can
 * have many, and one incoming transaction can pay back many purchases.
 *
 * The linked part comes off the purchase in its own month and doesn't count on the
 * incoming side: [TransactionEntity.refundedTotal] and
 * [TransactionEntity.refundLinkedTotal] hold each side's sum of live links, so
 * `countedAmount()` needs no join. RefundLinkDao.syncRefundTotals keeps them in step.
 */
@Entity(
    tableName = "refund_links",
    foreignKeys = [
        ForeignKey(entity = TransactionEntity::class, parentColumns = ["id"], childColumns = ["purchase_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = TransactionEntity::class, parentColumns = ["id"], childColumns = ["refund_id"], onDelete = ForeignKey.CASCADE)
    ],
    // One link per pair; also makes a repeat backup merge idempotent.
    indices = [Index(value = ["purchase_id", "refund_id"], unique = true), Index("refund_id")]
)
@Serializable
data class RefundLinkEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "purchase_id")
    val purchaseId: Long = 0,

    @ColumnInfo(name = "refund_id")
    val refundId: Long = 0,

    @ColumnInfo(name = "amount")
    @Contextual
    val amount: Decimal = Decimals.ZERO,

    @ColumnInfo(name = "created_at")
    @Contextual
    val createdAt: LocalDateTime = currentDateTime()
)

/** A transaction on the other side of a refund link (#1525), with the amount that link carries. */
data class LinkedTransaction(
    @androidx.room3.Embedded val transaction: TransactionEntity,
    @ColumnInfo(name = "link_amount") val linkAmount: Decimal,
)
