package com.pennywiseai.shared.data.backup

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.pennywiseai.shared.SharedRuleItem
import com.pennywiseai.shared.data.local.SharedDatabase
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedExchangeRateEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantMappingEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.domain.money.InvalidSplitException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Restore on a real Room database (iOS only: the Android target has no shared database). Synthetic values. */
class SharedBackupRestoreTest {
    private val db = Room.inMemoryDatabaseBuilder<SharedDatabase>()
        .setDriver(BundledSQLiteDriver())
        .setQueryCoroutineContext(Dispatchers.Default)
        .build()
    private val dao = db.backupDao()

    @Test
    fun transactionCalendarEvidenceSurvivesRestoreAndExport() = runTest {
        val source = snapshot(
            listOf(
                tx("Fixture clock", "fixture-clock").copy(ruleLocalTimestamp = "2026-06-15T00:30"),
                tx("Fixture date", "fixture-date").copy(ruleLocalTimestamp = "2026-06-15"),
                tx("Fixture legacy", "fixture-legacy")
            )
        )
        dao.replace(source.toTables(june1))
        val read = dao.read().toSnapshot().transactions.associateBy { it.transactionHash }
        for (transaction in source.transactions) {
            val restored = assertNotNull(read[transaction.transactionHash])
            assertEquals(transaction.ruleLocalTimestamp, restored.ruleLocalTimestamp)
            assertEquals(transaction.occurredAtEpochMillis, restored.occurredAtEpochMillis)
        }
        val invalid = snapshot(listOf(tx("Fixture invalid", "fixture-invalid").copy(ruleLocalTimestamp = "2026-06-15T24:00")))
        assertFailsWith<IllegalArgumentException> { invalid.toTables(june1) }
    }

    @AfterTest
    fun close() = db.close()

    private val june1 = 1_780_272_000_000L
    private val july1 = 1_782_864_000_000L

    private fun snapshot(transactions: List<SharedBackupTransaction> = listOf(tx("Test Cafe", "hash-1"), tx("Test Shop", "hash-2"))) =
        SharedBackupSnapshot(
            categories = listOf(SharedBackupCategory("Food", "#336699", isIncome = false, isSystem = true, displayOrder = 1)),
            accounts = listOf(
                SharedBackupAccount("Test Bank", "0001", 125_005, "JOD", "SAVINGS", isCreditCard = false, updatedAtEpochMillis = june1)
            ),
            budgets = listOf(
                SharedBackupBudget(
                    name = "June",
                    limitMinor = 300_000,
                    periodType = "monthly",
                    groupType = "LIMIT",
                    currency = "JOD",
                    isActive = true,
                    startEpochMillis = june1,
                    endEpochMillis = july1,
                    categoryLimits = listOf(SharedBackupBudgetCategory("Food", 100_000))
                )
            ),
            transactions = transactions
        )

    private fun tx(merchant: String, hash: String?) = SharedBackupTransaction(
        merchantName = merchant,
        category = "Food",
        amountMinor = 10_005,
        currency = "JOD",
        transactionType = "EXPENSE",
        occurredAtEpochMillis = june1 + 1_000,
        note = null,
        bankName = "Test Bank",
        accountLast4 = "0001",
        transactionHash = hash,
        reference = null,
        balanceAfterMinor = 115_000
    )

    @Test
    fun aRestoreWritesEveryRowAsItIsWithItsBudgetDates() = runTest {
        dao.replace(snapshot().toTables(nowEpochMillis = july1))

        val read = dao.read().toSnapshot()
        assertEquals(snapshot().categories, read.categories)
        assertEquals(snapshot().accounts, read.accounts)
        // The budget keeps its own month and its category limit, linked to the new budget id.
        assertEquals(snapshot().budgets, read.budgets)
        assertEquals(snapshot().transactions.toSet(), read.transactions.toSet())
        // Rows go in directly: the account balance is the backup's, not moved by its transactions.
        assertEquals(125_005L, read.accounts.single().balanceMinor)
    }

    @Test
    fun replaceDoesNotReuseLiveOrDeletedTransactionIds() = runTest {
        val original = dao.replace(snapshot().toTables(july1))
        val transactions = db.transactionDao()
        transactions.softDelete(original.last(), updatedAtEpochMillis = july1)
        assertTrue(assertNotNull(transactions.getById(original.last())).isDeleted)

        // Restore one still-live source and one tombstoned source, both with the same SMS hashes.
        val restored = dao.replace(snapshot().toTables(july1 + 1))

        assertTrue(restored.first() > original.last())
        assertTrue(restored.last() > restored.first())
        for (id in original) assertNull(transactions.getById(id))
        assertEquals(restored.first(), transactions.getByHash("hash-1")?.id)
        assertEquals(restored.last(), transactions.getByHash("hash-2")?.id)
    }

