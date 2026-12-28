package com.pennywiseai.tracker.domain.refund

import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.rules.MoneyBack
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
        assertFalse(MoneyBack.editBreaksLinks(purchase, purchase.copy(amount = bd("450"), merchantName = "Renamed"), asPurchase))
        assertTrue(MoneyBack.editBreaksLinks(purchase, purchase.copy(amount = bd("400")), asPurchase))
        assertTrue(MoneyBack.editBreaksLinks(purchase, purchase.copy(currency = "USD"), asPurchase))
        assertTrue(MoneyBack.editBreaksLinks(purchase, purchase.copy(transactionType = TransactionType.INCOME), asPurchase))
        assertTrue(MoneyBack.editBreaksLinks(purchase, purchase.copy(loanId = 3), asPurchase))
        val refund = tx(TransactionType.INCOME, "300").copy(refundLinkedTotal = bd("300"))
        assertTrue(MoneyBack.editBreaksLinks(refund, refund.copy(transactionType = TransactionType.TRANSFER), asRefund))
        assertFalse(MoneyBack.editBreaksLinks(tx(TransactionType.EXPENSE, "5"), tx(TransactionType.INCOME, "1"), unlinked))
    }

    @Test
    fun `a linked refund can't move a budget itself`() {
        val refund = tx(TransactionType.INCOME, "100").copy(refundLinkedTotal = bd("40"))
        assertFalse(MoneyBack.editBreaksLinks(refund, refund.copy(merchantName = "Renamed"), asRefund))
        assertTrue(MoneyBack.editBreaksLinks(refund, refund.copy(budgetImpactType = BudgetImpactType.DEDUCT_SPENT, budgetCategory = "Food"), asRefund))
        val plain = tx(TransactionType.INCOME, "100")
        assertFalse(MoneyBack.editBreaksLinks(plain, plain.copy(budgetImpactType = BudgetImpactType.DEDUCT_SPENT), unlinked))
    }

    @Test
    fun `a link to a deleted row still holds currency and type, not an amount`() {
        // The refund is in the trash: the purchase's live total is gone, its link isn't.
        val purchase = tx(TransactionType.EXPENSE, "1000")
        assertTrue(MoneyBack.editBreaksLinks(purchase, purchase.copy(currency = "USD"), asPurchase))
        assertTrue(MoneyBack.editBreaksLinks(purchase, purchase.copy(transactionType = TransactionType.INCOME), asPurchase))
        assertFalse(MoneyBack.editBreaksLinks(purchase, purchase.copy(amount = bd("10")), asPurchase))
        val refund = tx(TransactionType.INCOME, "300")
        assertTrue(MoneyBack.editBreaksLinks(refund, refund.copy(currency = "USD"), asRefund))
        assertFalse(MoneyBack.editBreaksLinks(refund, refund.copy(currency = "egp"), asRefund))
    }

    @Test
    fun `the budget month follows a cycle that doesn't start on the 1st`() {
        fun d(s: String) = java.time.LocalDate.parse(s)
        assertEquals(d("2026-11-01") to d("2026-11-30"), MoneyBackTotals.budgetMonthOf(d("2026-11-26"), 1))
        // From the 25th: the 24th and the 26th are in different budget months.
        assertEquals(d("2026-10-25") to d("2026-11-24"), MoneyBackTotals.budgetMonthOf(d("2026-11-24"), 25))
        assertEquals(d("2026-11-25") to d("2026-12-24"), MoneyBackTotals.budgetMonthOf(d("2026-11-26"), 25))
    }

    @Test
    fun `a purchase that counts in no total can't take money back`() {
        val card = tx(TransactionType.CREDIT, "500")
        assertFalse(MoneyBackTotals.countsInTotals(card, countCreditAsExpense = false, ignoredAccounts = emptySet()))
        assertTrue(MoneyBackTotals.countsInTotals(card, countCreditAsExpense = true, ignoredAccounts = emptySet()))
        val onIgnored = tx(TransactionType.EXPENSE, "500").copy(bankName = "Example Bank", accountNumber = "1234")
        val ignored = setOf(com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore.keyFor("Example Bank", "1234"))
        assertFalse(MoneyBackTotals.countsInTotals(onIgnored, countCreditAsExpense = true, ignoredAccounts = ignored))
        assertTrue(MoneyBackTotals.countsInTotals(onIgnored, countCreditAsExpense = true, ignoredAccounts = emptySet()))
        assertEquals(MoneyBackTotals.Uncounted.CARD_SPEND_NOT_COUNTED, MoneyBackTotals.uncountedReason(card, false, emptySet()))
        assertEquals(MoneyBackTotals.Uncounted.IGNORED_ACCOUNT, MoneyBackTotals.uncountedReason(onIgnored, true, ignored))
        // Excluded from analytics is still allowed: it and its money back both count 0.
        assertTrue(MoneyBackTotals.countsInTotals(tx(TransactionType.EXPENSE, "5").copy(excludedFromAnalytics = true), false, emptySet()))
    }

    private val asPurchase = MoneyBack.LinkSides(asPurchase = true, asRefund = false)
    private val asRefund = MoneyBack.LinkSides(asPurchase = false, asRefund = true)
    private val unlinked = MoneyBack.LinkSides(asPurchase = false, asRefund = false)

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
