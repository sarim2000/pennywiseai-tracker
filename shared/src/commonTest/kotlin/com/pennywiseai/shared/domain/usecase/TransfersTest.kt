package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.model.SharedTransactionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A transfer's two legs. Synthetic accounts and amounts. */
class TransfersTest {
    private val wallet = TransferAccount("Test Wallet", "0001")
    private val savings = TransferAccount("Test Savings", "")

    private fun input(amountMinor: Long = 10_000, from: TransferAccount = wallet, to: TransferAccount = savings) =
        TransferInput(amountMinor, "jod", occurredAtEpochMillis = 5_000L, note = "  Monthly top-up ", from = from, to = to)

    @Test
    fun aTransferIsOneLegOutOfItsSourceAndOneIntoItsDestination() {
        val (out, into) = Transfers.legs("pair-1", input(), now = 9_000L)

        assertEquals("Transfer to Test Savings", out.merchantName)
        assertEquals("Test Wallet", out.bankName)
        assertEquals("0001", out.accountLast4)
        assertFalse(out.isTransferIn)

        assertEquals("Transfer from Test Wallet ••0001", into.merchantName)
        assertEquals("Test Savings", into.bankName)
        // An account with no last four is stored as none, as a manual add stores it.
        assertNull(into.accountLast4)
        assertTrue(into.isTransferIn)

        for (leg in listOf(out, into)) {
            assertEquals("pair-1", leg.transferPairId)
            assertEquals(SharedTransactionType.TRANSFER, leg.transactionType)
            // 10.000 JOD on both sides, in three decimals.
            assertEquals(10_000L, leg.amountMinor)
            assertEquals("JOD", leg.currency)
            assertEquals(Transfers.CATEGORY, leg.category)
            assertEquals(5_000L, leg.occurredAtEpochMillis)
            assertEquals("Monthly top-up", leg.note)
        }
    }

    @Test
    fun aTransferNeedsAnAmountAndTwoDifferentAccounts() {
        assertNull(Transfers.problem(input()))
        assertEquals("Amount must be greater than zero", Transfers.problem(input(amountMinor = 0)))
        assertEquals("Pick two different accounts", Transfers.problem(input(to = TransferAccount(" Test Wallet ", "0001"))))
        assertEquals(
            "Pick the account the money leaves and the one it goes to",
            Transfers.problem(input(from = TransferAccount(" ", "")))
        )
    }
}