    @Test
    fun budgetBucketRestoreAndMergeKeepTypedAndSameNameOrdinaryRowsDistinct() = runTest {
        val archive = snapshot().let { source ->
            source.copy(budgets = source.budgets.map {
                it.copy(categoryLimits = listOf(
                    SharedBackupBudgetCategory("Investments", 11_005),
                    SharedBackupBudgetCategory("Investments", 20_010, "INVESTMENT")
                ))
            })
        }
        dao.replace(archive.copy(budgets = emptyList()).toTables(july1))
        assertEquals(1, dao.mergeAndroid(archive.toTables(july1)).budgets)
        assertEquals(0, dao.mergeAndroid(archive.toTables(july1)).budgets)
        val exported = dao.read().toSnapshot()
        assertEquals(archive.budgets, exported.budgets)
        dao.replace(exported.toTables(july1))
        assertEquals(archive.budgets, dao.read().toSnapshot().budgets)

        val invalid = archive.copy(budgets = archive.budgets.map {
            it.copy(categoryLimits = listOf(SharedBackupBudgetCategory("Fixture unsupported", 5, "INCOME")))
        })
        assertFailsWith<IllegalArgumentException> { dao.replace(invalid.toTables(july1)) }
        assertEquals(archive.budgets, dao.read().toSnapshot().budgets)
    }

    @Test
    fun nativeManualRatesRoundTripExactlyAndAnAbsentSectionProtectsLocalOverrides() = runTest {
        val rates = db.exchangeRateDao()
        val original = SharedBackupManualExchangeRate("USD", "JOD", 709_125, june1 + 125)
        val updated = SharedBackupManualExchangeRate("EUR", "JOD", 766_321, june1 + 1)
        val market = SharedExchangeRateEntity(
            fromCurrency = "GBP", toCurrency = "JOD", rateMicros = 899_845, provider = "Fixture Market",
            updatedAtEpochMillis = june1, expiresAtEpochMillis = july1
        )
        rates.upsert(original.toEntity())
        val marketId = rates.upsert(market)
        val legacy = SharedBackupSnapshot(categories = emptyList(), accounts = emptyList(), budgets = emptyList(), transactions = emptyList())
        val archived = dao.read().toSnapshot()
        assertEquals(listOf(original), archived.extras?.manualExchangeRates)

        dao.replace(legacy.toTables(july1))
        assertEquals(original, rates.getRate("USD", "JOD")?.toManualBackup())
        dao.replace(legacy.copy(extras = SharedBackupExtras(manualExchangeRates = listOf(updated))).toTables(july1))
        assertNull(rates.getRate("USD", "JOD"))
        assertEquals(updated, rates.getRate("EUR", "JOD")?.toManualBackup())
        assertEquals(market.copy(id = marketId), rates.getRate("GBP", "JOD"))

        dao.replace(archived.toTables(july1))
        assertEquals(listOf(original), dao.read().toSnapshot().extras?.manualExchangeRates)
        assertFailsWith<IllegalArgumentException> {
            dao.replace(legacy.copy(extras = SharedBackupExtras(manualExchangeRates = listOf(updated.copy(rateMicros = 0)))).toTables(july1))
        }
        assertEquals(original, rates.getRate("USD", "JOD")?.toManualBackup())
        dao.replace(legacy.copy(extras = SharedBackupExtras(manualExchangeRates = emptyList())).toTables(july1))
        assertNull(rates.getRate("USD", "JOD"))
        assertEquals(market.copy(id = marketId), rates.getRate("GBP", "JOD"))
    }

    @Test
    fun androidManualRateMergePreservesEveryExistingDirectedPairAndIsIdempotent() = runTest {
        val rates = db.exchangeRateDao()
        val existing = SharedBackupManualExchangeRate("USD", "JOD", 709_125, june1)
        rates.upsert(existing.toEntity())
        rates.upsert(SharedExchangeRateEntity(
            fromCurrency = "GBP", toCurrency = "JOD", rateMicros = 701_512, provider = "Fixture Market",
            updatedAtEpochMillis = june1, expiresAtEpochMillis = july1
        ))
        val reverse = SharedBackupManualExchangeRate("JOD", "USD", 1_410_197, june1 + 101, july1 + 25)
        val archived = SharedBackupSnapshot(
            categories = emptyList(), accounts = emptyList(), budgets = emptyList(), transactions = emptyList(),
            extras = SharedBackupExtras(manualExchangeRates = listOf(
                existing.copy(rateMicros = 709_999),
                SharedBackupManualExchangeRate("GBP", "JOD", 899_811, june1 + 101),
                reverse
            ))
        )
        val result = dao.mergeAndroid(archived.toTables(july1))
        assertEquals(1, result.manualExchangeRates)
        assertEquals(2, result.existingRows)
        assertEquals(existing, rates.getRate("USD", "JOD")?.toManualBackup())
        assertEquals(701_512L, rates.getRate("GBP", "JOD")?.rateMicros)
        assertEquals(false, rates.getRate("GBP", "JOD")?.isCustomRate)
        assertEquals(reverse, rates.getRate("JOD", "USD")?.toManualBackup())
        val repeated = dao.mergeAndroid(archived.toTables(july1))
        assertEquals(0, repeated.manualExchangeRates)
        assertEquals(3, repeated.existingRows)
    }

