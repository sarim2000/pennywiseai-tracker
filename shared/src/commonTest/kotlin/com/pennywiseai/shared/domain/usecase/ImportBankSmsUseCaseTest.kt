package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.local.dao.DuplicateSmsTransactionException
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantMappingEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.model.SharedCategory
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.SharedAccountRepository
import com.pennywiseai.shared.data.repository.SharedCategoryRepository
import com.pennywiseai.shared.data.repository.SharedMerchantMappingRepository
import com.pennywiseai.shared.data.repository.SharedRuleRepository
import com.pennywiseai.shared.data.repository.SharedTransactionRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

// SMS bodies follow parser-core's test formats; every number in them is fake.
private const val HDFC_UPI =
    "Sent Rs.450.00 From HDFC Bank A/C *1234 To SWIGGY On 22/10/26 Ref 000011112222 Not You? Call 18000000000/SMS BLOCK UPI to 7000000000"
private const val HDFC_NEFT_WITH_BALANCE =
    "Update! INR 1,500.00 deposited in HDFC Bank A/c XX9999 on 22-OCT-26 for NEFT Cr-TEST0000000-ACME TECHNOLOGIES-PERSON NAME-TEST00000000000.Avl bal INR 8,250.50. Cheque deposits in A/C are subject to clearing"
private const val KOTAK_UPI =
    "Sent Rs.15.00 from Kotak Bank AC X1234 to paytmqr000000000000@paytm on 22-10-26.UPI Ref 0000000000. Not you, https://kotak.com/KBANKT/Fraud"
private const val RECEIVED_AT = 1_792_000_000_000L

class ImportBankSmsUseCaseTest {
    private val transactions = FakeTransactions()
    private val accounts = FakeAccounts()
    private val mappings = FakeMappings()
    private val rules = FakeRules()
    private val useCase = ImportBankSmsUseCase(transactions, accounts, mappings, rules, FakeCategories())

    @Test
    fun previewReadsTheBankAndAmountWithoutWritingRowsOrBalance() {
        val draft = ImportBankSmsUseCase.preview("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT)
        assertEquals("HDFC Bank", draft?.bankName)
        assertEquals(150_000L, draft?.amountMinor)
        assertEquals("INR", draft?.currency)
        assertEquals(emptyList(), transactions.rows)
        assertEquals(emptyList(), accounts.balances)
    }

    @Test
    fun savesAParsedBankSms() = runTest {
        val result = useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT)

        val saved = assertIs<BankSmsImportResult.Saved>(result).transaction
        assertEquals(45_000L, saved.amountMinor)
        assertEquals("INR", saved.currency)
        assertEquals("Swiggy", saved.merchantName)
        assertEquals("Food & Dining", saved.category)
        assertEquals(SharedTransactionType.EXPENSE, saved.transactionType)
        assertEquals("HDFC Bank", saved.bankName)
        assertEquals("1234", saved.accountLast4)
        assertEquals(RECEIVED_AT, saved.occurredAtEpochMillis)
        assertEquals(listOf(saved), transactions.rows)
        assertEquals(emptyList(), accounts.balances) // no balance in the SMS, no made-up 0 balance
    }

