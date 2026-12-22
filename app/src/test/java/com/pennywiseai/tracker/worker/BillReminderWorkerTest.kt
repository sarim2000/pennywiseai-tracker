package com.pennywiseai.tracker.worker

import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** The reminder picks only active expense bills due exactly tomorrow. */
class BillReminderWorkerTest {

    private val today = LocalDate.of(2026, 3, 10)

    private fun sub(
        id: Long,
        due: LocalDate?,
        state: SubscriptionState = SubscriptionState.ACTIVE,
        direction: SubscriptionDirection = SubscriptionDirection.EXPENSE
    ) = SubscriptionEntity(
        id = id, merchantName = "Sub $id", amount = BigDecimal("10"), nextPaymentDate = due,
        state = state, currency = "SAR", direction = direction
    )

    private fun txn(
        id: Long,
        reimbursableAmount: BigDecimal? = BigDecimal("100.00"),
        dueDate: LocalDate? = today.plusDays(2),
        remind: Boolean = true,
        type: TransactionType = TransactionType.EXPENSE,
        isDeleted: Boolean = false
    ) = TransactionEntity(
        id = id,
        amount = BigDecimal("100.00"),
        merchantName = "Merchant $id",
        category = "Travel",
        transactionType = type,
        dateTime = today.minusDays(2).atTime(14, 59),
        transactionHash = "hash-$id",
        currency = "INR",
        isDeleted = isDeleted,
        reimbursableAmount = reimbursableAmount,
        reimbursableDueAt = dueDate?.atTime(14, 59),
        reimbursableRemind = remind
    )

    @Test
    fun `only active expense subscriptions due tomorrow are reminded`() {
        val tomorrow = today.plusDays(1)
        val subs = listOf(
            sub(1, tomorrow),
            sub(2, today),
            sub(3, today.plusDays(2)),
            sub(4, tomorrow, direction = SubscriptionDirection.INCOME),
            sub(5, tomorrow, state = SubscriptionState.HIDDEN),
            sub(6, tomorrow, state = SubscriptionState.ENDED),
            sub(7, null)
        )
        assertEquals(listOf(1L), BillReminderWorker.dueTomorrow(subs, today).map { it.id })
    }

    @Test
    fun `reimbursable reminders cover 3 days before through overdue and stop when settled or disabled`() {
        val txns = listOf(
            txn(1, dueDate = today.plusDays(4)),             // too early -> excluded
            txn(2, dueDate = today.plusDays(3)),             // 3 days left -> included
            txn(3, dueDate = today.plusDays(1)),             // tomorrow -> included
            txn(4, dueDate = today),                         // today -> included
            txn(5, dueDate = today.minusDays(2)),            // overdue -> included
            txn(6, dueDate = today.plusDays(1), remind = false), // reminders off -> excluded
            txn(7, dueDate = today.plusDays(1)),             // fully reimbursed via links -> excluded
            txn(8, dueDate = today.plusDays(1)),             // partially reimbursed -> remaining 40
            txn(9, dueDate = today.plusDays(1), type = TransactionType.INCOME), // income -> excluded
            txn(10, dueDate = today.plusDays(1), isDeleted = true), // deleted -> excluded
            txn(11, reimbursableAmount = null, dueDate = today)     // unset -> excluded
        )
        val offsets = mapOf(
            7L to BigDecimal("100.00"),
            8L to BigDecimal("60.00")
        )

        val result = ReimbursableReminderWorker.reimbursableDue(txns, offsets, today)
        assertEquals(listOf(2L, 3L, 4L, 5L, 8L), result.map { it.transaction.id })
        assertEquals(listOf(3L, 1L, 0L, -2L, 1L), result.map { it.daysUntil })
        assertEquals(0, result.first { it.transaction.id == 8L }.remaining.compareTo(BigDecimal("40.00")))
    }

    @Test
    fun `reimbursable nextTriggerTime preserves transaction time of day`() {
        val zone = ZoneId.of("Asia/Kolkata")
        val now = ZonedDateTime.of(2026, 3, 10, 10, 0, 0, 0, zone)

        // 7 days out -> schedules 3 days before at 2:59 PM
        val futureDue = LocalDateTime.of(2026, 3, 17, 14, 59)
        assertEquals(
            ZonedDateTime.of(2026, 3, 14, 14, 59, 0, 0, zone),
            ReimbursableReminderWorker.nextTriggerTime(now, futureDue)
        )

        // 2 days out, 2:59 PM still ahead today -> fires today at 2:59 PM
        val soonDue = LocalDateTime.of(2026, 3, 12, 14, 59)
        assertEquals(
            ZonedDateTime.of(2026, 3, 10, 14, 59, 0, 0, zone),
            ReimbursableReminderWorker.nextTriggerTime(now, soonDue)
        )

        // Past time today -> fires tomorrow at 2:59 PM
        val laterNow = ZonedDateTime.of(2026, 3, 10, 16, 0, 0, 0, zone)
        assertEquals(
            ZonedDateTime.of(2026, 3, 11, 14, 59, 0, 0, zone),
            ReimbursableReminderWorker.nextTriggerTime(laterNow, soonDue)
        )
    }
}
