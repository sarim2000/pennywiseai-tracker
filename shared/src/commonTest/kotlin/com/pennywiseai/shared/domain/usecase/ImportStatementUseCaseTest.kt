package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.statement.SharedStatementImportResult
import com.pennywiseai.shared.data.statement.SliceSharedStatementParser
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

// A synthetic slice statement (layout only; every name, number and reference is made up).
private val STATEMENT = """
    01 Jan '26 - 31 Jan '26
    1/1
    Mr TEST PERSON
    Customer ID 100000000001
    Account SAVINGS
    A/C number 999900005678
    IFSC NESF0000999
    Opening balance Total credits Interest earned Total debits Closing balance
    + + - =
    ₹100 ₹0 ₹0 ₹12.35 ₹87.65
    DATE DETAILS REF NO. AMOUNT BALANCE
    04 Jan '26 UPI-Debit-999900002222-OTHER SHOP-WXYZ0AB1234-shop@upi-123456 2026010412345679 -₹12.35 ₹87.65
    Generated on 31 Jan '26
    Need help? Contact our support team at help@slice.bank.in or +91-0000000000 slice small finance bank
""".trimIndent()

class ImportStatementUseCaseTest {
    private val transactions = FakeTransactions()
    private val useCase = ImportStatementUseCase(
        transactions,
        ruleRepository = null,
        merchantMappingRepository = null,
        categoryRepository = null,
        references = { reference -> transactions.rows.filter { it.reference == reference } },
        write = { candidates, _ ->
            var inserted = 0
            for (candidate in candidates) {
                val row = candidate.transaction
                if (transactions.getByHash(checkNotNull(row.transactionHash)) != null) continue
                if (candidate.trustedReference != null && transactions.rows.any {
                        it.reference == candidate.trustedReference && candidate.matchesReference(it)
                    }
                ) continue
                transactions.insert(row)
                inserted++
            }
            inserted
        }
    )

    @Test
    fun aSameDayRowInAnotherCurrencyIsNotADuplicate() = runTest {
        val row = SliceSharedStatementParser().parse(STATEMENT).single()
        assertEquals("2026-01-04", row.ruleLocalTimestamp)
        assertEquals(1_235L, row.amountMinor) // INR 12.35
        // JOD 1.235 stores the same integer on the same day; it isn't the same money.
        transactions.insert(
            SharedTransaction(
                amountMinor = 1_235L, merchantName = "Test Cafe", category = "Food & Dining",
                transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = row.timestampEpochMillis,
                currency = "JOD"
            )
        )

        val preview = useCase.previewText(STATEMENT)
        assertEquals(1, transactions.rows.size)
        val result = assertIs<SharedStatementImportResult.Success>(useCase.commit(preview, listOf(0)))

        assertEquals(1, result.imported)
        assertEquals(0, result.skippedDuplicates)
        assertEquals("INR", transactions.rows.last().currency)
    }

    @Test
    fun uncategorizedStatementRowsApplyLearningOnlyToTheSameKind() = runTest {
        val mappings = FakeMappings()
        val row = SliceSharedStatementParser().parse(STATEMENT).single()
        mappings.rows[checkNotNull(row.merchant)] = "Salary"
        val classified = ImportStatementUseCase(
            transactions, ruleRepository = null, merchantMappingRepository = mappings,
            categoryRepository = FakeCategories(), references = { emptyList() }, write = { _, _ -> 0 }
        )
        val rows = listOf(
            row.copy(category = null),
            row.copy(transactionType = SharedTransactionType.INCOME, category = null, reference = null),
            row.copy(transactionType = SharedTransactionType.INCOME, category = "Others", preserveClassification = true, reference = null)
        )
        val result = classified.previewRows(rows, invalidRows = 0)
        assertTrue(result.rows[0].category != "Salary")
        assertEquals("Salary", result.rows[1].category)
        assertEquals("Others", result.rows[2].category)
    }

