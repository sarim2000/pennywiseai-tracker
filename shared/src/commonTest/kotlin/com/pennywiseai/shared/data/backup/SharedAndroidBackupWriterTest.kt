package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.local.entity.SharedMerchantMappingEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedAndroidBackupWriterTest {
    @Test
    fun typedBudgetWireLabelsRespectAndroidUniquenessAndRoundTripCurrencyAndType() {
        val budget = SharedBackupBudget(
            name = "Test Planning", limitMinor = 10_005, periodType = "monthly", groupType = "TARGET", currency = "JOD",
            isActive = false, startEpochMillis = 1_780_272_000_000, endEpochMillis = 1_782_864_000_000, repeatAnchor = 1,
            categoryLimits = listOf(
                SharedBackupBudgetCategory("Investments", 3_501),
                SharedBackupBudgetCategory("Investments (transaction type)", 2_500),
                SharedBackupBudgetCategory("Investments", 4_004, "INVESTMENT")
            )
        )
        val payload = snapshot(emptyList()).copy(budgets = listOf(budget))
        val result = SharedAndroidBackupWriter.encode(SharedBackupExport(payload, emptyList()), source, "UTC", midnight)
        val wire = database(result)
        val limits = wire.rows("budget_categories")
        assertEquals(listOf("Investments", "Investments (transaction type)", "Investments (transaction type) 2"), limits.map { it.string("categoryName") })
        assertEquals(listOf(null, null, "INVESTMENT"), limits.map { it.string("matchType") })
        assertEquals(listOf("3.501", "2.500", "4.004"), limits.map { it.string("budgetAmount") })
        assertEquals("Investments", limits.last().string("iosOriginalCategoryName"))
        assertEquals(1, result.adjustedBudgetBucketLabels)
        val portableBudget = wire.rows("budgets").single()
        assertEquals("TARGET", portableBudget.string("groupType"))
        assertEquals("2026-06-15T00:00:00", portableBudget.string("createdAt"))
        assertEquals("2026-06-15T00:00:00", portableBudget.string("updatedAt"))
        assertEquals("false", portableBudget.string("includeAllCategories"))

        val exported = assertNotNull(result.json)
        val recovered = SharedAndroidBackupReader.parse(exported, "UTC")
        assertEquals(listOf(budget), recovered.snapshot?.budgets)
        assertEquals(0, recovered.skippedRows)
        val renamedWire = exported.replace("Investments (transaction type) 2", "Test Alternate Typed Label")
        val other = SharedAndroidBackupReader.parse(renamedWire, "UTC")
        assertEquals("Test Alternate Typed Label", other.snapshot?.budgets?.single()?.categoryLimits?.last()?.categoryName)
        assertEquals("INVESTMENT", other.snapshot?.budgets?.single()?.categoryLimits?.last()?.matchType)
    }

    @Test
    fun incapableTypedBudgetExportReportsTheOmissionAndNeverLooksUnscoped() {
        val unknown = SharedBackupBudgetCategory("Test Future Type", 22_000, "TRANSFER")
        val budget = SharedBackupBudget(
            name = "Test Planning", limitMinor = 22_000, periodType = "custom", groupType = "LIMIT", currency = "JOD",
            isActive = true, startEpochMillis = 1_780_272_000_000, endEpochMillis = 1_782_864_000_000,
            categoryLimits = listOf(unknown)
        )
        val payload = snapshot(emptyList()).copy(budgets = listOf(budget))
        val result = SharedAndroidBackupWriter.encode(SharedBackupExport(payload, emptyList()), source, "UTC", midnight)
        assertNull(database(result)["budgets"])
        assertNull(database(result)["budget_categories"])
        assertEquals(1, result.omittedSections["unsupported transaction-type budget buckets"])
        assertEquals(1, result.omittedSections["budgets without supported buckets"])
    }

    @Test
    fun learnedMerchantCategoriesUseAndroidFieldsAndRoundTripWithTimestamps() {
        val mapping = SharedMerchantMappingEntity("Test Market", "Food", midnight, midnight + 90_125)
        val payload = snapshot(emptyList()).copy(extras = SharedBackupExtras(merchantMappings = listOf(mapping)))
        val result = SharedAndroidBackupWriter.encode(SharedBackupExport(payload, emptyList()), source, "Asia/Amman", midnight)
        val wire = database(result).rows("merchant_mappings").single()
        assertEquals("Test Market", wire.string("merchantName"))
        assertEquals("Food", wire.string("category"))
        assertEquals("2026-06-15T03:00:00", wire.string("createdAt"))
        assertEquals("2026-06-15T03:01:30.125", wire.string("updatedAt"))
        val restored = SharedAndroidBackupReader.parse(assertNotNull(result.json), "Asia/Amman")
        assertEquals(listOf(mapping), restored.snapshot?.extras?.merchantMappings)
        assertEquals(0, restored.skippedRows)
        assertTrue(restored.unsupportedSections.isEmpty())
    }

    @Test
    fun incomeSchedulesExportHiddenSoAndroidDoesNotPostMissedDeposits() {
        val income = SharedSubscriptionEntity(
            merchantName = "Test Income", amountMinor = 12_005, currency = "JOD", direction = "INCOME",
            nextPaymentEpochMillis = midnight - 86_400_000, billingCadence = "SEMI_ANNUAL",
            bankName = "Test Bank", accountLast4 = "1001", createdAtEpochMillis = 0, updatedAtEpochMillis = 0
        )
        val payload = snapshot(emptyList()).copy(extras = SharedBackupExtras(subscriptions = listOf(income)))
        val result = SharedAndroidBackupWriter.encode(SharedBackupExport(payload, emptyList()), source, "UTC", midnight)
        assertEquals(1, result.omittedSections["active state for scheduled income on Android"])
        val row = database(result).rows("subscriptions").single()
        assertEquals("HIDDEN", row.string("state"))
        assertEquals("INCOME", row.string("direction"))
        assertEquals("Semi-Annual", row.string("billingCycle"))
        val imported = SharedAndroidBackupReader.parse(assertNotNull(result.json), "UTC")
        val schedule = assertNotNull(imported.snapshot?.extras?.subscriptions).single()
        assertEquals(income.copy(state = "HIDDEN", billingAnchorDay = schedule.billingAnchorDay), schedule)
    }

    @Test
    fun pairsReceiptsWithExportedTransactionsAndRejectsAmbiguousOrUnsafeArchivePaths() {
        val transactions = listOf(row(), row().copy(transactionHash = null, amountMinor = -1))
        val result = SharedAndroidBackupWriter.encodeWithReceipts(
            SharedBackupExport(snapshot(transactions), listOf(71L, 72L)),
            source,
            "UTC",
            midnight,
            listOf(SharedAndroidExportReceipt(0, true, "JVBERi0="), SharedAndroidExportReceipt(1, false, "/9j/")),
            2
        )
        assertEquals(1, result.receipts)
        assertEquals(3, result.omittedSections["receipts"])
        val text = assertNotNull(result.json)
        val path = "receipts/receipt_ios_${source}_71.pdf"
        assertEquals(path, database(result).rows("transactions").single().string("receiptPath"))
        val good = SharedAndroidBackupReader.parse(text, "UTC")
        assertEquals(listOf(SharedAndroidBackupReceipt(0, "JVBERi0=")), good.receipts)
        assertTrue(good.droppingReceiptPayload().receipts.isEmpty())
        val unsafe = SharedAndroidBackupReader.parse(text.replace(path, "receipts/../floating.pdf"), "UTC")
        assertTrue(unsafe.receipts.isEmpty())
        assertEquals(1, unsafe.unsupportedSections["receipts"])
        val archive = """{"path":"$path","data_base64":"JVBERi0="}"""
        val duplicate = SharedAndroidBackupReader.parse(text.replace(archive, "$archive,$archive"), "UTC")
        assertTrue(duplicate.receipts.isEmpty())
        assertEquals(2, duplicate.unsupportedSections["receipts"])
    }

    @Test
    fun emitsAndroidFieldsAndRoundTripsAnExactCurrencyLedger() {
        val purchase = row().copy(
            reference = "synthetic-reference",
            balanceAfterMinor = -75_005,
            splits = listOf(SharedTransactionSplit("Food", 3_001), SharedTransactionSplit("Work", 7_004)),
            tags = listOf("Trip", "Work")
        )
        val refund = row().copy(
            transactionHash = null,
            transactionType = "INCOME",
            amountMinor = 2_345,
            isRefund = true,
            tags = listOf("trip"),
            excludedFromAnalytics = true
        )
        val from = row().copy(
            transactionHash = null,
            transactionType = "TRANSFER",
            currency = "USD",
            amountMinor = 75_025,
            bankName = "Test Wallet",
            accountLast4 = "0002",
            transferPairId = "synthetic-pair"
        )
        val to = from.copy(
            bankName = "Test Savings",
            accountLast4 = "0003",
            isTransferIn = true
        )
        val result = write(listOf(purchase, refund, from, to), sourceIds = listOf(71L, 72L, 73L, 74L), zone = "Asia/Amman")
        val text = assertNotNull(result.json)
        assertNull(result.error)
        assertEquals(listOf(4, 2, 2, 2), listOf(result.transactions, result.categories, result.tags, result.splits))
        assertTrue(result.omittedSections.isEmpty())
        val root = Json.parseToJsonElement(text).jsonObject
        assertEquals("PennyWise Backup v1.3", root.string("_format"))
        assertEquals("2026-06-15T03:00:00", root.string("_created"))
        val data = root.getValue("database").jsonObject
        val wire = data.rows("transactions")
        assertEquals("10.005", wire[0].string("amount"))
        assertEquals("-75.005", wire[0].string("balanceAfter"))
        assertEquals("synthetic-source-hash", wire[0].string("transactionHash"))
        assertEquals("ios:$source:72", wire[1].string("transactionHash"))
        assertEquals("DEDUCT_SPENT", wire[1].string("budgetImpactType"))
        assertEquals("Food", wire[1].string("budgetCategory"))
        assertNull(wire[1]["isRefund"])
        wire.drop(2).forEach {
            assertEquals("750.25", it.string("amount"))
            assertEquals("0002", it.string("fromAccount"))
            assertEquals("0003", it.string("toAccount"))
            assertEquals("Test Wallet", it.string("fromBankName"))
            assertEquals("Test Savings", it.string("toBankName"))
            assertEquals("synthetic-pair", it.string("transferPairId"))
        }
        val firstTransaction = wire.first().getValue("id").jsonPrimitive.long
        assertEquals(listOf(firstTransaction, firstTransaction), data.rows("transaction_splits").map { it.getValue("transactionId").jsonPrimitive.long })
        assertEquals(listOf("3.001", "7.004"), data.rows("transaction_splits").map { it.string("amount") })
        assertEquals(listOf("#CC3399", "#336699"), data.rows("categories").map { it.string("color") })
        val identifiers = data.rows("tags").map { it.getValue("id").jsonPrimitive.long }.toSet()
        assertTrue(data.rows("transaction_tag_cross_refs").all { it.getValue("tagId").jsonPrimitive.long in identifiers })

        val read = SharedAndroidBackupReader.parse(text, "Asia/Amman")
        val ledger = assertNotNull(read.snapshot)
        assertEquals(0, read.skippedRows)
        assertEquals(listOf(purchase.amountMinor, refund.amountMinor, from.amountMinor, to.amountMinor), ledger.transactions.map { it.amountMinor })
        assertEquals(purchase.occurredAtEpochMillis, ledger.transactions.first().occurredAtEpochMillis)
        assertEquals(purchase.splits, ledger.transactions[0].splits)
        assertEquals(purchase.tags, ledger.transactions[0].tags)
        assertEquals(listOf("Trip"), ledger.transactions[1].tags)
        assertTrue(ledger.transactions[1].isRefund)
        assertTrue(ledger.transactions[1].excludedFromAnalytics)
        assertEquals(listOf(false, true), ledger.transactions.drop(2).map { it.isTransferIn })
        assertEquals(listOf("synthetic-pair", "synthetic-pair"), ledger.transactions.drop(2).map { it.transferPairId })
    }

    @Test
    fun preservesHashlessRowIdentitiesAcrossReorder() {
        val first = row().copy(transactionHash = null, merchantName = "Test First")
        val second = row().copy(transactionHash = null, merchantName = "Test Second")
        val normal = write(listOf(first, second), sourceIds = listOf(23L, 24L))
        val reversed = write(listOf(second, first), sourceIds = listOf(24L, 23L))
        fun hashes(result: SharedAndroidBackupWriteResult): Map<String, String> =
            database(result).rows("transactions").associate {
                assertNotNull(it.string("merchantName")) to assertNotNull(it.string("transactionHash"))
            }

        assertEquals(mapOf("Test First" to "ios:$source:23", "Test Second" to "ios:$source:24"), hashes(normal))
        assertEquals(hashes(normal), hashes(reversed))
    }

    @Test
    fun disclosesUnsupportedSectionsAndKeepsMalformedTransferLegsOutOfAndroid() {
        val linked = row().copy(transactionType = "TRANSFER", transferPairId = "missing-leg")
        val orphan = row().copy(
            transactionHash = null,
            splits = listOf(SharedTransactionSplit("Food", 100)),
            tripUid = "synthetic-trip"
        )
        val snapshot = snapshot(listOf(linked, orphan)).copy(
            accounts = listOf(SharedBackupAccount("Test Bank", "0001", 1_001, "JOD", "SAVINGS", false, midnight))
        )
        val result = SharedAndroidBackupWriter.encode(SharedBackupExport(snapshot, listOf(7, 8)), source, "UTC", midnight)
        assertEquals(1, result.transactions)
        assertEquals(0, result.splits)
        assertEquals(
            mapOf("transactions with invalid transfer pairing" to 1,
                "invalid transaction splits" to 1, "transaction trip links" to 1),
            result.omittedSections
        )
        assertEquals("1.001", database(result).rows("account_balances").single().string("balance"))
        assertNull(database(result).rows("transactions").single()["transferPairId"])
    }

    @Test
    fun writesAnUnnumberedAccountTransferAndSignedFullRangeBalanceExactly() {
        val from = row().copy(
            transactionType = "TRANSFER", transferPairId = "cash-pair",
            bankName = "Test Cash", accountLast4 = null, balanceAfterMinor = Long.MIN_VALUE
        )
        val to = from.copy(
            transactionHash = null, bankName = "Test Bank", accountLast4 = "0003", isTransferIn = true
        )
        val result = write(listOf(from, to), sourceIds = listOf(11L, 12L))
        val wire = database(result).rows("transactions")
        assertEquals(2, wire.size)
        assertEquals("", wire[0].string("accountNumber"))
        assertEquals("", wire[0].string("fromAccount"))
        assertEquals("Test Cash", wire[1].string("fromBankName"))
        assertEquals("Test Bank", wire[1].string("toBankName"))
        assertEquals("-9223372036854775.808", wire[0].string("balanceAfter"))
        val read = SharedAndroidBackupReader.parse(assertNotNull(result.json), "UTC")
        assertEquals(0, read.skippedRows)
        val imported = assertNotNull(read.snapshot).transactions
        assertEquals(listOf("cash-pair", "cash-pair"), imported.map { it.transferPairId })
        assertEquals(listOf(false, true), imported.map { it.isTransferIn })
        assertEquals(Long.MIN_VALUE, imported.first().balanceAfterMinor)
    }

    @Test
    fun refusesWhenTheSourceIdentityIsUnavailable() {
        val result = SharedAndroidBackupWriter.encode(SharedBackupExport(snapshot(listOf(row())), emptyList()), source, "UTC", midnight)
        assertNull(result.json)
        assertNotNull(result.error)
    }

    private fun database(result: SharedAndroidBackupWriteResult): JsonObject =
        Json.parseToJsonElement(assertNotNull(result.json)).jsonObject.getValue("database").jsonObject

    private fun JsonObject.rows(key: String) = getValue(key).jsonArray.map { it.jsonObject }
    private fun JsonObject.string(key: String) = this[key]?.jsonPrimitive?.contentOrNull

    private fun write(rows: List<SharedBackupTransaction>, sourceIds: List<Long>, zone: String = "UTC") =
        SharedAndroidBackupWriter.encode(SharedBackupExport(snapshot(rows), sourceIds), source, zone, midnight)

    private fun snapshot(rows: List<SharedBackupTransaction>) = SharedBackupSnapshot(
        categories = listOf(
            SharedBackupCategory("Food", "#CC3399", false, true, 0),
            SharedBackupCategory("Work", "#336699", false, false, 1)
        ),
        accounts = emptyList(),
        budgets = emptyList(),
        transactions = rows
    )

    private fun row() = SharedBackupTransaction(
        merchantName = "Test Store",
        category = "Food",
        amountMinor = 10_005,
        currency = "JOD",
        transactionType = "EXPENSE",
        occurredAtEpochMillis = midnight,
        note = null,
        bankName = "Test Bank",
        accountLast4 = "0001",
        transactionHash = "synthetic-source-hash",
        reference = null,
        balanceAfterMinor = null
    )

    private companion object {
        const val source = "ad27a740-267f-4d80-b440-8481e354037d"
        const val midnight = 1_781_481_600_000L
    }
}
