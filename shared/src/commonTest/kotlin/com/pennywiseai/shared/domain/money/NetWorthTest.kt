package com.pennywiseai.shared.domain.money

import com.pennywiseai.shared.SharedAccountItem
import com.pennywiseai.shared.SharedCardItem
import com.pennywiseai.shared.SharedLoanItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetWorthTest {

    private fun account(
        bank: String,
        last4: String,
        balanceMinor: Long,
        currency: String,
        isCreditCard: Boolean = false,
    ) = SharedAccountItem(
        bankName = bank,
        accountLast4 = last4,
        balanceMinor = balanceMinor,
        currency = currency,
        accountType = if (isCreditCard) "CREDIT" else "SAVINGS",
        isCreditCard = isCreditCard,
        lastUpdatedEpochMillis = 0L,
    )

    private fun card(
        id: Long,
        bank: String,
        last4: String,
        balanceMinor: Long?,
        currency: String,
        type: String = "CREDIT",
        isActive: Boolean = true,
    ) = SharedCardItem(
        id = id,
        cardLast4 = last4,
        cardType = type,
        bankName = bank,
        accountLast4 = null,
        isActive = isActive,
        lastBalanceMinor = balanceMinor,
        currency = currency,
    )

    private fun loan(
        id: Long,
        isLent: Boolean,
        amountMinor: Long,
        paidMinor: Long,
        currency: String,
    ) = SharedLoanItem(
        id = id,
        uid = "loan-$id",
        personName = "Person $id",
        isLent = isLent,
        amountMinor = amountMinor,
        currency = currency,
        paidMinor = paidMinor,
        remainingMinor = amountMinor - paidMinor,
        isSettled = amountMinor - paidMinor <= 0,
        note = null,
        occurredAtEpochMillis = 0L,
        paymentCount = if (paidMinor > 0) 1 else 0,
        lastPaymentEpochMillis = null,
    )

    @Test
    fun jodCashAndLoans_countTogether_usdCardStandsApartUncounted() {
        val sections = NetWorth.sections(
            accounts = listOf(
                account("Cash Wallet", "0001", 120_500, "JOD"),
                account("Test Card Bank", "4321", 250_00, "USD", isCreditCard = true),
            ),
            cards = emptyList(),
            loans = listOf(
                // Lent 50.000 JOD, 20.000 back: 30.000 still owed to the user.
                loan(1, isLent = true, amountMinor = 50_000, paidMinor = 20_000, currency = "JOD"),
                // Borrowed 10.005 JOD, nothing paid back yet.
                loan(2, isLent = false, amountMinor = 10_005, paidMinor = 0, currency = "JOD"),
            ),
        )

        assertEquals(listOf("JOD", "USD"), sections.map { it.currency })
        val jod = sections[0]
        assertEquals(120_500L + 30_000L - 10_005L, jod.totalMinor)
        assertEquals(2, jod.loans.size)
        assertTrue(jod.cards.isEmpty())
        assertTrue(jod.hasTotal)

        val usd = sections[1]
        assertFalse(usd.hasTotal)
        assertEquals(0L, usd.totalMinor)
        assertEquals(listOf(NetWorthCard("Test Card Bank", "4321", 250_00, "USD")), usd.cards)
    }

    @Test
    fun cardBalance_neverMovesTheTotal_whateverItsSign() {
        val withCard = NetWorth.sections(
            accounts = listOf(
                account("Bank A", "1111", 1_000_00, "USD"),
                account("Bank B", "2222", 400_00, "USD", isCreditCard = true),
            ),
            cards = emptyList(),
            loans = emptyList(),
        )
        assertEquals(1_000_00L, withCard.single().totalMinor)
        assertEquals(1, withCard.single().cards.size)
        assertEquals(1, withCard.single().accounts.size)
    }

    @Test
    fun cardRowThatIsACreditAccount_isListedOnce() {
        val sections = NetWorth.sections(
            accounts = listOf(account("Bank B", "2222", 400_00, "USD", isCreditCard = true)),
            cards = listOf(
                card(1, "Bank B", "2222", 380_00, "USD"),
                card(2, "Bank C", "3333", 90_00, "USD"),
            ),
            loans = emptyList(),
        )
        assertEquals(
            listOf(NetWorthCard("Bank B", "2222", 400_00, "USD"), NetWorthCard("Bank C", "3333", 90_00, "USD")),
            sections.single().cards,
        )
    }

    @Test
    fun anAccountThatIsARegisteredCreditCard_isListedNotCounted() {
        // A card-spend SMS stored the card's available limit on an account not marked credit.
        val sections = NetWorth.sections(
            accounts = listOf(
                account("Bank B", "2222", 900_00, "USD"),
                account("Bank A", "1111", 100_00, "USD"),
            ),
            cards = listOf(card(1, "Bank B", "2222", 900_00, "USD")),
            loans = emptyList(),
        )
        val usd = sections.single()
        assertEquals(100_00L, usd.totalMinor)
        assertEquals(listOf("1111"), usd.accounts.map { it.accountLast4 })
        assertEquals(listOf(NetWorthCard("Bank B", "2222", 900_00, "USD")), usd.cards)
    }

    @Test
    fun aDebitCardRow_doesNotTurnItsAccountIntoACard() {
        val sections = NetWorth.sections(
            accounts = listOf(account("Bank D", "4444", 300_00, "USD")),
            cards = listOf(card(1, "Bank D", "4444", 300_00, "USD", type = "DEBIT")),
            loans = emptyList(),
        )
        assertEquals(300_00L, sections.single().totalMinor)
        assertTrue(sections.single().cards.isEmpty())
    }

    @Test
    fun debitInactiveAndUnknownBalanceCards_areLeftOut() {
        val sections = NetWorth.sections(
            accounts = emptyList(),
            cards = listOf(
                card(1, "Bank D", "4444", 50_00, "USD", type = "DEBIT"),
                card(2, "Bank E", "5555", 60_00, "USD", isActive = false),
                card(3, "Bank F", "6666", null, "USD"),
            ),
            loans = emptyList(),
        )
        assertTrue(sections.isEmpty())
    }

    @Test
    fun settledLoans_areLeftOut() {
        val sections = NetWorth.sections(
            accounts = emptyList(),
            cards = emptyList(),
            loans = listOf(loan(1, isLent = true, amountMinor = 5_000, paidMinor = 5_000, currency = "JOD")),
        )
        assertTrue(sections.isEmpty())
    }

    @Test
    fun currencies_neverAddUp_andCaseDoesNotSplitASection() {
        val sections = NetWorth.sections(
            accounts = listOf(
                account("Bank A", "1111", 10_000, "jod"),
                account("Bank G", "7777", 25_00, "USD"),
            ),
            cards = emptyList(),
            loans = listOf(loan(1, isLent = false, amountMinor = 4_000, paidMinor = 0, currency = "JOD")),
        )
        assertEquals(listOf("JOD", "USD"), sections.map { it.currency })
        assertEquals(6_000L, sections[0].totalMinor)
        assertEquals(25_00L, sections[1].totalMinor)
    }

    @Test
    fun aNegativeAccount_lowersItsOwnCurrencyOnly() {
        val sections = NetWorth.sections(
            accounts = listOf(account("Bank A", "1111", -2_500, "JOD"), account("Bank G", "7777", 10_00, "USD")),
            cards = emptyList(),
            loans = emptyList(),
        )
        assertEquals(-2_500L, sections[0].totalMinor)
        assertEquals(10_00L, sections[1].totalMinor)
    }

    @Test
    fun signedLoan_isPositiveWhenOwedToMe() {
        assertEquals(30_000L, NetWorth.signedLoanMinor(loan(1, true, 50_000, 20_000, "JOD")))
        assertEquals(-30_000L, NetWorth.signedLoanMinor(loan(2, false, 50_000, 20_000, "JOD")))
    }
}