    @Test
    fun amountRuleClassifiesStatementRowsSeparatelyInTheirStoredCurrency() = runTest {
        val rules = FakeRules()
        rules.rows += SharedRuleEntity(
            id = "fixture-amount-rule", name = "Fixture amount rule", priority = 0,
            conditionsJson = """[{"field":"AMOUNT","operator":"LESS_THAN","value":"12.3499"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Fixture Amount Match"}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 0, updatedAtEpochMillis = 0
        )
        val classified = ImportStatementUseCase(
            transactions, ruleRepository = rules, merchantMappingRepository = null,
            categoryRepository = null, references = { emptyList() }, write = { _, _ -> 0 }
        )
        val row = SliceSharedStatementParser().parse(STATEMENT).single()
        assertEquals(1_235L, row.amountMinor)
        val result = classified.previewRows(
            listOf(
                row.copy(category = "Fixture Existing"),
                row.copy(currency = "JOD", category = "Fixture Existing"),
                row.copy(currency = "JOD", category = "Fixture Exported", preserveClassification = true)
            ),
            invalidRows = 0
        )
        assertEquals(listOf("Fixture Existing", "Fixture Amount Match", "Fixture Exported"), result.rows.map { it.category })
        assertEquals(listOf("INR", "JOD", "JOD"), result.rows.map { it.currency })
        assertTrue(result.rows.all { it.amountMinor == 1_235L })
    }

    @Test
    fun statementRulesMatchTheDescriptionButNeverTreatTheRawRowAsAnSms() = runTest {
        val rules = FakeRules()
        val smsBlock = SharedRuleEntity(
            id = "fixture-sms-block", name = "Fixture SMS block", priority = 0,
            conditionsJson = """[{"field":"SMS_TEXT","operator":"CONTAINS","value":"Fixture raw row"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
        )
        rules.rows += smsBlock
        rules.rows += smsBlock.copy(
            id = "fixture-note-rule",
            conditionsJson = """[{"field":"NARRATION","operator":"CONTAINS","value":"fixture description"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Fixture Description Match"}]"""
        )
        val reviewed = ImportStatementUseCase(
            transactions, rules, merchantMappingRepository = null, categoryRepository = null,
            references = { emptyList() }, write = { _, _ -> 0 }
        )
        val row = SliceSharedStatementParser().parse(STATEMENT).single().copy(
            category = "Others", note = "Fixture description", rawText = "Fixture raw row"
        )
        val result = reviewed.previewRows(listOf(row, row.copy(note = "A different note")), invalidRows = 0)
        assertEquals(listOf("Fixture Description Match", "Others"), result.rows.map { it.category })
        assertTrue(result.rows.none { it.isBlocked })
    }

    @Test
    fun aRuleBlocksExplicitCategoriesWithoutChangingSourceIdentityOrHidingAnEligibleRow() = runTest {
        val rules = FakeRules()
        rules.rows += SharedRuleEntity(
            id = "fixture-block", name = "Fixture block", priority = 100,
            conditionsJson = """[{"field":"CATEGORY","operator":"EQUALS","value":"Fixture blocked"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]""",
            isActive = false, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
        )
        val reviewed = ImportStatementUseCase(
            transactions, rules, merchantMappingRepository = null, categoryRepository = null,
            references = { reference -> transactions.rows.filter { it.reference == reference } },
            write = { candidates, _ ->
                candidates.forEach { transactions.insert(it.transaction) }
                candidates.size
            }
        )
        val row = SliceSharedStatementParser().parse(STATEMENT).single().copy(currency = "JOD", preserveClassification = true)
        val rows = listOf(
            row.copy(category = "Fixture blocked", sourceRow = 12),
            row.copy(category = "Fixture kept", sourceRow = 13)
        )
        val withoutBlock = reviewed.previewRows(rows, invalidRows = 1)
        assertTrue(withoutBlock.rows.last().isDuplicate)
        rules.rows[0] = rules.rows[0].copy(isActive = true)
        val preview = reviewed.previewRows(rows, invalidRows = 1)
        val blocked = preview.rows.first()
        assertTrue(blocked.isBlocked)
        assertEquals("Fixture blocked", blocked.category)
        assertEquals(12, blocked.sourceRow)
        assertEquals(row.amountMinor, blocked.amountMinor)
        assertEquals(row.currency, blocked.currency)
        assertEquals(row.reference, blocked.candidate.transaction.reference)
        assertEquals(1, preview.invalidRows)
        assertFalse(preview.rows.last().isDuplicate)
        assertFalse(preview.rows.last().isPossibleDuplicate)
        assertEquals(withoutBlock.rows.map { it.candidate.transaction.transactionHash }, preview.rows.map { it.candidate.transaction.transactionHash })
        assertIs<SharedStatementImportResult.Error>(reviewed.commit(preview, listOf(0)))
        assertTrue(transactions.rows.isEmpty())

        // An old blocked selection stays blocked even after the rule has been disabled.
        rules.rows[0] = rules.rows[0].copy(isActive = false)
        val result = assertIs<SharedStatementImportResult.Success>(reviewed.commit(preview, listOf(0, 1)))
        assertEquals(1, result.imported)
        assertEquals("Fixture kept", transactions.rows.single().category)
    }

    @Test
    fun amountBlockUsesTheSourceCurrencyEvenForAnExplicitCategory() = runTest {
        val rules = FakeRules()
        rules.rows += SharedRuleEntity(
            id = "fixture-amount-block", name = "Fixture amount block", priority = 0,
            conditionsJson = """[{"field":"AMOUNT","operator":"LESS_THAN","value":"12.3499"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 0, updatedAtEpochMillis = 0
        )
        val reviewed = ImportStatementUseCase(
            transactions, rules, merchantMappingRepository = null, categoryRepository = null,
            references = { emptyList() }, write = { _, _ -> 0 }
        )
        val row = SliceSharedStatementParser().parse(STATEMENT).single().copy(
            category = "Fixture Exported", preserveClassification = true, reference = null
        )
        val preview = reviewed.previewRows(listOf(row, row.copy(currency = "JOD")), invalidRows = 0)
        assertEquals(listOf("INR", "JOD"), preview.rows.map { it.currency })
        assertEquals(listOf(false, true), preview.rows.map { it.isBlocked })
        assertEquals(listOf("Fixture Exported", "Fixture Exported"), preview.rows.map { it.category })
    }

    @Test
    fun sameAmountForAnotherMerchantIsNotADuplicate() = runTest {
        val row = SliceSharedStatementParser().parse(STATEMENT).single()
        transactions.insert(
            SharedTransaction(
                amountMinor = 1_235L, merchantName = "Different Shop", category = "Shopping",
                transactionType = SharedTransactionType.EXPENSE, occurredAtEpochMillis = row.timestampEpochMillis,
                currency = "INR"
            )
        )

        val preview = useCase.previewText(STATEMENT)
        assertFalse(preview.rows.single().isDuplicate)
        assertFalse(preview.rows.single().isPossibleDuplicate)
        val result = assertIs<SharedStatementImportResult.Success>(useCase.commit(preview, listOf(0)))

        assertEquals(1, result.imported)
        assertEquals(0, result.skippedDuplicates)
    }

    @Test
    fun preservesIdenticalPurchasesAndReusingTheSamePreviewIsIdempotent() = runTest {
        val row = SliceSharedStatementParser().parse(STATEMENT).single().copy(reference = null)
        val preview = useCase.previewRows(listOf(row, row), invalidRows = 0)
        assertTrue(transactions.rows.isEmpty())
        val result = assertIs<SharedStatementImportResult.Success>(useCase.commit(preview, listOf(0, 1)))
        assertEquals(2, result.imported)

        val retry = assertIs<SharedStatementImportResult.Success>(useCase.commit(preview, listOf(0, 1)))
        assertEquals(0, retry.imported)
        assertEquals(2, retry.skippedDuplicates)
        assertTrue(useCase.previewRows(listOf(row, row), invalidRows = 0).rows.all { it.isDuplicate })
    }

    @Test
    fun onlySelectedRowsAreSaved() = runTest {
        val row = SliceSharedStatementParser().parse(STATEMENT).single()
        val other = row.copy(merchant = "Test Market", reference = "999900000001")
        val preview = useCase.previewRows(listOf(row, other), invalidRows = 0)
        assertIs<SharedStatementImportResult.Error>(useCase.commit(preview, emptyList()))
        assertTrue(transactions.rows.isEmpty())
        useCase.commit(preview, listOf(1))
        assertEquals("Test Market", transactions.rows.single().merchantName)
    }

    @Test
    fun googlePayKeepsEachRowsDateAndReceivingAccount() = runTest {
        val preview = useCase.previewText(
            """
            Google Pay
            01 Sep,
            2025
            03:02 PM
            Received from Sample Store
            UPI Transaction ID: 999900000001
            Paid to Example Bank 1234
            ₹12.00
            02 Sep, 2025 Paid to Test Market ₹12.00
            03:05 PM UPI Transaction ID: 999900000002
            Paid by Example Bank 1234
            """.trimIndent()
        )
        assertEquals(listOf("Sample Store", "Test Market"), preview.rows.map { it.merchantName })
        assertEquals(listOf("INCOME", "EXPENSE"), preview.rows.map { it.transactionType })
        assertEquals(listOf("Example Bank", "Example Bank"), preview.rows.map { it.bankName })
        assertEquals(86_580_000L, preview.rows[1].occurredAtEpochMillis - preview.rows[0].occurredAtEpochMillis)
        assertEquals(listOf("2025-09-01T15:02", "2025-09-02T15:05"), preview.rows.map { it.candidate.ruleSubject.ruleLocalTimestamp })
    }

    @Test
    fun googlePayNewerLayoutReadsMaskedReferencesAndSelfTransfers() = runTest {
        val preview = useCase.previewText(
            """
            Google Pay
            06 Dec, 2026
            10:04 PM
            Received from SAMPLE FRIEND
            UPI reference number: ********3406
            Paid to Example Bank 1234
            ₹10,000
            07 Dec, 2026
            09:18 AM
            Self transfer to Sample Bank 5678
            UPI reference number: ********6203
            Paid by Example Bank 1234
            ₹12,000
            07 Dec, 2026
            02:14 PM
            Paid to SAMPLE STORE
            UPI reference number: ********6701
            Paid by Example Bank 1234
            ₹130
            """.trimIndent()
        )
        assertEquals(listOf("SAMPLE FRIEND", "Self transfer to Sample Bank 5678", "SAMPLE STORE"), preview.rows.map { it.merchantName })
        assertEquals(listOf("INCOME", "TRANSFER", "EXPENSE"), preview.rows.map { it.transactionType })
        assertEquals(listOf(1_000_000L, 1_200_000L, 13_000L), preview.rows.map { it.amountMinor })
        assertEquals(List(3) { "Example Bank" }, preview.rows.map { it.bankName })
        assertEquals(List(3) { null }, preview.rows.map { it.candidate.transaction.reference })
        assertEquals(
            listOf("2026-12-06T22:04", "2026-12-07T09:18", "2026-12-07T14:14"),
            preview.rows.map { it.candidate.ruleSubject.ruleLocalTimestamp }
        )
    }

    @Test
    fun paytmResolvesDatesAcrossNewYearAndSkipsMandates() = runTest {
        val preview = useCase.previewText(
            """
            Paytm Statement for
            18 JUL'25 - 17 JUL'26
            17 Jul
            8:24 PM
            Money sent to Example Shop
            UPI Ref No: 999900000002
            Example Bank - 1234
            - Rs.220
            29 Dec
            9:30 AM
            Received from Sample Shop
            UPI Ref No: 999900000003
            Example Bank - 1234
            + Rs.50.00
            30 Jun
            2:28 AM
            Money unblocked for Sample IPO
            UPI Ref No: 999900000004
            Example Bank - 1234
            Rs.50.00
            """.trimIndent()
        )
        assertEquals(listOf(22_000L, 5_000L), preview.rows.map { it.amountMinor })
        assertEquals(listOf("EXPENSE", "INCOME"), preview.rows.map { it.transactionType })
        assertTrue(preview.rows[0].occurredAtEpochMillis > preview.rows[1].occurredAtEpochMillis)
        assertEquals(listOf("2026-07-17T20:24", "2025-12-29T09:30"), preview.rows.map { it.candidate.ruleSubject.ruleLocalTimestamp })
        assertEquals(0, preview.invalidRows)
    }

    @Test
    fun iciciUsesBalanceToTellCreditsFromDebits() = runTest {
        val preview = useCase.previewText(
            """
            ICICI Bank
            Account No: 999900001234
            DATE
            PARTICULARS
            DEPOSITS
            WITHDRAWALS
            BALANCE
            B/F: 100.00
            UPI/TEST STORE/999900000001
            01-06-2026
            25.00
            75.00
            02-06-2026 UPI/SAMPLE SHOP/999900000002 5.00 80.00
            """.trimIndent()
        )
        assertEquals(listOf(2_500L, 500L), preview.rows.map { it.amountMinor })
        assertEquals(listOf(7_500L, 8_000L), preview.rows.map { it.balanceAfterMinor })
        assertEquals(listOf("EXPENSE", "INCOME"), preview.rows.map { it.transactionType })
        assertEquals(0, preview.invalidRows)
    }
}
