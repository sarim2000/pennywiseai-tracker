package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.RecurringFrequency
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

class RecurringChargeTest {

    @Test
    fun `merchant match ignores case and punctuation, not a suffix`() {
        assertTrue(RecurringCharge.sameMerchant("netflix.com", "NETFLIX.COM"))
        assertTrue(RecurringCharge.sameMerchant("Swiggy One", "SWIGGYONE"))
        assertFalse(RecurringCharge.sameMerchant("Swiggy", "Swiggy One"))
        assertFalse(RecurringCharge.sameMerchant("Netflix", "Spotify"))
        assertFalse(RecurringCharge.sameMerchant("", ""))
    }

    @Test
    fun `a charge pays the cycle from a few days before it is due`() {
        val due = LocalDate.of(2026, 12, 1)
        assertFalse(RecurringCharge.canPayCycle(due, LocalDate.of(2026, 11, 10)))
        assertFalse(RecurringCharge.canPayCycle(due, LocalDate.of(2026, 11, 25)))
        assertTrue(RecurringCharge.canPayCycle(due, LocalDate.of(2026, 11, 26)))
        // Overdue (schedule fell behind) still matches.
        assertTrue(RecurringCharge.canPayCycle(due, LocalDate.of(2027, 2, 1)))
        assertTrue(RecurringCharge.canPayCycle(null, LocalDate.of(2026, 11, 10)))
    }

    @Test
    fun `amount match is a symmetric 5 percent band`() {
        assertTrue(RecurringCharge.sameAmount(BigDecimal("100"), BigDecimal("104.99")))
        assertTrue(RecurringCharge.sameAmount(BigDecimal("104.99"), BigDecimal("100")))
        assertFalse(RecurringCharge.sameAmount(BigDecimal("15.49"), BigDecimal("17.99")))
    }

    @Test
    fun `gap between charges maps to a billing cycle`() {
        assertEquals("Weekly", RecurringCharge.cycleForGap(7))
        assertEquals("Monthly", RecurringCharge.cycleForGap(28))
        assertEquals("Monthly", RecurringCharge.cycleForGap(31))
        assertEquals("Quarterly", RecurringCharge.cycleForGap(91))
        assertEquals("Annual", RecurringCharge.cycleForGap(365))
        assertNull(RecurringCharge.cycleForGap(3))
        assertNull(RecurringCharge.cycleForGap(50))
    }

    private val due = LocalDate.of(2026, 11, 24)

    @Test
    fun `a new price near the due date is a price change`() {
        assertTrue(RecurringCharge.isPriceChange(BigDecimal("15.49"), due, BigDecimal("17.99"), due))
        assertTrue(RecurringCharge.isPriceChange(BigDecimal("15.49"), due, BigDecimal("12.99"), due.plusDays(5)))
        assertTrue(RecurringCharge.isPriceChange(BigDecimal("100"), due, BigDecimal("200"), due.minusDays(5)))
        assertTrue(RecurringCharge.isPriceChange(BigDecimal("100"), due, BigDecimal("50"), due))
    }

    @Test
    fun `same amount, far from due date or wild amount is not a price change`() {
        // Same price is a plain match, not a change.
        assertFalse(RecurringCharge.isPriceChange(BigDecimal("15.49"), due, BigDecimal("15.49"), due))
        assertFalse(RecurringCharge.isPriceChange(BigDecimal("15.49"), due, BigDecimal("17.99"), due.plusDays(6)))
        assertFalse(RecurringCharge.isPriceChange(BigDecimal("15.49"), due, BigDecimal("17.99"), due.minusDays(6)))
        assertFalse(RecurringCharge.isPriceChange(BigDecimal("100"), due, BigDecimal("200.01"), due))
        assertFalse(RecurringCharge.isPriceChange(BigDecimal("100"), due, BigDecimal("49.99"), due))
        assertFalse(RecurringCharge.isPriceChange(BigDecimal("15.49"), null, BigDecimal("17.99"), due))
    }

