package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PaydayProjectionTest {
    @Test
    fun selectsTheEarliestIncomeInEachCurrencyAndStopsBeforePayday() {
        val today = date("2026-01-03")
        val result = PaydayProjection.calculate(
            today, date("2026-01-31"),
            balances = listOf(PaydayBalance("USD", 200), PaydayBalance("JOD", 2_000)),
            bills = listOf(
                bill("2026-01-04", "USD", 150), bill("2026-01-05", "USD", 75),
                bill("2026-01-06", "USD", 600), bill("2026-01-31", "JOD", 180), bill("2026-02-01", "JOD", 300)
            ),
            incomes = listOf(
                PaydayIncome("Salary", "USD", date("2026-02-01")),
                PaydayIncome("Part-time", "USD", date("2026-01-06")),
                PaydayIncome("Quarterly", "JOD", today.plus(46, DateTimeUnit.DAY))
            )
        ).associateBy { it.currency }

        val usd = result.getValue("USD")
        assertEquals("Part-time", usd.incomeName)
        assertEquals(-25L, usd.lowestMinor)
        assertEquals(date("2026-01-05").civilMillis(), usd.belowZeroFrom)
        assertEquals(2, usd.billsCount)
        val jod = result.getValue("JOD")
        assertNull(jod.incomeOn)
        assertEquals(1_820L, jod.lowestMinor)
        assertEquals(1, jod.billsCount)
    }

    @Test
    fun includesDayFortyFiveAndExcludesBillsOnPaydayToday() {
        val today = date("2028-02-05")
        val next = today.plus(45, DateTimeUnit.DAY)
        val balances = listOf(PaydayBalance("USD", 400L))
        val bills = listOf(PaydayBill("Late card", "USD", 100L, date("2028-02-01"), isStatement = true))
        val later = PaydayProjection.calculate(today, date("2028-02-29"), balances, bills, listOf(PaydayIncome("Pay", "USD", next))).single()
        assertEquals(next.civilMillis(), later.incomeOn)
        assertEquals(300L, later.lowestMinor)
        assertEquals(today.civilMillis(), later.lowestOn)
        val immediate = PaydayProjection.calculate(today, date("2028-02-29"), balances, bills, listOf(PaydayIncome("Pay", "USD", today))).single()
        assertEquals(400L, immediate.lowestMinor)
        assertEquals(0, immediate.billsCount)
    }

    @Test
    fun doesNotInventAZeroForMissingBalancesOrWrapCurrencyArithmetic() {
        val today = date("2026-01-03")
        val bills = listOf(bill("2026-01-03", "USD", 1), bill("2026-01-03", "JOD", 1), bill("2026-01-03", "JPY", 1))
        val results = PaydayProjection.calculate(today, date("2026-01-31"), listOf(
            PaydayBalance("USD", null), PaydayBalance("USD", 0), PaydayBalance("JOD", null),
            PaydayBalance("JPY", Long.MIN_VALUE)
        ), bills, emptyList()).associateBy { it.currency }
        assertEquals(-1L, results.getValue("USD").lowestMinor)
        assertTrue(results.getValue("USD").isPartial)
        assertNull(results.getValue("JOD").balanceMinor)
        assertNull(results.getValue("JOD").lowestMinor)
        assertTrue(results.getValue("JOD").isPartial)
        assertEquals(Long.MIN_VALUE, results.getValue("JPY").balanceMinor)
        assertNull(results.getValue("JPY").lowestMinor)
    }

    @Test
    fun keepsBillsWhenActiveAndInactiveCardsShareAnAmbiguousSuffix() {
        val today = date("2028-02-05")
        val active = SharedCardEntity(bankName = "Sample Active Card", cardLast4 = "1001", currency = "USD",
            createdAtEpochMillis = 0, updatedAtEpochMillis = 0)
        val inactive = active.copy(bankName = "Sample Inactive Card", isActive = false)
        val upcoming = template("sample", "Sample Bill", "2028-02-06", "EXPENSE", 600).copy(accountLast4 = "1001")
        val cash = listOf(account("Sample Cash", "2001", 1_000))
        val ambiguous = PaydayLedger.read(today, TimeZone.UTC, cash, emptyList(), listOf(upcoming), listOf(active, inactive), emptyList()).single()
        assertEquals(1, ambiguous.billsCount)
        assertEquals(400L, ambiguous.lowestMinor)
        assertTrue(ambiguous.isPartial)
        val inactiveOnly = PaydayLedger.read(today, TimeZone.UTC, cash, emptyList(),
            listOf(upcoming.copy(bankName = inactive.bankName)), listOf(active, inactive), emptyList()).single()
        assertEquals(0, inactiveOnly.billsCount)
        assertEquals(1_000L, inactiveOnly.lowestMinor)
        assertTrue(inactiveOnly.isPartial)
    }

    @Test
    fun ledgerExpandsSchedulesAndDeduplicatesTheSameBillWithoutPosting() {
        val today = date("2028-02-27")
        val zone = TimeZone.of("America/New_York")
        val subscriptions = listOf(SharedSubscriptionEntity(
            merchantName = "Fiber", amountMinor = 500, nextPaymentEpochMillis = date("2028-02-29").civilMillis() + 12 * 3_600_000L,
            currency = "USD", createdAtEpochMillis = 0, updatedAtEpochMillis = 0,
            billingCadence = "MONTHLY", billingAnchorDay = 31, bankName = "Synthetic Cash", accountLast4 = "1001"
        ))
        val templates = listOf(
            template("1", " fiber ", "2028-02-29", "EXPENSE", 500).copy(bankName = " synthetic cash ", accountLast4 = "1001"),
            template("2", "Weekend shift", "2028-02-25", "INCOME", 1_000, cadence = "WEEKLY"),
            template("3", "Salary", "2028-03-31", "INCOME", 5_000),
            template("4", "Paused income", "2028-02-28", "INCOME", 5_000).copy(isActive = false),
            template("5", "Rent", "2028-03-01", "EXPENSE", 600)
        )
        val projection = PaydayLedger.read(today, zone, listOf(account("Synthetic Cash", "1001", 1_000)),
            subscriptions, templates, emptyList(), emptyList()).single()
        assertEquals("Weekend shift", projection.incomeName)
        assertEquals(date("2028-03-03").civilMillis(), projection.incomeOn)
        assertEquals(2, projection.billsCount)
        assertEquals(-100L, projection.lowestMinor)
        assertFalse(projection.isPartial)
    }

    @Test
    fun trackedIncomeUsesTheNextAnchoredDateWithoutBecomingCashOrACharge() {
        val today = date("2028-02-27")
        val subscriptions = listOf(
            SharedSubscriptionEntity(
                merchantName = "Salary", amountMinor = 100_000, nextPaymentEpochMillis = date("2028-01-31").civilMillis(),
                currency = "USD", createdAtEpochMillis = 0, updatedAtEpochMillis = 0,
                billingCadence = "MONTHLY", billingAnchorDay = 31, direction = "INCOME"
            )
        )
        val templates = listOf(
            template("later", "Side income", "2028-03-01", "INCOME", 600),
            template("before", "Test Bill", "2028-02-28", "EXPENSE", 800),
            template("on", "Payday Bill", "2028-02-29", "EXPENSE", 2_000)
        )
        val output = PaydayLedger.read(today, TimeZone.UTC, listOf(account("Test cash", "1001", 500)),
            subscriptions, templates, emptyList(), emptyList()).single()
        assertEquals("Salary", output.incomeName)
        assertEquals(date("2028-02-29").civilMillis(), output.incomeOn)
        assertEquals(500L, output.balanceMinor)
        assertEquals(-300L, output.lowestMinor)
        assertEquals(1, output.billsCount)
    }

    @Test
    fun identicalAmountsFromDifferentOrUnknownFundingSourcesStaySeparate() {
        val today = date("2028-02-05")
        val due = "2028-02-08"
        val subscription = SharedSubscriptionEntity(
            merchantName = "Fiber", amountMinor = 500, nextPaymentEpochMillis = date(due).civilMillis(),
            currency = "USD", createdAtEpochMillis = 0, updatedAtEpochMillis = 0,
            bankName = "Synthetic Card", accountLast4 = "1001"
        )
        val card = SharedCardEntity(
            cardLast4 = "1001", bankName = "Synthetic Card", currency = "USD",
            createdAtEpochMillis = 0, updatedAtEpochMillis = 0, statementDay = 10, dueDay = 14
        )
        val recurring = template("1", "Fiber", due, "EXPENSE", 500)
        val accounts = listOf(account("Synthetic Cash", "1001", 700))
        val unknownBank = "Unavailable Source"
        val scenarios = listOf(
            subscription to recurring.copy(bankName = "Synthetic Cash", accountLast4 = "1001"),
            subscription to recurring.copy(accountLast4 = "1001"),
            subscription.copy(bankName = null, accountLast4 = null) to recurring,
            subscription.copy(bankName = unknownBank) to recurring.copy(bankName = unknownBank, accountLast4 = "1001")
        )
        for ((tracked, scheduled) in scenarios) {
            val projection = PaydayLedger.read(today, TimeZone.UTC, accounts, listOf(tracked),
                listOf(scheduled), listOf(card), emptyList()).single()
            assertEquals(2, projection.billsCount)
            assertEquals(-300L, projection.lowestMinor)
        }
    }

    @Test
    fun aMatchingSubscriptionCanSuppressOnlyOneRecurringOccurrence() {
        val today = date("2028-02-05")
        val due = "2028-02-08"
        val subscription = SharedSubscriptionEntity(
            merchantName = "Fiber", amountMinor = 500, nextPaymentEpochMillis = date(due).civilMillis(),
            currency = "USD", createdAtEpochMillis = 0, updatedAtEpochMillis = 0,
            bankName = "Synthetic Cash", accountLast4 = "1001"
        )
        val recurring = template("1", "Fiber", due, "EXPENSE", 500).copy(bankName = "Synthetic Cash", accountLast4 = "1001")
        val projection = PaydayLedger.read(today, TimeZone.UTC, listOf(account("Synthetic Cash", "1001", 700)),
            listOf(subscription), listOf(recurring, recurring.copy(uid = "2")), emptyList(), emptyList()).single()
        assertEquals(2, projection.billsCount)
        assertEquals(-300L, projection.lowestMinor)
    }

    @Test
    fun cardPaymentsReduceTheStatementAndForeignCardChargesStayOutOfCashForecast() {
        val today = date("2026-01-10")
        val card = SharedCardEntity(
            cardLast4 = "0011", bankName = "Synthetic Card", currency = "USD", createdAtEpochMillis = 0, updatedAtEpochMillis = 0,
            statementDay = 5, dueDay = 8, statementDateEpochMillis = date("2026-01-05").civilMillis(), statementAmountMinor = 700
        )
        val subscriptions = listOf(
            template("1", "Parking", "2026-01-11", "EXPENSE", 300).copy(bankName = card.bankName, accountLast4 = card.cardLast4),
            template("2", "International", "2026-01-11", "EXPENSE", 400).copy(bankName = card.bankName, accountLast4 = card.cardLast4, currency = "JOD"),
            template("3", "JOD salary", "2026-02-18", "INCOME", 50).copy(currency = "JOD")
        )
        val accounts = listOf(account("Synthetic Cash", "", 900), account("Synthetic Wallet", "", 800).copy(currency = "JOD"))
        val payments = listOf(
            payment(1L, 200, isTransferIn = true), payment(2L, 200, isTransferIn = true), payment(3L, 300, isTransferIn = false),
            payment(4L, 500, isTransferIn = true).copy(currency = "JOD"),
            payment(5L, 500, isTransferIn = true).copy(occurredAtEpochMillis = date("2026-01-05").civilMillis()),
            payment(6L, 500, isTransferIn = true).copy(transactionType = "INCOME", merchantName = "Purchase reversal", transferPairId = null)
        )
        val result = PaydayLedger.read(today, TimeZone.UTC, accounts, emptyList(), subscriptions, listOf(card), payments)
            .associateBy { it.currency }
        val usd = result.getValue("USD")
        val jod = result.getValue("JOD")
        assertEquals(1, usd.billsCount)
        assertEquals(400L, usd.lowestMinor)
        assertEquals(today.civilMillis(), usd.lowestOn)
        assertEquals(0, jod.billsCount)
        assertEquals(800L, jod.lowestMinor)
    }

    @Test
    fun onlyConfirmedZeroBalancesSupportAnEstimate() {
        val today = date("2026-01-10")
        val accounts = listOf(
            account("Placeholder", "1010", 0),
            account("Known opening", "2222", 0).copy(openingBalanceMinor = 0),
            account("Bank checkpoint", "3333", 0).copy(transactionId = 4, currency = "JOD")
        )
        val recurring = listOf(
            template("1", "USD salary", "2026-01-20", "INCOME", 50),
            template("2", "JOD salary", "2026-01-20", "INCOME", 50).copy(currency = "JOD")
        )
        val result = PaydayLedger.read(today, TimeZone.UTC, accounts, emptyList(), recurring, emptyList(), emptyList())
            .associateBy { it.currency }
        assertEquals(0L, result.getValue("USD").lowestMinor)
        assertTrue(result.getValue("USD").isPartial)
        assertEquals(0L, result.getValue("JOD").lowestMinor)
        assertFalse(result.getValue("JOD").isPartial)
    }

    private fun date(value: String) = LocalDate.parse(value)

    private fun bill(on: String, currency: String, amount: Long) = PaydayBill("Scheduled bill", currency, amount, date(on))

    private fun account(bank: String, last4: String, amount: Long) = SharedAccountBalanceEntity(
        bankName = bank, accountLast4 = last4, timestampEpochMillis = 0, balanceMinor = amount,
        currency = "USD", createdAtEpochMillis = 0
    )

    private fun template(id: String, name: String, on: String, type: String, amount: Long, cadence: String = "MONTHLY") =
        SharedRecurringTemplateEntity(uid = id, merchantName = name, nextDueDate = on, transactionType = type,
            amountMinor = amount, currency = "USD", dayOfMonth = 31, isActive = true, cadence = cadence)

    private fun payment(id: Long, amount: Long, isTransferIn: Boolean) = SharedTransactionEntity(
        id = id, amountMinor = amount, merchantName = "Card payment", category = "Transfer", transactionType = "TRANSFER",
        occurredAtEpochMillis = date("2026-01-07").civilMillis(), currency = "USD", bankName = "Synthetic Card",
        accountLast4 = "0011", transferPairId = "paired-transfer", isTransferIn = isTransferIn
    )
}