    @Test
    fun accountRulesSeeTheRoutedPairWithoutChangingBankNamePredicates() = runTest {
        rules.rows += SharedRuleEntity(
            id = "fixture-account-rule", name = "Fixture account", priority = 1,
            conditionsJson = """[{"field":"ACCOUNT","operator":"EQUALS","value":"Fixture Bank||0987"},
                {"field":"BANK_NAME","operator":"EQUALS","value":"HDFC Bank"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Groceries"}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
        )
        val routed = ImportBankSmsUseCase(
            transactions, accounts, mappings, rules, FakeCategories(),
            captureAlias = { bank, last4, currency ->
                SharedAccountCaptureAliasEntity(bank.lowercase(), last4, currency, "Fixture Bank", "0987")
            }
        )
        val saved = assertIs<BankSmsImportResult.Saved>(routed.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT)).transaction
        assertEquals("Groceries", saved.category)
        assertEquals("Fixture Bank", saved.bankName)
        assertEquals("0987", saved.accountLast4)
    }

    @Test
    fun aiDerivedAccountIdentityDoesNotTriggerANegatedBlockRule() = runTest {
        rules.rows += SharedRuleEntity(
            id = "fixture-account-block", name = "Fixture account block", priority = 1,
            conditionsJson = """[{"field":"ACCOUNT","operator":"NOT_EQUALS","value":"Other Bank||5678"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
        )
        val reading = AiSmsReading(
            amount = "10.00", currency = "JOD", type = "expense", merchant = "Fixture shop",
            accountLast4 = "1234", bankName = "Fixture Bank", isBankTransaction = true
        )
        val result = useCase.executeAiReading(
            "Fixture account 1234 paid JOD 10.00 at Fixture shop.", RECEIVED_AT, reading, knownBank = null
        )
        val saved = assertIs<BankSmsImportResult.Saved>(result).transaction
        assertEquals("1234", saved.accountLast4)
        assertEquals("Fixture Bank", saved.bankName)
    }

    @Test
    fun aiValidatedSmsMatchesItsOriginalBodyRatherThanItsGeneratedNote() = runTest {
        rules.rows += SharedRuleEntity(
            id = "fixture-ai-marker", name = "Fixture note rule", priority = 0,
            conditionsJson = """[{"field":"NARRATION","operator":"STARTS_WITH","value":"Read by AI"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
        )
        rules.rows += rules.rows.single().copy(
            id = "fixture-sms-rule",
            conditionsJson = """[{"field":"SMS_TEXT","operator":"CONTAINS","value":"fixture account"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Fixture Category"}]"""
        )
        val reading = AiSmsReading(true, "10.00", "JOD", "expense", "Fixture shop", "1234", "Fixture Bank")
        val result = useCase.executeAiReading(
            "Fixture account 1234 paid JOD 10.00 at Fixture shop.", RECEIVED_AT, reading, knownBank = null
        )
        val saved = assertIs<BankSmsImportResult.Saved>(result).transaction
        assertEquals("Fixture Category", saved.category)
        assertEquals(AiSmsValidator.AI_NOTE, saved.note)
    }

    @Test
    fun ignoredAccountSkipsBothTransactionAndReportedBalance() = runTest {
        val ignored = listOf(IgnoredSmsAccount(bankName = "hdfc bank", accountLast4 = "9999"))
        val outcome = useCase.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT, ignored)

        assertEquals(BankSmsImportResult.IgnoredAccount, outcome)
        assertEquals(emptyList(), transactions.rows)
        assertEquals(emptyList(), accounts.balances)
        assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT, ignored))
    }

    @Test
    fun aReportedBalanceAlertsWhenItCrossesTheAccountThreshold() = runTest {
        accounts.balances += SharedAccountBalanceEntity(
            bankName = "HDFC Bank", accountLast4 = "9999", timestampEpochMillis = RECEIVED_AT - 1,
            balanceMinor = 900_000, currency = "INR", createdAtEpochMillis = 0, lowBalanceThresholdMinor = 825_050
        )
        val crossing = assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT))
        assertEquals(true, crossing.crossedLowBalance)
        assertEquals(825_050L, accounts.balances.last().lowBalanceThresholdMinor)
        assertEquals(BankSmsImportResult.Duplicate, useCase.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT + 1))
    }

    @Test
    fun aDelayedBalanceDoesNotTriggerALowBalanceAlert() = runTest {
        accounts.balances += SharedAccountBalanceEntity(
            bankName = "HDFC Bank", accountLast4 = "9999", timestampEpochMillis = RECEIVED_AT + 1,
            balanceMinor = 900_000, currency = "INR", createdAtEpochMillis = 0, lowBalanceThresholdMinor = 825_050
        )
        val delayed = assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT))
        assertEquals(false, delayed.crossedLowBalance)
        assertEquals(825_050L, accounts.balances.last().lowBalanceThresholdMinor)
    }

    @Test
    fun aBalanceOnlyReportMustChangeTheCurrentBalanceToCountAsAnUpdate() = runTest {
        fun federalBalance(amount: String) = "Your available balance for a/c no(s) SBA0001 is INR $amount . - Federal Bank"
        val first = federalBalance("15000.50")
        fun latestAmount() = accounts.balances.maxBy { it.timestampEpochMillis }.balanceMinor

        assertEquals(BankSmsImportResult.BalanceOnly, useCase.execute("VM-FEDBNK-S", first, RECEIVED_AT))
        assertEquals(BankSmsImportResult.BalanceUnchanged, useCase.execute("VM-FEDBNK-S", first, RECEIVED_AT + 1))
        assertEquals(1_500_050L, latestAmount())
        assertEquals(BankSmsImportResult.BalanceOnly, useCase.execute("VM-FEDBNK-S", federalBalance("17000.75"), RECEIVED_AT + 2))
        assertEquals(BankSmsImportResult.BalanceUnchanged, useCase.execute("VM-FEDBNK-S", first, RECEIVED_AT - 1))
        assertEquals(1_700_075L, latestAmount())
        assertEquals(4, accounts.balances.size) // Known older balance reports remain in account history.
        assertEquals(emptyList(), transactions.rows)
    }

    @Test
    fun aDifferentCurrencyBalanceDoesNotReplaceTheKnownAccountBalance() = runTest {
        accounts.balances += balanceRow(balanceMinor = 900_000).copy(
            accountLast4 = "9999", currency = "JOD", lowBalanceThresholdMinor = 850_000
        )
        val debit = assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT))
        assertEquals("INR", debit.transaction.currency)
        assertEquals(false, debit.crossedLowBalance)
        assertEquals(900_000L, accounts.balances.single().balanceMinor)
        assertEquals("JOD", accounts.balances.single().currency)
    }

    @Test
    fun crossingUsesTheBalanceFromBeforeTheLedgerWrite() = runTest {
        val before = balanceRow(balanceMinor = 425_000L).copy(
            bankName = "Liv Bank", accountLast4 = "0000", currency = "AED", lowBalanceThresholdMinor = 420_000
        )
        accounts.balances += before
        val withDerivedBalance = ImportBankSmsUseCase(
            transactions, accounts, mappings, rules, FakeCategories(), captureAlias = { _, _, _ -> null },
            write = { transaction, body, _, _ ->
                val id = transactions.insert(transaction, sourceSmsBody = body)
                accounts.balances += before.copy(balanceMinor = 417_500, timestampEpochMillis = RECEIVED_AT)
                id
            }
        )
        val body = "Purchase of AED 75.00 with Debit Card ending 0000 at TEST STORE. Avl Balance is AED 4,100.00."
        val result = assertIs<BankSmsImportResult.Saved>(withDerivedBalance.execute("Liv", body, RECEIVED_AT))
        assertEquals(true, result.crossedLowBalance)
        assertEquals(410_000L, accounts.balances.last().balanceMinor)
    }

    @Test
    fun anExplicitCaptureRouteRespectsBothExclusionsAndPreservesDeduplication() = runTest {
        val routed = ImportBankSmsUseCase(transactions, accounts, mappings, rules, FakeCategories()) { bank, last4, currency ->
            assertEquals("HDFC Bank", bank)
            assertEquals("9999", last4)
            assertEquals("INR", currency)
            SharedAccountCaptureAliasEntity("hdfc bank", last4, currency, "Test Destination", "0001")
        }
        for (excluded in listOf(IgnoredSmsAccount("HDFC Bank", "9999"), IgnoredSmsAccount("Test Destination", "0001"))) {
            assertEquals(
                BankSmsImportResult.IgnoredAccount,
                routed.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT, listOf(excluded))
            )
        }
        assertEquals(emptyList(), transactions.rows)
        assertEquals(emptyList(), accounts.balances)
        val result = assertIs<BankSmsImportResult.Saved>(routed.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT))
        assertEquals("Test Destination", result.transaction.bankName)
        assertEquals("0001", result.transaction.accountLast4)
        assertEquals("INR", result.transaction.currency)
        assertEquals("Test Destination", accounts.balances.single().bankName)
        assertEquals("0001", accounts.balances.single().accountLast4)
        assertEquals(
            BankSmsImportResult.Duplicate,
            useCase.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT)
        )
    }

    @Test
    fun aSupportedBlockingRuleSkipsTheTransactionAndBalanceBeforeOrdinaryActions() = runTest {
        val condition = """[{"field":"BANK_NAME","operator":"CONTAINS","value":"HDFC","logicalOperator":"AND"}]"""
        rules.rows += SharedRuleEntity(
            id = "rewrite", name = "Test category rule", priority = 0, conditionsJson = condition,
            actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Salary"}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
        )
        rules.rows += SharedRuleEntity(
            id = "block", name = "Test capture block", priority = 100, conditionsJson = condition,
            actionsJson = """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
        )
        assertEquals(
            BankSmsImportResult.BlockedByRule,
            useCase.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT)
        )
        assertEquals(emptyList(), transactions.rows)
        assertEquals(emptyList(), accounts.balances)

        rules.rows[1] = rules.rows[1].copy(
            conditionsJson = """[{"field":"SMS_TEXT","operator":"STARTS_WITH","value":"update!"}]"""
        )
        assertEquals(BankSmsImportResult.BlockedByRule, useCase.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT))
        assertEquals(emptyList(), accounts.balances)

        // An unsupported comparison cannot turn a capture rule into a partial block.
        rules.rows[1] = rules.rows[1].copy(
            conditionsJson = """[{"field":"SMS_TEXT","operator":"NOT_EQUALS","value":"Fixture"}]"""
        )
        assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT))
        assertEquals(1, accounts.balances.size)
    }

    @Test
    fun theSameSmsTwiceIsADuplicate() = runTest {
        useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT)

        // A later delivery of the same text (different timestamp) still dedupes, as on Android.
        assertEquals(BankSmsImportResult.Duplicate, useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT + 60_000))
        assertEquals(1, transactions.rows.size)
    }

    @Test
    fun theSameSmsWithAndWithoutItsSenderIsADuplicate() = runTest {
        useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT)

        // One automation passes the sender, another doesn't (it's then guessed from the body).
        assertEquals(BankSmsImportResult.Duplicate, useCase.execute(null, HDFC_UPI, RECEIVED_AT))
        assertEquals(BankSmsImportResult.Duplicate, useCase.execute("HDFCBK", HDFC_UPI, RECEIVED_AT))
        assertEquals(1, transactions.rows.size)
    }

    @Test
    fun aParsersOwnHashStillDedupesItsTwins() = runTest {
        // M-Pesa Tanzania sends one credit in English and in Swahili; its parser hashes both on the reference.
        val english = "ABC1D2EF3G confirmed. You have received a payment of Tsh4,000.00 from 000000 - TIPS-SELCOM MF on 19/6/26 at 10:38 pm. New M-Pesa balance is Tsh4,000.36"
        val swahili = "ABC1D2EF3G imethibitishwa. Umepokea Tshs 4,000.00 kutoka SELCOM MF, Akaunti ****0000 - PERSON ONE tarehe 19/06/2026 saa 22:38:24."

        assertIs<BankSmsImportResult.Saved>(useCase.execute("M-Pesa", english, RECEIVED_AT))
        assertEquals(BankSmsImportResult.Duplicate, useCase.execute("M-Pesa", swahili, RECEIVED_AT))
    }

    @Test
    fun aTimeStampedParserHashStillDedupesALaterRun() = runTest {
        // With no reference, time or balance in it, JK Bank's own hash mixes in the sender and the time.
        val jk = "Your A/c XX1234 has been debited with INR 100.00 at GROCERYMART. -JK Bank"

        assertIs<BankSmsImportResult.Saved>(useCase.execute("JKBANK", jk, RECEIVED_AT))
        assertEquals(BankSmsImportResult.Duplicate, useCase.execute("JKB", jk, RECEIVED_AT + 60_000))
    }

    @Test
    fun aDeletedTransactionIsNotBroughtBack() = runTest {
        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT))
        transactions.rows[0] = saved.transaction.copy(isDeleted = true)

        assertEquals(BankSmsImportResult.Duplicate, useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT))
    }

    @Test
    fun aPersonalMessageIsNotATransaction() = runTest {
        assertEquals(BankSmsImportResult.NotATransaction, useCase.execute("+910000000000", "See you at 6?", RECEIVED_AT))
        assertEquals(BankSmsImportResult.NotATransaction, useCase.execute(null, "See you at 6?", RECEIVED_AT))
        assertEquals(emptyList(), transactions.rows)
    }

    @Test
    fun anOtpFromAKnownBankIsUnparsed() = runTest {
        val otp = "000000 is the OTP for your HDFC Bank transaction. Valid for 5 mins. Do not share it with anyone."

        assertEquals(BankSmsImportResult.Unparsed("HDFC Bank"), useCase.execute("AX-HDFCBK-S", otp, RECEIVED_AT))
        assertEquals(emptyList(), transactions.rows)
    }

    @Test
    fun theSenderIsInferredFromTheBodyWhenShortcutsOmitsIt() = runTest {
        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute(null, KOTAK_UPI, RECEIVED_AT)).transaction

        assertEquals("Kotak Bank", saved.bankName)
        assertEquals(1_500L, saved.amountMinor)
    }

    @Test
    fun aBankNamedInTheBodyBeatsAPayeeWord() = runTest {
        // "INDIAN" (the payee) also matches Indian Bank's sender check; the sign-off names the real bank.
        val federal = "Rs 450.00 debited from your A/c XX1234 to INDIAN OIL CORP via UPI on 22-10-2026 10:30:25 Ref No 000011112222.Small txns?Use UPI Lite!-Federal Bank"

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute(null, federal, RECEIVED_AT)).transaction

        assertEquals("Federal Bank", saved.bankName)
        assertEquals(45_000L, saved.amountMinor)
        assertEquals(emptyList(), accounts.balances.filter { it.bankName != "Federal Bank" })
    }

    @Test
    fun triggerWordsBeforeTheSignOffDontPickTheBank() = runTest {
        val words = listOf("CENTRAL", "AMEX", "CHASE", "DISCOVER", "SLICE", "HSBC", "DBS", "BOB", "LIVE", "OLIVE", "ALIVE", "DELIVERED")
        for ((i, word) in words.withIndex()) {
            val body = "Rs ${100 + i}.00 debited via UPI on 22-10-2026 10:30:25 to VPA ${word.lowercase()}.store@okbank.Ref No 0000111122${i.toString().padStart(2, '0')}.Small txns?Use UPI Lite!-Federal Bank"
            val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute(null, body, RECEIVED_AT), word).transaction
            assertEquals("Federal Bank", saved.bankName, word)
        }
    }

    @Test
    fun theRecipientsBankDoesntTakeOverAnOutgoingTransfer() = runTest {
        // Sent from HSBC (header marker) to someone's HDFC account: HDFC's parser would call it income.
        val hsbc = "HSBC: Dear HSBC Customer, your NEFT transaction with reference number HSBCN00000000000 for INR 150,000.00 has been credited to the HDFC A/c XXXXXXXXXX0000 of PERSON ONE on 01-01-2026 at 15:36:47 ."

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute(null, hsbc, RECEIVED_AT)).transaction

        assertEquals("HSBC Bank", saved.bankName)
        assertEquals(SharedTransactionType.TRANSFER, saved.transactionType)
    }

    @Test
    fun twoBanksAutomationsMatchingOneSmsSaveItOnce() = runTest {
        // "HDFC Bank" and "SBI" are both Message Contains phrases; each automation passes its own sender ID.
        val credit = "INR 2,000.00 credited to HDFC Bank A/c XX1234 from SBI. Avl Bal INR 8,000.00"

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("SBI", credit, RECEIVED_AT)).transaction
        assertEquals(BankSmsImportResult.Duplicate, useCase.execute("HDFCBK", credit, RECEIVED_AT))

        assertEquals("HDFC Bank", saved.bankName)
        assertEquals(listOf("HDFC Bank"), accounts.balances.map { it.bankName })
    }

    @Test
    fun theRemittersBankDoesntTakeACredit() = runTest {
        val credit = "INR 2,000.00 credited to HDFC Bank A/c XX1234 from Axis Bank. Avl Bal INR 8,000.00"

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("HDFCBK", credit, RECEIVED_AT)).transaction
        assertEquals(BankSmsImportResult.Duplicate, useCase.execute("AXISBK", credit, RECEIVED_AT))

        assertEquals("HDFC Bank", saved.bankName)
        assertEquals(listOf("HDFC Bank"), accounts.balances.map { it.bankName })
    }

    @Test
    fun overlappingAutomationsSaveOnceEvenWhenTheBodyNamesNoBankInFull() = runTest {
        // Only short phrases ("Kotak", "SBI") match, so each automation's own sender decides the bank.
        val credit = "Rs 500.00 credited to your Kotak a/c XX1234 from SBI a/c XX9999 on 22-10-26. UPI Ref 000011112222"

        val first = useCase.execute("KOTAK", credit, RECEIVED_AT)
        val second = useCase.execute("SBI", credit, RECEIVED_AT)

        assertIs<BankSmsImportResult.Saved>(first)
        assertEquals(BankSmsImportResult.Duplicate, second)
        assertEquals(1, transactions.rows.size)
    }

    @Test
    fun aPlainHdfcDebitWithoutSenderIsHdfc() = runTest {
        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute(null, HDFC_UPI, RECEIVED_AT)).transaction

        assertEquals("HDFC Bank", saved.bankName)
        assertEquals(SharedTransactionType.EXPENSE, saved.transactionType)
    }

    @Test
    fun anIncomingCreditStaysWithTheBankNamedInFull() = runTest {
        // "to HDFC Bank A/c" is the user's own account here; "from SBI" is the remitter.
        val credit = "INR 2,000.00 credited to HDFC Bank A/c XX1234 from SBI. Avl Bal INR 8,000.00"

        val result = useCase.execute(null, credit, RECEIVED_AT)

        assertEquals("HDFC Bank", assertIs<BankSmsImportResult.Saved>(result).transaction.bankName)
        assertEquals(emptyList(), accounts.balances.filter { it.bankName == "State Bank of India" })
    }

    @Test
    fun anAbsurdAmountIsNoAmountAndDoesntAbortTheGuess() = runTest {
        // 17 integer digits: past iOS's BigDecimal, so no parser may throw its way out of the loop.
        val huge = "Rs 99999999999999999.00 debited via UPI on 22-10-2026 10:30:25 to VPA test.store@okbank.Ref No 000011112222.Small txns?Use UPI Lite!-Federal Bank"

        assertEquals(BankSmsImportResult.Unparsed("Federal Bank"), useCase.execute(null, huge, RECEIVED_AT))
        assertEquals(emptyList(), transactions.rows)
    }

    @Test
    fun aSingleWordSignOffIsReadFromTheEnd() = runTest {
        val sbi = "Dear UPI user A/C X1234 debited by 450.0 on date 22Oct26 trf to INDIAN OIL CORP Refno 000011112222. If not u? call 1800000000. -SBI"

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute(null, sbi, RECEIVED_AT)).transaction

        assertEquals("State Bank of India", saved.bankName)
    }

    @Test
    fun aForeignSpendKeepsTheAccountsCurrency() = runTest {
        accounts.balances += balanceRow(balanceMinor = 0L).copy(bankName = "Liv Bank", accountLast4 = "0000", currency = "AED")
        val usdSpend = "Purchase of USD 75.00 with Debit Card ending 0000 at TEST STORE. Avl Balance is AED 4,100.00."

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("Liv", usdSpend, RECEIVED_AT)).transaction

        assertEquals("USD", saved.currency)
        val balance = accounts.balances.last()
        assertEquals(410_000L, balance.balanceMinor)
        assertEquals("AED", balance.currency) // the account's, not the spend's
    }

    @Test
    fun aBalanceInAnotherCurrencyStaysOnTheAccountOnly() = runTest {
        val usdSpend = "12.00 USD at TEST STORE.\nCard 123.\nAvailable balance: 30.125 JOD."

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("BankEtihad", usdSpend, RECEIVED_AT)).transaction

        assertEquals("USD", saved.currency)
        assertEquals(1_200L, saved.amountMinor)
        // A USD row can't carry a JOD figure: the balance lives on the JOD-tagged account.
        assertEquals(null, saved.balanceAfterMinor)
        val balance = accounts.balances.single()
        assertEquals(30_125L, balance.balanceMinor)
        assertEquals("JOD", balance.currency)
    }

    @Test
    fun theReportedBalanceUpdatesTheAccount() = runTest {
        val saved = assertIs<BankSmsImportResult.Saved>(
            useCase.execute("CP-HDFCBK-S", HDFC_NEFT_WITH_BALANCE, RECEIVED_AT)
        ).transaction

        assertEquals(SharedTransactionType.INCOME, saved.transactionType)
        assertEquals(150_000L, saved.amountMinor)
        val balance = accounts.balances.single()
        assertEquals("HDFC Bank", balance.bankName)
        assertEquals("9999", balance.accountLast4)
        assertEquals(825_050L, balance.balanceMinor)
        assertEquals("INR", balance.currency)
        assertEquals(saved.id, balance.transactionId)
    }

    @Test
    fun anSmsWithoutABalanceLeavesAccountsAlone() = runTest {
        accounts.balances += balanceRow(balanceMinor = 99_00L)

        useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT)

        assertEquals(listOf(99_00L), accounts.balances.map { it.balanceMinor })
    }

    @OptIn(kotlin.time.ExperimentalTime::class)
    @Test
    fun bankMessageSuppliesAStoredDateButDoesNotMatchAnInferredClock() = runTest {
        val date = kotlin.time.Instant.fromEpochMilliseconds(RECEIVED_AT).toLocalDateTime(TimeZone.currentSystemDefault()).date.toString()
        rules.rows += SharedRuleEntity(
            id = "fixture-clock-block", name = "Fixture clock block", priority = 1,
            conditionsJson = """[{"field":"TRANSACTION_TIME","operator":"GREATER_THAN_OR_EQUAL","value":"00:00"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 1, updatedAtEpochMillis = 1
        )
        rules.rows += SharedRuleEntity(
            id = "fixture-date", name = "Fixture date", priority = 2,
            conditionsJson = """[{"field":"TRANSACTION_DATE","operator":"EQUALS","value":"$date"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Groceries"}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 2, updatedAtEpochMillis = 2
        )
        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT)).transaction
        assertEquals(date, saved.ruleLocalTimestamp)
        assertEquals(RECEIVED_AT, saved.occurredAtEpochMillis)
        assertEquals("Groceries", saved.category)
    }

    @Test
    fun aMerchantMappingOverridesTheDefaultCategory() = runTest {
        mappings.rows["Swiggy"] = "Groceries"

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT))

        assertEquals("Groceries", saved.transaction.category)
    }

    @Test
    fun anIncomeCategoryMappingIsNotAppliedToASpend() = runTest {
        mappings.rows["Swiggy"] = "Salary"

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT))

        assertEquals("Food & Dining", saved.transaction.category)
    }

    @Test
    fun aRemovedLearnedCategoryDoesNotComeBackThroughCapture() = runTest {
        mappings.rows["Swiggy"] = "Former Category"

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT))

        assertEquals("Food & Dining", saved.transaction.category)
    }

    @Test
    fun amountRuleCanBlockAnSmsBeforeAnyLedgerWrite() = runTest {
        rules.rows += SharedRuleEntity(
            id = "fixture-amount-block", name = "Fixture amount block", priority = 0,
            conditionsJson = """[{"field":"AMOUNT","operator":"LESS_THAN","value":"450.001"}]""",
            actionsJson = """[{"field":"CATEGORY","actionType":"BLOCK","value":""}]""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 0, updatedAtEpochMillis = 0
        )
        val inr = useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT)
        assertEquals(BankSmsImportResult.BlockedByRule, inr)
        assertEquals(emptyList(), transactions.rows)
        assertEquals(emptyList(), accounts.balances)
        val message = "A Trx using Card XXXX0000 from TEST STORE for JOD 450.002 " +
            "on 20-Jun-2026 at 14:21 GMT+3. Available balance is JOD 999.125."
        val jod = assertIs<BankSmsImportResult.Saved>(useCase.execute("ArabBank", message, RECEIVED_AT))
        assertEquals(450_002L, jod.transaction.amountMinor)
        assertEquals("JOD", jod.transaction.currency)
    }

    @Test
    fun aSmartRuleWinsOverTheMapping() = runTest {
        mappings.rows["Swiggy"] = "Groceries"
        rules.rows += SharedRuleEntity(
            id = "r1", name = "Work lunches", priority = 1,
            conditionsJson = """{"type":"merchant_contains","value":"swig"}""",
            actionsJson = """{"category":"Travel","transactionType":"TRANSFER"}""",
            isActive = true, isSystemTemplate = false, createdAtEpochMillis = 0L, updatedAtEpochMillis = 0L
        )

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("AX-HDFCBK-S", HDFC_UPI, RECEIVED_AT)).transaction

        assertEquals("Travel", saved.category)
        assertEquals(SharedTransactionType.TRANSFER, saved.transactionType)
    }

    @Test
    fun plainAmountsBecomeMinorUnits() {
        assertEquals(45_000L, ImportBankSmsUseCase.toMinor("450.00", "INR"))
        assertEquals(-12_345L, ImportBankSmsUseCase.toMinor("-123.45", "USD"))
        assertEquals(50L, ImportBankSmsUseCase.toMinor("0.50", "INR"))
        // Three-decimal currencies keep their fils: value x 1000.
        assertEquals(1_235L, ImportBankSmsUseCase.toMinor("1.235", "JOD"))
        assertEquals(-50_000L, ImportBankSmsUseCase.toMinor("-50.000", "KWD"))
        assertEquals(100L, ImportBankSmsUseCase.toMinor("0.1", "OMR"))
    }

    @Test
    fun aThreeDecimalSmsKeepsItsLastDigit() = runTest {
        val jodSpend = "A Trx using Card XXXX0000 from TEST STORE for JOD 1.235 " +
            "on 20-Jun-2026 at 14:21 GMT+3. Available balance is JOD 100.125."

        val saved = assertIs<BankSmsImportResult.Saved>(useCase.execute("ArabBank", jodSpend, RECEIVED_AT)).transaction

        assertEquals("JOD", saved.currency)
        assertEquals(1_235L, saved.amountMinor) // not 1.24 (124)
        assertEquals(100_125L, saved.balanceAfterMinor)
        val balance = accounts.balances.single()
        assertEquals(100_125L, balance.balanceMinor)
        assertEquals("JOD", balance.currency)
    }
}