    @Test
    fun `the due date around a charge catches up a schedule a missed new price left behind`() {
        val jan10 = LocalDate.of(2027, 1, 10)
        // Unconfirmed: the stored date stays on Jan 10, a month before the next charge.
        assertEquals(LocalDate.of(2027, 2, 10), RecurringCharge.dueAround(jan10, "Monthly", LocalDate.of(2027, 2, 10)))
        assertTrue(
            RecurringCharge.isPriceChange(
                BigDecimal("240"),
                RecurringCharge.dueAround(jan10, "Monthly", LocalDate.of(2027, 2, 12)),
                BigDecimal("300"),
                LocalDate.of(2027, 2, 12)
            )
        )
        // Several cycles behind, and on the window's edges.
        assertEquals(LocalDate.of(2027, 4, 10), RecurringCharge.dueAround(jan10, "Monthly", LocalDate.of(2027, 4, 5)))
        assertEquals(LocalDate.of(2027, 4, 10), RecurringCharge.dueAround(jan10, "Monthly", LocalDate.of(2027, 4, 15)))
        // Mid-cycle: the next payment, too far off for a price change.
        val midCycle = LocalDate.of(2027, 2, 25)
        assertEquals(LocalDate.of(2027, 3, 10), RecurringCharge.dueAround(jan10, "Monthly", midCycle))
        assertFalse(
            RecurringCharge.isPriceChange(
                BigDecimal("240"), RecurringCharge.dueAround(jan10, "Monthly", midCycle), BigDecimal("300"), midCycle
            )
        )
        // A schedule ahead of the charge (paid, then an older SMS re-read) stays put.
        assertEquals(LocalDate.of(2027, 3, 10), RecurringCharge.dueAround(LocalDate.of(2027, 3, 10), "Monthly", jan10))
        assertNull(RecurringCharge.dueAround(null, "Monthly", jan10))
    }

    @Test
    fun `a new price is the same merchant and currency, near its cycle, unsettled`() {
        val bill = SubscriptionEntity(
            id = 1, merchantName = "Synthetic Stream", amount = BigDecimal("240"), currency = "EGP",
            nextPaymentDate = LocalDate.of(2027, 1, 10), billingCycle = "Monthly", lastPaidAt = LocalDate.of(2026, 12, 10),
        )
        fun charge(id: Long, on: LocalDate, amount: String = "300", currency: String = "EGP", merchant: String = "SYNTHETIC STREAM") =
            TransactionEntity(
                id = id, amount = BigDecimal(amount), merchantName = merchant, category = "Entertainment",
                transactionType = TransactionType.EXPENSE, dateTime = on.atStartOfDay(), transactionHash = "h$id", currency = currency,
            )
        val feb10 = LocalDate.of(2027, 2, 10)
        assertTrue(RecurringCharge.isNewPriceFor(bill, charge(1, feb10)))
        assertFalse(RecurringCharge.isNewPriceFor(bill, charge(2, feb10, currency = "USD")))
        assertFalse(RecurringCharge.isNewPriceFor(bill, charge(3, feb10, merchant = "Other Shop")))
        assertFalse(RecurringCharge.isNewPriceFor(bill, charge(4, feb10, amount = "240")))
        // Like the payment matcher, the account doesn't matter: a bank often sends a
        // bill's charge from a linked card, or with no number at all.
        val tied = bill.copy(bankName = "Synthetic Bank", accountLast4 = "1111")
        assertTrue(RecurringCharge.isNewPriceFor(tied, charge(9, feb10).copy(bankName = "Synthetic Bank", accountNumber = "2222")))
        assertTrue(RecurringCharge.isNewPriceFor(tied, charge(9, feb10)))
        assertFalse(RecurringCharge.isNewPriceFor(bill.copy(direction = com.pennywiseai.tracker.data.database.entity.SubscriptionDirection.INCOME), charge(5, feb10)))

        // The newest unsettled one: not one already on a bill, nor one before the last payment.
        val jan10 = LocalDate.of(2027, 1, 10)
        val charges = listOf(charge(6, jan10), charge(7, feb10), charge(8, LocalDate.of(2027, 3, 11)).copy(isRecurring = true))
        assertEquals(7L, RecurringCharge.pendingNewPrice(bill, charges, listOf(bill))?.id)
        assertNull(RecurringCharge.pendingNewPrice(bill.copy(lastPaidAt = feb10), charges, listOf(bill)))
    }