    @Test
    fun androidRuleMergeKeepsLocalRuleIdentityAuditAndExistingOrImportedClassifications() = runTest {
        val local = ruleForAndroidMerge("fixture-local-rule", "Fixture Rule Owned Here")
        val ownedName = ruleForAndroidMerge("fixture-local-name", "Fixture Name With Spaces")
        val preservedTransaction = tx("Test Store Already Classified", "fixture-kept-transaction").copy(category = "Others")
        val source = snapshot(listOf(preservedTransaction)).copy(accounts = emptyList(), budgets = emptyList())
        val id = dao.replace(source.toTables(june1)).single()
        db.ruleDao().upsert(local)
        db.ruleDao().upsert(ownedName)
        val historical = SharedRuleItem(local.id, local.name, local.conditionsJson, local.actionsJson, local.isActive, local.priority)
        assertEquals(1, db.ledgerDao().applyHistoricalCategoryRule(historical, listOf(id), june1))
        val localRow = assertNotNull(db.transactionDao().getById(id))
        val existingAudit = db.ruleDao().applicationsForReview(local.id)
        assertEquals(1, existingAudit.size)

        val collision = local.copy(name = "Fixture Android Variant", priority = -8)
        val sibling = ownedName.copy(id = "fixture-android-name", name = "  Fixture name with spaces ")
        val supported = ruleForAndroidMerge("fixture-compatible-rule", "Fixture From Android").copy(isActive = false, priority = -4)
        val active = ruleForAndroidMerge("fixture-compatible-active", "Fixture Active From Android")
            .copy(actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Fixture Category"}]""")
        val unsupported = ruleForAndroidMerge("fixture-unsupported-rule", "Fixture Unsupported")
            .copy(conditionsJson = """[{"field":"SMS_TEXT","operator":"NOT_EQUALS","value":"fixture"}]""")
        val incoming = source.copy(
            categories = emptyList(),
            transactions = listOf(tx("Test Store Already Classified", "fixture-android-transaction").copy(category = "Others")),
            extras = SharedBackupExtras(rules = listOf(collision, sibling, supported, active, unsupported))
        )
        val results = dao.mergeAndroid(incoming.toTables(july1))
        assertEquals(2, results.rules)
        assertEquals(2, results.existingRows)
        assertEquals(1, results.skippedRows)
        assertEquals(1, results.transactions)
        val stored = db.ruleDao().listForReview().associateBy { it.id }
        assertEquals(mapOf(local.id to local, ownedName.id to ownedName, supported.id to supported, active.id to active), stored)
        assertEquals(localRow, db.transactionDao().getById(id))
        assertEquals(existingAudit, db.ruleDao().applicationsForReview(local.id))
        val imported = assertNotNull(db.transactionDao().getByHash("fixture-android-transaction"))
        assertEquals("Others", imported.category)
        assertTrue(db.ruleApplicationDao().getByTransaction(imported.id).isEmpty())

        val repeat = dao.mergeAndroid(incoming.toTables(july1))
        assertEquals(0, repeat.rules)
        assertEquals(0, repeat.transactions)
        assertEquals(stored, db.ruleDao().listForReview().associateBy { it.id })
    }

    private fun ruleForAndroidMerge(id: String, name: String) = SharedRuleEntity(
        id = id, name = name, priority = 40,
        conditionsJson = """[{"field":"MERCHANT","operator":"STARTS_WITH","value":"Test Store"}]""",
        actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Food"}]""",
        isActive = true, isSystemTemplate = false, createdAtEpochMillis = june1, updatedAtEpochMillis = june1 + 100
    )

    @Test
    fun nativeCardStatementPaymentRestoreRemapsBothLedgerRowsAndTheCard() = runTest {
        val archive = cardStatementArchive()
        val firstIds = dao.replace(archive.toTables(july1))
        val first = dao.read().toSnapshot()
        val secondIds = dao.replace(first.toTables(july1))
        val restored = dao.read().toSnapshot()
        val payment = assertNotNull(restored.extras?.cardStatementPayments).single()
        assertTrue(firstIds.toSet().intersect(secondIds.toSet()).isEmpty())
        assertEquals("test-card-debit", restored.transactions[payment.sourceTransactionIndex].transactionHash)
        assertEquals("test-card-receipt", restored.transactions[assertNotNull(payment.counterpartTransactionIndex)].transactionHash)
        assertEquals("Test Card Bank", payment.cardBankName)
        assertEquals("9001", payment.cardLast4)
        assertEquals(10_005L, payment.amountMinor)
        assertEquals(first, restored)

        val older = archive.copy(extras = assertNotNull(archive.extras).copy(cardStatementPayments = null))
        dao.replace(older.toTables(july1))
        val legacy = dao.read().toSnapshot()
        assertNull(legacy.extras?.cardStatementPayments)
        assertEquals(first.transactions, legacy.transactions)
    }

    @Test
    fun invalidCardStatementLinkRefusesNativeRestoreBeforeReplacingTheLedger() = runTest {
        val archive = cardStatementArchive()
        dao.replace(archive.toTables(july1))
        val before = dao.read()
        val extras = assertNotNull(archive.extras)
        val payment = assertNotNull(extras.cardStatementPayments).single()
        val wrong = archive.copy(extras = extras.copy(cardStatementPayments = listOf(
            payment.copy(counterpartTransactionIndex = payment.sourceTransactionIndex)
        )))
        assertFailsWith<IllegalArgumentException> { dao.replace(wrong.toTables(july1)) }
        assertEquals(before, dao.read())
    }

