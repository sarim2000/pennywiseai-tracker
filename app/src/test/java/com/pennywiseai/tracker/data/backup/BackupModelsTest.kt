package com.pennywiseai.tracker.data.backup

import com.pennywiseai.shared.data.backup.SharedAndroidBackupWriter
import com.pennywiseai.shared.data.backup.SharedBackupExport
import com.pennywiseai.shared.data.backup.SharedBackupExtras
import com.pennywiseai.shared.data.backup.SharedBackupManualExchangeRate
import com.pennywiseai.shared.data.backup.SharedBackupSnapshot
import com.pennywiseai.tracker.data.database.SCHEMA_VERSION
import com.pennywiseai.tracker.data.database.entity.*
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.builtinKey
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class BackupModelsTest {

    @Test
    fun androidDecodesPortableIPhoneManualRateWithItsCustomFlagAndExactPrecision() {
        val snapshot = SharedBackupSnapshot(
            categories = emptyList(), accounts = emptyList(), budgets = emptyList(), transactions = emptyList(),
            extras = SharedBackupExtras(manualExchangeRates = listOf(
                SharedBackupManualExchangeRate("USD", "JOD", 709_125, 1_781_481_600_125)
            ))
        )
        val wire = SharedAndroidBackupWriter.encode(
            SharedBackupExport(snapshot, emptyList()), "ad27a740-267f-4d80-b440-8481e354037d", "UTC", 1_781_481_600_000
        )
        val rate = backupJson.decodeFromString<PennyWiseBackup>(checkNotNull(wire.json)).database.exchangeRates.single()
        assertEquals(0L, rate.id)
        assertEquals("USD", rate.fromCurrency)
        assertEquals("JOD", rate.toCurrency)
        assertEquals(BigDecimal("0.709125"), rate.rate)
        assertEquals("Custom", rate.provider)
        assertTrue(rate.isCustomRate)
        assertEquals(LocalDateTime.parse("2026-06-15T00:00:00.125"), rate.updatedAt)
        assertEquals(LocalDateTime.parse("9999-12-31T00:00:00"), rate.expiresAt)
    }

    @Test
    fun transferBanksSurviveBackupRoundtrip() {
        val transaction = TransactionEntity(amount = BigDecimal.ONE, merchantName = "Example transfer",
            category = "Transfer", transactionType = TransactionType.TRANSFER,
            dateTime = LocalDateTime.of(2026, 1, 1, 0, 0), transactionHash = "synthetic-transfer-backup",
            fromAccount = "000", toAccount = "1000", fromBankName = "Example Bank", toBankName = "Another Bank")
        val restored = backupJson.decodeFromString<TransactionEntity>(backupJson.encodeToString(transaction))
        assertEquals(transaction, restored)
    }

    @Test
    fun oldBackupTransferWithoutPairId_restoresUnlinked() {
        val oldShape = """
            {"amount":"1","merchantName":"Example transfer","category":"Transfer",
             "transactionType":"TRANSFER","dateTime":"2026-01-01T00:00:00",
             "transactionHash":"synthetic-old-transfer","fromAccount":"000","toAccount":"1000"}
        """.trimIndent()
        val restored = backupJson.decodeFromString<TransactionEntity>(oldShape)
        assertNull(restored.transferPairId)
        assertEquals("000", restored.fromAccount)
    }

    /** A backup from before schema 72 has no reimbursables: every row restores as plain spending (#1389). */
    @Test
    fun oldBackupMissingReimbursement_restoresNotReimbursable() {
        val oldShape = """
            {"id":7,"amount":"1200.00","merchantName":"Example hotel","category":"Travel",
             "transactionType":"EXPENSE","dateTime":"2026-01-01T00:00:00",
             "transactionHash":"synthetic-old-expense"}
        """.trimIndent()
        val restored = backupJson.decodeFromString<TransactionEntity>(oldShape)
        assertNull(restored.reimbursementStatus)
        assertNull(restored.reimbursedById)
    }

    /** A backup from before schema 78 has no flag: it restores unflagged, and the importer recomputes it (#1830). */
    @Test
    fun oldBackupTransferWithoutCountsAsSpending_restoresUnflagged() {
        val oldShape = """
            {"amount":"5000","merchantName":"Example EMI","category":"Others",
             "transactionType":"TRANSFER","dateTime":"2026-01-01T00:00:00",
             "transactionHash":"synthetic-old-emi","toBankName":"Bank","toAccount":"0002"}
        """.trimIndent()
        assertFalse(backupJson.decodeFromString<TransactionEntity>(oldShape).countsAsSpending)
    }

    /** #1757: a repayment's unused part; a backup before schema 80 has none, so nothing is offered. */
    @Test
    fun loanCreditSurvivesBackupRoundtrip_andIsNullWhenMissing() {
        val oldShape = """
            {"amount":"6000","merchantName":"Example payment","category":"Income",
             "transactionType":"INCOME","dateTime":"2026-01-01T00:00:00",
             "transactionHash":"synthetic-old-repayment","loanId":5,"loanContribution":"5000"}
        """.trimIndent()
        val old = backupJson.decodeFromString<TransactionEntity>(oldShape)
        assertNull(old.loanCredit)
        assertEquals(BigDecimal("5000"), old.loanContribution)

        val capped = old.copy(loanCredit = BigDecimal("1000"))
        assertEquals(BigDecimal("1000"), backupJson.decodeFromString<TransactionEntity>(backupJson.encodeToString(capped)).loanCredit)
    }

    @Test
    fun countsAsSpendingSurvivesBackupRoundtrip() {
        val emi = TransactionEntity(amount = BigDecimal("5000"), merchantName = "Example EMI", category = "Others",
            transactionType = TransactionType.TRANSFER, dateTime = LocalDateTime.of(2026, 1, 1, 0, 0),
            transactionHash = "synthetic-emi", toBankName = "Bank", toAccount = "0002", countsAsSpending = true)
        assertTrue(backupJson.decodeFromString<TransactionEntity>(backupJson.encodeToString(emi)).countsAsSpending)
    }

    /** #1799: an investment account's money put in, and a SIP's flag; both missing from a backup before schema 79. */
    @Test
    fun investmentFieldsSurviveBackupRoundtrip_andDefaultWhenMissing() {
        val at = LocalDateTime.of(2026, 1, 1, 0, 0)
        val fund = AccountBalanceEntity(bankName = "Example Fund", accountLast4 = "WALLET", balance = BigDecimal("60000.00"),
            timestamp = at, accountType = "INVESTMENT", investedBase = BigDecimal("50000.00"))
        val json = backupJson.encodeToString(fund)
        assertEquals(BigDecimal("50000.00"), backupJson.decodeFromString<AccountBalanceEntity>(json).investedBase)
        val oldFund = """{"bankName":"Example Fund","accountLast4":"WALLET","balance":"60000.00","timestamp":"2026-01-01T00:00:00"}"""
        assertNull(backupJson.decodeFromString<AccountBalanceEntity>(oldFund).investedBase)

        val sip = TransactionEntity(amount = BigDecimal("5000"), merchantName = "Example SIP", category = "Investment",
            transactionType = TransactionType.TRANSFER, dateTime = at, transactionHash = "synthetic-sip", countsAsInvestment = true)
        assertTrue(backupJson.decodeFromString<TransactionEntity>(backupJson.encodeToString(sip)).countsAsInvestment)
        val oldSip = """
            {"amount":"5000","merchantName":"Example SIP","category":"Investment",
             "transactionType":"TRANSFER","dateTime":"2026-01-01T00:00:00","transactionHash":"synthetic-old-sip"}
        """.trimIndent()
        assertFalse(backupJson.decodeFromString<TransactionEntity>(oldSip).countsAsInvestment)
    }

    /** #1888: missing from a backup before schema 83. */
    @Test
    fun cardBillFieldsSurviveBackupRoundtrip_andDefaultWhenMissing() {
        val bill = TransactionEntity(amount = BigDecimal("6000"), merchantName = "Example bill", category = "Others",
            transactionType = TransactionType.EXPENSE, dateTime = LocalDateTime.of(2026, 1, 1, 0, 0),
            transactionHash = "synthetic-bill", paysCard = "Example Bank_0003", countsCardBill = true)
        val restored = backupJson.decodeFromString<TransactionEntity>(backupJson.encodeToString(bill))
        assertEquals("Example Bank_0003" to true, restored.paysCard to restored.countsCardBill)
        val oldShape = """
            {"amount":"6000","merchantName":"Example bill","category":"Others",
             "transactionType":"EXPENSE","dateTime":"2026-01-01T00:00:00","transactionHash":"synthetic-old-bill"}
        """.trimIndent()
        val old = backupJson.decodeFromString<TransactionEntity>(oldShape)
        assertEquals(null to false, old.paysCard to old.countsCardBill)
    }

    @Test
    fun reimbursementSurvivesBackupRoundtrip() {
        val expense = TransactionEntity(id = 7, amount = BigDecimal("1200.00"), merchantName = "Example hotel",
            category = "Travel", transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 1, 1, 0, 0), transactionHash = "synthetic-reimbursed",
            reimbursementStatus = ReimbursementStatus.REIMBURSED, reimbursedById = 9)
        val restored = backupJson.decodeFromString<TransactionEntity>(backupJson.encodeToString(expense))
        assertEquals(ReimbursementStatus.REIMBURSED, restored.reimbursementStatus)
        assertEquals(9L, restored.reimbursedById)
    }

    /** An older app's unknown status name decodes to "not reimbursable" instead of failing the file. */
    @Test
    fun unknownReimbursementStatus_decodesToNull() {
        val shape = """
            {"amount":"1","merchantName":"Example","category":"Travel","transactionType":"EXPENSE",
             "dateTime":"2026-01-01T00:00:00","transactionHash":"synthetic-future","reimbursementStatus":"PARTIAL"}
        """.trimIndent()
        assertNull(backupJson.decodeFromString<TransactionEntity>(shape).reimbursementStatus)
    }

    /** #1690: a deleted SMS row rides along as a deleted record with what the rescan matches on, and no links. */
    @Test
    fun deletedSmsTransactionSurvivesBackupAsDeletedRecord() {
        val deleted = TransactionEntity(id = 12, amount = BigDecimal("250.00"), merchantName = "Example store",
            category = "Shopping", transactionType = TransactionType.EXPENSE,
            dateTime = LocalDateTime.of(2026, 1, 1, 9, 30), transactionHash = "DELETED_12_synthetic-hash",
            smsBody = "Synthetic debit of 250.00 at Example store", smsSender = "EXMPLBNK", isDeleted = true,
            loanId = 3, groupId = 4, receiptPath = "receipts/synthetic.jpg", transferPairId = "synthetic-pair",
            reimbursementStatus = ReimbursementStatus.PENDING, reimbursedById = 9)
        val backup = PennyWiseBackup(database = DatabaseSnapshot(transactions = listOf(deleted.asDeletedRecord())))

        val restored = backupJson.decodeFromString<PennyWiseBackup>(backupJson.encodeToString(backup))
            .database.transactions.single()

        assertTrue(restored.isDeleted)
        assertEquals(deleted.smsBody, restored.smsBody)
        assertEquals(deleted.smsSender, restored.smsSender)
        assertEquals(deleted.dateTime, restored.dateTime)
        assertEquals(deleted.transactionHash, restored.transactionHash)
        assertEquals(listOf(null, null, null, null, null, null), listOf(restored.loanId, restored.groupId,
            restored.receiptPath, restored.transferPairId, restored.reimbursementStatus, restored.reimbursedById))
    }

    /**
     * A backup from before money back (#1525, schema 76) has no refund_links, no
     * total_refund_links counter and no refund totals on its rows: it restores with no
     * links and every purchase at its full amount.
     */
    @Test
    fun oldBackupWithoutMoneyBack_restoresNoLinks() {
        val oldShape = """
            {"_format":"PennyWise Backup v1.3",
             "metadata":{"statistics":{"total_transactions":2,"total_loan_shares":0}},
             "database":{"transactions":[
              {"id":1,"amount":"400","merchantName":"Example shop","category":"Shopping","transactionType":"EXPENSE",
               "dateTime":"2026-01-01T00:00:00","transactionHash":"synthetic-old-purchase"},
              {"id":2,"amount":"150","merchantName":"Example shop","category":"Shopping","transactionType":"INCOME",
               "dateTime":"2026-01-03T00:00:00","transactionHash":"synthetic-old-refund"}],
             "loan_shares":[]}}
        """.trimIndent()
        val backup = backupJson.decodeFromString<PennyWiseBackup>(oldShape)
        assertEquals(emptyList<Any>(), backup.database.refundLinks)
        assertEquals(0, backup.metadata.statistics.totalRefundLinks)
        assertEquals(listOf(null, null), backup.database.transactions.map { it.refundedTotal })
        assertEquals(listOf(null, null), backup.database.transactions.map { it.refundLinkedTotal })
    }

    /** Money back (#1525): a link and its counter survive a round trip under their wire keys. */
    @Test
    fun refundLinksSurviveBackupRoundtrip() {
        val link = RefundLinkEntity(id = 4, purchaseId = 3, refundId = 9, amount = BigDecimal("450.50"),
            createdAt = LocalDateTime.of(2026, 11, 12, 18, 5, 30))
        val backup = PennyWiseBackup(
            metadata = BackupMetadata(statistics = BackupStatistics(totalRefundLinks = 1)),
            database = DatabaseSnapshot(refundLinks = listOf(link))
        )

        val json = backupJson.encodeToString(backup)
        val restored = backupJson.decodeFromString<PennyWiseBackup>(json)

        assertTrue(json.contains("\"refund_links\""))
        assertTrue(json.contains("\"total_refund_links\""))
        assertEquals(listOf(link), restored.database.refundLinks)
        assertEquals("450.50", restored.database.refundLinks.single().amount.toPlainString())
        assertEquals(1, restored.metadata.statistics.totalRefundLinks)
    }

    /** #1690: a backup from before deleted records (no isDeleted key at all) restores every row live, as before. */
    @Test
    fun oldBackupWithoutDeletedRecords_restoresEveryRowLive() {
        val oldShape = """
            {"_format":"PennyWise Backup v1.3","database":{"transactions":[
             {"id":1,"amount":"10","merchantName":"Example","category":"Food","transactionType":"EXPENSE",
              "dateTime":"2026-01-01T00:00:00","transactionHash":"synthetic-old-1","smsBody":"Synthetic debit"}]}}
        """.trimIndent()
        val rows = backupJson.decodeFromString<PennyWiseBackup>(oldShape).database.transactions
        assertEquals(listOf(false), rows.map { it.isDeleted })
    }

    @Test
    fun transferPairIdSurvivesBackupRoundtrip() {
        val leg = TransactionEntity(amount = BigDecimal.ONE, merchantName = "Example transfer",
            category = "Transfer", transactionType = TransactionType.TRANSFER,
            dateTime = LocalDateTime.of(2026, 1, 1, 0, 0), transactionHash = "synthetic-paired-leg",
            transferPairId = "synthetic-pair")
        val restored = backupJson.decodeFromString<TransactionEntity>(backupJson.encodeToString(leg))
        assertEquals("synthetic-pair", restored.transferPairId)
    }

    @Test
    fun backupSerializationRoundtripWithAllFields() {
        val backup = PennyWiseBackup(
            metadata = BackupMetadata(
                exportId = "test-export-id",
                appVersion = "2.15.50",
                databaseVersion = 20,
                device = "Test Device",
                androidVersion = 30,
                statistics = BackupStatistics(
                    totalTransactions = 1,
                    totalCategories = 1,
                    totalCards = 0,
                    totalSubscriptions = 0,
                    totalRules = 1,
                    totalRuleApplications = 1,
                    totalExchangeRates = 1,
                    totalBudgets = 1,
                    totalBudgetCategories = 1,
                    totalTransactionSplits = 1,
                    totalBankNotifications = 1,
                    dateRange = DateRange(earliest = "2024-01-01T00:00:00", latest = "2024-01-02T00:00:00")
                )
            ),
            database = DatabaseSnapshot(
                transactions = listOf(
                    TransactionEntity(
                        id = 1,
                        amount = BigDecimal("100.0"),
                        merchantName = "Test Merchant",
                        category = "Food",
                        transactionType = TransactionType.EXPENSE,
                        dateTime = LocalDateTime.of(2024, 1, 1, 10, 0),
                        description = "Test description",
                        smsBody = "Test SMS",
                        bankName = "Test Bank",
                        smsSender = "TEST",
                        accountNumber = "1234567890",
                        balanceAfter = BigDecimal("1000.0"),
                        transactionHash = "hash123",
                        isRecurring = false,
                        isDeleted = false,
                        createdAt = LocalDateTime.now(),
                        updatedAt = LocalDateTime.now(),
                        currency = "INR",
                        fromAccount = null,
                        toAccount = null,
                        reference = null
                    )
                ),
                categories = listOf(
                    CategoryEntity(
                        id = 1,
                        name = "Food",
                        color = "#FF0000",
                        isSystem = false,
                        isIncome = false,
                        displayOrder = 1,
                        createdAt = LocalDateTime.now(),
                        updatedAt = LocalDateTime.now()
                    )
                ),
                cards = emptyList(),
                accountBalances = emptyList(),
                subscriptions = emptyList(),
                merchantMappings = emptyList(),
                unrecognizedSms = emptyList(),
                chatMessages = emptyList(),
                rules = listOf(
                    RuleEntity(
                        id = "rule-1",
                        name = "Test Rule",
                        description = "Test description",
                        priority = 0,
                        conditions = """{"merchant": ".*"}""",
                        actions = """{"category": "Food"}""",
                        isActive = true,
                        isSystemTemplate = false,
                        createdAt = LocalDateTime.now(),
                        updatedAt = LocalDateTime.now()
                    )
                ),
                ruleApplications = listOf(
                    RuleApplicationEntity(
                        id = "app-1",
                        ruleId = "rule-1",
                        ruleName = "Test Rule",
                        transactionId = "1",
                        fieldsModified = """["category"]""",
                        appliedAt = LocalDateTime.now()
                    )
                ),
                exchangeRates = listOf(
                    ExchangeRateEntity(
                        id = 1,
                        fromCurrency = "USD",
                        toCurrency = "INR",
                        rate = BigDecimal("83.0"),
                        provider = "test",
                        updatedAt = LocalDateTime.now(),
                        updatedAtUnix = 0,
                        expiresAt = LocalDateTime.now().plusDays(1),
                        expiresAtUnix = 0,
                        isCustomRate = false
                    )
                ),
                budgets = listOf(
                    BudgetEntity(
                        id = 1,
                        name = "Monthly Food",
                        limitAmount = BigDecimal("5000.0"),
                        periodType = BudgetPeriodType.MONTHLY,
                        startDate = LocalDate.of(2024, 1, 1),
                        endDate = LocalDate.of(2024, 12, 31),
                        currency = "INR",
                        isActive = true,
                        includeAllCategories = false,
                        color = "#1565C0",
                        groupType = BudgetGroupType.LIMIT,
                        displayOrder = 0,
                        createdAt = LocalDateTime.now(),
                        updatedAt = LocalDateTime.now()
                    )
                ),
                budgetCategories = listOf(
                    BudgetCategoryEntity(
                        id = 1,
                        budgetId = 1,
                        categoryName = "Food",
                        budgetAmount = BigDecimal("3000.0")
                    )
                ),
                transactionSplits = listOf(
                    TransactionSplitEntity(
                        id = 1,
                        transactionId = 1,
                        category = "Food",
                        amount = BigDecimal("50.0"),
                        createdAt = LocalDateTime.now()
                    )
                ),
                bankNotifications = listOf(
                    BankNotificationEntity(
                        id = 1,
                        packageName = "com.test.bank",
                        senderAlias = "Test Bank",
                        messageBody = "Test notification",
                        messageHash = "hash456",
                        postedAt = LocalDateTime.now(),
                        processed = false,
                        transactionId = null,
                        createdAt = LocalDateTime.now()
                    )
                )
            ),
            preferences = PreferencesSnapshot(
                theme = ThemePreferences(
                    isDarkThemeEnabled = true,
                    isDynamicColorEnabled = false
                ),
                sms = SmsPreferences(
                    hasSkippedSmsPermission = false,
                    smsScanMonths = 6,
                    lastScanTimestamp = null,
                    lastScanPeriod = null
                ),
                developer = DeveloperPreferences(
                    isDeveloperModeEnabled = false,
                    systemPrompt = null
                ),
                app = AppPreferences(
                    hasShownScanTutorial = true,
                    firstLaunchTime = null,
                    hasShownReviewPrompt = false,
                    lastReviewPromptTime = null
                )
            )
        )

        val json = backupJson.encodeToString(backup)
        assertNotNull(json)

        val deserialized = backupJson.decodeFromString<PennyWiseBackup>(json)
        assertNotNull(deserialized)

        assertEquals(backup.metadata.statistics.totalRules, deserialized.metadata.statistics.totalRules)
        assertEquals(backup.metadata.statistics.totalRuleApplications, deserialized.metadata.statistics.totalRuleApplications)
        assertEquals(backup.metadata.statistics.totalExchangeRates, deserialized.metadata.statistics.totalExchangeRates)
        assertEquals(backup.metadata.statistics.totalBudgets, deserialized.metadata.statistics.totalBudgets)
        assertEquals(backup.metadata.statistics.totalBudgetCategories, deserialized.metadata.statistics.totalBudgetCategories)
        assertEquals(backup.metadata.statistics.totalTransactionSplits, deserialized.metadata.statistics.totalTransactionSplits)
        assertEquals(backup.metadata.statistics.totalBankNotifications, deserialized.metadata.statistics.totalBankNotifications)

        assertEquals(1, deserialized.database.rules.size)
        assertEquals(1, deserialized.database.ruleApplications.size)
        assertEquals(1, deserialized.database.exchangeRates.size)
        assertEquals(1, deserialized.database.budgets.size)
        assertEquals(1, deserialized.database.budgetCategories.size)
        assertEquals(1, deserialized.database.transactionSplits.size)
        assertEquals(1, deserialized.database.bankNotifications.size)

        val rule = deserialized.database.rules[0]
        assertEquals("Test Rule", rule.name)

        val rate = deserialized.database.exchangeRates[0]
        assertEquals("USD", rate.fromCurrency)
        assertEquals(BigDecimal("83.0"), rate.rate)

        val budget = deserialized.database.budgets[0]
        assertEquals("Monthly Food", budget.name)
        assertEquals(BudgetPeriodType.MONTHLY, budget.periodType)
    }

    /**
     * Regression for issue #386 — backup must round-trip transaction groups and
     * loans (both ACTIVE and SETTLED), and a transaction's loan_id/group_id
     * pointers must still match the deserialised entities so the importer can
     * re-link them. The model used to omit these tables entirely.
     */
    @Test
    fun backupSerializationIncludesLoansAndTransactionGroups() {
        val now = LocalDateTime.of(2026, 5, 31, 12, 0)

        val activeLoan = LoanEntity(
            id = 11L,
            personName = "Alex",
            direction = LoanDirection.LENT,
            originalAmount = BigDecimal("500.00"),
            remainingAmount = BigDecimal("300.00"),
            currency = "INR",
            status = LoanStatus.ACTIVE,
            note = "Trip split",
            createdAt = now,
            updatedAt = now
        )
        val settledLoan = LoanEntity(
            id = 12L,
            personName = "Riya",
            direction = LoanDirection.BORROWED,
            originalAmount = BigDecimal("1000.00"),
            remainingAmount = BigDecimal.ZERO,
            currency = "INR",
            status = LoanStatus.SETTLED,
            note = null,
            createdAt = now.minusDays(30),
            updatedAt = now.minusDays(1),
            settledAt = now.minusDays(1)
        )
        val group = TransactionGroupEntity(
            id = 21L,
            name = "Goa Trip",
            note = "March holiday",
            createdAt = now,
            updatedAt = now
        )
        val transactionLinkedToLoanAndGroup = TransactionEntity(
            id = 100L,
            amount = BigDecimal("200.00"),
            merchantName = "Cafe",
            category = "Food",
            transactionType = TransactionType.EXPENSE,
            dateTime = now,
            transactionHash = "hash-loans-groups",
            createdAt = now,
            updatedAt = now,
            currency = "INR",
            loanId = activeLoan.id,
            groupId = group.id
        )

        val backup = PennyWiseBackup(
            metadata = BackupMetadata(
                exportId = "loans-groups-test",
                appVersion = "test",
                databaseVersion = SCHEMA_VERSION,
                device = "Test",
                androidVersion = 30,
                statistics = BackupStatistics(
                    totalTransactions = 1,
                    totalCategories = 0,
                    totalCards = 0,
                    totalSubscriptions = 0,
                    totalLoans = 2,
                    totalTransactionGroups = 1,
                    dateRange = null
                )
            ),
            database = DatabaseSnapshot(
                transactions = listOf(transactionLinkedToLoanAndGroup),
                categories = emptyList(),
                cards = emptyList(),
                accountBalances = emptyList(),
                subscriptions = emptyList(),
                merchantMappings = emptyList(),
                unrecognizedSms = emptyList(),
                chatMessages = emptyList(),
                loans = listOf(activeLoan, settledLoan),
                transactionGroups = listOf(group)
            ),
            preferences = PreferencesSnapshot(
                theme = ThemePreferences(isDarkThemeEnabled = null, isDynamicColorEnabled = false),
                sms = SmsPreferences(hasSkippedSmsPermission = false, smsScanMonths = 6, lastScanTimestamp = null, lastScanPeriod = null),
                developer = DeveloperPreferences(isDeveloperModeEnabled = false, systemPrompt = null),
                app = AppPreferences(hasShownScanTutorial = false, firstLaunchTime = null, hasShownReviewPrompt = false, lastReviewPromptTime = null)
            )
        )

        val json = backupJson.encodeToString(backup)
        val deserialized = backupJson.decodeFromString<PennyWiseBackup>(json)

        // Statistics survive.
        assertEquals(2, deserialized.metadata.statistics.totalLoans)
        assertEquals(1, deserialized.metadata.statistics.totalTransactionGroups)

        // Both loans round-trip with every field intact, including the SETTLED
        // status and the optional settledAt timestamp.
        assertEquals(2, deserialized.database.loans.size)
        val deserializedActive = deserialized.database.loans.first { it.id == 11L }
        assertEquals("Alex", deserializedActive.personName)
        assertEquals(LoanDirection.LENT, deserializedActive.direction)
        assertEquals(LoanStatus.ACTIVE, deserializedActive.status)
        assertEquals(BigDecimal("500.00"), deserializedActive.originalAmount)
        assertEquals(BigDecimal("300.00"), deserializedActive.remainingAmount)
        assertEquals("Trip split", deserializedActive.note)
        assertNull(deserializedActive.settledAt)

        val deserializedSettled = deserialized.database.loans.first { it.id == 12L }
        assertEquals(LoanStatus.SETTLED, deserializedSettled.status)
        assertEquals(LoanDirection.BORROWED, deserializedSettled.direction)
        assertEquals(BigDecimal.ZERO, deserializedSettled.remainingAmount)
        // Equality (not just non-null) — guards against silent timestamp drift
        // through the LocalDateTime serializer.
        assertEquals(settledLoan.settledAt, deserializedSettled.settledAt)
        assertEquals(settledLoan.createdAt, deserializedSettled.createdAt)
        assertEquals(settledLoan.updatedAt, deserializedSettled.updatedAt)

        // Transaction group round-trips with every field intact.
        assertEquals(1, deserialized.database.transactionGroups.size)
        val deserializedGroup = deserialized.database.transactionGroups[0]
        assertEquals(21L, deserializedGroup.id)
        assertEquals("Goa Trip", deserializedGroup.name)
        assertEquals("March holiday", deserializedGroup.note)

        // The transaction's loan_id / group_id still match the deserialised
        // entities, so the importer can resolve the foreign-key references.
        val deserializedTxn = deserialized.database.transactions[0]
        assertEquals(activeLoan.id, deserializedTxn.loanId)
        assertEquals(group.id, deserializedTxn.groupId)
    }

    @Test
    fun backupSerializationWithEmptyLists() {
        val backup = PennyWiseBackup(
            metadata = BackupMetadata(
                exportId = "empty-test",
                appVersion = "2.15.50",
                databaseVersion = 20,
                device = "Test Device",
                androidVersion = 30,
                statistics = BackupStatistics(
                    totalTransactions = 0,
                    totalCategories = 0,
                    totalCards = 0,
                    totalSubscriptions = 0,
                    totalRules = 0,
                    totalRuleApplications = 0,
                    totalExchangeRates = 0,
                    totalBudgets = 0,
                    totalBudgetCategories = 0,
                    totalTransactionSplits = 0,
                    totalBankNotifications = 0,
                    dateRange = null
                )
            ),
            database = DatabaseSnapshot(
                transactions = emptyList(),
                categories = emptyList(),
                cards = emptyList(),
                accountBalances = emptyList(),
                subscriptions = emptyList(),
                merchantMappings = emptyList(),
                unrecognizedSms = emptyList(),
                chatMessages = emptyList(),
                rules = emptyList(),
                ruleApplications = emptyList(),
                exchangeRates = emptyList(),
                budgets = emptyList(),
                budgetCategories = emptyList(),
                transactionSplits = emptyList(),
                bankNotifications = emptyList()
            ),
            preferences = PreferencesSnapshot(
                theme = ThemePreferences(isDarkThemeEnabled = null, isDynamicColorEnabled = false),
                sms = SmsPreferences(hasSkippedSmsPermission = false, smsScanMonths = 6, lastScanTimestamp = null, lastScanPeriod = null),
                developer = DeveloperPreferences(isDeveloperModeEnabled = false, systemPrompt = null),
                app = AppPreferences(hasShownScanTutorial = false, firstLaunchTime = null, hasShownReviewPrompt = false, lastReviewPromptTime = null)
            )
        )

        val json = backupJson.encodeToString(backup)
        val deserialized = backupJson.decodeFromString<PennyWiseBackup>(json)

        assertEquals(0, deserialized.database.rules.size)
        assertEquals(0, deserialized.database.exchangeRates.size)
        assertEquals(0, deserialized.database.budgets.size)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Forward / backward compatibility — the core of issues #414 + #415.
    // These build raw JSON shaped like an OLDER app's backup (fields the
    // current entities have were simply not written yet) and assert it
    // imports with defaults instead of crashing.
    // ─────────────────────────────────────────────────────────────────────

    /**
     * #414 regression. An older backup's subscription has NO `billingCycle`
     * or `direction` key, and an older transaction has no `isDeleted` /
     * `profileId`. Under Gson these arrived as null on non-null fields and
     * blew up the whole restore. kotlinx must fall back to the Kotlin
     * defaults instead.
     */
    @Test
    fun oldBackupMissingNewerFields_fallsBackToDefaults() {
        val json = """
        {
          "_format": "PennyWise Backup v1.0",
          "metadata": { "export_id": "old", "app_version": "2.0.0" },
          "database": {
            "transactions": [
              {
                "id": 5,
                "amount": "250.00",
                "merchantName": "Old Merchant",
                "category": "Food",
                "transactionType": "EXPENSE",
                "dateTime": "2023-05-01T09:30:00",
                "transactionHash": "old-hash-1"
              }
            ],
            "subscriptions": [
              {
                "id": 9,
                "merchantName": "Netflix",
                "amount": "499.00",
                "nextPaymentDate": "2023-06-01"
              }
            ]
          }
        }
        """.trimIndent()

        val backup = backupJson.decodeFromString<PennyWiseBackup>(json)

        // Transaction: newer non-null columns fall back to their defaults.
        val tx = backup.database.transactions.single()
        assertEquals("Old Merchant", tx.merchantName)
        assertEquals(false, tx.isDeleted)        // default
        assertEquals("INR", tx.currency)          // default
        assertNull(tx.profileId)                  // nullable default
        assertNull(tx.fromBankName)
        assertNull(tx.toBankName)

        // Subscription: billingCycle + direction were added later — must
        // default, not crash.
        val sub = backup.database.subscriptions.single()
        assertEquals("Netflix", sub.merchantName)
        assertEquals("Monthly", sub.billingCycle)                 // default
        assertEquals(SubscriptionDirection.EXPENSE, sub.direction) // default enum
        assertEquals(SubscriptionState.ACTIVE, sub.state)          // default enum

        // Whole tables omitted by the old format default to empty, not null.
        assertTrue(backup.database.loans.isEmpty())
        assertTrue(backup.database.budgets.isEmpty())
        assertTrue(backup.database.profiles.isEmpty())
    }

    /**
     * #570 regression. An older backup's subscription predates the
     * `account_last4` column (which pairs with `bank_name` to identify the
     * funding account), so the key is simply absent. It must default to null,
     * not crash the restore. A second row that *does* carry the key must
     * round-trip its value.
     */
    @Test
    fun oldBackupMissingAccountLast4_defaultsToNull() {
        val json = """
        {
          "database": {
            "subscriptions": [
              {
                "id": 9,
                "merchantName": "Netflix",
                "amount": "499.00",
                "nextPaymentDate": "2023-06-01",
                "bankName": "HDFC"
              },
              {
                "id": 10,
                "merchantName": "Spotify",
                "amount": "119.00",
                "nextPaymentDate": "2023-06-05",
                "bankName": "HDFC",
                "accountLast4": "4321"
              }
            ]
          }
        }
        """.trimIndent()

        val subs = backupJson.decodeFromString<PennyWiseBackup>(json)
            .database.subscriptions

        // Older row: account_last4 key absent → default null, no crash.
        val netflix = subs.single { it.merchantName == "Netflix" }
        assertNull(netflix.accountLast4)
        assertEquals("HDFC", netflix.bankName)

        // Newer row: value round-trips.
        val spotify = subs.single { it.merchantName == "Spotify" }
        assertEquals("4321", spotify.accountLast4)
    }

    /** A backup from before schema 70 has no payment plans: every row keeps renewing (#1061). */
    @Test
    fun oldBackupMissingPaymentPlan_hasNoEnd() {
        val json = """
        {
          "database": {
            "subscriptions": [
              { "id": 9, "merchantName": "Netflix", "amount": "499.00", "nextPaymentDate": "2023-06-01" },
              { "id": 10, "merchantName": "Synthetic EMI", "amount": "1500.00", "nextPaymentDate": "2023-06-05",
                "totalPayments": 12, "paymentsMade": 3 }
            ]
          }
        }
        """.trimIndent()

        val subs = backupJson.decodeFromString<PennyWiseBackup>(json).database.subscriptions

        val legacy = subs.single { it.id == 9L }
        assertNull(legacy.totalPayments)
        assertEquals(0, legacy.paymentsMade)
        val plan = subs.single { it.id == 10L }
        assertEquals(12, plan.totalPayments)
        assertEquals(3, plan.paymentsMade)
    }

    /** A backup from before schema 77 has no shared bills: every bill is all yours. */
    @Test
    fun oldBackupMissingBillShare_isNotShared() {
        val json = """
        {
          "database": {
            "subscriptions": [
              { "id": 9, "merchantName": "Netflix", "amount": "499.00", "nextPaymentDate": "2023-06-01" },
              { "id": 10, "merchantName": "Streamer", "amount": "300.00", "nextPaymentDate": "2023-06-05",
                "myShareAmount": "120.50" },
              { "id": 11, "merchantName": "Music", "amount": "90.00", "nextPaymentDate": "2023-06-07",
                "shareSplitCount": 3 }
            ]
          }
        }
        """.trimIndent()

        val subs = backupJson.decodeFromString<PennyWiseBackup>(json).database.subscriptions

        val legacy = subs.single { it.id == 9L }
        assertNull(legacy.myShareAmount)
        assertNull(legacy.shareSplitCount)
        assertEquals(0, BigDecimal("120.50").compareTo(subs.single { it.id == 10L }.myShareAmount))
        assertEquals(3, subs.single { it.id == 11L }.shareSplitCount)
    }

    /** A backup from before schema 85 links no EMI to a loan; a newer one keeps its link. */
    @Test
    fun loanAccount_defaultsToNone_andRoundTrips() {
        val old = backupJson.decodeFromString<SubscriptionEntity>(
            """{ "id": 9, "merchantName": "Home loan EMI", "amount": "499.00", "nextPaymentDate": "2023-06-01" }"""
        )
        assertNull(old.loanAccount)
        val linked = old.copy(loanAccount = "Test Bank_1234")
        assertEquals(linked.loanAccount, backupJson.decodeFromString<SubscriptionEntity>(backupJson.encodeToString(linked)).loanAccount)
    }

    @Test
    fun billShare_roundTrips() {
        val sub = SubscriptionEntity(
            id = 4, merchantName = "Streamer", amount = BigDecimal("300"), nextPaymentDate = null,
            myShareAmount = BigDecimal("75.25"), shareSplitCount = null
        )
        val split = sub.copy(id = 5, myShareAmount = null, shareSplitCount = 4)
        val decoded = backupJson.decodeFromString<List<SubscriptionEntity>>(backupJson.encodeToString(listOf(sub, split)))
        assertEquals(0, BigDecimal("75.25").compareTo(decoded[0].myShareAmount))
        assertNull(decoded[0].shareSplitCount)
        assertNull(decoded[1].myShareAmount)
        assertEquals(4, decoded[1].shareSplitCount)
    }

    /**
     * #509 regression. An older backup's account_balances row predates the
     * per-account `lowBalanceThreshold` column, so the key is simply absent.
     * It must default to null (alert off), not crash the restore. A second row
     * that *does* carry the key must round-trip its BigDecimal value.
     */
    @Test
    fun oldBackupMissingLowBalanceThreshold_defaultsToNull() {
        val json = """
        {
          "database": {
            "account_balances": [
              {
                "id": 1,
                "bankName": "Test Bank",
                "accountLast4": "1234",
                "balance": "1500.00",
                "timestamp": "2024-01-01T10:00:00"
              },
              {
                "id": 2,
                "bankName": "Test Bank",
                "accountLast4": "5678",
                "balance": "200.00",
                "timestamp": "2024-01-01T10:00:00",
                "lowBalanceThreshold": "500.00"
              }
            ]
          }
        }
        """.trimIndent()

        val balances = backupJson.decodeFromString<PennyWiseBackup>(json)
            .database.accountBalances

        // Older row without the key → default (no alert set).
        val legacy = balances.first { it.id == 1L }
        assertNull(legacy.lowBalanceThreshold)
        // Other defaulted fields still default too.
        assertNull(legacy.creditLimit)
        assertNull(legacy.alias)

        // Newer row carrying the key round-trips its BigDecimal value.
        val withThreshold = balances.first { it.id == 2L }
        assertEquals(BigDecimal("500.00"), withThreshold.lowBalanceThreshold)
    }

    /** A backup from before schema 81 has no currency_chosen: not chosen; the restore backfills it. */
    @Test
    fun oldBackupMissingCurrencyChosen_defaultsToFalse() {
        val json = """
        {
          "database": {
            "account_balances": [
              {
                "id": 1,
                "bankName": "Test Bank",
                "accountLast4": "1234",
                "balance": "40.00",
                "timestamp": "2024-01-01T10:00:00",
                "currency": "USD"
              }
            ]
          }
        }
        """.trimIndent()

        val row = backupJson.decodeFromString<PennyWiseBackup>(json).database.accountBalances.single()
        assertFalse(row.currencyChosen)
        assertEquals("USD", row.currency)
    }

    /** A backup from before schema 69 has no card bill: all unknown. */
    @Test
    fun oldBackupMissingCardBill_defaultsToNull() {
        val json = """
        {
          "database": {
            "account_balances": [
              {
                "id": 1,
                "bankName": "Test Bank",
                "accountLast4": "1234",
                "balance": "1500.00",
                "timestamp": "2024-01-01T10:00:00",
                "isCreditCard": true,
                "statementDay": 12
              }
            ]
          }
        }
        """.trimIndent()

        val legacy = backupJson.decodeFromString<PennyWiseBackup>(json).database.accountBalances.single()

        assertEquals(12, legacy.statementDay)
        assertNull(legacy.cardDueDay)
        assertNull(legacy.cardBillAmount)
        assertNull(legacy.cardBillAsOf)
    }

    @Test
    fun cardBillSurvivesBackupRoundtrip() {
        val card = AccountBalanceEntity(
            bankName = "Test Bank",
            accountLast4 = "1234",
            balance = BigDecimal("4200.00"),
            timestamp = LocalDateTime.of(2024, 3, 1, 9, 0),
            isCreditCard = true,
            cardDueDay = 31,
            cardBillAmount = BigDecimal("3900.50"),
            cardBillAsOf = LocalDateTime.of(2024, 2, 20, 8, 30),
        )

        val restored = backupJson.decodeFromString<AccountBalanceEntity>(backupJson.encodeToString(card))

        assertEquals(card, restored)
    }

    /** A backup from before schema 70 has no rollover: the budget restores with it off. */
    @Test
    fun oldBackupMissingRollover_defaultsToOff() {
        val json = """
        {
          "database": {
            "budgets": [
              {
                "id": 1,
                "name": "Groceries",
                "limitAmount": "500",
                "periodType": "WEEKLY",
                "startDate": "2024-01-01",
                "endDate": "2024-01-07"
              }
            ]
          }
        }
        """.trimIndent()

        val legacy = backupJson.decodeFromString<PennyWiseBackup>(json).database.budgets.single()

        assertFalse(legacy.rolloverEnabled)
        assertNull(legacy.rolloverSince)
    }

    @Test
    fun rolloverSurvivesBackupRoundtrip() {
        val budget = BudgetEntity(
            name = "Groceries",
            limitAmount = BigDecimal("500"),
            periodType = BudgetPeriodType.MONTHLY,
            startDate = LocalDate.of(2024, 2, 1),
            endDate = LocalDate.of(2024, 2, 29),
            monthStartDay = 1,
            createdAt = LocalDateTime.of(2024, 1, 1, 9, 0),
            updatedAt = LocalDateTime.of(2024, 1, 1, 9, 0),
            rolloverEnabled = true,
            rolloverSince = LocalDate.of(2024, 2, 10),
        )

        val restored = backupJson.decodeFromString<BudgetEntity>(backupJson.encodeToString(budget))

        assertEquals(budget, restored)
    }

    /**
     * #583 regression. An older backup predates the `merchant_aliases` table,
     * so the key is simply absent from the database snapshot. It must default
     * to an empty list (not null, not a crash) so the restore succeeds. A newer
     * backup that *does* carry the table must round-trip its rows, and a row
     * missing the newer `createdAt`/`updatedAt` keys must fall back to defaults
     * rather than throwing.
     */
    @Test
    fun oldBackupMissingMerchantAliases_defaultsToEmptyList() {
        val json = """
        {
          "database": {
            "merchant_mappings": [
              { "merchantName": "xyz@upi", "category": "Food" }
            ]
          }
        }
        """.trimIndent()

        val db = backupJson.decodeFromString<PennyWiseBackup>(json).database

        // The whole table was omitted by the older format → empty, not null.
        assertTrue(db.merchantAliases.isEmpty())
        // The sibling table that existed before still decodes.
        assertEquals(1, db.merchantMappings.size)
    }

    @Test
    fun oldBackupCategoryWithoutSystemName_defaultsToNull() {
        // Backups from before #823 have no systemName on categories.
        val json = """
        {
          "database": {
            "categories": [
              { "name": "Food & Dining", "color": "#FC8019", "isSystem": true },
              { "name": "Pets", "color": "#757575" }
            ]
          }
        }
        """.trimIndent()

        val categories = backupJson.decodeFromString<PennyWiseBackup>(json).database.categories

        assertEquals(listOf(null, null), categories.map { it.systemName })
        // A system row from an old backup is still recognised as its own built-in.
        assertEquals("Food & Dining", categories[0].builtinKey)
        assertEquals(null, categories[1].builtinKey)
    }

    @Test
    fun merchantAliases_roundTripAndTolerateMissingDates() {
        val json = """
        {
          "database": {
            "merchant_aliases": [
              {
                "merchantName": "xyz@upi",
                "alias": "John's Store",
                "createdAt": "2024-01-01T10:00:00",
                "updatedAt": "2024-01-02T10:00:00"
              },
              {
                "merchantName": "abc@ybl",
                "alias": "Corner Shop"
              }
            ]
          }
        }
        """.trimIndent()

        val aliases = backupJson.decodeFromString<PennyWiseBackup>(json)
            .database.merchantAliases

        assertEquals(2, aliases.size)

        val full = aliases.first { it.merchantName == "xyz@upi" }
        assertEquals("John's Store", full.alias)
        assertEquals(LocalDateTime.of(2024, 1, 1, 10, 0), full.createdAt)
        assertEquals(LocalDateTime.of(2024, 1, 2, 10, 0), full.updatedAt)

        // Row without the newer date keys → defaults applied, no crash.
        val minimal = aliases.first { it.merchantName == "abc@ybl" }
        assertEquals("Corner Shop", minimal.alias)
        assertNotNull(minimal.createdAt)
        assertNotNull(minimal.updatedAt)
    }

    /**
     * #706 regression. An older backup predates the `recurring_transactions`
     * table, so the key is absent — it must default to an empty list, not crash.
     */
    @Test
    fun oldBackupMissingRecurringTransactions_defaultsToEmptyList() {
        val json = """
        {
          "database": {
            "merchant_mappings": [
              { "merchantName": "xyz@upi", "category": "Food" }
            ]
          }
        }
        """.trimIndent()

        val db = backupJson.decodeFromString<PennyWiseBackup>(json).database

        assertTrue(db.recurringTransactions.isEmpty())
    }

    /**
     * #706. A backup carrying recurring templates must round-trip every field,
     * and a row missing newer keys must fall back to defaults rather than throw.
     */
    @Test
    fun recurringTransactions_roundTripAndTolerateMissingFields() {
        val json = """
        {
          "database": {
            "recurring_transactions": [
              {
                "id": 5,
                "merchantName": "Rent",
                "amount": "1200.00",
                "currency": "USD",
                "category": "Bills",
                "transactionType": "EXPENSE",
                "frequency": "MONTHLY",
                "dayOfMonth": 1,
                "nextDueDate": "2026-09-01",
                "isActive": true,
                "note": "Landlord",
                "profileId": 1,
                "createdAt": "2026-08-01T10:00:00",
                "updatedAt": "2026-08-01T10:00:00"
              },
              {
                "merchantName": "Allowance"
              }
            ]
          }
        }
        """.trimIndent()

        val recurring = backupJson.decodeFromString<PennyWiseBackup>(json)
            .database.recurringTransactions

        assertEquals(2, recurring.size)

        val full = recurring.first { it.merchantName == "Rent" }
        assertEquals(java.math.BigDecimal("1200.00"), full.amount)
        assertEquals("USD", full.currency)
        assertEquals(
            com.pennywiseai.tracker.data.database.entity.RecurringFrequency.MONTHLY,
            full.frequency
        )
        assertEquals(1, full.dayOfMonth)
        assertEquals(LocalDate.of(2026, 9, 1), full.nextDueDate)

        // Minimal row: only the name provided → every other field defaults, no crash.
        val minimal = recurring.first { it.merchantName == "Allowance" }
        assertEquals("INR", minimal.currency)
        assertEquals(
            com.pennywiseai.tracker.data.database.entity.RecurringFrequency.MONTHLY,
            minimal.frequency
        )
        assertTrue(minimal.isActive)
        assertNotNull(minimal.nextDueDate)
    }

    /**
     * Forward compatibility (#415). A backup from a *newer* app carries keys
     * this version has never heard of — both unknown object keys and a whole
     * unknown table. They must be ignored, not rejected.
     */
    @Test
    fun newerBackupWithUnknownKeys_isIgnored() {
        val json = """
        {
          "_format": "PennyWise Backup v9.9",
          "metadata": { "export_id": "future", "some_future_meta": 123 },
          "database": {
            "transactions": [
              {
                "id": 1,
                "amount": "10.00",
                "merchantName": "Future",
                "category": "X",
                "transactionType": "EXPENSE",
                "dateTime": "2030-01-01T00:00:00",
                "transactionHash": "f1",
                "a_field_from_the_future": "ignore me"
              }
            ],
            "a_table_that_does_not_exist_yet": [ { "whatever": true } ]
          }
        }
        """.trimIndent()

        val backup = backupJson.decodeFromString<PennyWiseBackup>(json)
        assertEquals(1, backup.database.transactions.size)
        assertEquals("Future", backup.database.transactions.single().merchantName)
    }

    /**
     * A backup that omits the entire `preferences` block (or a section of it)
     * still imports — each section defaults.
     */
    @Test
    fun missingPreferencesAndMetadata_useDefaults() {
        val json = """{ "database": { "transactions": [] } }"""
        val backup = backupJson.decodeFromString<PennyWiseBackup>(json)

        assertEquals(false, backup.preferences.developer.isDeveloperModeEnabled)
        assertEquals(6, backup.preferences.sms.smsScanMonths)
        assertFalse(backup.preferences.sms.smsScanUseCustomDate)
        assertNull(backup.preferences.sms.smsScanCustomDate)
        assertNull(backup.preferences.theme.isDarkThemeEnabled)
        assertEquals("", backup.metadata.exportId)
        assertTrue(backup.database.transactions.isEmpty())
    }

    /**
     * Present-but-null on a defaulted field is coerced to the default rather
     * than failing (`coerceInputValues = true`).
     */
    @Test
    fun explicitNullOnDefaultedField_isCoerced() {
        val json = """
        {
          "database": {
            "subscriptions": [
              {
                "id": 1,
                "merchantName": "X",
                "amount": "1.00",
                "nextPaymentDate": null,
                "billingCycle": null,
                "direction": null
              }
            ]
          }
        }
        """.trimIndent()

        val sub = backupJson.decodeFromString<PennyWiseBackup>(json)
            .database.subscriptions.single()
        assertEquals("Monthly", sub.billingCycle)
        assertEquals(SubscriptionDirection.EXPENSE, sub.direction)
    }

    @Test
    fun customSmsScanPreferences_roundTrip() {
        val customDateMillis = 1_705_276_800_000L
        val backup = PennyWiseBackup(
            metadata = BackupMetadata(
                exportId = "custom-sms-scan",
                appVersion = "test",
                databaseVersion = SCHEMA_VERSION,
                device = "Test",
                androidVersion = 30,
                statistics = BackupStatistics(
                    totalTransactions = 0,
                    totalCategories = 0,
                    totalCards = 0,
                    totalSubscriptions = 0,
                    dateRange = null
                )
            ),
            database = DatabaseSnapshot(),
            preferences = PreferencesSnapshot(
                theme = ThemePreferences(isDarkThemeEnabled = null, isDynamicColorEnabled = false),
                sms = SmsPreferences(
                    hasSkippedSmsPermission = false,
                    smsScanMonths = 3,
                    lastScanTimestamp = null,
                    lastScanPeriod = -2,
                    smsScanUseCustomDate = true,
                    smsScanCustomDate = customDateMillis,
                ),
                developer = DeveloperPreferences(isDeveloperModeEnabled = false, systemPrompt = null),
                app = AppPreferences(
                    hasShownScanTutorial = false,
                    firstLaunchTime = null,
                    hasShownReviewPrompt = false,
                    lastReviewPromptTime = null
                )
            )
        )

        val deserialized = backupJson.decodeFromString<PennyWiseBackup>(backupJson.encodeToString(backup))

        assertTrue(deserialized.preferences.sms.smsScanUseCustomDate)
        assertEquals(customDateMillis, deserialized.preferences.sms.smsScanCustomDate)
        assertEquals(-2, deserialized.preferences.sms.lastScanPeriod)
    }

    @Test
    fun oldBackupMissingCustomSmsScanFields_fallsBackToDefaults() {
        val json = """
        {
          "preferences": {
            "sms": {
              "sms_scan_months": 6,
              "last_scan_period": 6
            }
          }
        }
        """.trimIndent()

        val sms = backupJson.decodeFromString<PennyWiseBackup>(json).preferences.sms

        assertEquals(6, sms.smsScanMonths)
        assertFalse(sms.smsScanUseCustomDate)
        assertNull(sms.smsScanCustomDate)
    }

    /**
     * #839 regression. Backups written before receipt photos existed have no
     * top-level `receipts` key (nor `total_receipts`); they must decode with an
     * empty list, not crash.
     */
    @Test
    fun oldBackupWithoutReceipts_defaultsToEmptyList() {
        val json = """
        {
          "_format": "PennyWise Backup v1.2",
          "metadata": { "statistics": { "total_transactions": 1 } },
          "database": {
            "transactions": [
              {
                "id": 1,
                "amount": "10.00",
                "merchantName": "Shop",
                "category": "X",
                "transactionType": "EXPENSE",
                "dateTime": "2024-01-01T00:00:00",
                "transactionHash": "r1",
                "receiptPath": "receipts/receipt_1.jpg"
              }
            ]
          }
        }
        """.trimIndent()

        val backup = backupJson.decodeFromString<PennyWiseBackup>(json)
        assertTrue(backup.receipts.isEmpty())
        assertEquals(0, backup.metadata.statistics.totalReceipts)
        assertEquals("receipts/receipt_1.jpg", backup.database.transactions.single().receiptPath)
    }

    @Test
    fun receipts_roundTripBytes() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0, 1, 2, 127, -128)
        val backup = PennyWiseBackup(
            receipts = listOf(
                BackupReceipt(
                    path = "receipts/receipt_1.jpg",
                    dataBase64 = java.util.Base64.getEncoder().encodeToString(bytes)
                )
            )
        )
        val json = backupJson.encodeToString(backup)
        assertTrue(json.contains("\"receipts\""))

        val restored = backupJson.decodeFromString<PennyWiseBackup>(json).receipts.single()
        assertEquals("receipts/receipt_1.jpg", restored.path)
        assertTrue(bytes.contentEquals(java.util.Base64.getDecoder().decode(restored.dataBase64)))
    }

    /** A receipt entry missing one of its own keys still decodes (defaults). */
    @Test
    fun receiptEntryMissingKeys_usesDefaults() {
        val json = """{ "receipts": [ { "path": "receipts/a.jpg" }, {} ] }"""
        val receipts = backupJson.decodeFromString<PennyWiseBackup>(json).receipts
        assertEquals(2, receipts.size)
        assertEquals("", receipts[0].dataBase64)
        assertEquals("", receipts[1].path)
    }

    /**
     * #914 regression. Backups written before savings goals have no `goals` /
     * `goal_contributions` keys (nor the stat counters): they must decode with
     * empty lists and zero counts, not crash.
     */
    @Test
    fun oldBackupMissingGoals_defaultsToEmptyLists() {
        val json = """
        {
          "_format": "PennyWise Backup v1.3",
          "metadata": { "statistics": { "total_transactions": 1, "total_recurring_transactions": 0 } },
          "database": {
            "transactions": [
              { "id": 3, "amount": "250.00", "merchantName": "Shop", "category": "Others",
                "transactionType": "EXPENSE", "dateTime": "2026-09-01T10:00:00", "transactionHash": "h3" }
            ],
            "recurring_transactions": []
          }
        }
        """.trimIndent()

        val backup = backupJson.decodeFromString<PennyWiseBackup>(json)

        assertTrue(backup.database.goals.isEmpty())
        assertTrue(backup.database.goalContributions.isEmpty())
        assertEquals(0, backup.metadata.statistics.totalGoals)
        assertEquals(0, backup.metadata.statistics.totalGoalContributions)
        assertEquals(1, backup.database.transactions.size)
    }

    /** #914. Goals and contributions keep every field, and a row missing keys falls back to defaults. */
    @Test
    fun goals_roundTripAndTolerateMissingFields() {
        val goal = GoalEntity(
            id = 4, uid = "g-uid", name = "Insurance", targetAmount = BigDecimal("24000.00"), currency = "INR",
            dueDate = LocalDate.of(2027, 3, 31), color = "#2E7D32", alreadySaved = BigDecimal("5000"),
            isArchived = true, createdAt = LocalDateTime.of(2026, 4, 1, 9, 30), updatedAt = LocalDateTime.of(2026, 5, 1, 9, 30)
        )
        val contribution = GoalContributionEntity(
            id = 8, uid = "c-uid", goalId = 4, amount = BigDecimal("-41.50"), date = LocalDate.of(2026, 6, 2),
            note = "Took some out", originalAmount = BigDecimal("-0.50"), originalCurrency = "USD", transactionId = 3,
            createdAt = LocalDateTime.of(2026, 6, 2, 8, 0), updatedAt = LocalDateTime.of(2026, 6, 2, 8, 0)
        )
        val backup = PennyWiseBackup(
            metadata = BackupMetadata(statistics = BackupStatistics(totalGoals = 1, totalGoalContributions = 1)),
            database = DatabaseSnapshot(goals = listOf(goal), goalContributions = listOf(contribution))
        )

        val json = backupJson.encodeToString(backup)
        assertTrue(json.contains("\"goals\""))
        assertTrue(json.contains("\"goal_contributions\""))
        assertTrue(json.contains("\"-41.50\"")) // BigDecimal stays a plain string
        val restored = backupJson.decodeFromString<PennyWiseBackup>(json)
        assertEquals(listOf(goal), restored.database.goals)
        assertEquals(listOf(contribution), restored.database.goalContributions)
        assertEquals(1, restored.metadata.statistics.totalGoals)
        assertEquals(1, restored.metadata.statistics.totalGoalContributions)

        val minimal = backupJson.decodeFromString<PennyWiseBackup>(
            """{ "database": { "goals": [ { "name": "Trip" } ], "goal_contributions": [ { "goalId": 1, "amount": "10" } ] } }"""
        ).database
        with(minimal.goals.single()) {
            assertEquals("INR", currency)
            assertEquals(0, BigDecimal.ZERO.compareTo(alreadySaved))
            assertFalse(isArchived)
            assertTrue(uid.isNotBlank())
        }
        with(minimal.goalContributions.single()) {
            assertNull(transactionId)
            assertNull(originalAmount)
            assertTrue(uid.isNotBlank())
        }
    }

    /** #346. A split bill round-trips: its shares, the bill's lent total and your UPI ID. */
    @Test
    fun splitBill_roundTrips() {
        val bill = TransactionEntity(
            id = 3, amount = BigDecimal("1000.00"), merchantName = "Dinner", category = "Food",
            transactionType = TransactionType.EXPENSE, dateTime = LocalDateTime.of(2026, 10, 1, 20, 0),
            transactionHash = "h3", lentSharesTotal = BigDecimal("666.66")
        )
        val loan = LoanEntity(
            id = 5, personName = "Alex", direction = LoanDirection.LENT,
            originalAmount = BigDecimal("333.33"), remainingAmount = BigDecimal("333.33"),
            createdAt = LocalDateTime.of(2026, 10, 1, 20, 1), updatedAt = LocalDateTime.of(2026, 10, 1, 20, 1)
        )
        val share = LoanShareEntity(id = 7, transactionId = 3, loanId = 5, amount = BigDecimal("333.33"), createdAt = LocalDateTime.of(2026, 10, 1, 20, 1))
        val backup = PennyWiseBackup(
            metadata = BackupMetadata(statistics = BackupStatistics(totalLoanShares = 1)),
            database = DatabaseSnapshot(transactions = listOf(bill), loans = listOf(loan), loanShares = listOf(share)),
            preferences = PreferencesSnapshot(app = AppPreferences(upiId = "you@okbank"))
        )

        val json = backupJson.encodeToString(backup)
        assertTrue(json.contains("\"loan_shares\""))
        assertTrue(json.contains("\"lentSharesTotal\":\"666.66\""))
        val restored = backupJson.decodeFromString<PennyWiseBackup>(json)
        assertEquals(listOf(bill), restored.database.transactions)
        assertEquals(listOf(loan), restored.database.loans)
        assertEquals(listOf(share), restored.database.loanShares)
        assertEquals(1, restored.metadata.statistics.totalLoanShares)
        assertEquals("you@okbank", restored.preferences.app.upiId)
    }

    /** #346. A backup from before split bills still restores: no shares, no lent total, no UPI ID. */
    @Test
    fun oldBackupMissingSplitBills_defaultsApply() {
        val json = """
        {
          "_format": "PennyWise Backup v1.3",
          "database": {
            "transactions": [
              { "id": 3, "amount": "250.00", "merchantName": "Shop", "category": "Others",
                "transactionType": "EXPENSE", "dateTime": "2026-09-01T10:00:00", "transactionHash": "h3",
                "loanId": 5, "loanContribution": "100" }
            ]
          },
          "preferences": { "app": { "has_shown_scan_tutorial": true } }
        }
        """.trimIndent()

        val backup = backupJson.decodeFromString<PennyWiseBackup>(json)

        assertTrue(backup.database.loanShares.isEmpty())
        assertEquals(0, backup.metadata.statistics.totalLoanShares)
        assertNull(backup.database.transactions.single().lentSharesTotal)
        assertNull(backup.preferences.app.upiId)

        // A share missing keys falls back to defaults.
        val minimal = backupJson.decodeFromString<PennyWiseBackup>("""{ "database": { "loan_shares": [ { "loanId": 1 } ] } }""")
        with(minimal.database.loanShares.single()) {
            assertEquals(0L, transactionId)
            assertEquals(0, BigDecimal.ZERO.compareTo(amount))
        }
    }

    @Test
    fun oldBackupWithoutTrips_restoresOrdinaryGroupsAndNoExclusions() {
        val json = """
        { "database": { "transaction_groups": [ { "id": 1, "name": "Synthetic group" } ] } }
        """.trimIndent()

        val backup = backupJson.decodeFromString<PennyWiseBackup>(json)

        val group = backup.database.transactionGroups.single()
        assertNull(group.tripStart)
        assertNull(group.tripEnd)
        assertTrue(backup.database.tripExclusions.isEmpty())
    }

    @Test
    fun tripWindowAndExclusionsRoundTrip() {
        val group = TransactionGroupEntity(
            id = 2, name = "Synthetic trip",
            tripStart = LocalDateTime.of(2026, 12, 1, 0, 0), tripEnd = null
        )
        val exclusion = TripExclusionEntity(groupId = 2, transactionHash = "synthetic-hash")
        val backup = PennyWiseBackup(
            metadata = BackupMetadata(statistics = BackupStatistics(totalTripExclusions = 1)),
            database = DatabaseSnapshot(transactionGroups = listOf(group), tripExclusions = listOf(exclusion))
        )

        val restored = backupJson.decodeFromString<PennyWiseBackup>(backupJson.encodeToString(backup))

        assertEquals(group.tripStart, restored.database.transactionGroups.single().tripStart)
        assertNull(restored.database.transactionGroups.single().tripEnd)
        assertEquals(listOf(exclusion), restored.database.tripExclusions)
        assertEquals(1, restored.metadata.statistics.totalTripExclusions)
    }

    /** #1395: a backup written before account reordering restores with no order. */
    @Test
    fun oldBackupWithoutAccountOrder_restoresNoOrder() {
        val json = """
        {
          "_format": "PennyWise Backup v1.3",
          "preferences": {
            "app": { "has_shown_scan_tutorial": true, "ignored_accounts": ["Zqt Bank_1111"] }
          }
        }
        """.trimIndent()

        val app = backupJson.decodeFromString<PennyWiseBackup>(json).preferences.app

        assertTrue(app.accountOrder.isEmpty())
        assertEquals(listOf("Zqt Bank_1111"), app.ignoredAccounts)
    }

    @Test
    fun accountOrderSurvivesBackupRoundtrip() {
        val order = listOf("Qrx Bank_3333", "Zqt Bank_1111", "Zqt Bank_2222")
        val backup = PennyWiseBackup(preferences = PreferencesSnapshot(app = AppPreferences(accountOrder = order)))

        val json = backupJson.encodeToString(backup)
        val restored = backupJson.decodeFromString<PennyWiseBackup>(json)

        assertTrue(json.contains("\"account_order\""))
        assertEquals(order, restored.preferences.app.accountOrder)
    }
}
