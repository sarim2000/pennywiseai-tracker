package com.pennywiseai.shared.domain.usecase

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TaughtBankSmsTest {
    private val sample = "Approved purchase of JOD 4.123 at TEST CAFE using card 2345."
    private val next = "Approved purchase of JOD 8.007 at TEST SHOP using card 0007."

    private fun taught(id: String = "fixture", bank: String = "Test Bank", stored: String = ""): String =
        assertNotNull(TaughtBankSms.save(
            stored, id, "AX-TESTBK-S", sample, TaughtBankSms.amountOptions(sample).first { it.text == "4.123" },
            "TEST CAFE", "2345", "CREDIT", "JOD", bank, "DOT_DECIMAL"
        ))

    @Test
    fun recognizesTheSameShapeAndSenderWithNoExampleAmountsOrMerchantsInStorage() {
        val raw = taught()
        assertEquals(listOf("TESTBK"), TaughtBankSms.catalog(raw).map { it.sender })
        val draft = assertNotNull(TaughtBankSms.preview(raw, "VM-TESTBK", next, 1234))
        assertEquals(8_007L, draft.amountMinor)
        assertEquals("JOD", draft.currency)
        assertEquals("TEST SHOP", draft.merchantName)
        assertNull(TaughtBankSms.preview(raw, "OTHER", next, 1234))
        assertNull(TaughtBankSms.preview(raw, "TESTBK", next.replace("Approved", "Declined"), 1234))
        assertNull(TaughtBankSms.save(
            "", "precision-fixture", "TESTBK", sample, TaughtBankSms.amountOptions(sample).first(),
            "TEST CAFE", "2345", "CREDIT", "INR", "Test Bank", "DOT_DECIMAL"
        ))
        assertEquals(false, raw.contains("TEST CAFE"))
        assertEquals(false, raw.contains("4.123"))
    }

    @Test
    fun conflictingTemplatesDoNotDraftAndAnAndroidMergeKeepsTheLocalTemplate() {
        val local = taught()
        assertEquals(local, TaughtBankSms.addFromAndroid(local, taught(bank = "Other Test Bank")))
        val conflict = taught(id = "other", bank = "Other Test Bank", stored = local)
        assertNull(TaughtBankSms.preview(conflict, "TESTBK", next, 1234))
        assertEquals(local, TaughtBankSms.delete(conflict, "other"))
    }

    @Test
    fun draftSavesOnlyOnConfirmationAndKeepsIgnoredAccountAndIdleRetryBehavior() = runTest {
        val transactions = FakeTransactions()
        val useCase = ImportBankSmsUseCase(transactions, FakeAccounts(), FakeMappings(), FakeRules(), FakeCategories())
        val raw = taught()
        assertNotNull(TaughtBankSms.preview(raw, "TESTBK", next, 1234))
        assertEquals(0, transactions.rows.size)
        assertIs<BankSmsImportResult.IgnoredAccount>(
            useCase.confirmTaught(raw, "TESTBK", next, 1234, listOf(IgnoredSmsAccount("Test Bank", "0007")))
        )
        assertEquals(0, transactions.rows.size)
        val saved = assertIs<BankSmsImportResult.Saved>(
            useCase.confirmTaught(raw, "TESTBK", next, 1234, emptyList())
        ).transaction
        assertEquals(8_007L, saved.amountMinor)
        assertEquals("0007", saved.accountLast4)
        assertIs<BankSmsImportResult.Duplicate>(
            useCase.confirmTaught(raw, "TESTBK", next, 1234, emptyList())
        )
        assertEquals(1, transactions.rows.size)
    }
}