    private val mar10 = LocalDate.of(2027, 3, 10)
    private fun bill(id: Long, amount: String, due: LocalDate? = mar10, cycle: String = "Monthly") = SubscriptionEntity(
        id = id, merchantName = "Synthetic Telecom", amount = BigDecimal(amount), currency = "EGP",
        nextPaymentDate = due, billingCycle = cycle,
    )

    private fun paid(id: Long, amount: String, on: LocalDate) = TransactionEntity(
        id = id, amount = BigDecimal(amount), merchantName = "Synthetic Telecom", category = "Bills",
        transactionType = TransactionType.EXPENSE, dateTime = on.atStartOfDay(), transactionHash = "p$id", currency = "EGP",
    )

    @Test
    fun `another bill's own payment is not a new price`() {
        val small = bill(1, "130")
        val big = bill(2, "200")
        val payment = listOf(paid(1, "200", mar10))
        assertNull(RecurringCharge.pendingNewPrice(small, payment, listOf(small, big)))
        // Also once that bill has moved on a cycle, as paying it does.
        val moved = big.copy(nextPaymentDate = LocalDate.of(2027, 4, 10), lastPaidAt = mar10)
        assertNull(RecurringCharge.pendingNewPrice(small, payment, listOf(small, moved)))
        // Neither one's price: a new price for either. An annual bill due months away can't claim it.
        assertEquals(1L, RecurringCharge.pendingNewPrice(small, listOf(paid(1, "160", mar10)), listOf(small, big))?.id)
        val annual = bill(3, "200", LocalDate.of(2027, 9, 10), "Annual")
        assertEquals(1L, RecurringCharge.pendingNewPrice(small, payment, listOf(small, annual))?.id)
    }

    @Test
    fun `the sheet offers the bill's price on any day and another price only near its due date`() {
        val sub = bill(1, "100")
        val midCycle = LocalDate.of(2027, 2, 22)
        val own = paid(1, "100", midCycle)
        val annualSwitch = paid(2, "1000", LocalDate.of(2027, 3, 8))
        // An ordinary purchase at the same shop, nowhere near the due date.
        val purchase = paid(3, "80", midCycle)
        assertEquals(listOf(own, annualSwitch), RecurringCharge.linkCandidates(sub, listOf(annualSwitch, purchase, own), listOf(sub), 5))
        // The window's edges, and a schedule left a cycle behind.
        assertEquals(1, RecurringCharge.linkCandidates(sub, listOf(paid(4, "80", LocalDate.of(2027, 3, 15))), listOf(sub), 5).size)
        assertEquals(0, RecurringCharge.linkCandidates(sub, listOf(paid(4, "80", LocalDate.of(2027, 3, 16))), listOf(sub), 5).size)
        assertEquals(1, RecurringCharge.linkCandidates(sub, listOf(paid(4, "80", LocalDate.of(2027, 4, 9))), listOf(sub), 5).size)
        // Nothing scheduled: only the bill's own price.
        assertEquals(listOf(own), RecurringCharge.linkCandidates(sub.copy(nextPaymentDate = null), listOf(annualSwitch, own), listOf(sub), 5))
        // Newer purchases near the due date don't push the bill's own payment out.
        val busy = (10L..16L).map { paid(it, "50", mar10) }
        assertEquals(own, RecurringCharge.linkCandidates(sub, busy + own, listOf(sub), 5).first())
        assertEquals(5, RecurringCharge.linkCandidates(sub, busy + own, listOf(sub), 5).size)
        // Income is never paid by an expense.
        val salary = sub.copy(direction = com.pennywiseai.tracker.data.database.entity.SubscriptionDirection.INCOME)
        assertEquals(emptyList<TransactionEntity>(), RecurringCharge.linkCandidates(salary, listOf(own), listOf(sub), 5))
    }