    @Test
    fun androidMergeKeepsPayerAndReceiptReservedForAnExistingCardStatementPayment() = runTest {
        val archive = cardStatementArchive()
        dao.replace(archive.toTables(july1))
        val original = dao.read().toSnapshot().extras?.cardStatementPayments
        val goal = SharedBackupGoal(
            uid = "test-goal", name = "Test Goal", targetMinor = 20_000, currency = "JOD",
            alreadySavedMinor = 0, dueEpochMillis = null, isArchived = false, createdAtEpochMillis = june1,
            contributions = listOf(SharedBackupGoalContribution(
                uid = "same-debit-contribution", amountMinor = 1_000, occurredAtEpochMillis = june1, note = null,
                sourceTransactionIndex = 0
            ))
        )
        val loan = androidBillLoan().copy(payments = listOf(
            SharedBackupLoanPayment("same-receipt-repayment", 1_000, july1, null, sourceTransactionIndex = 1)
        ))
        val incoming = archive.copy(
            goals = listOf(goal),
            loans = listOf(loan),
            extras = SharedBackupExtras(billShares = listOf(androidBillShare()))
        )
        val result = dao.mergeAndroid(incoming.toTables(july1))
        assertEquals(2, result.unlinkedMovements)
        assertEquals(1, result.skippedRows)
        assertEquals(0, result.billShares)
        val after = dao.read()
        assertNotNull(original)
        assertEquals(original, after.toSnapshot().extras?.cardStatementPayments)
        assertNull(assertNotNull(after.goals).single().second.single().transactionId)
        assertNull(assertNotNull(after.loans).single().second.single().transactionId)
    }

    @Test
    fun restoringTheSameBackupTwiceLeavesOneCopy() = runTest {
        dao.replace(snapshot().toTables(nowEpochMillis = july1))
        dao.replace(snapshot().toTables(nowEpochMillis = july1 + 1))

        val read = dao.read()
        assertEquals(listOf(1, 1, 1, 2), listOf(read.categories.size, read.accounts.size, read.budgets.size, read.transactions.size))
        assertEquals(1, read.budgets.single().second.size)
    }

    @Test
    fun chosenAndroidProfileMergesIdempotentlyAndReceiptsKeepTheSameLocalTarget() = runTest {
        val source = checkNotNull(SharedAndroidBackupReader.inspect(ANDROID_MULTI_PROFILE_BACKUP).source)
        val chosen = source.preview(42, includeShared = false, timeZoneId = "UTC")
        val snapshot = checkNotNull(chosen.snapshot)
        val positions = chosen.receipts.map { it.transactionIndex }
        val first = dao.mergeAndroid(snapshot.toTables(july1), positions)
        val second = dao.mergeAndroid(snapshot.toTables(july1), positions)

        assertEquals(4, first.transactions)
        assertEquals(0, second.transactions)
        assertEquals(0, second.goals)
        assertEquals(first.receiptTransactions, second.receiptTransactions)
        val target = first.receiptTransactions.single()
        assertEquals("work-purchase", dao.read().transactions.single { it.id == target.transactionId }.transactionHash)
        val read = dao.read().toSnapshot()
        assertEquals(setOf("work-purchase", "work-transfer-from", "work-transfer-to", "work-cross-transfer"), read.transactions.map { it.transactionHash }.toSet())
        assertEquals(listOf("work-deposit"), read.goals?.single()?.contributions?.map { it.uid })
    }

    @Test
    fun androidBillSharesLinkToLiveRowsWithoutAddingToPrincipalOrAttributingPooledRepayments() = runTest {
        val bill = tx("Test Dinner", "android-bill")
        val repayment = tx("Test Repayment", "android-repayment").copy(transactionType = "INCOME", amountMinor = 2_000)
        val localBillId = dao.replace(snapshot(listOf(bill.copy(note = "Test local note"))).toTables(july1)).single()
        val incoming = snapshot(listOf(bill, repayment)).copy(
            loans = listOf(androidBillLoan().copy(payments = listOf(
                SharedBackupLoanPayment("source-payment", 1_000, july1, null, sourceTransactionIndex = 1),
                SharedBackupLoanPayment("existing-paid-total", 2_000, july1, null)
            ))),
            extras = SharedBackupExtras(billShares = listOf(androidBillShare()))
        )

        val first = dao.mergeAndroid(incoming.toTables(july1))
        assertEquals(1, first.loans)
        assertEquals(1, first.billShares)
        assertEquals(0, first.skippedRows)
        val shares = db.billShareDao().forTransaction(localBillId)
        assertEquals(listOf("android-bill-share"), shares.map { it.uid })
        assertEquals(listOf(2_000L), shares.map { it.amountMinor })
        val stored = dao.read()
        val (loan, payments) = assertNotNull(stored.loans).single()
        assertEquals(8_000L, loan.amountMinor)
        assertEquals(loan.id, shares.single().loanId)
        assertEquals("Test local note", stored.transactions.single { it.id == localBillId }.note)
        val repaymentId = stored.transactions.single { it.transactionHash == "android-repayment" }.id
        assertEquals(repaymentId, payments.single { it.uid == "source-payment" }.transactionId)
        assertNull(payments.single { it.uid == "existing-paid-total" }.transactionId)
        assertEquals(0L, assertNotNull(db.transactionDao().getWithSplitsById(repaymentId)).billRepaymentMinor)

        val retry = dao.mergeAndroid(incoming.toTables(july1))
        assertEquals(0, retry.loans)
        assertEquals(0, retry.billShares)
        assertEquals(0, retry.skippedRows)
        assertEquals(stored, dao.read())
    }

