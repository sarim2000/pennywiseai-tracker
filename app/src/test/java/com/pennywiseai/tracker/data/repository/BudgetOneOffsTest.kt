package com.pennywiseai.tracker.data.repository

import com.pennywiseai.tracker.data.database.entity.BudgetCategoryEntity
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.BudgetWithCategories
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.TransactionWithSplits
import com.pennywiseai.tracker.domain.spending.PayeeHistory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

/** Only big payments the budget itself counts are taken as one-offs, in its currency. */
class BudgetOneOffsTest {

    private fun budget(vararg categories: String) = BudgetWithCategories(
        BudgetEntity(
            id = 1, name = "Monthly", limitAmount = BigDecimal("50000"), periodType = BudgetPeriodType.MONTHLY,
            startDate = LocalDate.of(2026, 11, 1), endDate = LocalDate.of(2026, 11, 30), groupType = BudgetGroupType.LIMIT
        ),
        categories.map { BudgetCategoryEntity(budgetId = 1, categoryName = it, budgetAmount = BigDecimal("10000")) }
    )

    private fun tx(payee: String, amount: String, category: String, type: TransactionType = TransactionType.EXPENSE, currency: String = "INR") =
        TransactionEntity(
            id = 0, amount = BigDecimal(amount), merchantName = payee, category = category, transactionType = type,
            dateTime = LocalDate.of(2026, 11, 3).atTime(9, 0), currency = currency, transactionHash = payee + amount
        )

    private val food = List(6) { tx("Cafe", "300", "Food") }
    private val rent = tx("Landlord", "20000", "Rent")

    private fun oneOffs(group: BudgetWithCategories, vararg extra: TransactionEntity) = runBlocking {
        budgetOneOffs(group, (food + extra).map { TransactionWithSplits(it, emptyList()) }, emptyMap(), 10, PayeeHistory.EMPTY) { from, amount ->
            when (from) { "INR" -> amount; "USD" -> amount * BigDecimal(80); else -> null }
        }.toInt()
    }

    @Test
    fun `counts what the budget counts`() {
        assertEquals(20000, oneOffs(budget(), rent))
        assertEquals(20000, oneOffs(budget("Food", "Rent"), rent))
        assertEquals(0, oneOffs(budget("Food"), rent))
        assertEquals(0, oneOffs(budget(), rent.copy(transactionType = TransactionType.INVESTMENT)))
        assertEquals(0, oneOffs(budget(), rent.copy(transactionType = TransactionType.TRANSFER)))
    }

    @Test
    fun `converts, and leaves out a payment with no rate`() {
        assertEquals(24000, oneOffs(budget(), tx("Hotel", "300", "Travel", currency = "USD")))
        assertEquals(0, oneOffs(budget(), tx("Hotel", "300", "Travel", currency = "XYZ")))
    }

    @Test
    fun `a refund comes off`() {
        val refund = tx("Landlord", "20000", "Refund", TransactionType.INCOME)
            .copy(budgetCategory = "Rent", budgetImpactType = BudgetImpactType.DEDUCT_SPENT)
        assertEquals(0, oneOffs(budget(), rent, refund))
        assertEquals(20000, oneOffs(budget("Food", "Rent"), rent, refund.copy(budgetCategory = "Travel")))
        // A grocery refund isn't the landlord's: the rent still counts once, in full.
        assertEquals(20000, oneOffs(budget(), rent, refund.copy(amount = BigDecimal("300"), budgetCategory = "Food")))
        // The total floors a refund at its category's spend, so nothing comes off for one with none.
        assertEquals(20000, oneOffs(budget(), rent, refund.copy(budgetCategory = "Travel")))
    }
}