    @Test
    fun `a sibling with no account, or a charge without a number, still claims its payment`() {
        val small = bill(1, "130")
        val moved = bill(2, "200", LocalDate.of(2027, 4, 10)).copy(lastPaidAt = mar10)
        val charge = paid(1, "200", mar10).copy(bankName = "Synthetic Bank", accountNumber = "1234")
        fun offered(sibling: SubscriptionEntity, payment: TransactionEntity = charge) =
            RecurringCharge.pendingNewPrice(small, listOf(payment), listOf(small, sibling))

        assertNull(offered(moved.copy(bankName = "Manual Entry")))
        assertNull(offered(moved.copy(bankName = "Synthetic Bank", accountLast4 = "1234")))
        assertNull(offered(moved.copy(bankName = "Synthetic Bank", accountLast4 = "1234"), charge.copy(accountNumber = null)))
        // Another bank, or another number: not that bill's payment.
        assertEquals(charge, offered(moved.copy(bankName = "Other Synthetic Bank")))
        assertEquals(charge, offered(moved.copy(bankName = "Synthetic Bank", accountLast4 = "9876")))
        // Only here: paying a bill without asking still needs its account.
        assertFalse(RecurringCharge.couldBePaidFrom(moved.copy(bankName = "Manual Entry"), charge))
    }

    @Test
    fun `the sheet leaves out another bill's payment but keeps a new price`() {
        val small = bill(1, "130")
        val big = bill(2, "200")
        val bigPayment = paid(1, "200", mar10)
        val newPrice = paid(2, "160", mar10)
        val offered = RecurringCharge.linkCandidates(small, listOf(bigPayment, newPrice), listOf(small, big), 5)
        assertEquals(listOf(newPrice), offered)
        // Two bills at one price: either can take the charge.
        val twin = bill(3, "130")
        val own = paid(3, "130", mar10)
        assertEquals(listOf(own), RecurringCharge.linkCandidates(small, listOf(own), listOf(small, twin), 5))
    }

    @Test
    fun `charges at the bill's price don't push a plan switch off the sheet`() {
        val sub = bill(1, "100")
        val own = (10L..15L).map { paid(it, "100", mar10) }
        val annual = paid(1, "1000", mar10)
        assertEquals(own.take(4) + annual, RecurringCharge.linkCandidates(sub, own + annual, listOf(sub), 5))
        assertEquals(own.take(5), RecurringCharge.linkCandidates(sub, own, listOf(sub), 5))
    }

    @Test
    fun `a new plan drops the old payment count and scales a fixed share`() {
        val old = bill(1, "130").copy(totalPayments = 12, paymentsMade = 11, myShareAmount = BigDecimal("65"))
        val annual = RecurringCharge.onNewPlan(old, BigDecimal("1300"), "Annual")
        assertNull(annual.totalPayments)
        assertEquals(0, annual.paymentsMade)
        assertEquals(BigDecimal("650.00"), annual.myShareAmount)
        // Its first payment doesn't end it.
        assertEquals(SubscriptionState.ACTIVE, RecurringCharge.afterPayment(annual, mar10, mar10.plusYears(1)).state)

        // Rounded to the currency's own decimals.
        val thirds = bill(1, "3").copy(currency = "JOD", myShareAmount = BigDecimal("1"))
        assertEquals(BigDecimal("6.667"), RecurringCharge.onNewPlan(thirds, BigDecimal("20"), "Annual").myShareAmount)
        // A share left above the bill counts as the whole bill; no share stays none; a free plan can't be scaled.
        assertEquals(BigDecimal("1300.00"), RecurringCharge.onNewPlan(old.copy(myShareAmount = BigDecimal("150")), BigDecimal("1300"), "Annual").myShareAmount)
        assertNull(RecurringCharge.onNewPlan(old.copy(myShareAmount = null), BigDecimal("1300"), "Annual").myShareAmount)
        val free = old.copy(amount = BigDecimal.ZERO)
        assertEquals(BigDecimal("65"), RecurringCharge.onNewPlan(free, BigDecimal("1300"), "Annual").myShareAmount)
    }

