package com.pennywiseai.tracker.domain.spending

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class NetWorthTest {
    private fun d(v: String) = BigDecimal(v)

    private fun account(
        last4: String,
        balance: String,
        type: String? = "SAVINGS",
        currency: String = "INR",
        card: Boolean = false,
    ) = AccountBalanceEntity(
        bankName = "Test Bank", accountLast4 = last4, balance = d(balance),
        timestamp = LocalDateTime.of(2026, 11, 15, 12, 0), isCreditCard = card, accountType = type, currency = currency,
    )

    @Test
    fun `cards and loan accounts are taken off what's held`() {
        val total = NetWorth.totals(
            listOf(
                account("1111", "50000"),
                account("2222", "2000", type = "CASH"),
                // The full outstanding, billed and unbilled.
                account("3333", "12000", type = "CREDIT", card = true),
                account("4444", "30000", type = "LOAN"),
            )
        ).single()
        assertEquals(d("50000"), total.assets)
        assertEquals(d("2000"), total.cash)
        assertEquals(d("12000"), total.cards)
        assertEquals(d("30000"), total.loans)
        assertEquals(d("10000"), total.net)
    }

    @Test
    fun `an investment account counts, apart from the money to spend`() {
        val accounts = listOf(account("1111", "1000"), account("WALLET", "60000", type = "INVESTMENT"))
        val total = NetWorth.totals(accounts).single()
        assertEquals(d("1000"), total.assets)
        assertEquals(d("60000"), total.investments)
        assertEquals(d("61000"), total.net)
        assertEquals(listOf("1111"), spendableAccounts(accounts).map { it.accountLast4 })
    }

    @Test
    fun `owing more than is held is a negative net worth`() {
        val total = NetWorth.totals(listOf(account("1111", "1000"), account("4444", "5000", type = "LOAN"))).single()
        assertEquals(d("-4000"), total.net)
    }

    @Test
    fun `an overdrawn account lowers assets`() {
        val total = NetWorth.totals(listOf(account("1111", "-250"), account("2222", "1000"))).single()
        assertEquals(d("750"), total.assets)
    }

    @Test
    fun `a card paid more than its bill adds to net worth`() {
        val total = NetWorth.totals(listOf(account("1111", "1000"), account("3333", "-4890", type = "CREDIT", card = true))).single()
        assertEquals(d("5890"), total.net)
    }

    @Test
    fun `each currency is its own total, never summed`() {
        val totals = NetWorth.totals(
            listOf(
                account("1111", "1000", currency = "INR"),
                account("2222", "2000", currency = "INR"),
                account("3333", "500", currency = "USD"),
                account("4444", "200", currency = "USD", type = "CREDIT", card = true),
            )
        )
        assertEquals(listOf("INR", "USD"), totals.map { it.currency })
        assertEquals(d("3000"), totals[0].net)
        assertEquals(d("300"), totals[1].net)
    }

    @Test
    fun `an account counts in the group of what it is`() {
        assertEquals(NetWorthGroup.ASSETS, account("1111", "1").netWorthGroup)
        // A wallet known only from its messages keeps the default type.
        assertEquals(NetWorthGroup.CASH, account("WALLET", "1", type = null).netWorthGroup)
        assertEquals(NetWorthGroup.CARDS, account("2222", "1", type = "CREDIT", card = true).netWorthGroup)
        assertEquals(NetWorthGroup.LOANS, account("3333", "1", type = "LOAN").netWorthGroup)
    }

    // History: rows over several days, counted as the headline counts the newest of them.

    private fun row(
        last4: String,
        day: Int,
        balance: String,
        id: Long = 0,
        type: String? = "SAVINGS",
        currency: String = "INR",
        hour: Int = 12,
        card: Boolean = false,
        source: String = "SMS_BALANCE",
    ) = AccountBalanceEntity(
        id = id, bankName = "Test Bank", accountLast4 = last4, balance = d(balance),
        timestamp = LocalDateTime.of(2026, 11, day, hour, 0), isCreditCard = card, accountType = type, currency = currency,
        sourceType = source, smsSource = "SMS".takeIf { source != "OPENING" && source != "MANUAL" },
    )

    private fun history(rows: List<AccountBalanceEntity>, transactions: List<TransactionEntity> = emptyList()) =
        NetWorth.history(rows, netWorthAccounts(rows, emptySet(), null), transactions, today = LocalDate.of(2026, 11, 30))

    private fun txn(
        day: Int,
        amount: String,
        type: TransactionType = TransactionType.EXPENSE,
        account: String? = "CASH",
        from: String? = null,
        to: String? = null,
        currency: String = "INR",
    ) = TransactionEntity(
        amount = d(amount), merchantName = "Shop", category = "Food", transactionType = type,
        dateTime = LocalDateTime.of(2026, 11, day, 10, 0), bankName = "Test Bank", accountNumber = account,
        transactionHash = "h$day$amount$type", currency = currency, fromAccount = from, toAccount = to,
    )

    /** A manual account as stored: an opening row and one current row rewritten on each change. */
    private fun manual(last4: String, opening: String, current: String, type: String? = "CASH") = listOf(
        row(last4, 1, opening, type = type, source = "OPENING", id = 100),
        row(last4, 29, current, type = type, source = "MANUAL", id = 101),
    )

    private fun List<NetWorthDay>.nets() = map { it.date.dayOfMonth to it.total.net }

    @Test
    fun `an account first seen later counts at its first balance before then, not as a jump`() {
        val days = history(
            listOf(
                row("1111", 1, "1000"), row("1111", 3, "1100"),
                row("2222", 2, "5000"), row("2222", 4, "5200"),
            )
        ).getValue("INR")
        assertEquals(listOf(1 to d("6000"), 2 to d("6000"), 3 to d("6100"), 4 to d("6300")), days.nets())
    }

    @Test
    fun `a loan lowers net worth`() {
        val days = history(listOf(row("1111", 1, "1000"), row("1111", 2, "1500"), row("4444", 2, "400", type = "LOAN")))
            .getValue("INR")
        assertEquals(listOf(1 to d("600"), 2 to d("1100")), days.nets())
    }

    @Test
    fun `each currency has its own series, never mixed`() {
        val series = history(
            listOf(
                row("1111", 1, "1000"), row("1111", 2, "2000"),
                row("3333", 1, "10", currency = "USD"), row("3333", 3, "30", currency = "USD"),
            )
        )
        assertEquals(listOf(1 to d("1000"), 2 to d("2000")), series.getValue("INR").nets())
        assertEquals(listOf(1 to d("10"), 3 to d("30")), series.getValue("USD").nets())
    }

    @Test
    fun `rows sharing a timestamp count by the higher id, as the headline does`() {
        val days = history(
            listOf(
                row("1111", 1, "100", id = 2), row("1111", 1, "999", id = 1),
                row("1111", 2, "700", id = 4), row("1111", 2, "300", id = 3),
                row("2222", 2, "50", id = 5),
            )
        ).getValue("INR")
        assertEquals(listOf(1 to d("150"), 2 to d("750")), days.nets())
    }

    @Test
    fun `the last day is the headline total`() {
        val rows = listOf(
            row("1111", 1, "1000"), row("1111", 5, "1800", hour = 9), row("1111", 5, "1700", hour = 18),
            row("2222", 3, "300", type = "CREDIT", card = true),
            row("4444", 2, "900", type = "LOAN"), row("4444", 4, "800", type = "LOAN"),
            row("5555", 2, "60000", type = "INVESTMENT"),
            row("3333", 1, "10", currency = "USD"),
        )
        val headline = NetWorth.totals(netWorthAccounts(rows, emptySet(), null)).single { it.currency == "INR" }
        assertEquals(headline, history(rows).getValue("INR").last().total)
    }

    @Test
    fun `a single day of rows has no history`() {
        assertEquals(emptyMap<String, List<NetWorthDay>>(), history(listOf(row("1111", 1, "1000"), row("2222", 1, "50", hour = 18))))
    }

    // Manual accounts: their past is derived from their transactions, not their two rows.

    @Test
    fun `a manual account's past balance is today's less what moved since`() {
        val series = history(
            manual("CASH", "1000", "800") + listOf(row("1111", 2, "5000"), row("1111", 4, "5000")),
            listOf(txn(2, "100"), txn(3, "100")),
        ).getValue("INR")
        assertEquals(
            listOf(2 to d("5900"), 3 to d("5800"), 4 to d("5800"), 30 to d("5800")),
            series.nets(),
        )
    }

    @Test
    fun `a transfer into a manual account raises it from that day`() {
        val series = history(
            manual("CASH", "0", "500") + row("1111", 1, "2000"),
            listOf(txn(5, "500", type = TransactionType.TRANSFER, account = "9999", from = "9999", to = "CASH")),
        ).getValue("INR")
        assertEquals(listOf(1 to d("2000"), 5 to d("2500"), 30 to d("2500")), series.nets())
    }

    @Test
    fun `a manual account and an SMS one each count their own way, and end at the headline`() {
        val rows = manual("CASH", "1000", "1150") +
            listOf(row("1111", 1, "3000"), row("1111", 10, "2500"), row("4444", 3, "900", type = "LOAN"))
        val transactions = listOf(
            txn(4, "200", type = TransactionType.INCOME), txn(12, "50"),
            // Another currency's row doesn't move a ₹ balance.
            txn(6, "999", currency = "USD"),
        )
        val series = history(rows, transactions).getValue("INR")
        assertEquals(
            listOf(1 to d("3100"), 3 to d("3100"), 4 to d("3300"), 10 to d("2800"), 12 to d("2750"), 30 to d("2750")),
            series.nets(),
        )
        val headline = NetWorth.totals(netWorthAccounts(rows, emptySet(), null)).single()
        assertEquals(headline, series.last().total)
    }

    @Test
    fun `a hand-valued investment holds today's value, moved only by what went in or out`() {
        // Its past market value isn't stored, so it can't be shown; only money moved in is known.
        val series = history(
            manual("FUND", "40000", "60000", type = "INVESTMENT") + row("1111", 3, "1000"),
            listOf(txn(8, "10000", type = TransactionType.TRANSFER, account = "9999", from = "9999", to = "FUND")),
        ).getValue("INR")
        assertEquals(listOf(3 to d("51000"), 8 to d("61000"), 30 to d("61000")), series.nets())
        assertEquals(d("50000"), series.first().total.investments)
    }

    @Test
    fun `a loan's opening row is not a balance it owed`() {
        // A loan is never a manual (derived) account, so it reads its rows, as balanceAsOf does.
        val series = history(
            listOf(
                row("4444", 1, "123", type = "LOAN", source = "OPENING"),
                row("4444", 3, "500", type = "LOAN"),
                row("4444", 5, "700", type = "LOAN"),
            )
        ).getValue("INR")
        assertEquals(listOf(3 to d("-500"), 5 to d("-700")), series.nets())
    }
}
