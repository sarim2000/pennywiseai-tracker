package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.model.SharedTransactionType
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

// Made-up wordings no bank parser reads; every name and number is fake.
private const val UNREAD_SPEND = "HDFC Bank: Rs 320.00 sent towards TESTSHOP."
private const val UNREAD_CHARGE = "Emirates NBD: AED 45.00 charged by TESTSHOP."
private const val OTP = "Your OTP for a payment of Rs 500.00 at TESTSHOP is 000000. Do not share it. HDFC Bank"
private const val PROMO = "HDFC Bank: Get a personal loan of up to Rs 5,00,000 today. Apply now."
private const val REMINDER = "HDFC Bank: Rs 320.00 will be debited from your account on 01-01 for TESTSHOP autopay."
private const val AT = 1_792_000_000_000L

class UnrecognizedSmsReviewTest {
    private val transactions = FakeTransactions()
    private val useCase = ImportBankSmsUseCase(transactions, FakeAccounts(), FakeMappings(), FakeRules(), FakeCategories())

    @Test
    fun aKnownBanksSpendNoParserReadsIsHeldForReview() = runTest {
        val result = assertIs<BankSmsImportResult.Unparsed>(useCase.execute("AX-HDFCBK-S", UNREAD_SPEND, AT))

        assertEquals("HDFC Bank", result.bankName)
        assertTrue(result.reviewable)
    }

    @Test
    fun aKnownBanksOtherMessagesAreNotHeld() = runTest {
        for (body in listOf(OTP, PROMO, REMINDER)) {
            val result = assertIs<BankSmsImportResult.Unparsed>(useCase.execute("AX-HDFCBK-S", body, AT), body)
            assertFalse(result.reviewable, body)
        }
    }

    @Test
    fun aMessageFromNoKnownBankIsNotHeld() = runTest {
        assertEquals(BankSmsImportResult.NotATransaction, useCase.execute(null, "Rs 320.00 sent towards TESTSHOP.", AT))
    }

    @Test
    fun readingAgainFillsInWhatItCan() {
        assertEquals(
            UnrecognizedSmsReading(
                bankName = "HDFC Bank", amountMinor = 32_000L, currency = "INR",
                transactionType = "EXPENSE", merchantName = "Testshop", accountLast4 = null
            ),
            readUnrecognizedSms("AX-HDFCBK-S", UNREAD_SPEND, AT)
        )
        // No sender given: the bank is guessed from the body, as on import.
        assertEquals("HDFC Bank", readUnrecognizedSms(null, UNREAD_SPEND, AT).bankName)
    }

    @Test
    fun aBareRupeeSignTakesTheBanksOwnRupee() {
        // "Rs" from a Nepali bank is NPR, not INR; a code spelled out is taken as written.
        assertEquals("NPR", readUnrecognizedSms("NABIL", "Nabil Bank: Rs 500.00 sent towards TESTSHOP.", AT).currency)
        assertEquals("INR", readUnrecognizedSms("NABIL", "Nabil Bank: INR 500.00 sent towards TESTSHOP.", AT).currency)
        assertEquals("INR", readUnrecognizedSms("AX-HDFCBK-S", UNREAD_SPEND, AT).currency)
        // Only INR has "₹", and a code counts glued to the figure or in lower case.
        assertEquals("INR", readUnrecognizedSms("NABIL", "Nabil Bank: ₹500.00 sent towards TESTSHOP.", AT).currency)
        assertEquals("INR", readUnrecognizedSms("NABIL", "Nabil Bank: INR500.00 sent towards TESTSHOP.", AT).currency)
        assertEquals("INR", readUnrecognizedSms("NABIL", "Nabil Bank: Rs 500.00 (inr) sent towards TESTSHOP.", AT).currency)
    }

    @Test
    fun anAddedTextArrivingAgainIsADuplicate() = runTest {
        val input = ManualTransactionInput(
            amountMinor = 32_000L, merchantName = "Testshop", category = "Others", currency = "INR",
            transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = AT
        )
        val create = CreateManualTransactionUseCase(transactions)
        assertIs<TransactionMutationResult.Success>(create.execute(input, resolvesUnrecognizedSmsId = 1L, smsBody = UNREAD_SPEND))

        // Only the text's fingerprint is kept, and the same text again, read any way, is that row.
        assertEquals(AiSmsValidator.aiTransactionHash(UNREAD_SPEND), transactions.rows.single().transactionHash)
        assertEquals(BankSmsImportResult.Duplicate, useCase.execute(null, UNREAD_SPEND, AT + 1))
        // A held copy of a text saved meanwhile isn't added a second time.
        assertIs<TransactionMutationResult.ValidationError>(create.execute(input, resolvesUnrecognizedSmsId = 2L, smsBody = UNREAD_SPEND))
        assertEquals(1, transactions.rows.size)
    }

    @Test
    fun readingAgainLeavesOutWhatItCantFind() {
        val charge = readUnrecognizedSms("ENBD", UNREAD_CHARGE, AT)
        assertEquals(4_500L, charge.amountMinor)
        assertEquals("AED", charge.currency)
        assertEquals(null, charge.merchantName)

        // An OTP yields only its bank: nothing to start an Add with.
        assertEquals(UnrecognizedSmsReading(bankName = "HDFC Bank"), readUnrecognizedSms("AX-HDFCBK-S", OTP, AT))
    }
}
