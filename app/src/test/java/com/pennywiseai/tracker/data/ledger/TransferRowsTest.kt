package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.presentation.common.filterTransactionsByAccount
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
    ) = TransactionEntity(
        id = id,
        amount = BigDecimal("100"),
        merchantName = "Transfer",
        category = "Others",
        transactionType = type,
        dateTime = LocalDateTime.of(2026, 1, 1, 12, 0),
        transactionHash = "transfer-rows-$id",
        bankName = bank,
        accountNumber = account,
        fromAccount = fromAccount,
        fromBankName = fromBank,
        toAccount = toAccount,
        toBankName = toBank,
        smsBody = smsBody,
        transferPairId = pairId,
        currency = "EGP",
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

    // ─── Title ───────────────────────────────────────────────────────────────

    @Test
    fun `the title names source then target with the original arrow, the same in every list`() {
        assertEquals("Transfer ${iso("••5202")} → ${iso("••0100")}", TransferRows.routeTitle(transfer(), "Transfer", rtl = false))
    }

    @Test
    fun `a Cash wallet with no number is named by its bank`() {
        assertEquals(
            "Transfer ${iso("••5202")} → ${iso("Cash")}",
            TransferRows.routeTitle(transfer(toBank = "Cash", toAccount = ""), "Transfer", rtl = false)
        )
    }

    @Test
    fun `in RTL the arrow points from source to target in reading order`() {
        // Laid out right to left this reads "تحويل ••5202 ← ••0100": source first, the arrow pointing on to the target.
        assertEquals("تحويل ${iso("••5202")} ← ${iso("••0100")}", TransferRows.routeTitle(transfer(), "تحويل", rtl = true))
    }

    @Test
    fun `a marked pair's legs keep their per-leg titles`() {
        assertNull(TransferRows.routeTitle(transfer(pairId = "pair-1"), "Transfer", rtl = false))
    }

    @Test
    fun `no route title without both accounts or for another type`() {
        assertNull(TransferRows.routeTitle(transfer(fromAccount = null), "Transfer", rtl = false))
        assertNull(TransferRows.routeTitle(transfer(toAccount = null), "Transfer", rtl = false))
        assertNull(TransferRows.routeTitle(row(1, TransactionType.EXPENSE, fromAccount = "5202", toAccount = "0100"), "Transfer", rtl = false))
    }

    private fun iso(s: String) = "\u2068$s\u2069"

    private companion object {
        const val SOURCE_BANK = "Test Bank"
        const val TARGET_BANK = "Other Test Bank"
    }
}
