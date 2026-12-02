package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Editing a row keeps how it counts, unless the edit makes it something that can't count that way. Synthetic values. */
class UpdateManualTransactionUseCaseTest {
    private val transactions = FakeTransactions()
    private val update = UpdateManualTransactionUseCase(transactions)

    private suspend fun refund(): Long = transactions.insert(
        SharedTransaction(
            amountMinor = 20_000, merchantName = "Test Shop", category = "Shopping", currency = "JOD",
            transactionType = SharedTransactionType.INCOME, occurredAtEpochMillis = 0L,
            isRefund = true, excludedFromAnalytics = true
        )
    )

    private fun input(type: SharedTransactionType) = ManualTransactionInput(
        amountMinor = 25_000, merchantName = "Test Shop", category = "Shopping", currency = "JOD", transactionType = type
    )

    @Test
    fun anIncomeEditStaysARefund() = runTest {
        val id = refund()
        update.execute(id, input(SharedTransactionType.INCOME))
        assertEquals(true, transactions.getById(id)?.isRefund)
        assertEquals(true, transactions.getById(id)?.excludedFromAnalytics)
    }

    @Test
    fun aRowEditedIntoAnExpenseStopsBeingARefund() = runTest {
        val id = refund()
        update.execute(id, input(SharedTransactionType.EXPENSE))
        assertEquals(false, transactions.getById(id)?.isRefund)
        // Exclusion fits any type, so it stays.
        assertEquals(true, transactions.getById(id)?.excludedFromAnalytics)
    }
}