    @Test
    fun `re-tap guard refuses a second payment but not the next cycle`() {
        val mar10 = LocalDate.of(2026, 3, 10)
        val mar15 = LocalDate.of(2026, 3, 15)
        val mar30 = LocalDate.of(2026, 3, 30)
        val apr10 = LocalDate.of(2026, 4, 10)
        // Due Mar 10, paid late Mar 30 -> next Apr 10. A second tap that day is a re-tap.
        assertTrue(RecurringCharge.isRetap(mar30, LocalDate.of(2026, 4, 30), apr10, mar30))
        // Paid late Mar 15: the Apr 10 bill can still be paid on time, or a few days early.
        assertFalse(RecurringCharge.isRetap(mar15, LocalDate.of(2026, 4, 15), apr10, apr10))
        assertFalse(RecurringCharge.isRetap(mar15, LocalDate.of(2026, 4, 15), apr10, LocalDate.of(2026, 4, 7)))
        assertTrue(RecurringCharge.isRetap(mar15, LocalDate.of(2026, 4, 15), apr10, LocalDate.of(2026, 4, 6)))
        // Paid on time: a tap the same day is a re-tap.
        assertTrue(RecurringCharge.isRetap(mar10, apr10, apr10, mar10))
        // Weekly, due Nov 19, paid Nov 23 -> next Nov 26 is due soon, but a second tap is still a re-tap.
        val nov23 = LocalDate.of(2026, 11, 23)
        val nov26 = LocalDate.of(2026, 11, 26)
        assertTrue(RecurringCharge.isRetap(nov23, LocalDate.of(2026, 11, 30), nov26, nov23))
        assertFalse(RecurringCharge.isRetap(nov23, LocalDate.of(2026, 11, 30), nov26, nov26))
    }

    @Test
    fun `the next payment shown keeps today and moves past dates on a month at a time`() {
        val today = LocalDate.of(2026, 11, 16)
        assertEquals(today, RecurringCharge.nextPaymentShown(today, "Monthly", today))
        assertEquals(LocalDate.of(2026, 12, 10), RecurringCharge.nextPaymentShown(LocalDate.of(2026, 10, 10), "Monthly", today))
        assertEquals(LocalDate.of(2026, 11, 20), RecurringCharge.nextPaymentShown(LocalDate.of(2026, 11, 20), "Monthly", today))
    }

    @Test
    fun `the next payment shown moves on by the subscription's own cycle`() {
        val today = LocalDate.of(2026, 11, 17)
        // Weekly: Nov 13 is next due Nov 20, not Dec 13.
        assertEquals(LocalDate.of(2026, 11, 20), RecurringCharge.nextPaymentShown(LocalDate.of(2026, 11, 13), "Weekly", today))
        // Annual: a missed March date is next due next March, with no monthly dates between.
        assertEquals(LocalDate.of(2027, 3, 5), RecurringCharge.nextPaymentShown(LocalDate.of(2026, 3, 5), "Annual", today))
        assertEquals(LocalDate.of(2027, 2, 1), RecurringCharge.nextPaymentShown(LocalDate.of(2026, 11, 1), "Quarterly", today))
        // Due today stays today, whatever the cycle.
        assertEquals(today, RecurringCharge.nextPaymentShown(today, "Weekly", today))
    }

    @Test
    fun `a template's next run keeps today and steps an overdue one past today on its own day`() {
        val today = LocalDate.of(2026, 11, 16)
        fun monthly(next: LocalDate) =
            RecurringTransactionEntity(frequency = RecurringFrequency.MONTHLY, dayOfMonth = 31, nextDueDate = next)
        assertEquals(today, RecurringCharge.nextTemplateRun(monthly(today), today))
        assertEquals(LocalDate.of(2026, 11, 20), RecurringCharge.nextTemplateRun(monthly(LocalDate.of(2026, 11, 20)), today))
        // Overdue since Sep 30: Oct 31 is past too, so the next run is Nov 30, not Nov 16.
        assertEquals(LocalDate.of(2026, 11, 30), RecurringCharge.nextTemplateRun(monthly(LocalDate.of(2026, 9, 30)), today))
        val weekly = RecurringTransactionEntity(frequency = RecurringFrequency.WEEKLY, nextDueDate = LocalDate.of(2026, 11, 9))
        assertEquals(LocalDate.of(2026, 11, 23), RecurringCharge.nextTemplateRun(weekly, today))
    }