private fun balanceRow(balanceMinor: Long) = SharedAccountBalanceEntity(
    bankName = "HDFC Bank", accountLast4 = "1234", timestampEpochMillis = 0L,
    balanceMinor = balanceMinor, currency = "INR", createdAtEpochMillis = 0L
)

internal class FakeTransactions : SharedTransactionRepository {
    val rows = mutableListOf<SharedTransaction>()
    override fun observeTransactions(): Flow<List<SharedTransaction>> = flowOf(rows.toList())
    override suspend fun getById(id: Long) = rows.firstOrNull { it.id == id }
    override suspend fun getByHash(hash: String) = rows.firstOrNull { it.transactionHash == hash }
    override suspend fun getByReference(reference: String) = rows.firstOrNull { it.reference == reference }
    override suspend fun getByAmountAndDate(amountMinor: Long, currency: String, startEpochMillis: Long, endEpochMillis: Long) =
        rows.filter {
            it.amountMinor == amountMinor && it.currency.equals(currency, ignoreCase = true) &&
                it.occurredAtEpochMillis in startEpochMillis..endEpochMillis
        }
    override suspend fun insert(
        transaction: SharedTransaction,
        opensAccount: Boolean,
        resolvesUnrecognizedSmsId: Long?,
        sourceSmsBody: String?
    ): Long {
        val hashes = listOfNotNull(transaction.transactionHash, sourceSmsBody?.let(AiSmsValidator::aiTransactionHash))
        if (rows.any { it.transactionHash in hashes }) throw DuplicateSmsTransactionException()
        val id = rows.size + 1L
        rows += transaction.copy(id = id)
        return id
    }
    override suspend fun insertAll(transactions: List<SharedTransaction>) { transactions.forEach { insert(it) } }
    override suspend fun update(transaction: SharedTransaction, opensAccount: Boolean) {
        val i = rows.indexOfFirst { it.id == transaction.id }
        if (i >= 0) rows[i] = transaction
    }
    override suspend fun softDelete(id: Long, updatedAtEpochMillis: Long) {
        val i = rows.indexOfFirst { it.id == id }
        if (i >= 0) rows[i] = rows[i].copy(isDeleted = true, splits = emptyList())
    }
    override suspend fun insertTransfer(from: SharedTransaction, to: SharedTransaction): Boolean = throw UnsupportedOperationException()
    override suspend fun updateTransfer(from: SharedTransaction, to: SharedTransaction) = throw UnsupportedOperationException()
    override suspend fun getTransferLegs(pairId: String): List<SharedTransaction> = throw UnsupportedOperationException()
    override suspend fun replaceSplits(id: Long, splits: List<SharedTransactionSplit>) {
        val i = rows.indexOfFirst { it.id == id && !it.isDeleted }
        if (i >= 0) rows[i] = rows[i].copy(splits = splits)
    }
    override suspend fun setCounting(id: Long, isRefund: Boolean, excludedFromAnalytics: Boolean, updatedAtEpochMillis: Long): Boolean {
        val i = rows.indexOfFirst { it.id == id && !it.isDeleted }
        if (i < 0) return false
        rows[i] = rows[i].copy(
            isRefund = isRefund && rows[i].transactionType == SharedTransactionType.INCOME,
            excludedFromAnalytics = excludedFromAnalytics
        )
        return true
    }
}

