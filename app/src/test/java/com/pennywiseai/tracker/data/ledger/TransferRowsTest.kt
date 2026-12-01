package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.presentation.common.filterTransactionsByAccount
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime

/** A manual transfer in its source's and its target's account filter. */
class TransferRowsTest {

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
        fromBankName = if (fromAccount != null) bank else null,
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
    fun `an SMS transfer is not shown in the target's filter`() {
        assertEquals(emptyList<Long>(), ids(filterTransactionsByAccount(listOf(transfer(smsBody = "synthetic")), target)))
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
    fun `a manual transfer to a Cash wallet shows in the wallet`() {
        val toWallet = transfer(toBank = "Cash", toAccount = "")
        val wallet = TransferRows.accountKey("Cash", "")
        assertEquals(listOf(1L), ids(filterTransactionsByAccount(listOf(toWallet), wallet)))
    }

    private companion object {
        const val SOURCE_BANK = "Test Bank"
        const val TARGET_BANK = "Other Test Bank"
    }
}