    @Test
    fun `a month-end payment lands on February's last day and comes back to the 31st`() {
        val jan31 = LocalDate.of(2027, 1, 31)
        assertEquals(LocalDate.of(2027, 2, 28), RecurringCharge.nextPaymentShown(jan31, "Monthly", LocalDate.of(2027, 2, 10)))
        assertEquals(
            LocalDate.of(2028, 2, 29),
            RecurringCharge.nextPaymentShown(LocalDate.of(2028, 1, 31), "Monthly", LocalDate.of(2028, 2, 10)),
        )
        assertEquals(LocalDate.of(2027, 3, 31), RecurringCharge.nextPaymentShown(jan31, "Monthly", LocalDate.of(2027, 3, 1)))
    }

    @Test
    fun `advance moves by the cycle, either way`() {
        val date = LocalDate.of(2026, 11, 13)
        assertEquals(LocalDate.of(2026, 11, 20), RecurringCharge.advance(date, "Weekly"))
        assertEquals(LocalDate.of(2026, 11, 6), RecurringCharge.advance(date, "WEEKLY", -1))
        assertEquals(LocalDate.of(2027, 5, 13), RecurringCharge.advance(date, "Semi-Annual"))
        assertEquals(LocalDate.of(2027, 11, 13), RecurringCharge.advance(date, "Yearly"))
        assertEquals(LocalDate.of(2026, 12, 13), RecurringCharge.advance(date, "Fortnightly"))
    }

    @Test
    fun `a charge pays only from every part of the account the bill names`() {
        fun sub(bank: String?, last4: String?) = SubscriptionEntity(
            merchantName = "Streamer", amount = BigDecimal("100"), nextPaymentDate = null, bankName = bank, accountLast4 = last4,
        )
        fun charge(bank: String?, account: String?) = TransactionEntity(
            amount = BigDecimal("100"), merchantName = "Streamer", category = "Bills", transactionType = TransactionType.EXPENSE,
            dateTime = LocalDate.of(2026, 11, 17).atStartOfDay(), transactionHash = "h", bankName = bank, accountNumber = account,
        )
        assertTrue(RecurringCharge.couldBePaidFrom(sub("Bank A", "1111"), charge("bank a", "1111")))
        assertFalse(RecurringCharge.couldBePaidFrom(sub("Bank A", "1111"), charge("Bank A", "2222")))
        assertFalse(RecurringCharge.couldBePaidFrom(sub("Bank A", "1111"), charge("Bank B", "1111")))
        // Missing on the charge: not enough to pay an account-tied bill.
        assertFalse(RecurringCharge.couldBePaidFrom(sub("Bank A", "1111"), charge("Bank A", null)))
        assertFalse(RecurringCharge.couldBePaidFrom(sub("Bank A", "1111"), charge(null, null)))
        assertFalse(RecurringCharge.couldBePaidFrom(sub("Bank A", null), charge(null, "1111")))
        // Only what the bill names has to match.
        assertTrue(RecurringCharge.couldBePaidFrom(sub("Bank A", null), charge("Bank A", "2222")))
        assertTrue(RecurringCharge.couldBePaidFrom(sub(null, null), charge(null, null)))
    }

    private fun plan(total: Int?, made: Int) = SubscriptionEntity(
        merchantName = "Synthetic EMI", amount = BigDecimal("1500.50"), currency = "INR",
        nextPaymentDate = LocalDate.of(2026, 12, 5), totalPayments = total, paymentsMade = made,
    )

    @Test
    fun `a payment on a plan counts and moves the schedule until the last one`() {
        val paid = LocalDate.of(2026, 12, 5)
        val next = LocalDate.of(2027, 1, 5)

        val third = RecurringCharge.afterPayment(plan(total = 12, made = 2), paid, next)
        assertEquals(3, third.paymentsMade)
        assertEquals(next, third.nextPaymentDate)
        assertEquals(paid, third.lastPaidAt)
        assertEquals(SubscriptionState.ACTIVE, third.state)
    }

    @Test
    fun `the last payment ends the plan without moving its date on`() {
        val paid = LocalDate.of(2026, 12, 5)

        val last = RecurringCharge.afterPayment(plan(total = 12, made = 11), paid, LocalDate.of(2027, 1, 5))

        assertEquals(12, last.paymentsMade)
        assertEquals(SubscriptionState.ENDED, last.state)
        assertEquals(LocalDate.of(2026, 12, 5), last.nextPaymentDate)
        assertEquals(paid, last.lastPaidAt)
    }

