package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.presentation.common.filterTransactionsByAccount
import com.pennywiseai.tracker.presentation.transactions.calculateCurrencyGroupedTotals
import com.pennywiseai.tracker.utils.CurrencyFormatter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime
import java.util.Locale

/** A manual transfer in its source's list, its target's list and the unfiltered list. */
class TransferRowsTest {

    private val defaultLocale = Locale.getDefault()

    @After
    fun restoreLocale() = Locale.setDefault(defaultLocale)

    private val source = TransferRows.accountKey(SOURCE_BANK, "5202")
    private val target = TransferRows.accountKey(TARGET_BANK, "0100")

    private fun transfer(
        id: Long = 1,
        toBank: String? = TARGET_BANK,
        toAccount: String? = "0100",
        fromAccount: String? = "5202",
        smsBody: String? = null,
        pairId: String? = null,
    ) = row(id, TransactionType.TRANSFER, fromAccount = fromAccount, toBank = toBank, toAccount = toAccount, smsBody = smsBody, pairId = pairId)

    private fun row(
        id: Long,
        type: TransactionType,
        bank: String = SOURCE_BANK,
        account: String = "5202",
        fromAccount: String? = null,
        fromBank: String? = if (fromAccount != null) bank else null,
        toBank: String? = null,
        toAccount: String? = null,
        smsBody: String? = null,
        pairId: String? = null,
        amount: String = "100",
        currency: String = "EGP",
        dateTime: LocalDateTime = LocalDateTime.of(2026, 1, 1, 12, 0),
    ) = TransactionEntity(
        id = id,
        amount = BigDecimal(amount),
        merchantName = "Transfer",
        category = "Others",
        transactionType = type,
        dateTime = dateTime,
        transactionHash = "transfer-rows-$id",
        bankName = bank,
        accountNumber = account,
        fromAccount = fromAccount,
        fromBankName = fromBank,
        toAccount = toAccount,
        toBankName = toBank,
        smsBody = smsBody,
        transferPairId = pairId,
        currency = currency,
    )

    private fun ids(rows: List<TransactionEntity>) = rows.map { it.id }

    // ─── Transactions screen account filter ──────────────────────────────────

