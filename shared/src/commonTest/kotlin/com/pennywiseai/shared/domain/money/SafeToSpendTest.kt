package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedAccountItem
import com.pennywiseai.shared.SharedBudgetCategoryBreakdown
import com.pennywiseai.shared.SharedBudgetItem
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.domain.cards.CardStatementPayments
import com.pennywiseai.shared.domain.cards.SharedCardStatementStatus
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SafeToSpendTest {
    private val today = LocalDate(2028, 2, 24)
    private val through = LocalDate(2028, 2, 29)
    private val now = today.civilMillis()

    @Test
    fun talliesDaysAndSignedAmountsInEachCurrencyWithTheTightestEligibleBudget() {
        val result = SafeToSpend.calculate(today, through, now,
            accounts = listOf(account("Savings", "JOD", 5_000), account("Checking", "JOD", -200), account("Wallet", "USD", 50)),
            bills = listOf(bill("now", "JOD", 650, 24), bill("month end", "JOD", 550, 29), bill("old card", "USD", 75, 20, isCard = true)),
            budgets = listOf(
                budget(1, "JOD", 4_000, 1_100), budget(2, "JOD", 2_000, 1_000),
                budget(3, "JOD", 20, 0, group = "TARGET"), budget(4, "JOD", 20, 0).copy(endEpochMillis = now),
                budget(5, "JOD", 20, 0).copy(categoryBreakdowns = listOf(SharedBudgetCategoryBreakdown("Food", 20, 0)))
            ), cardsNeedingStatement = emptyList())
        val jod = result.currencies.first()
        assertEquals("JOD", jod.currency)
        assertEquals(4_800L, jod.balanceMinor)
        assertEquals(1_200L, jod.commitmentsMinor)
        assertEquals(2L, jod.budget?.id)
        assertTrue(jod.isCapped)
        assertEquals(1_000L, jod.amountMinor)
        assertEquals(166L, jod.perDayMinor)
        assertFalse(jod.isPartial)
        val usd = result.currencies.last()
        assertEquals(-25L, usd.amountMinor)
        assertNull(usd.perDayMinor)
        assertNull(usd.budget)
    }

    @Test
    fun unknownBalancesAreUnavailableAndExcludedAccountsNeverBecomeZero() {
        val result = SafeToSpend.calculate(today, through, now, listOf(
            account("Unknown", "JOD", null), account("Hidden", "JOD", 9_000).copy(isExcluded = true),
            account("Confirmed zero", "USD", 0), account("Wallet gap", "USD", -170).copy(isTrackingGap = true)
        ), listOf(bill("USD bill", "USD", 20, 25), bill("JOD bill", "JOD", 20, 25),
            bill("Overdue subscription", "USD", 500, 23)), emptyList(), emptyList())
        val jod = result.currencies.first()
        val usd = result.currencies.last()
        assertNull(jod.balanceMinor)
        assertNull(jod.amountMinor)
        assertTrue(jod.isPartial)
        assertEquals(0L, usd.balanceMinor)
        assertEquals(-20L, usd.amountMinor)
        assertEquals(1, usd.commitments.size)
        assertTrue(usd.isPartial)
    }

    @Test
    fun knownBillsWithoutAnyCashAccountStillExposeMissingCoverage() {
        val row = SafeToSpend.calculate(today, through, now, emptyList(), listOf(bill("Card bill", "jod", 350, 25)),
            emptyList(), emptyList()).currencies.single()
        assertEquals("JOD", row.currency)
        assertNull(row.amountMinor)
        assertEquals(350L, row.commitmentsMinor)
        assertTrue(row.isPartial)
    }

    @Test
    fun reportedAvailableCreditIsNotAnOutstandingBalance() {
        val card = SharedCardEntity(bankName = "Sample Card", cardLast4 = "1001", currency = "AED",
            createdAtEpochMillis = 0, updatedAtEpochMillis = 0, reportedAvailableCreditMinor = 800_000,
            reportedAvailableCreditAtEpochMillis = now)
        val status = CardStatementPayments.statuses(listOf(card), emptyList(), emptyList(), emptyList(), today, TimeZone.UTC).single()
        assertTrue(status.needsStatement)
        assertTrue(status.isPartial)
        assertNull(status.remainingMinor)
    }

    @Test
    fun overflowNeverBecomesSpendingRoomAndExhaustedBudgetsDoNotMaskShortfalls() {
        val result = SafeToSpend.calculate(today, through, now, listOf(
            account("A", "JPY", Long.MAX_VALUE), account("B", "JPY", 1), account("A", "USD", 2), account("A", "JOD", 100)
        ), listOf(bill("USD bill", "USD", 40, 25)), listOf(budget(1, "USD", 2, 3), budget(2, "JOD", 2, 3)), emptyList())
        assertEquals(0L, result.currencies.first { it.currency == "JOD" }.amountMinor)
        assertEquals(-38L, result.currencies.first { it.currency == "USD" }.amountMinor)
        assertNull(result.currencies.first { it.currency == "JPY" }.amountMinor)
    }

    @Test
    fun nextSubscriptionsAndReconciledCardBillsUseTheirOwnDueDates() {
        val card = SharedCardEntity(
            id = 1, cardLast4 = "1001", bankName = "Test Card", currency = "USD",
            createdAtEpochMillis = 0, updatedAtEpochMillis = 0, statementDay = 24, dueDay = 29
        )
        val statement = SharedCardStatementStatus(
            cardId = 1, bankName = card.bankName, cardLast4 = card.cardLast4, currency = "USD",
            statementDateEpochMillis = day(24), statementAmountMinor = 750, paidMinor = 250, remainingMinor = 500,
            dueDateEpochMillis = day(29), isOverdue = false, needsStatement = false, isPartial = false
        )
        val weekly = SharedSubscriptionEntity(
            id = 2, merchantName = "Test Weekly", amountMinor = 100, currency = "USD", billingCadence = "WEEKLY",
            nextPaymentEpochMillis = day(24), createdAtEpochMillis = 0, updatedAtEpochMillis = 0
        )
        val (bills, gaps) = SafeToSpend.commitments(today, through, TimeZone.UTC, listOf(
            weekly,
            weekly.copy(id = 3, bankName = card.bankName, accountLast4 = card.cardLast4),
            weekly.copy(id = 4, bankName = card.bankName, accountLast4 = card.cardLast4, nextPaymentEpochMillis = day(25)),
            weekly.copy(id = 5, nextPaymentEpochMillis = day(23)),
            weekly.copy(id = 6, direction = "INCOME")
        ), listOf(card), listOf(statement))
        assertEquals(listOf(500L, 100L), bills.map { it.amountMinor })
        assertEquals(listOf(day(29), day(24)), bills.map { it.dueOn })
        assertEquals(listOf(null, 2L), bills.map { it.subscriptionId })
        assertTrue(gaps.isEmpty())

        val missing = statement.copy(needsStatement = true, remainingMinor = null, dueDateEpochMillis = null)
        val (_, incomplete) = SafeToSpend.commitments(today, through, TimeZone.UTC, emptyList(), listOf(card), listOf(missing))
        assertEquals(listOf(SafeToSpendCardGap("Test Card", "1001", "USD")), incomplete)
    }

    @Test
    fun distinguishesAccountPlaceholdersFromConfirmedZeroAndCreditFromCash() {
        val raw = SharedAccountBalanceEntity(bankName = "Test Bank", accountLast4 = "1001", timestampEpochMillis = 0,
            balanceMinor = 0, currency = "JOD", createdAtEpochMillis = 0)
        val item = account("Test Bank", "JOD", 0).account
        assertNull(SafeToSpend.account(raw, item, emptySet()).amountMinor)
        assertEquals(0L, SafeToSpend.account(raw.copy(transactionId = 1), item, emptySet()).amountMinor)
        assertFalse(SafeToSpend.isSpendable(raw.copy(isCreditCard = true)))
        assertFalse(SafeToSpend.isSpendable(raw.copy(accountType = "LOAN")))
        assertTrue(SafeToSpend.account(raw.copy(accountType = "CASH", balanceMinor = -10), item, emptySet()).isTrackingGap)
        assertFalse(SafeToSpend.account(raw.copy(accountType = "CURRENT", balanceMinor = -10), item, emptySet()).isTrackingGap)
    }

    @Test
    fun inactiveCardsKeepActualDebtWithoutProjectingNewSubscriptionCharges() {
        val card = SharedCardEntity(
            id = 1, cardLast4 = "1001", bankName = "Test Card", currency = "USD", isActive = false,
            createdAtEpochMillis = 0, updatedAtEpochMillis = 0, statementDay = 26, dueDay = 29
        )
        val outstanding = SharedCardStatementStatus(
            cardId = card.id, bankName = card.bankName, cardLast4 = card.cardLast4, currency = "USD",
            statementDateEpochMillis = day(20), statementAmountMinor = 500, paidMinor = 100, remainingMinor = 400,
            dueDateEpochMillis = day(24), isOverdue = false, needsStatement = false, isPartial = false
        )
        val expense = SharedSubscriptionEntity(
            id = 2, merchantName = "Test Subscription", amountMinor = 100, currency = "USD",
            bankName = " test card ", accountLast4 = card.cardLast4, nextPaymentEpochMillis = day(26),
            createdAtEpochMillis = 0, updatedAtEpochMillis = 0
        )
        val (unpaid, gaps) = SafeToSpend.commitments(today, through, TimeZone.UTC, listOf(expense), listOf(card), listOf(outstanding))
        assertEquals(listOf(400L), unpaid.map { it.amountMinor })
        assertNull(unpaid.single().subscriptionId)
        assertTrue(gaps.isEmpty())

        val (fullyPaid, _) = SafeToSpend.commitments(today, through, TimeZone.UTC, listOf(expense), listOf(card), emptyList())
        assertTrue(fullyPaid.isEmpty())

        val otherCard = card.copy(id = 3, bankName = "Other Card", isActive = true)
        val (ambiguous, unresolved) = SafeToSpend.commitments(today, through, TimeZone.UTC,
            listOf(expense.copy(bankName = null)), listOf(card, otherCard), emptyList())
        assertTrue(ambiguous.isEmpty())
        assertEquals(setOf(card.bankName, otherCard.bankName), unresolved.map { it.bankName }.toSet())
    }

    private fun day(number: Int) = LocalDate(2028, 2, number).civilMillis()

    private fun account(name: String, currency: String, amount: Long?) = SafeToSpendAccount(
        SharedAccountItem(name, "1001", amount ?: 0L, currency, "SAVINGS", false, 0), amount, false, false
    )

    private fun bill(name: String, currency: String, amount: Long, dueDay: Int, isCard: Boolean = false) = SafeToSpendCommitment(
        name, name, currency, amount, day(dueDay), cardLast4 = "1001".takeIf { isCard }
    )

    private fun budget(id: Long, currency: String, limit: Long, spent: Long, group: String = "LIMIT") = SharedBudgetItem(
        id, "Test Budget", limit, spent, "MONTHLY", group, currency, true, emptyList(), day(1), through.civilMillis()
    )
}