    @Test
    fun `a bill with no end only moves on and counts nothing`() {
        val next = LocalDate.of(2027, 1, 5)

        val after = RecurringCharge.afterPayment(plan(total = null, made = 0), LocalDate.of(2026, 12, 5), next)

        assertEquals(0, after.paymentsMade)
        assertEquals(next, after.nextPaymentDate)
        assertEquals(SubscriptionState.ACTIVE, after.state)
    }

    @Test
    fun `what's left is one payment for each still to make`() {
        assertEquals(BigDecimal("13504.50"), RecurringCharge.amountLeft(plan(total = 12, made = 3)))
        assertEquals(0, BigDecimal.ZERO.compareTo(RecurringCharge.amountLeft(plan(total = 12, made = 12))))
        // A plan shortened below what's been paid owes nothing, never a negative amount.
        assertEquals(0, BigDecimal.ZERO.compareTo(RecurringCharge.amountLeft(plan(total = 2, made = 3))))
        assertNull(RecurringCharge.amountLeft(plan(total = null, made = 0)))
    }

    @Test
    fun `a plan ends in its last payment's month`() {
        val today = LocalDate.of(2026, 12, 10)
        // Next is 5 Dec 2026 and 9 are left: the ninth falls 8 months on.
        assertEquals(YearMonth.of(2027, 8), RecurringCharge.lastPaymentMonth(plan(total = 12, made = 3), today))
        assertEquals(YearMonth.of(2026, 12), RecurringCharge.lastPaymentMonth(plan(total = 12, made = 11), today))
        assertEquals(YearMonth.of(2028, 12), RecurringCharge.lastPaymentMonth(plan(total = 12, made = 3).copy(billingCycle = "Quarterly"), today))
        assertNull(RecurringCharge.lastPaymentMonth(plan(total = 12, made = 12), today))
        assertNull(RecurringCharge.lastPaymentMonth(plan(total = null, made = 0), today))
        assertNull(RecurringCharge.lastPaymentMonth(plan(total = 12, made = 3).copy(nextPaymentDate = null), today))
        // Two left from 5 Dec is January, already over in March: some weren't recorded, so no end is named.
        assertEquals(YearMonth.of(2027, 1), RecurringCharge.lastPaymentMonth(plan(total = 12, made = 10), LocalDate.of(2027, 1, 31)))
        assertNull(RecurringCharge.lastPaymentMonth(plan(total = 12, made = 10), LocalDate.of(2027, 3, 1)))
    }

    @Test
    fun `a plan added 3 payments in owes 9 and counts on from 3`() {
        val midWay = plan(total = 12, made = 3)

        assertEquals(BigDecimal("1500.50").multiply(BigDecimal(9)), RecurringCharge.amountLeft(midWay))
        val fourth = RecurringCharge.afterPayment(midWay, LocalDate.of(2026, 12, 5), LocalDate.of(2027, 1, 5))
        assertEquals(4, fourth.paymentsMade)
        assertEquals(SubscriptionState.ACTIVE, fourth.state)
        assertEquals(BigDecimal("1500.50").multiply(BigDecimal(8)), RecurringCharge.amountLeft(fourth))
    }

    @Test
    fun `a new plan's first payment counts each cycle from the charge`() {
        val jan31 = java.time.LocalDate.of(2027, 1, 31)
        // One cycle at least, even when that's already in the future.
        assertEquals(java.time.LocalDate.of(2027, 2, 28), RecurringCharge.firstCycleFrom(jan31, "Monthly", jan31))
        // Caught up to today from the charge, not from Feb 28: Mar 31, not Mar 28.
        assertEquals(
            java.time.LocalDate.of(2027, 3, 31),
            RecurringCharge.firstCycleFrom(jan31, "Monthly", java.time.LocalDate.of(2027, 3, 1)),
        )
        // A payment due today stays today.
        assertEquals(
            java.time.LocalDate.of(2027, 2, 14),
            RecurringCharge.firstCycleFrom(java.time.LocalDate.of(2027, 1, 31), "Weekly", java.time.LocalDate.of(2027, 2, 14)),
        )
    }
}