    @Test
    fun repaymentOfAnImportedBillOnlyLoanIsExcludedFromIncome() = runTest {
        val bill = tx("Sample Dinner", "sample-pure-bill")
        val payment = tx("Sample Repayment", "sample-pure-repayment").copy(transactionType = "INCOME", amountMinor = 1_500)
        val share = androidBillShare()
        val loan = androidBillLoan().copy(amountMinor = share.amountMinor, payments = listOf(
            SharedBackupLoanPayment("sample-pure-payment", 1_000, july1, null, sourceTransactionIndex = 1)
        ))
        val incoming = snapshot(listOf(bill, payment)).copy(
            loans = listOf(loan), extras = SharedBackupExtras(billShares = listOf(share))
        )
        assertEquals(1, dao.mergeAndroid(incoming.toTables(july1)).billShares)
        val storedPayment = dao.read().transactions.single { it.transactionHash == "sample-pure-repayment" }
        assertEquals(1_000L, assertNotNull(db.transactionDao().getWithSplitsById(storedPayment.id)).billRepaymentMinor)
    }

    @Test
    fun androidBillSharesSkipEditedTombstonedAndAlreadyAllocatedExpenses() = runTest {
        val edited = tx("Test Changed Bill", "changed-bill")
        val removed = tx("Test Deleted Bill", "removed-bill")
        val reserved = tx("Test Reserved Bill", "reserved-bill")
        val initial = snapshot(listOf(edited.copy(amountMinor = 9_000), removed, reserved)).copy(
            goals = listOf(SharedBackupGoal(
                uid = "test-goal", name = "Test Goal", targetMinor = 20_000, currency = "JOD",
                alreadySavedMinor = 0, dueEpochMillis = null, isArchived = false, createdAtEpochMillis = june1,
                contributions = listOf(SharedBackupGoalContribution(
                    uid = "reserved-funds", amountMinor = 9_000, occurredAtEpochMillis = june1, note = null,
                    sourceTransactionIndex = 2
                ))
            ))
        )
        val ids = dao.replace(initial.toTables(july1))
        db.ledgerDao().softDelete(ids[1], july1)
        val incoming = snapshot(listOf(edited, removed, reserved)).copy(
            loans = listOf(androidBillLoan()),
            extras = SharedBackupExtras(billShares = (0..2).map { position ->
                androidBillShare().copy(uid = "candidate-share-$position", sourceTransactionIndex = position)
            })
        )

        val result = dao.mergeAndroid(incoming.toTables(july1))
        assertEquals(1, result.loans)
        assertEquals(0, result.transactions)
        assertEquals(0, result.billShares)
        assertEquals(3, result.skippedRows)
        for (id in ids) assertTrue(db.billShareDao().forTransaction(id).isEmpty())
        assertEquals(9_000L, assertNotNull(db.transactionDao().getById(ids[0])).amountMinor)
        assertTrue(assertNotNull(db.transactionDao().getById(ids[1])).isDeleted)
        assertEquals(ids[2], dao.read().goals?.single()?.second?.single()?.transactionId)
    }

    @Test
    fun androidBillSharesLeavePreviouslyImportedOrLocallyEditedLoansAlone() = runTest {
        val bill = tx("Test Dinner", "android-bill")
        val localLoan = androidBillLoan().copy(amountMinor = 13_000, note = "Test local change")
        dao.replace(snapshot(listOf(bill)).copy(loans = listOf(localLoan)).toTables(july1))
        val before = dao.read()
        val incoming = snapshot(listOf(bill)).copy(
            loans = listOf(androidBillLoan()),
            extras = SharedBackupExtras(billShares = listOf(androidBillShare()))
        )
        val result = dao.mergeAndroid(incoming.toTables(july1))
        assertEquals(0, result.loans)
        assertEquals(0, result.billShares)
        assertEquals(1, result.skippedRows)
        assertEquals(before, dao.read())
    }

    @Test
    fun androidBillMergeSkipsTheWholeLoanWhenItsPaymentAlreadyBelongsToAnotherLoan() = runTest {
        val bill = tx("Test Dinner", "android-bill")
        val payment = SharedBackupLoanPayment("duplicate-payment", 1_000, july1, null)
        val localLoan = androidBillLoan().copy(uid = "test-local-loan", payments = listOf(payment))
        dao.replace(snapshot(listOf(bill)).copy(loans = listOf(localLoan)).toTables(july1))
        val before = dao.read()
        val incoming = snapshot(listOf(bill)).copy(
            loans = listOf(androidBillLoan().copy(payments = listOf(payment))),
            extras = SharedBackupExtras(billShares = listOf(androidBillShare()))
        )
        val result = dao.mergeAndroid(incoming.toTables(july1))
        assertEquals(0, result.loans)
        assertEquals(0, result.billShares)
        assertEquals(3, result.skippedRows)
        assertEquals(before, dao.read())
    }

    private fun androidBillLoan() = SharedBackupLoan(
        uid = "android:pooled-loan", personName = "Test Person", direction = "LENT", amountMinor = 8_000,
        currency = "JOD", note = null, occurredAtEpochMillis = june1, createdAtEpochMillis = june1, payments = emptyList()
    )

    private fun androidBillShare() = SharedBackupBillShare(
        uid = "android-bill-share", loanUid = "android:pooled-loan", amountMinor = 2_000L, currency = "JOD",
        occurredAtEpochMillis = june1, sourceTransactionIndex = 0
    )

    @Test
    fun androidReceiptPositionsResolveExistingRowsAndSkipTombstones() = runTest {
        val tables = snapshot().toTables(july1)
        val positions = listOf(0, 1, 2)
        val first = dao.mergeAndroid(tables, positions)
        assertEquals(listOf(0, 1), first.receiptTransactions.map { it.transactionIndex })
        val retry = dao.mergeAndroid(tables, positions)
        assertEquals(first.receiptTransactions, retry.receiptTransactions)
        db.transactionDao().softDelete(first.receiptTransactions[0].transactionId, july1 + 1)
        val afterDelete = dao.mergeAndroid(tables, positions)
        assertEquals(listOf(first.receiptTransactions[1]), afterDelete.receiptTransactions)
    }

