package com.pennywiseai.tracker.data.ledger

import com.pennywiseai.parser.core.ParsedTransaction
import com.pennywiseai.parser.core.bank.BankParserFactory
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.mapper.toEntity
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.pennywiseai.parser.core.TransactionType as ParsedType

/** A transfer SMS marks its own side, then moves its own account by direction. */
class SmsTransferSidesTest {

    private val noMerges: (String, String, String) -> String = { _, _, suffix -> suffix }

    private fun parse(body: String, sender: String): ParsedTransaction =
        requireNotNull(BankParserFactory.parse(body, sender, TIME)) { "not parsed: $body" }

    private fun saved(
        parsed: ParsedTransaction,
        merges: (String, String, String) -> String = noMerges,
        edit: TransactionEntity.() -> TransactionEntity = { this }
    ) = parsed.toEntity().edit().withSmsTransferSides(parsed, merges)

    private fun TransactionEntity.sides() = listOf(fromBankName, fromAccount, toBankName, toAccount)

    @Test
    fun `a Banque Misr transfer between two accounts marks its own as the source`() {
        val row = saved(parse(BM_TRANSFER, BM))

        assertEquals(listOf(BM, "1111", null, "2222"), row.sides())
        assertEquals(TransactionType.EXPENSE, row.ownTransferLegType())
    }

    @Test
    fun `a Banque Misr card payment moves its account out and a reversal moves it back in`() {
        val payment = saved(parse(BM_CARD_PAYMENT, BM))
        assertEquals(listOf(BM, "5678", null, null), payment.sides())
        assertEquals(TransactionType.EXPENSE, payment.ownTransferLegType())

        val reversal = saved(parse(BM_CARD_REVERSAL, BM))
        assertEquals(listOf(null, null, BM, "5678"), reversal.sides())
        assertEquals(TransactionType.INCOME, reversal.ownTransferLegType())
    }

    @Test
    fun `both FAB transfer shapes mark their own account as the source`() {
        for ((body, own, other) in listOf(
            Triple(FAB_TO_IBAN, "0002", "0001"), Triple(FAB_FROM_TO, "0003", "0002")
        )) {
            val parsed = parse(body, "FAB")
            val row = saved(parsed)
            assertEquals(body, listOf(parsed.bankName, own, null, other), row.sides())
            assertEquals(body, TransactionType.EXPENSE, row.ownTransferLegType())
        }
    }

    @Test
    fun `an ICICI short mask merged into a 4-digit account keeps its direction`() {
        val raw = parse(ICICI_IMPS, "JD-ICICIT-S")
        val mappings = mapOf(BankAccountMergeStore.mappingKey(raw.bankName, raw.currency, "123") to "9123")
        val parsed = BankAccountMergeStore.resolve(raw, mappings)

        val row = saved(parsed, { bank, currency, suffix -> BankAccountMergeStore.resolveSuffix(bank, currency, suffix, mappings) })

        assertEquals(listOf(raw.bankName, "9123", null, "456"), row.sides())
        assertEquals(TransactionType.EXPENSE, row.ownTransferLegType())
    }

    @Test
    fun `nothing is marked when the own account is neither side or both`() {
        val transfer = parse(BM_TRANSFER, BM)
        for (parsed in listOf(
            transfer.copy(accountLast4 = "3333"),
            transfer.copy(toAccount = "1111")
        )) {
            val row = saved(parsed)
            assertEquals(parsed.toEntity().sides(), row.sides())
            assertNull(row.ownTransferLegType())
        }
    }

    @Test
    fun `a card's SMS, another type, or no account leaves the row as it is`() {
        val transfer = parse(BM_TRANSFER, BM)
        for (parsed in listOf(
            transfer.copy(isFromCard = true),
            transfer.copy(type = ParsedType.EXPENSE),
            transfer.copy(accountLast4 = null)
        )) {
            assertEquals(parsed.toEntity().sides(), saved(parsed).sides())
        }
    }

    @Test
    fun `a row a rule moved, retyped or paired, or a side it set, isn't marked`() {
        val transfer = parse(BM_TRANSFER, BM)
        val unmarked = transfer.toEntity().sides()

        assertEquals(unmarked, saved(transfer) { copy(accountNumber = "9999") }.sides()) // moved
        assertEquals(unmarked, saved(transfer) { copy(transactionType = TransactionType.EXPENSE) }.sides())
        assertEquals(unmarked, saved(transfer) { copy(transferPairId = "pair") }.sides())
        // A rule named the source: the rule's side stays, the destination isn't the own account.
        val ruleSide = saved(transfer) { copy(fromAccount = "1111", fromBankName = "Other Bank") }
        assertEquals(listOf("Other Bank", "1111", null, "2222"), ruleSide.sides())
        assertNull(ruleSide.ownTransferLegType())
    }

    @Test
    fun `a transfer moves its own account only when the SMS and the saved row are both transfers off an account`() {
        val row = saved(parse(BM_TRANSFER, BM))

        assertEquals(TransactionType.EXPENSE, row.smsTransferBalanceType(ParsedType.TRANSFER, ParsedType.TRANSFER, false))
        assertNull(row.smsTransferBalanceType(ParsedType.TRANSFER, ParsedType.EXPENSE, false)) // a rule retyped it
        assertNull(row.smsTransferBalanceType(ParsedType.EXPENSE, ParsedType.TRANSFER, false)) // e.g. a routed ATM SMS
        assertNull(row.smsTransferBalanceType(ParsedType.TRANSFER, ParsedType.TRANSFER, true))
    }

    @Test
    fun `an older row whose sides name no bank, or a paired leg, has no own direction`() {
        val old = parse(BM_TRANSFER, BM).toEntity()
        assertNull(old.ownTransferLegType())

        val marked = saved(parse(BM_TRANSFER, BM))
        assertNull(marked.copy(transferPairId = "pair").ownTransferLegType())
    }

    private companion object {
        const val TIME = 1_767_225_600_000L
        const val BM = "Banque Misr"

        // Synthetic samples, as in the parsers' own tests.
        const val BM_TRANSFER =
            "تم تحويل مبلغ 15000.75EGP  من حساب رقم xxx1111      الى حساب رقم xxx2222      فى 01-FEB-2026"
        const val BM_CARD_PAYMENT =
            "تم تحويل مبلغ 4000EGP      من حساب رقم xxx5678      الى كارت ائتمان / مسبق الدفع فى 03-SEP-2025"
        const val BM_CARD_REVERSAL =
            "تم الغاء تحويل مبلغ 4000EGP      من حساب رقم xxx5678      الى كارت ائتمان / مسبق الدفع فى 03-SEP-2025"
        const val FAB_TO_IBAN = "Dear Customer, your funds transfer request of  AED 3,555.00 to IBAN/Account/Card " +
            "XXXX0001  has been processed successfully from your account/card XXXX0002 on 12/06/2025 16:43"
        const val FAB_FROM_TO = "Dear Customer, your funds transfer request of AED 130.00 from account XXXX0003 " +
            "to account XXXX0002 has been processed on 24/02/2025 00:31."
        const val ICICI_IMPS = "ICICI Bank Acct XX123 debited with Rs 10 on 20-Dec-25 & Acct XX456 credited." +
            "IMPS:ABCDEF123456. -ICICI Bank"
    }
}
