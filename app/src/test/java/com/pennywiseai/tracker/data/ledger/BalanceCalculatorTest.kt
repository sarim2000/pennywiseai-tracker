package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.dao.BalanceSourceRow
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.mapper.toEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

class BalanceCalculatorTest {

    @Test
    fun `statedBalanceOf drops an available balance a debit-style SMS states on a credit card`() {
        val stated = BigDecimal("8900.00")
        // Spend and refund SMS the parser didn't type CREDIT, on a card: the figure is available, not owed.
        assertNull(BalanceCalculator.statedBalanceOf(stated, TransactionType.EXPENSE, hasCreditLimit = false, isCreditCard = true))
        assertNull(BalanceCalculator.statedBalanceOf(stated, TransactionType.INCOME, hasCreditLimit = false, isCreditCard = true))
        // Kept: a genuine card SMS, one carrying a limit, and any non-card account (a loan resolves to non-card).
        assertEquals(stated, BalanceCalculator.statedBalanceOf(stated, TransactionType.CREDIT, hasCreditLimit = false, isCreditCard = true))
        assertEquals(stated, BalanceCalculator.statedBalanceOf(stated, TransactionType.EXPENSE, hasCreditLimit = true, isCreditCard = true))
        assertEquals(stated, BalanceCalculator.statedBalanceOf(stated, TransactionType.EXPENSE, hasCreditLimit = false, isCreditCard = false))
        assertNull(BalanceCalculator.statedBalanceOf(null, TransactionType.CREDIT, hasCreditLimit = false, isCreditCard = true))
    }

    @Test
    fun `availableCredit is the limit left after the outstanding, matching the SMS figure`() {
        // An SMS: spent 10,000, "avl limit 90,000". The row stores the total limit
        // (90,000 + 10,000) and the outstanding; Available Credit must read 90,000,
        // not the 100,000 total next to "Outstanding: 10,000".
        val storedLimit = BigDecimal("90000.00") + BigDecimal("10000.00")
        assertEquals(
            BigDecimal("90000.00"),
            BalanceCalculator.availableCredit(storedLimit, BigDecimal("10000.00"))
        )
        // Over the limit: shown as negative headroom, not clamped to the limit.
        assertEquals(
            BigDecimal("-500.00"),
            BalanceCalculator.availableCredit(BigDecimal("1000.00"), BigDecimal("1500.00"))
        )
    }

    @Test
    fun `preservedAccountType carries over the existing account's type`() {
        val existing = AccountBalanceEntity(
            bankName = "HDFC",
            accountLast4 = "1234",
            balance = BigDecimal("1000.00"),
            timestamp = LocalDateTime.now(),
            accountType = "CURRENT"
        )
        assertEquals("CURRENT", BalanceCalculator.preservedAccountType(existing))
    }

    @Test
    fun `preservedAccountType is null when there is no existing account`() {
        assertNull(BalanceCalculator.preservedAccountType(null))
    }

    @Test
    fun `preservedAccountType is null when the existing account never had a type set`() {
        val existing = AccountBalanceEntity(
            bankName = "SBI",
            accountLast4 = "9999",
            balance = BigDecimal("2000.00"),
            timestamp = LocalDateTime.now(),
            accountType = null
        )
        assertNull(BalanceCalculator.preservedAccountType(existing))
    }

