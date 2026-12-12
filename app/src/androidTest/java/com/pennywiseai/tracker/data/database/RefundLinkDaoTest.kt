package com.pennywiseai.tracker.data.database

import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.GoalContributionEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.ReimbursementStatus
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.math.BigDecimal
import java.time.LocalDateTime

/** Money back (#1525): links, their limits, and the totals that mirror them through deletes and merges. */
@RunWith(AndroidJUnit4::class)
class RefundLinkDaoTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, PennyWiseDatabase::class.java
    ).setDriver(AndroidSQLiteDriver()).build()
    private val dao = db.refundLinkDao()
    private val txns = db.transactionDao()

    @After fun close() = db.close()

    private suspend fun insert(
        id: Long,
        amount: String,
        type: TransactionType,
        currency: String = "EGP",
        status: ReimbursementStatus? = null,
        impact: BudgetImpactType? = null,
    ) = txns.insertTransaction(
        TransactionEntity(
            id = id, amount = BigDecimal(amount), merchantName = "M$id", category = "Shopping",
            transactionType = type, dateTime = LocalDateTime.of(2026, 11, 10, 12, 0),
            transactionHash = "h$id", currency = currency, reimbursementStatus = status,
            budgetImpactType = impact, budgetCategory = impact?.let { "Shopping" },
        )
    )

    private suspend fun row(id: Long) = txns.getTransactionById(id)!!

    private fun assertAmount(expected: String?, actual: BigDecimal?) =
        assertEquals(expected, actual?.stripTrailingZeros()?.toPlainString())

    @Test fun ticksFillThePurchaseInOrderAndNeverPastIt() = runBlocking {
        insert(1, "1000", TransactionType.EXPENSE)
        insert(2, "300", TransactionType.INCOME)
        insert(3, "900", TransactionType.INCOME)
        insert(4, "50", TransactionType.INCOME)

        val made = dao.link(1, listOf(2L to null, 3L to null, 4L to null))

        assertEquals(listOf(2L to BigDecimal("300"), 3L to BigDecimal("700")), made)
        assertAmount("1000", row(1).refundedTotal)
        assertAmount("700", row(3).refundLinkedTotal)
        assertNull(row(4).refundLinkedTotal)
    }

    @Test fun oneRefundPaysSeveralPurchasesBack() = runBlocking {
        insert(1, "400", TransactionType.EXPENSE)
        insert(2, "400", TransactionType.CREDIT)
        insert(3, "600", TransactionType.INCOME, impact = BudgetImpactType.DEDUCT_SPENT)

        dao.link(1, listOf(3L to null))
        dao.link(2, listOf(3L to null))

        assertAmount("400", row(1).refundedTotal)
        assertAmount("200", row(2).refundedTotal)
        assertAmount("600", row(3).refundLinkedTotal)
        // Linking clears the refund's own budget impact.
        assertNull(row(3).budgetImpactType)
    }

    @Test fun rowsTheRulesDontAllowAreNotLinked() = runBlocking {
        insert(1, "100", TransactionType.EXPENSE)
        insert(2, "100", TransactionType.INCOME, currency = "USD")
        insert(3, "100", TransactionType.EXPENSE)
        insert(4, "100", TransactionType.INCOME)

        assertTrue(dao.link(1, listOf(2L to null, 3L to null, 1L to null)).isEmpty())
        // An explicit amount above what's left or free is refused whole.
        assertTrue(dao.link(1, listOf(4L to BigDecimal("150"))).isEmpty())
        assertNull(row(1).refundedTotal)
    }

    @Test fun aWaitingPurchaseWaitsUntilNothingIsLeft() = runBlocking {
        insert(1, "1000", TransactionType.EXPENSE, status = ReimbursementStatus.PENDING)
        insert(2, "400", TransactionType.INCOME)
        insert(3, "600", TransactionType.INCOME)

        dao.link(1, listOf(2L to null))
        assertEquals(ReimbursementStatus.PENDING, row(1).reimbursementStatus)
        dao.link(1, listOf(3L to null))
        assertNull(row(1).reimbursementStatus)
    }

    @Test fun aDeletedRowStopsCountingAndCountsAgainOnRestore() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "200", TransactionType.INCOME)
        dao.link(1, listOf(2L to null))

        txns.softDeleteTransaction(2)
        dao.syncWithCounterparts(2)
        assertNull(row(1).refundedTotal)

        txns.updateTransaction(row(2).copy(isDeleted = false))
        dao.syncWithCounterparts(2)
        assertAmount("200", row(1).refundedTotal)
    }

    @Test fun aDuplicatesLinksMoveToTheKeeper() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "500", TransactionType.EXPENSE)
        insert(3, "200", TransactionType.INCOME)
        dao.link(1, listOf(3L to null))

        dao.moveLinksToKeeper(1, 2)
        txns.softDeleteTransaction(1)
        dao.syncWithCounterparts(2)

        assertAmount("200", row(2).refundedTotal)
        assertNull(row(1).refundedTotal)
        assertAmount("200", row(3).refundLinkedTotal)
    }

    @Test fun aWriteThatBreaksALinkDropsIt() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "200", TransactionType.INCOME)
        dao.link(1, listOf(2L to null))

        txns.updateTransaction(row(1).copy(currency = "USD"))
        dao.dropBrokenLinks(1)

        assertTrue(dao.getAllLinks().isEmpty())
        assertNull(row(1).refundedTotal)
        assertNull(row(2).refundLinkedTotal)
    }

    @Test fun aLinkToADeletedRowIsKeptButBlocksNothing() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "200", TransactionType.INCOME)
        dao.link(1, listOf(2L to null))

        txns.softDeleteTransaction(2)
        dao.syncWithCounterparts(2)

        // Kept for an undo, but it counts nowhere and the user can't unlink it: it blocks nothing.
        assertNull(row(1).refundedTotal)
        assertTrue(dao.hasLinks(1))
        assertFalse(dao.hasLiveLinks(1))
        assertFalse(dao.hasLiveLinksAsPurchase(1))
        // The deleted refund itself still sees its live purchase.
        assertTrue(dao.hasLiveLinksAsRefund(2))
        assertEquals(setOf(2L), dao.getLiveLinkedIds().toSet())
    }

    @Test fun restoringAPurchaseDropsTheLinkOfARefundGivenABudgetImpactMeanwhile() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "200", TransactionType.INCOME)
        dao.link(1, listOf(2L to null))
        txns.softDeleteTransaction(1)
        dao.syncWithCounterparts(1)
        // While the purchase is deleted, the refund becomes a category refund.
        txns.updateTransaction(row(2).copy(budgetImpactType = BudgetImpactType.DEDUCT_SPENT))

        txns.updateTransaction(row(1).copy(isDeleted = false))
        dao.dropBrokenLinks(1)
        dao.syncWithCounterparts(1)

        assertTrue(dao.getAllLinks().isEmpty())
        assertNull(row(1).refundedTotal)
        assertNull(row(2).refundLinkedTotal)
    }

    @Test fun aKeeperTakingAPaymentLinkLosesItsOwnBudgetImpact() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "200", TransactionType.INCOME)
        insert(3, "200", TransactionType.INCOME, impact = BudgetImpactType.DEDUCT_SPENT)
        dao.link(1, listOf(2L to BigDecimal("100")))

        dao.moveLinksToKeeper(2, 3)

        assertEquals(listOf(1L to 3L), dao.getAllLinks().map { it.purchaseId to it.refundId })
        assertNull(row(3).budgetImpactType)
        assertAmount("100", row(3).refundLinkedTotal)
    }

    @Test fun aMovedLinkToADeletedPurchaseKeepsTheKeepersBudgetImpact() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "200", TransactionType.INCOME)
        insert(3, "200", TransactionType.INCOME, impact = BudgetImpactType.DEDUCT_SPENT)
        dao.link(1, listOf(2L to BigDecimal("100")))
        txns.softDeleteTransaction(1)
        dao.syncWithCounterparts(1)

        dao.moveLinksToKeeper(2, 3)

        assertEquals(listOf(1L to 3L), dao.getAllLinks().map { it.purchaseId to it.refundId })
        assertEquals(BudgetImpactType.DEDUCT_SPENT, row(3).budgetImpactType)
        assertNull(row(3).refundLinkedTotal)
    }

    @Test fun restoringARefundDropsTheLinkThePurchaseCantHoldAnyMore() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "400", TransactionType.INCOME)
        dao.link(1, listOf(2L to null))
        txns.softDeleteTransaction(2)
        dao.syncWithCounterparts(2)
        // While the refund is deleted, the purchase drops below what was linked.
        txns.updateTransaction(row(1).copy(amount = BigDecimal("300")))
        dao.dropBrokenLinks(1)

        txns.updateTransaction(row(2).copy(isDeleted = false))
        dao.dropBrokenLinks(2)
        dao.syncWithCounterparts(2)

        assertTrue(dao.getAllLinks().isEmpty())
        assertNull(row(1).refundedTotal)
        assertNull(row(2).refundLinkedTotal)
    }

    @Test fun aMovedLinkToADeletedRowTakesNoRoomFromALiveOne() = runBlocking {
        insert(1, "100", TransactionType.EXPENSE)
        insert(2, "100", TransactionType.EXPENSE)
        insert(3, "80", TransactionType.INCOME)
        insert(4, "80", TransactionType.INCOME)
        dao.link(1, listOf(3L to null))
        txns.softDeleteTransaction(3)
        dao.syncWithCounterparts(3)
        dao.link(1, listOf(4L to null))

        dao.moveLinksToKeeper(1, 2)

        assertEquals(setOf(3L, 4L), dao.getAllLinks().filter { it.purchaseId == 2L }.map { it.refundId }.toSet())
        assertAmount("80", row(2).refundedTotal)
        assertAmount("80", row(4).refundLinkedTotal)
    }

    @Test fun aKeeperKeepsItsOwnLinksAndTakesOnlyWhatFits() = runBlocking {
        insert(1, "1000", TransactionType.EXPENSE)
        insert(2, "1000", TransactionType.EXPENSE)
        insert(3, "300", TransactionType.INCOME)
        insert(4, "800", TransactionType.INCOME)
        insert(5, "500", TransactionType.INCOME)
        dao.link(2, listOf(3L to null))
        dao.link(1, listOf(5L to null, 4L to null))

        // The duplicate's 500 fits next to the keeper's 300; its 500 from row 4 doesn't.
        dao.moveLinksToKeeper(1, 2)

        assertEquals(listOf(2L to 3L, 2L to 5L), dao.getAllLinks().map { it.purchaseId to it.refundId }.sortedBy { it.second })
        assertAmount("800", row(2).refundedTotal)
        assertAmount("300", row(3).refundLinkedTotal)
        assertAmount("500", row(5).refundLinkedTotal)
        assertNull(row(4).refundLinkedTotal)
        assertNull(row(1).refundedTotal)
    }

    @Test fun aDeletedRefundKeepsNoTotalOfItsOwn() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "200", TransactionType.INCOME)
        dao.link(1, listOf(2L to null))

        txns.softDeleteTransaction(2)
        dao.syncWithCounterparts(2)
        assertNull(row(2).refundLinkedTotal)
        assertTrue(dao.hasLinksAsRefund(2))

        txns.updateTransaction(row(2).copy(isDeleted = false))
        dao.syncWithCounterparts(2)
        assertAmount("200", row(2).refundLinkedTotal)
    }

    @Test fun aPaymentPutTowardAGoalCantPayMoneyBack() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "200", TransactionType.INCOME)
        val goalId = db.goalDao().insertGoal(GoalEntity(name = "Synthetic goal", currency = "EGP", targetAmount = BigDecimal("1000")))
        db.goalDao().insertContribution(GoalContributionEntity(goalId = goalId, amount = BigDecimal("200"), transactionId = 2))

        assertTrue(dao.link(1, listOf(2L to null)).isEmpty())
        assertTrue(dao.getRefundCandidates(1, "EGP", LocalDateTime.of(2026, 11, 1, 0, 0)).isEmpty())
    }

    @Test fun candidatesMatchTheCurrencyInAnyCase() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "200", TransactionType.INCOME, currency = "egp")
        insert(3, "200", TransactionType.INCOME, currency = "USD")

        val ids = dao.getRefundCandidates(1, "EGP", LocalDateTime.of(2026, 11, 1, 0, 0)).map { it.id }
        assertEquals(listOf(2L), ids)
    }

    @Test fun anSmsAmountRepairSkipsALinkedRow() = runBlocking {
        insert(1, "1000", TransactionType.EXPENSE)
        insert(2, "400", TransactionType.INCOME)
        dao.link(1, listOf(2L to null))

        val changed = txns.repairParsedAmount(1, BigDecimal("100"), "EGP", LocalDateTime.now(), BigDecimal("1000"), "EGP")
        assertEquals(0, changed)
        assertAmount("1000", row(1).amount)
    }

    @Test fun aHardDeleteCascadesTheLink() = runBlocking {
        insert(1, "500", TransactionType.EXPENSE)
        insert(2, "200", TransactionType.INCOME)
        dao.link(1, listOf(2L to null))

        txns.deleteTransactionById(2)
        dao.syncRefundTotals(1)

        assertTrue(dao.getAllLinks().isEmpty())
        assertNull(row(1).refundedTotal)
    }
}