    @Test
    fun `the target's filter shows a manual transfer, the source's still does`() {
        val rows = listOf(transfer())
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(rows, target)))
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(rows, source)))
    }

    @Test
    fun `a row of another type with a target account is not pulled in`() {
        val rows = listOf(
            row(1, TransactionType.EXPENSE, toBank = TARGET_BANK, toAccount = "0100"),
            row(2, TransactionType.INCOME, toBank = TARGET_BANK, toAccount = "0100"),
        )
        assertEquals(emptyList<Long>(), ids(filterTransactionsByAccount(rows, target)))
    }

    @Test
    fun `an SMS row edited into a transfer shows in the target with a plus`() {
        val edited = transfer(smsBody = "synthetic")
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(edited), target)))
        assertEquals("+", TransferRows.transferSign(edited, target))
    }

    @Test
    fun `an incoming SMS row filed under the target shows in the source with a minus`() {
        val incoming = row(
            1, TransactionType.TRANSFER, bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = SOURCE_BANK,
            toBank = TARGET_BANK, toAccount = "0100", smsBody = "synthetic",
        )
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(incoming), source)))
        assertEquals("-", TransferRows.transferSign(incoming, source))
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(incoming), target)))
        assertEquals("+", TransferRows.transferSign(incoming, target))
    }

    @Test
    fun `an ATM withdrawal routed to a Cash wallet shows in the wallet with a plus`() {
        val atm = transfer(toBank = "Cash", toAccount = "", smsBody = "synthetic")
        val wallet = TransferRows.accountKey("Cash", "")
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(atm), wallet)))
        assertEquals("+", TransferRows.transferSign(atm, wallet))
    }

    @Test
    fun `a parsed SMS transfer with no bank on the other side is not matched`() {
        val incoming = row(1, TransactionType.TRANSFER, bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = null, toAccount = "0100", smsBody = "synthetic")
        val outgoing = row(2, TransactionType.TRANSFER, fromAccount = "5202", toBank = null, toAccount = "0100", smsBody = "synthetic")
        assertEquals(listOf(2L), ids(filterTransactionsByAccount(listOf(incoming, outgoing), source)))
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(incoming, outgoing), target)))
    }

    @Test
    fun `a row filed under the account that also names it as a side is listed once`() {
        val filed = row(1, TransactionType.TRANSFER, bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = SOURCE_BANK, toBank = TARGET_BANK, toAccount = "0100")
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(filed), target)))
    }

    @Test
    fun `a transfer with no target bank is not matched`() {
        assertEquals(emptyList<Long>(), ids(filterTransactionsByAccount(listOf(transfer(toBank = null)), target)))
    }

    @Test
    fun `the same last four at another bank is not matched`() {
        val other = TransferRows.accountKey("Other Bank", "0100")
        assertEquals(emptyList<Long>(), ids(filterTransactionsByAccount(listOf(transfer()), other)))
    }

    @Test
    fun `a marked pair's legs are not duplicated`() {
        val out = transfer(1, pairId = "pair-1")
        val incoming = row(2, TransactionType.TRANSFER, bank = TARGET_BANK, account = "0100", fromAccount = "5202", toBank = TARGET_BANK, toAccount = "0100", pairId = "pair-1")
        assertEquals(listOf(2L), ids(filterTransactionsByAccount(listOf(out, incoming), target)))
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(out, incoming), source)))
    }

    @Test
    fun `a manual transfer to a Cash wallet shows in the wallet with a plus`() {
        val toWallet = transfer(toBank = "Cash", toAccount = "")
        val wallet = TransferRows.accountKey("Cash", "")
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(toWallet), wallet)))
        assertEquals("+", TransferRows.transferSign(toWallet, wallet))
    }

    // ─── Sign ────────────────────────────────────────────────────────────────

    @Test
    fun `minus in the source's list, plus in the target's, none unfiltered`() {
        assertEquals("-", TransferRows.transferSign(transfer(), source))
        assertEquals("+", TransferRows.transferSign(transfer(), target))
        assertEquals("", TransferRows.transferSign(transfer(), null))
    }

    @Test
    fun `a transfer SMS linked to your other account at the bank is minus in its own, plus in the other`() {
        val linked = row(
            1, TransactionType.TRANSFER, fromAccount = "5202", toBank = SOURCE_BANK, toAccount = "7300", smsBody = "synthetic",
        )
        val other = TransferRows.accountKey(SOURCE_BANK, "7300")
        assertEquals("-", TransferRows.transferSign(linked, source))
        assertEquals("+", TransferRows.transferSign(linked, other))
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(linked), other)))
    }

    @Test
    fun `an incoming row whose unknown source shares the target's last four still gets a plus`() {
        val incoming = row(
            1, TransactionType.TRANSFER, bank = TARGET_BANK, account = "0100", fromAccount = "0100", fromBank = null,
            toBank = TARGET_BANK, toAccount = "0100", smsBody = "synthetic",
        )
        assertEquals("+", TransferRows.transferSign(incoming, target))
    }

    @Test
    fun `a parsed incoming row with no bank on either side gets a plus in its own account`() {
        val incoming = row(
            1, TransactionType.TRANSFER, bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = null,
            toBank = null, toAccount = "0100", smsBody = "synthetic",
        )
        assertEquals("+", TransferRows.transferSign(incoming, target))
    }

    @Test
    fun `a parsed row with its own last four on both bankless sides gets no sign`() {
        val ambiguous = row(
            1, TransactionType.TRANSFER, bank = TARGET_BANK, account = "0100", fromAccount = "0100", fromBank = null,
            toBank = null, toAccount = "0100", smsBody = "synthetic",
        )
        assertEquals("", TransferRows.transferSign(ambiguous, target))
    }

    @Test
    fun `a parsed outgoing row with no source bank still gets a minus in its own account`() {
        val outgoing = row(1, TransactionType.TRANSFER, fromAccount = "5202", fromBank = null, toAccount = "0100", smsBody = "synthetic")
        assertEquals("-", TransferRows.transferSign(outgoing, source))
    }

    @Test
    fun `no sign for a row of another type or an account on both sides`() {
        assertEquals("", TransferRows.transferSign(row(1, TransactionType.EXPENSE, toBank = TARGET_BANK, toAccount = "0100"), target))
        assertEquals("", TransferRows.transferSign(transfer(toBank = SOURCE_BANK, toAccount = "5202"), source))
    }

    @Test
    fun `the sign stays on the left in an RTL locale`() {
        Locale.setDefault(Locale.forLanguageTag("ar"))
        val amount = "EGP 100"
        val plus = CurrencyFormatter.signed(TransferRows.transferSign(transfer(), target), amount)
        val minus = CurrencyFormatter.signed(TransferRows.transferSign(transfer(), source), amount)
        // Inside a left-to-right isolate, so the sign renders before the amount.
        assertEquals("\u2066+EGP 100\u2069", plus)
        assertEquals("\u2066-EGP 100\u2069", minus)
    }

    // ─── Balance after ───────────────────────────────────────────────────────

    @Test
    fun `an SMS row's balance shows only in the account it is filed under`() {
        val edited = transfer(smsBody = "synthetic")
        assertEquals(true, TransferRows.balanceAfterBelongsTo(edited, source))
        assertEquals(false, TransferRows.balanceAfterBelongsTo(edited, target))
        assertEquals(true, TransferRows.balanceAfterBelongsTo(edited, null))
    }

    @Test
    fun `an incoming row's balance shows in the target it is filed under, not the source`() {
        val incoming = row(
            1, TransactionType.TRANSFER, bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = SOURCE_BANK,
            toBank = TARGET_BANK, toAccount = "0100", smsBody = "synthetic",
        )
        assertEquals(true, TransferRows.balanceAfterBelongsTo(incoming, target))
        assertEquals(false, TransferRows.balanceAfterBelongsTo(incoming, source))
    }

    @Test
    fun `a row that isn't a transfer keeps its balance`() {
        assertEquals(true, TransferRows.balanceAfterBelongsTo(row(1, TransactionType.EXPENSE), target))
    }

    // ─── An account's own row for the same money ─────────────────────────────

    private val noon = LocalDateTime.of(2026, 1, 1, 12, 0)

    /** The target's own SMS row for [transfer]'s money, as its bank sent it. */
    private fun credit(type: TransactionType = TransactionType.INCOME, amount: String = "100", currency: String = "EGP", at: LocalDateTime = noon) =
        row(2, type, bank = TARGET_BANK, account = "0100", amount = amount, currency = currency, dateTime = at)

    @Test
    fun `a manual transfer is not listed in a target that has its own credit row`() {
        val rows = listOf(transfer(), credit())
        assertEquals(listOf(2L), ids(filterTransactionsByAccount(rows, target)))
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(rows, source)))
    }

    @Test
    fun `a manual transfer into an account with no row of its own is listed with a plus`() {
        val rows = listOf(transfer())
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(rows, target)))
        assertEquals("+", TransferRows.transferSign(rows[0], target))
    }

    @Test
    fun `the source's own debit suppresses a transfer filed under the target, its own credit does not`() {
        // A transfer filed under the target, naming the source: the source's own row is a debit.
        val incoming = row(
            1, TransactionType.TRANSFER, bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = SOURCE_BANK,
            toBank = TARGET_BANK, toAccount = "0100",
        )
        val debit = row(2, TransactionType.EXPENSE)
        val wrongWay = row(3, TransactionType.INCOME)
        assertEquals(listOf(2L), ids(filterTransactionsByAccount(listOf(incoming, debit), source)))
        assertEquals(listOf(1L, 3L), ids(filterTransactionsByAccount(listOf(incoming, wrongWay), source)))
    }

    @Test
    fun `an own row going the wrong way does not suppress the transfer`() {
        // The target's own row is a debit of the same amount: not the money that arrived.
        assertEquals(listOf(1L, 2L), ids(filterTransactionsByAccount(listOf(transfer(), credit(TransactionType.EXPENSE)), target)))
    }

    @Test
    fun `two unpaired transfers edited one by one show once per account and total once`() {
        val out = transfer(id = 1)
        val into = row(
            2, TransactionType.TRANSFER, bank = TARGET_BANK, account = "0100", fromAccount = "5202", fromBank = SOURCE_BANK,
            toBank = TARGET_BANK, toAccount = "0100",
        )
        val rows = listOf(out, into)
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(rows, source)))
        assertEquals(listOf(2L), ids(filterTransactionsByAccount(rows, target)))
        val totals = calculateCurrencyGroupedTotals(filterTransactionsByAccount(rows, target))
        assertEquals(0, BigDecimal("100").compareTo(totals.totalsByCurrency.getValue("EGP").transfer))
    }

    @Test
    fun `a near miss does not suppress the transfer`() {
        val nearMisses = listOf(
            credit(amount = "101"),
            credit(currency = "USD"),
            credit(at = noon.plusMinutes(61)),
            credit(at = noon.minusMinutes(61)),
        )
        nearMisses.forEach { near ->
            assertEquals(listOf(1L, 2L), ids(filterTransactionsByAccount(listOf(transfer(), near), target)))
        }
        // Inside the window, and the same amount written differently, it does.
        assertEquals(listOf(2L), ids(filterTransactionsByAccount(listOf(transfer(), credit(amount = "100.00", at = noon.plusMinutes(60))), target)))
    }

    @Test
    fun `a deleted own row does not suppress the transfer`() {
        val deleted = credit().copy(isDeleted = true)
        assertEquals(listOf(1L, 2L), ids(filterTransactionsByAccount(listOf(transfer(), deleted), target)))
    }

    @Test
    fun `a paired leg is unaffected by an own row`() {
        val paired = transfer(pairId = "pair-1")
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(paired), source)))
        assertEquals(listOf(2L), ids(filterTransactionsByAccount(listOf(paired, credit()), target)))
    }

    // ─── Title ───────────────────────────────────────────────────────────────

    @Test
    fun `the title names source then target with the original arrow, the same in every list`() {
        assertEquals("Transfer ${iso("••5202")} → ${iso("••0100")}", TransferRows.routeTitle(transfer(), "Transfer"))
    }

    @Test
    fun `a Cash wallet with no number is named by its bank`() {
        assertEquals(
            "Transfer ${iso("••5202")} → ${iso("Cash")}",
            TransferRows.routeTitle(transfer(toBank = "Cash", toAccount = ""), "Transfer")
        )
    }

    @Test
    fun `a wallet saved without a number is named by its bank, not by the end of its marker`() {
        assertEquals(
            "Transfer ${iso("••5202")} → ${iso("GPay Wallet")}",
            TransferRows.routeTitle(transfer(toBank = "GPay Wallet", toAccount = "WALLET"), "Transfer")
        )
        assertEquals(null, TransferRows.shortAccount("WALLET"))
        assertEquals("0100", TransferRows.shortAccount("0100"))
    }

    @Test
    fun `an English title keeps the rightward arrow, whatever the system layout`() {
        // The title is laid out by its own first strong character, so the arrow can't follow the layout direction.
        assertEquals("Transfer ${iso("••5202")} → ${iso("••0100")}", TransferRows.routeTitle(transfer(), "Transfer"))
    }

    @Test
    fun `a title that reads right to left gets the arrow pointing on to the target`() {
        // Laid out right to left this reads "تحويل ••5202 ← ••0100": source first, the arrow pointing on to the target.
        assertEquals("تحويل ${iso("••5202")} ← ${iso("••0100")}", TransferRows.routeTitle(transfer(), "تحويل"))
    }

    @Test
    fun `a marked pair's legs keep their per-leg titles`() {
        assertNull(TransferRows.routeTitle(transfer(pairId = "pair-1"), "Transfer"))
    }

    @Test
    fun `no route title without both accounts or for another type`() {
        assertNull(TransferRows.routeTitle(transfer(fromAccount = null), "Transfer"))
        assertNull(TransferRows.routeTitle(transfer(toAccount = null), "Transfer"))
        assertNull(TransferRows.routeTitle(row(1, TransactionType.EXPENSE, fromAccount = "5202", toAccount = "0100"), "Transfer"))
    }

    private fun iso(s: String) = "\u2068$s\u2069"

    private companion object {
        const val SOURCE_BANK = "Test Bank"
        const val TARGET_BANK = "Other Test Bank"
    }
}