    @Test
    fun `explicit balance takes priority over all logic`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = BigDecimal("100.00"),
            isCreditCard = false,
            transactionType = TransactionType.INCOME,
            transactionAmount = BigDecimal("50.00"),
            currentBalance = BigDecimal("500.00")
        )
        assertEquals(BigDecimal("100.00"), newBalance)
    }

    @Test
    fun `credit card income transaction subtracts from outstanding balance`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = true,
            transactionType = TransactionType.INCOME,
            transactionAmount = BigDecimal("30.00"),
            currentBalance = BigDecimal("100.00")
        )
        assertEquals(BigDecimal("70.00"), newBalance)
    }

    @Test
    fun `credit card income transaction supports negative outstanding balance representing overpayment`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = true,
            transactionType = TransactionType.INCOME,
            transactionAmount = BigDecimal("150.00"),
            currentBalance = BigDecimal("100.00")
        )
        assertEquals(BigDecimal("-50.00"), newBalance)
    }

    @Test
    fun `credit card credit purchase adds to outstanding balance`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = true,
            transactionType = TransactionType.CREDIT,
            transactionAmount = BigDecimal("50.00"),
            currentBalance = BigDecimal("100.00")
        )
        assertEquals(BigDecimal("150.00"), newBalance)
    }

    @Test
    fun `debit income adds to standard account balance`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = false,
            transactionType = TransactionType.INCOME,
            transactionAmount = BigDecimal("50.00"),
            currentBalance = BigDecimal("100.00")
        )
        assertEquals(BigDecimal("150.00"), newBalance)
    }

    @Test
    fun `debit expense subtracts from standard account balance`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = false,
            transactionType = TransactionType.EXPENSE,
            transactionAmount = BigDecimal("40.00"),
            currentBalance = BigDecimal("100.00")
        )
        assertEquals(BigDecimal("60.00"), newBalance)
    }

    @Test
    fun `debit investment subtracts from standard account balance`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = false,
            transactionType = TransactionType.INVESTMENT,
            transactionAmount = BigDecimal("40.00"),
            currentBalance = BigDecimal("100.00")
        )
        assertEquals(BigDecimal("60.00"), newBalance)
    }

    @Test
    fun `debit transfer preserves standard account balance`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = false,
            transactionType = TransactionType.TRANSFER,
            transactionAmount = BigDecimal("100.00"),
            currentBalance = BigDecimal("500.00")
        )
        assertEquals(BigDecimal("500.00"), newBalance)
    }

    @Test
    fun `credit card with null current balance defaults to zero`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = true,
            transactionType = TransactionType.CREDIT,
            transactionAmount = BigDecimal("50.00"),
            currentBalance = null
        )
        assertEquals(BigDecimal("50.00"), newBalance)
    }

    @Test
    fun `credit card transfer preserves outstanding balance`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = true,
            transactionType = TransactionType.TRANSFER,
            transactionAmount = BigDecimal("100.00"),
            currentBalance = BigDecimal("500.00")
        )
        assertEquals(BigDecimal("500.00"), newBalance)
    }

    @Test
    fun `credit card expense adds to outstanding balance`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = true,
            transactionType = TransactionType.EXPENSE,
            transactionAmount = BigDecimal("75.00"),
            currentBalance = BigDecimal("100.00")
        )
        assertEquals(BigDecimal("175.00"), newBalance)
    }

    @Test
    fun `credit card investment adds to outstanding balance`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = true,
            transactionType = TransactionType.INVESTMENT,
            transactionAmount = BigDecimal("150.00"),
            currentBalance = BigDecimal("100.00")
        )
        assertEquals(BigDecimal("250.00"), newBalance)
    }

    @Test
    fun `debit expense supports negative balance representing overdraft`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = false,
            transactionType = TransactionType.EXPENSE,
            transactionAmount = BigDecimal("150.00"),
            currentBalance = BigDecimal("100.00")
        )
        assertEquals(BigDecimal("-50.00"), newBalance)
    }

    @Test
    fun `debit investment supports negative balance representing overdraft`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = false,
            transactionType = TransactionType.INVESTMENT,
            transactionAmount = BigDecimal("150.00"),
            currentBalance = BigDecimal("100.00")
        )
        assertEquals(BigDecimal("-50.00"), newBalance)
    }

    @Test
    fun `debit credit preserves standard account balance`() {
        val newBalance = BalanceCalculator.calculateNewBalance(
            explicitBalance = null,
            isCreditCard = false,
            transactionType = TransactionType.CREDIT,
            transactionAmount = BigDecimal("100.00"),
            currentBalance = BigDecimal("500.00")
        )
        assertEquals(BigDecimal("500.00"), newBalance)
    }

    // ── signedBalanceEffect — the shared sign convention for add/edit/delete ──

    @Test
    fun `signed effect on debit account follows money direction`() {
        val a = BigDecimal("100.00")
        assertEquals(a, BalanceCalculator.signedBalanceEffect(false, TransactionType.INCOME, a))
        assertEquals(a.negate(), BalanceCalculator.signedBalanceEffect(false, TransactionType.EXPENSE, a))
        assertEquals(a.negate(), BalanceCalculator.signedBalanceEffect(false, TransactionType.INVESTMENT, a))
        assertEquals(a.negate(), BalanceCalculator.signedBalanceEffect(false, TransactionType.CREDIT, a))
    }

    @Test
    fun `signed effect on credit card tracks outstanding owed`() {
        val a = BigDecimal("100.00")
        // Spending raises outstanding; income (refund/repayment) lowers it.
        assertEquals(a, BalanceCalculator.signedBalanceEffect(true, TransactionType.EXPENSE, a))
        assertEquals(a, BalanceCalculator.signedBalanceEffect(true, TransactionType.CREDIT, a))
        assertEquals(a, BalanceCalculator.signedBalanceEffect(true, TransactionType.INVESTMENT, a))
        assertEquals(a.negate(), BalanceCalculator.signedBalanceEffect(true, TransactionType.INCOME, a))
    }

    @Test
    fun `transfers have no single-account effect - their legs carry it`() {
        val a = BigDecimal("100.00")
        assertEquals(0, BalanceCalculator.signedBalanceEffect(false, TransactionType.TRANSFER, a).signum())
        assertEquals(0, BalanceCalculator.signedBalanceEffect(true, TransactionType.TRANSFER, a).signum())
    }

    @Test
    fun `ownLegType reads a transfer by the leg its own account is`() {
        fun t(from: String?, to: String?, fromBank: String? = null, type: TransactionType = TransactionType.TRANSFER) =
            com.pennywiseai.tracker.data.database.entity.TransactionEntity(
                amount = BigDecimal.TEN, merchantName = "Synthetic", category = "Others", transactionType = type,
                dateTime = LocalDateTime.of(2026, 1, 1, 12, 0), transactionHash = "h",
                fromAccount = from, toAccount = to, fromBankName = fromBank
            )
        fun leg(txn: com.pennywiseai.tracker.data.database.entity.TransactionEntity) =
            BalanceCalculator.ownLegType(txn.transactionType, txn, "Bank", "1111")
        assertEquals(TransactionType.EXPENSE, leg(t("1111", "9999")))
        assertEquals(TransactionType.INCOME, leg(t("9999", "1111")))
        assertEquals(TransactionType.TRANSFER, leg(t(null, null)))
        assertEquals(TransactionType.TRANSFER, leg(t("1111", "1111")))
        assertEquals(TransactionType.TRANSFER, leg(t("1111", "9999", fromBank = "Other Bank")))
        assertEquals(TransactionType.EXPENSE, leg(t("1111", "9999", fromBank = "Bank")))
        assertEquals(TransactionType.INCOME, leg(t("1111", "9999", type = TransactionType.INCOME)))
    }

    /** #1742: a transfer SMS as the mapper saves it, read by the ledger. */
    private fun smsTransfer(from: String?, to: String?) = com.pennywiseai.parser.core.ParsedTransaction(
        amount = BigDecimal.TEN, type = com.pennywiseai.parser.core.TransactionType.TRANSFER, merchant = null,
        reference = null, accountLast4 = "1111", balance = null, smsBody = "Synthetic", sender = "TEST",
        timestamp = 0L, bankName = "Bank", fromAccount = from, toAccount = to
    ).toEntity()

    private fun manualSum(txn: com.pennywiseai.tracker.data.database.entity.TransactionEntity, bank: String, acct: String) =
        signedAccountSum(bank, acct, emptyList(), listOf(txn)) { true }

    @Test
    fun `a one-sided SMS transfer names its own side with the SMS's bank and moves only that account`() {
        val out = smsTransfer("1111", "9999")
        assertEquals("Bank", out.fromBankName)
        assertNull(out.toBankName)
        assertEquals(TransactionType.EXPENSE, BalanceCalculator.ownLegType(out.transactionType, out, "Bank", "1111"))
        assertEquals(BigDecimal.TEN, manualSum(out, "Cash", "9999"))

        val inbound = smsTransfer("9999", "1111")
        assertNull(inbound.fromBankName)
        assertEquals("Bank", inbound.toBankName)
        assertEquals(TransactionType.INCOME, BalanceCalculator.ownLegType(inbound.transactionType, inbound, "Bank", "1111"))
    }

    @Test
    fun `an SMS transfer never moves another bank's account that shares its last 4`() {
        val out = smsTransfer("1111", "9999")
        assertEquals(0, manualSum(out, "Other Bank", "1111").signum())
        assertEquals(TransactionType.TRANSFER, BalanceCalculator.ownLegType(out.transactionType, out, "Other Bank", "1111"))
    }

    @Test
    fun `an SMS transfer to an account with the same last 4 lowers the source`() {
        val same = smsTransfer("1111", "1111")
        assertEquals(true, same.ownLegStamped)
        assertEquals("Bank", same.fromBankName)
        assertNull(same.toBankName)
        assertEquals(TransactionType.EXPENSE, BalanceCalculator.ownLegType(same.transactionType, same, "Bank", "1111"))
        // The destination, another bank's account with those digits, gets the money.
        assertEquals(BigDecimal.TEN, manualSum(same, "Other Bank", "1111"))
        assertEquals(BigDecimal.TEN.negate(), manualSum(same, "Bank", "1111"))
        assertEquals("-", TransferRows.transferSign(same, TransferRows.accountKey("Bank", "1111")))
    }

    @Test
    fun `a row saved before #1742 with a banked side and a bankless one on the same digits sums as before`() {
        // e.g. a merge of Bank ••1234 into Bank ••5678 left from=(Bank, 5678), to=(none, 5678).
        val merged = smsTransfer("1111", "1111").copy(
            fromBankName = "Bank", fromAccount = "5678", toAccount = "5678", ownLegStamped = false
        )
        assertEquals(0, manualSum(merged, "Bank", "5678").signum())
        assertEquals(TransactionType.TRANSFER, BalanceCalculator.ownLegType(merged.transactionType, merged, "Bank", "5678"))
    }

    @Test
    fun `edit net effect - expense to income on a debit account swings by twice the amount`() {
        val a = BigDecimal("100.00")
        val net = BalanceCalculator.signedBalanceEffect(false, TransactionType.INCOME, a) -
            BalanceCalculator.signedBalanceEffect(false, TransactionType.EXPENSE, a)
        assertEquals(BigDecimal("200.00"), net)
    }

    // ── transferLegEffect — credit-card-aware transfer legs ──

    @Test
    fun `transfer leg on debit account moves with the money`() {
        val a = BigDecimal("100.00")
        assertEquals(a, BalanceCalculator.transferLegEffect(false, incoming = true, a))
        assertEquals(a.negate(), BalanceCalculator.transferLegEffect(false, incoming = false, a))
    }

    @Test
    fun `transfer leg on credit card flips sign - a payment reduces outstanding`() {
        val a = BigDecimal("100.00")
        assertEquals(a.negate(), BalanceCalculator.transferLegEffect(true, incoming = true, a))
        assertEquals(a, BalanceCalculator.transferLegEffect(true, incoming = false, a))
    }

    @Test
    fun `unanchoredAccounts flags only accounts whose rows are all transaction deltas`() {
        fun row(acct: String, source: String?, stated: Boolean?) = BalanceSourceRow("Bank", acct, source, stated)
        val rows = listOf(
            // Every SMS stated no balance: running total from 0 (#982).
            row("1111", "TRANSACTION", false),
            // One SMS stated the balance.
            row("2222", "TRANSACTION", false), row("2222", "TRANSACTION", true),
            // The user set it via Update Balance.
            row("3333", "TRANSACTION", false), row("3333", "MANUAL", null),
            // A balance-notification SMS.
            row("4444", "TRANSACTION", false), row("4444", null, null),
            // A TRANSACTION row whose transaction is gone: ambiguous, not flagged.
            row("5555", "TRANSACTION", null),
            // A manual account.
            row("6666", "OPENING", null), row("6666", "MANUAL", null)
        )
        assertEquals(setOf("Bank" to "1111"), BalanceCalculator.unanchoredAccounts(rows))
    }
}
