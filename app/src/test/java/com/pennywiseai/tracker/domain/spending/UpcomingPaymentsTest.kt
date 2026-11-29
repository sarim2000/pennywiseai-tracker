package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.RecurringFrequency
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionState
import com.pennywiseai.tracker.utils.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate

class UpcomingPaymentsTest {

    private fun d(s: String) = BigDecimal(s)
    private fun date(s: String) = LocalDate.parse(s)
    private val today = date("2026-10-23")
    private val end = date("2026-11-21")
    private var nextId = 1L

    private fun sub(
        name: String,
        next: String?,
        amount: String = "100",
        cycle: String = "Monthly",
        bank: String? = null,
        last4: String? = null,
        state: SubscriptionState = SubscriptionState.ACTIVE,
        direction: SubscriptionDirection = SubscriptionDirection.EXPENSE,
    ) = SubscriptionEntity(
        id = nextId++, merchantName = name, amount = d(amount), nextPaymentDate = next?.let(::date),
        billingCycle = cycle, bankName = bank, accountLast4 = last4, state = state, direction = direction,
    )

    private fun template(name: String, next: String, amount: String = "100", frequency: RecurringFrequency = RecurringFrequency.MONTHLY, last4: String? = null) =
        RecurringTransactionEntity(
            merchantName = name, amount = d(amount), nextDueDate = date(next), frequency = frequency,
            dayOfMonth = date(next).dayOfMonth, accountLast4 = last4, bankName = last4?.let { "Test Bank" },
        )

    private val card = AccountBalanceEntity(
        bankName = "Test Bank", accountLast4 = "4444", balance = d("3000"),
        timestamp = today.atStartOfDay(), isCreditCard = true,
    )

    private fun upcoming(
        subscriptions: List<SubscriptionEntity> = emptyList(),
        recurring: List<RecurringTransactionEntity> = emptyList(),
        cardBills: List<CardBillStatus> = emptyList(),
        isExcluded: (String?, String?) -> Boolean = { _, _ -> false },
    ) = UpcomingPayments.of(subscriptions, recurring, cardBills, listOf(card), today, end, isExcluded)

    @Test
    fun `each occurrence carries its schedule's id`() {
        val weekly = sub("Gym", "2026-10-25", cycle = "Weekly")
        val rent = template("Rent", "2026-11-01").copy(id = 42)

        val bills = upcoming(subscriptions = listOf(weekly), recurring = listOf(rent))

        assertEquals(setOf(weekly.id), bills.filter { it.source == BillSource.Subscription }.map { it.seriesId }.toSet())
        assertEquals(listOf(42L), bills.filter { it.source == BillSource.Recurring }.map { it.seriesId })
    }

    @Test
    fun `only active expense subscriptions with a date count`() {
        val bills = upcoming(
            subscriptions = listOf(
                sub("Netflix", "2026-10-28"),
                sub("No date", null),
                sub("Ended", "2026-10-28", state = SubscriptionState.ENDED),
                sub("Salary", "2026-10-28", direction = SubscriptionDirection.INCOME),
            ),
        )
        assertEquals(listOf("Netflix"), bills.map { it.name })
        assertEquals(BillSource.Subscription, bills.single().source)
    }

    @Test
    fun `a weekly subscription shows every time it falls in the window`() {
        val bills = upcoming(subscriptions = listOf(sub("Cleaner", "2026-10-24", cycle = "Weekly")))

        assertEquals(
            listOf("2026-10-24", "2026-10-31", "2026-11-07", "2026-11-14", "2026-11-21").map(::date),
            bills.map { it.dueDate },
        )
    }

    @Test
    fun `a bill due on the 31st comes back to the 31st after a short month`() {
        val bills = UpcomingPayments.of(
            listOf(sub("Rent", "2027-01-31")), emptyList(), emptyList(), emptyList(),
            today, date("2027-03-31"), from = date("2027-03-01"),
        )

        assertEquals(listOf(date("2027-03-31")), bills.map { it.dueDate })
    }

    @Test
    fun `a weekly template shows every time too, and the one due today`() {
        val bills = upcoming(recurring = listOf(template("Allowance", "2026-10-23", frequency = RecurringFrequency.WEEKLY)))

        assertEquals(5, bills.size)
        assertEquals(today, bills.first().dueDate)
        assertTrue(bills.all { it.source == BillSource.Recurring })
    }

    @Test
    fun `a missed template is the worker's to post, the count resumes after today`() {
        val bills = upcoming(recurring = listOf(template("Rent", "2026-10-01", frequency = RecurringFrequency.WEEKLY)))

        assertEquals(listOf("2026-10-29", "2026-11-05", "2026-11-12", "2026-11-19").map(::date), bills.map { it.dueDate })
    }

    @Test
    fun `a subscription already due before today isn't shown again`() {
        assertEquals(listOf(date("2026-11-20")), upcoming(subscriptions = listOf(sub("Gym", "2026-10-20"))).map { it.dueDate })
    }

    @Test
    fun `asked for, an unpaid subscription past its date shows once as overdue, then its next ones`() {
        val bills = UpcomingPayments.of(
            listOf(sub("Gym", "2026-10-20"), sub("Netflix", "2026-10-28")), emptyList(), emptyList(), listOf(card),
            today, end, includeOverdue = true,
        )

        assertEquals(
            listOf("Gym" to "2026-10-20", "Netflix" to "2026-10-28", "Gym" to "2026-11-20"),
            bills.map { it.name to it.dueDate.toString() },
        )
    }