    @Test
    fun merchantAliasesRoundTripWithoutChangingRawNamesAndLocalAliasesWinMerge() = runTest {
        val local = SharedMerchantAliasEntity("test cafe", "Test Cafe", "Local Name", june1)
        db.merchantAliasDao().upsert(local)
        // No alias section in a v12-style backup: the already saved name remains.
        dao.replace(snapshot().toTables(july1))
        val exported = dao.read().toSnapshot()
        assertEquals(listOf(local), exported.extras?.merchantAliases)
        assertEquals(setOf("Test Cafe", "Test Shop"), exported.transactions.map { it.merchantName }.toSet())

        val android = snapshot().copy(
            extras = SharedBackupExtras(merchantAliases = listOf(
                SharedMerchantAliasEntity("test cafe", " TEST CAFE ", "Android Name", july1),
                SharedMerchantAliasEntity("test shop", "Test Shop", "Imported Name", july1)
            ))
        )
        val merged = dao.mergeAndroid(android.toTables(july1))
        assertEquals(1, merged.merchantAliases)
        assertEquals(0, dao.mergeAndroid(android.toTables(july1)).merchantAliases)
        assertEquals(listOf("Local Name", "Imported Name"), db.merchantAliasDao().list().map { it.alias })

        dao.replace(exported.toTables(july1))
        assertEquals(listOf(local), db.merchantAliasDao().list())
        assertEquals(setOf("Test Cafe", "Test Shop"), dao.read().transactions.map { it.merchantName }.toSet())
    }

    @Test
    fun savedMerchantCategoriesSurviveNativeRestoreAndMergeWithoutOverwritingLocalLearning() = runTest {
        val local = SharedMerchantMappingEntity("Test Cafe", "Food", june1, june1)
        db.merchantMappingDao().upsert(local)
        dao.replace(snapshot().toTables(july1))
        val exported = dao.read().toSnapshot()
        assertEquals(listOf(local), exported.extras?.merchantMappings)

        val latest = SharedMerchantMappingEntity("Test Market", "Groceries", june1, july1)
        val older = SharedMerchantMappingEntity("TEST MARKET", "Food", june1, june1)
        val conflicting = SharedMerchantMappingEntity("TEST CAFE", "Entertainment", july1, july1)
        val incoming = snapshot().copy(extras = SharedBackupExtras(merchantMappings = listOf(older, conflicting, latest)))
        val first = dao.mergeAndroid(incoming.toTables(july1))
        assertEquals(1, first.merchantMappings)
        assertEquals(listOf(local, latest), db.merchantMappingDao().observeAll().first())
        assertEquals(0, dao.mergeAndroid(incoming.toTables(july1)).merchantMappings)
        assertEquals(exported.transactions, dao.read().toSnapshot().transactions)

        dao.replace(exported.toTables(july1))
        assertEquals(listOf(local), db.merchantMappingDao().observeAll().first())
        val cleared = exported.copy(extras = assertNotNull(exported.extras).copy(merchantMappings = emptyList()))
        dao.replace(cleared.toTables(july1))
        assertEquals(emptyList(), db.merchantMappingDao().observeAll().first())
    }

    @Test
    fun restoreReturnsNewTransactionIdsInBackupOrderForReceiptRemapping() = runTest {
        val rows = listOf(tx("Test Cafe", "hash-1"), tx("Test Shop", "hash-2"))
        val imported = snapshot(rows).toTables(nowEpochMillis = july1)
        val originalIds = dao.replace(imported)
        val restoredIds = dao.replace(imported)
        val byId = dao.read().transactions.associateBy { it.id }

        assertTrue(originalIds.intersect(restoredIds.toSet()).isEmpty())
        assertEquals(rows.map { it.transactionHash }, restoredIds.map { byId[it]?.transactionHash })
    }

    @Test
    fun aLastRowThatFailsToWriteLeavesTheDatabaseAsItWas() = runTest {
        dao.replace(snapshot().toTables(nowEpochMillis = july1))
        val before = dao.read().toSnapshot()

        // Valid JSON, but the last row repeats a hash, so its insert fails after every other row went in.
        val broken = snapshot(listOf(tx("Other Cafe", "hash-9"), tx("Other Shop", "hash-10"), tx("Other Shop", "hash-10")))
        val failure = assertFailsWith<Throwable> { dao.replace(broken.toTables(nowEpochMillis = july1 + 1)) }

        // The repeated hash is what failed, not something before the first write.
        assertTrue(failure.message.orEmpty().contains("shared_transactions.transaction_hash"), failure.message)
        assertEquals(before, dao.read().toSnapshot())
    }

    @Test
    fun aTypeThisBuildDoesNotKnowRefusesTheFileAndAKnownOneInAnyCaseIsKept() = runTest {
        val unknown = snapshot(listOf(tx("Test Cafe", "hash-1").copy(transactionType = "INCOM")))
        assertFailsWith<IllegalArgumentException> { unknown.toTables(nowEpochMillis = july1) }

        dao.replace(snapshot(listOf(tx("Test Cafe", "hash-1").copy(transactionType = "income"))).toTables(nowEpochMillis = july1))
        assertEquals(listOf("INCOME"), dao.read().transactions.map { it.transactionType })
    }

