package com.pennywiseai.tracker.domain.refund

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class MoneyBackTest {

    @Test
    fun `fill takes each item's capacity until nothing is left`() {
        val shares = MoneyBack.fill(bd("1000"), listOf("a" to bd("300"), "b" to bd("900"), "c" to bd("330")))
        assertEquals(listOf("a" to bd("300"), "b" to bd("700")), shares)
    }

    @Test
    fun `fill skips items with nothing to give and stops at zero`() {
        assertEquals(listOf("b" to bd("50")), MoneyBack.fill(bd("50"), listOf("a" to bd("0"), "b" to bd("80"))))
        assertEquals(emptyList<Pair<String, BigDecimal>>(), MoneyBack.fill(bd("0"), listOf("a" to bd("10"))))
    }

    @Test
    fun `left and free never go below zero`() {
        assertEquals(bd("550"), MoneyBack.leftOn(tx(TransactionType.EXPENSE, "1000").copy(refundedTotal = bd("450"))))
        assertEquals(bd("0"), MoneyBack.leftOn(tx(TransactionType.EXPENSE, "100").copy(refundedTotal = bd("150"))))
        assertEquals(bd("100"), MoneyBack.freeOn(tx(TransactionType.INCOME, "300").copy(refundLinkedTotal = bd("200"))))
    }

    @Test
    fun `split, loan-linked and transfer rows can't be linked`() {
        assertTrue(MoneyBack.canBePurchase(tx(TransactionType.CREDIT, "10")))
        assertTrue(MoneyBack.canBePurchase(tx(TransactionType.EXPENSE, "10").copy(excludedFromAnalytics = true)))
        assertFalse(MoneyBack.canBePurchase(tx(TransactionType.EXPENSE, "10").copy(lentSharesTotal = bd("4"))))
        assertFalse(MoneyBack.canBePurchase(tx(TransactionType.EXPENSE, "10").copy(loanId = 1)))
        assertFalse(MoneyBack.canBePurchase(tx(TransactionType.INCOME, "10")))
        assertTrue(MoneyBack.canBeRefund(tx(TransactionType.INCOME, "10")))
        assertFalse(MoneyBack.canBeRefund(tx(TransactionType.INCOME, "10").copy(transferPairId = "p")))
        assertFalse(MoneyBack.canBeRefund(tx(TransactionType.INCOME, "10").copy(loanId = 2)))
        assertFalse(MoneyBack.canBeRefund(tx(TransactionType.INCOME, "10").copy(isDeleted = true)))
    }

    @Test
    fun `an edit that a linked row can't hold is refused`() {
        val purchase = tx(TransactionType.EXPENSE, "1000").copy(refundedTotal = bd("450"))
        assertFalse(MoneyBack.editBreaksLinks(purchase, purchase.copy(amount = bd("450"), merchantName = "Renamed")))
        assertTrue(MoneyBack.editBreaksLinks(purchase, purchase.copy(amount = bd("400"))))
        assertTrue(MoneyBack.editBreaksLinks(purchase, purchase.copy(currency = "USD")))
        assertTrue(MoneyBack.editBreaksLinks(purchase, purchase.copy(transactionType = TransactionType.INCOME)))
        assertTrue(MoneyBack.editBreaksLinks(purchase, purchase.copy(loanId = 3)))
        val refund = tx(TransactionType.INCOME, "300").copy(refundLinkedTotal = bd("300"))
        assertTrue(MoneyBack.editBreaksLinks(refund, refund.copy(transactionType = TransactionType.TRANSFER)))
        assertFalse(MoneyBack.editBreaksLinks(tx(TransactionType.EXPENSE, "5"), tx(TransactionType.INCOME, "1")))
    }

    private fun bd(v: String) = BigDecimal(v)

    private fun tx(type: TransactionType, amount: String) = TransactionEntity(
        amount = bd(amount),
        merchantName = "Synthetic",
        category = "Others",
        transactionType = type,
        dateTime = LocalDateTime.of(2026, 11, 10, 12, 0),
        transactionHash = "h",
        currency = "EGP",
    )
}