    @Test
    fun `two subscriptions from the same merchant both show`() {
        val bills = upcoming(
            subscriptions = listOf(
                sub("Google", "2026-10-25", amount = "130"),
                sub("Google", "2026-10-25", amount = "650"),
            )
        )

        assertEquals(listOf(d("130"), d("650")), bills.map { it.amount.amount }.sorted())
    }

    @Test
    fun `a subscription and a template for the same payment show once`() {
        val bills = upcoming(
            subscriptions = listOf(sub("Rent", "2026-11-01", amount = "15000")),
            recurring = listOf(
                template("rent", "2026-11-01", amount = "15000"),
                template("Rent", "2026-11-02", amount = "15000"), // another day: another payment
            ),
        )

        assertEquals(listOf(date("2026-11-01"), date("2026-11-02")), bills.map { it.dueDate })
    }

    @Test
    fun `a payment charged to a card stays on its own day`() {
        val bills = upcoming(
            subscriptions = listOf(sub("Spotify", "2026-10-28", bank = "Test Bank", last4 = "4444")),
            recurring = listOf(template("Fuel", "2026-10-30", last4 = "4444")),
            cardBills = listOf(CardBillStatus(card, null, needsBill = false, enteredStatement = date("2026-10-12"))),
        )

        assertEquals(listOf("Spotify" to date("2026-10-28"), "Fuel" to date("2026-10-30")), bills.map { it.name to it.dueDate })
        assertTrue(bills.all { it.onCreditCard })
    }

    @Test
    fun `a card charge carries the day its card bill is due`() {
        val withDueDay = card.copy(statementDay = 30, cardDueDay = 10)
        val bills = UpcomingPayments.of(
            listOf(sub("Spotify", "2026-10-28", bank = "Test Bank", last4 = "4444")), emptyList(), emptyList(), listOf(withDueDay), today, end,
        )

        // Charged 28 Oct, the statement closes 30 Oct, due 10 Nov.
        assertEquals(listOf(date("2026-11-10")), bills.map { it.cardDueDate })
    }

    @Test
    fun `a charge naming digits two banks' cards share gets no card due day`() {
        val mine = card.copy(statementDay = 30, cardDueDay = 10)
        val other = mine.copy(bankName = "Other Bank", cardDueDay = 20)
        val bills = UpcomingPayments.of(
            listOf(sub("Spotify", "2026-10-28", last4 = "4444")), emptyList(), emptyList(), listOf(mine, other), today, end,
        )

        assertTrue(bills.single().onCreditCard)
        assertEquals(null, bills.single().cardDueDate)
    }

    @Test
    fun `a payment from a bank account isn't marked as on a card`() {
        val bills = upcoming(subscriptions = listOf(sub("Rent", "2026-11-01", bank = "Test Bank", last4 = "9999"), sub("Gym", "2026-11-01")))

        assertTrue(bills.none { it.onCreditCard })
    }

    @Test
    fun `payments from an excluded account don't show`() {
        val bills = upcoming(
            subscriptions = listOf(sub("Rent", "2026-11-01", bank = "Test Bank", last4 = "9999"), sub("Gym", "2026-11-01")),
            recurring = listOf(template("Fuel", "2026-10-30", last4 = "9999")),
            isExcluded = { bank, last4 -> bank == "Test Bank" && last4 == "9999" },
        )

        assertEquals(listOf("Gym"), bills.map { it.name })
    }

    @Test
    fun `a payment on a hidden card doesn't show, even when it names only the card's digits`() {
        val bills = upcoming(
            subscriptions = listOf(sub("Spotify", "2026-10-28", last4 = "4444"), sub("Gym", "2026-11-01")),
            isExcluded = { bank, last4 -> bank == "Test Bank" && last4 == "4444" },
        )

        assertEquals(listOf("Gym"), bills.map { it.name })
    }

    @Test
    fun `card bills show what's left, overdue ones included, until the window ends`() {
        fun bill(due: String, amount: String = "4000", paid: String = "0") = CardBill(
            "Test Bank", "4444", "Card", "INR", d(amount), d(paid), date(due).minusDays(20), date(due),
        )
        val bills = upcoming(
            cardBills = listOf(
                bill("2026-10-20", paid = "1500"), // overdue, part paid
                bill("2026-11-05"),
                bill("2026-11-10", paid = "4000"), // paid off
                bill("2026-12-02"), // after the window
            ).map { CardBillStatus(card, it, needsBill = false) }
        )

        assertEquals(listOf(Money(d("2500"), "INR"), Money(d("4000"), "INR")), bills.map { it.amount })
        assertTrue(bills.all { it.source == BillSource.Card("Test Bank", "4444") })
    }

    @Test
    fun `a month far ahead still holds every daily and weekly payment`() {
        // Over 400 days out: the guard on a schedule counts from the window, not today.
        val from = date("2028-03-01")
        val bills = UpcomingPayments.of(
            subscriptions = listOf(sub("Cleaner", "2026-10-24", cycle = "Weekly")),
            recurring = listOf(template("Lunch", "2026-10-24", frequency = RecurringFrequency.DAILY)),
            cardBills = emptyList(),
            cards = listOf(card),
            today = today,
            end = date("2028-03-31"),
            from = from,
        )

        assertEquals(31, bills.count { it.name == "Lunch" })
        assertEquals(from, bills.first { it.name == "Lunch" }.dueDate)
        assertEquals(4, bills.count { it.name == "Cleaner" }) // the Saturdays of March 2028
    }
}