    @Test
    fun olderBackupsLeaveSubscriptionsAndCardsAlone() = runTest {
        db.subscriptionDao().upsert(
            SharedSubscriptionEntity(merchantName = "Test Stream", amountMinor = 4_990, currency = "JOD", createdAtEpochMillis = 0, updatedAtEpochMillis = 0)
        )
        db.cardDao().upsert(
            SharedCardEntity(cardLast4 = "0002", bankName = "Test Bank", currency = "JOD", createdAtEpochMillis = 0, updatedAtEpochMillis = 0)
        )

        dao.replace(snapshot().toTables(nowEpochMillis = july1))

        assertEquals(1, db.subscriptionDao().observeAll().first().size)
        assertEquals(1, db.cardDao().observeAll().first().size)
    }

    @Test
    fun subscriptionsRulesAndCardsRoundTripAndAnEmptyCollectionClearsIt() = runTest {
        val extras = SharedBackupExtras(
            subscriptions = listOf(
                SharedSubscriptionEntity(merchantName = "Test Stream", amountMinor = 4_990, currency = "JOD", createdAtEpochMillis = 0, updatedAtEpochMillis = 0)
            ),
            rules = listOf(
                SharedRuleEntity(
                    id = "synthetic-rule",
                    name = "Test Rule",
                    priority = 1,
                    conditionsJson = """{"type":"merchant_contains","value":"Test Shop"}""",
                    actionsJson = """{"category":"Food"}""",
                    isActive = true,
                    isSystemTemplate = false,
                    createdAtEpochMillis = june1,
                    updatedAtEpochMillis = july1
                )
            ),
            cards = listOf(SharedCardEntity(cardLast4 = "0002", bankName = "Test Bank", currency = "JOD", createdAtEpochMillis = 0, updatedAtEpochMillis = 0))
        )

        dao.replace(snapshot().copy(extras = extras).toTables(july1))
        val restored = dao.read().toSnapshot().extras
        assertEquals(extras.subscriptions, restored?.subscriptions)
        assertEquals(extras.rules, restored?.rules)
        assertEquals(extras.cards, restored?.cards)
        assertEquals(emptyList(), restored?.recurringTemplates)

        dao.replace(snapshot().copy(extras = SharedBackupExtras(subscriptions = emptyList())).toTables(july1))
        val cleared = dao.read().toSnapshot().extras
        assertEquals(emptyList(), cleared?.subscriptions)
        assertEquals(extras.rules, cleared?.rules)
        assertEquals(extras.cards, cleared?.cards)
    }

    @Test
    fun aMergeKeepsLocalRowsAndRollsBackIfADerivedBalanceCannotBeStored() = runTest {
        val original = snapshot().let { initial ->
            initial.copy(
                accounts = initial.accounts.map { it.copy(openingBalanceMinor = 0, balanceMinor = Long.MIN_VALUE) }
            )
        }
        dao.replace(original.toTables(july1))
        val before = dao.read().toSnapshot()
        val incoming = snapshot(transactions = listOf(tx("Duplicate", "hash-1"), tx("New", "new-hash")))
            .copy(categories = listOf(SharedBackupCategory("New Category", "#336699", false, false, 0)))

        assertFailsWith<IllegalStateException> { dao.mergeAndroid(incoming.toTables(july1)) }
        assertEquals(before, dao.read().toSnapshot())
    }

    @Test
    fun deletedRowsPreventReimportAndLocalAnnotationsArePreserved() = runTest {
        dao.replace(snapshot().toTables(july1))
        val removed = dao.read().transactions.single { it.transactionHash == "hash-1" }
        db.ledgerDao().softDelete(removed.id, july1)
        val incoming = snapshot(transactions = listOf(tx("Resurrected", "hash-1"), tx("Overwrite", "hash-2"), tx("Fresh", "hash-3")))

        val first = dao.mergeAndroid(incoming.toTables(july1))
        val second = dao.mergeAndroid(incoming.toTables(july1))

        assertEquals(1, first.transactions)
        assertEquals(0, second.transactions)
        assertEquals(setOf("Test Shop", "Fresh"), dao.read().transactions.map { it.merchantName }.toSet())
    }

    @Test
    fun anExportHoldsAnAccountsBalanceHistoryAndNoDeletedRows() = runTest {
        dao.replace(snapshot().toTables(nowEpochMillis = july1))
        val balances = db.accountBalanceDao()
        balances.insert(balances.getLatest("Test Bank", "0001")!!.copy(id = 0, timestampEpochMillis = july1, balanceMinor = 99_000))
        val transactions = db.transactionDao()
        val id = transactions.insert(
            SharedTransactionEntity(amountMinor = 1, merchantName = "Gone", category = "Food", transactionType = "EXPENSE", occurredAtEpochMillis = june1)
        )
        transactions.softDelete(id, updatedAtEpochMillis = july1)

        val read = dao.read().toSnapshot()
        assertEquals(listOf(125_005L, 99_000L), read.accounts.map { it.balanceMinor })
        assertEquals(setOf("Test Cafe", "Test Shop"), read.transactions.map { it.merchantName }.toSet())
    }