internal class FakeAccounts : SharedAccountRepository {
    val balances = mutableListOf<SharedAccountBalanceEntity>()
    override fun observeBalances(): Flow<List<SharedAccountBalanceEntity>> = flowOf(balances.toList())
    override fun observeCards(): Flow<List<SharedCardEntity>> = flowOf(emptyList())
    override suspend fun insertBalance(balance: SharedAccountBalanceEntity): Long {
        balances += balance
        return balances.size.toLong()
    }
    override suspend fun upsertCard(card: SharedCardEntity) = 0L
    override suspend fun getLatestBalance(bankName: String, accountLast4: String) =
        balances.lastOrNull { it.bankName == bankName && it.accountLast4 == accountLast4 }
    override suspend fun getDistinctAccounts() = balances.toList()
    override suspend fun deleteByAccount(bankName: String, accountLast4: String) {}
    override suspend fun deleteCardById(id: Long) {}
    override suspend fun renameAccount(oldBankName: String, newBankName: String, accountLast4: String) {}
}

internal class FakeMappings : SharedMerchantMappingRepository {
    val rows = mutableMapOf<String, String>()
    override suspend fun getByMerchant(merchantName: String) =
        rows[merchantName]?.let { SharedMerchantMappingEntity(merchantName, it, 0L, 0L) }
}

internal class FakeRules : SharedRuleRepository {
    val rows = mutableListOf<SharedRuleEntity>()
    override fun observeRules(): Flow<List<SharedRuleEntity>> = flowOf(rows.toList())
    override suspend fun upsertRule(rule: SharedRuleEntity) {}
    override suspend fun deleteRuleById(ruleId: String) {}
}

internal class FakeCategories : SharedCategoryRepository {
    private val categories = listOf("Food & Dining" to false, "Groceries" to false, "Travel" to false, "Salary" to true)
        .map { (name, isIncome) -> SharedCategory(name = name, colorHex = "#000000", isIncome = isIncome, createdAtEpochMillis = 0L, updatedAtEpochMillis = 0L) }
    override fun observeCategories(): Flow<List<SharedCategory>> = flowOf(categories)
    override suspend fun getById(id: Long): SharedCategory? = null
    override suspend fun countCategories() = categories.size
    override suspend fun insertCategories(categories: List<SharedCategory>) {}
    override suspend fun insertCategory(category: SharedCategory) = 0L
    override suspend fun updateCategory(category: SharedCategory) {}
    override suspend fun deleteCategory(id: Long) = false
}