    @Test
    fun aRestorePreservesTheLatestBalanceWhenTwoCheckpointsShareATime() = runTest {
        dao.replace(snapshot().toTables(nowEpochMillis = july1))
        val balances = db.accountBalanceDao()
        val latest = balances.getLatest("Test Bank", "0001")!!
        balances.insert(latest.copy(id = 0, timestampEpochMillis = july1, balanceMinor = 98_000))
        balances.insert(latest.copy(id = 0, timestampEpochMillis = july1, balanceMinor = 99_000))

        val saved = dao.read().toSnapshot()
        assertEquals(listOf(125_005L, 98_000L, 99_000L), saved.accounts.map { it.balanceMinor })
        dao.replace(saved.toTables(july1))
        assertEquals(99_000L, balances.getLatest("Test Bank", "0001")?.balanceMinor)
    }

    @Test
    fun aDeletedSmsRowStaysDeletedAcrossARestore() = runTest {
        val transactions = db.transactionDao()
        val id = transactions.insert(
            SharedTransactionEntity(
                amountMinor = 2_000, merchantName = "Removed", category = "Food", transactionType = "EXPENSE",
                occurredAtEpochMillis = june1, transactionHash = "hash-removed"
            )
        )
        transactions.softDelete(id, updatedAtEpochMillis = july1)

        dao.replace(snapshot().toTables(nowEpochMillis = july1))

        // The marker survives, so the same SMS arriving again is still a duplicate, and it stays hidden.
        assertEquals(true, transactions.getByHash("hash-removed")?.isDeleted)
        assertEquals(setOf("Test Cafe", "Test Shop"), dao.read().transactions.map { it.merchantName }.toSet())
    }

    @Test
    fun aBackupThatHoldsADeletedRowBringsItBack() = runTest {
        val transactions = db.transactionDao()
        val id = transactions.insert(
            SharedTransactionEntity(
                amountMinor = 10_005, merchantName = "Test Cafe", category = "Food", transactionType = "EXPENSE",
                occurredAtEpochMillis = june1, transactionHash = "hash-1"
            )
        )
        transactions.softDelete(id, updatedAtEpochMillis = july1)

        dao.replace(snapshot().toTables(nowEpochMillis = july1))

        assertEquals(false, transactions.getByHash("hash-1")?.isDeleted)
        assertEquals(2, dao.read().transactions.size)
    }

    @Test
    fun aRefundAndAnExcludedRowKeepHowTheyCountAcrossARestore() = runTest {
        val refund = tx("Test Shop", "hash-3").copy(transactionType = "INCOME", isRefund = true)
        val excluded = tx("Test Cafe", "hash-4").copy(excludedFromAnalytics = true)
        // A file can't make an expense a refund.
        val notARefund = tx("Other Shop", "hash-5").copy(isRefund = true)

        dao.replace(snapshot(listOf(refund, excluded, notARefund)).toTables(nowEpochMillis = july1))

        val read = dao.read().toSnapshot().transactions.associateBy { it.transactionHash }
        assertEquals(true, read["hash-3"]?.isRefund)
        assertEquals(true, read["hash-4"]?.excludedFromAnalytics)
        assertEquals(false, read["hash-4"]?.isRefund)
        assertEquals(false, read["hash-5"]?.isRefund)
    }

    private val parts = listOf(SharedTransactionSplit("Food", 3_001), SharedTransactionSplit("Household", 7_004))

    @Test
    fun aSplitRoundTripsWithItsRowAndReplacesTheOldOnes() = runTest {
        // A split already on this phone, on a row the restore replaces.
        dao.replace(snapshot(listOf(tx("Old Market", "hash-old").copy(splits = parts))).toTables(nowEpochMillis = june1))

        val split = tx("Test Market", "hash-3").copy(splits = parts)
        dao.replace(snapshot(listOf(split, tx("Test Cafe", "hash-4"))).toTables(nowEpochMillis = july1))

        val read = dao.read().toSnapshot().transactions.associateBy { it.transactionHash }
        assertEquals(parts, read["hash-3"]?.splits)
        assertEquals(emptyList(), read["hash-4"]?.splits)
        // Only the restored row's two parts are left: the old row's went with it.
        assertEquals(2, db.transactionSplitDao().observeForTransaction(dao.read().transactions.single { it.transactionHash == "hash-3" }.id).first().size)
        val all = dao.read().transactions.sumOf { db.transactionSplitDao().observeForTransaction(it.id).first().size }
        assertEquals(2, all)
    }

    @Test
    fun aRestoredPartsCategoryIsTrimmedLikeASavedOne() = runTest {
        val padded = listOf(SharedTransactionSplit(" Food ", 3_001), SharedTransactionSplit("Household", 7_004))
        dao.replace(snapshot(listOf(tx("Test Market", "hash-3").copy(splits = padded))).toTables(nowEpochMillis = july1))

        assertEquals(parts, dao.read().toSnapshot().transactions.single().splits)
    }

    @Test
    fun aSplitThatDoesntAddUpRefusesTheWholeRestore() = runTest {
        dao.replace(snapshot().toTables(nowEpochMillis = july1))
        val before = dao.read().toSnapshot()

        val broken = tx("Test Market", "hash-3").copy(splits = listOf(SharedTransactionSplit("Food", 3_001), SharedTransactionSplit("Household", 7_003)))
        assertFailsWith<InvalidSplitException> { dao.replace(snapshot(listOf(tx("Other Cafe", "hash-9"), broken)).toTables(nowEpochMillis = july1 + 1)) }

        assertEquals(before, dao.read().toSnapshot())
    }
}
