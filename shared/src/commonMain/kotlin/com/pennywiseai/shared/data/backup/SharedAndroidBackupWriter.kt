package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.shared.domain.money.TransactionSplits
import com.pennywiseai.shared.domain.reimbursements.Reimbursements
import com.pennywiseai.shared.domain.tags.Tags
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.absoluteValue
import kotlin.time.Instant

data class SharedAndroidBackupWriteResult(
    val json: String? = null,
    val transactions: Int = 0,
    val categories: Int = 0,
    val tags: Int = 0,
    val splits: Int = 0,
    val omittedSections: Map<String, Int> = emptyMap(),
    val error: String? = null
)

/** The portable ledger subset of Android's real v1.3 backup. Restore by merging on Android. */
object SharedAndroidBackupWriter {
    fun encode(
        export: SharedBackupExport,
        sourceId: String,
        timeZoneId: String,
        madeAtEpochMillis: Long
    ): SharedAndroidBackupWriteResult {
        val ids = export.transactionIds
        val snapshot = export.snapshot
        if (!UUID.matches(sourceId) || ids.size != snapshot.transactions.size || ids.any { it <= 0 } || ids.toSet().size != ids.size) {
            return SharedAndroidBackupWriteResult(error = "Couldn't establish a stable identity for this iPhone ledger.")
        }
        return try {
            val zone = TimeZone.of(timeZoneId)
            PortableLedger(snapshot, ids, sourceId.lowercase(), zone, madeAtEpochMillis).encode()
        } catch (_: IllegalArgumentException) {
            SharedAndroidBackupWriteResult(error = "Couldn't encode this iPhone ledger for Android.")
        }
    }

    private val UUID = Regex("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")
}

private class PortableLedger(
    private val snapshot: SharedBackupSnapshot,
    private val sourceRowIds: List<Long>,
    private val sourceId: String,
    private val zone: TimeZone,
    madeAtEpochMillis: Long
) {
    private val omitted = linkedMapOf<String, Int>()
    private val madeAt = date(madeAtEpochMillis)

    fun encode(): SharedAndroidBackupWriteResult {
        reportUnsupportedCollections()

        val rows = prepareRows()
        val transfers = rows.filter { it.row.transferPairId != null }.groupBy { checkNotNull(it.row.transferPairId) }
            .mapValues { (_, legs) -> validTransfer(legs) }
        val exported = rows.filter {
            val pair = it.row.transferPairId
            val invalid = pair != null && transfers[pair] == null
            if (invalid) omit("transactions with invalid transfer pairing")
            !invalid
        }

        val tagIds = linkedMapOf<String, Pair<String, Long>>()
        val tagLinks = exported.flatMap { transaction ->
            val names = Tags.distinct(transaction.row.tags)
            omit("invalid or duplicate tag links", transaction.row.tags.size - names.size)
            names.map { tag ->
                val tagId = tagIds.getOrPut(tag.lowercase()) { tag to (tagIds.size.toLong() + 1) }.second
                buildJsonObject {
                    put("transactionId", transaction.id)
                    put("tagId", tagId)
                }
            }
        }
        val tags = tagIds.values.map { (name, id) ->
            buildJsonObject {
                put("id", id)
                put("name", name)
                put("createdAt", madeAt)
            }
        }
        val splits = exported.flatMap { transaction ->
            val parts = transaction.row.splits
            if (TransactionSplits.problem(transaction.row.amountMinor, parts) != null) {
                omit("invalid transaction splits", parts.size)
                emptyList()
            } else parts.map { part ->
                buildJsonObject {
                    put("transactionId", transaction.id)
                    put("category", part.category.trim())
                    put("amount", plain(part.amountMinor, transaction.currency))
                    put("createdAt", transaction.dateTime)
                }
            }
        }
        val transactions = exported.map { transaction(it, transfers[it.row.transferPairId]) }
        val categories = categories()
        val backup = buildJsonObject {
            put("_format", "PennyWise Backup v1.3")
            put("_warning", "Contains sensitive financial data. Merge this partial iPhone ledger into Android without overlapping edited records.")
            put("_created", madeAt)
            put("metadata", buildJsonObject {
                put("device", "iPhone")
                put("statistics", buildJsonObject {
                    put("total_transactions", transactions.size)
                    put("total_categories", categories.size)
                    put("total_transaction_splits", splits.size)
                })
            })
            put("database", buildJsonObject {
                put("transactions", JsonArray(transactions))
                put("categories", JsonArray(categories))
                put("transaction_splits", JsonArray(splits))
                put("tags", JsonArray(tags))
                put("transaction_tag_cross_refs", JsonArray(tagLinks))
            })
        }
        return SharedAndroidBackupWriteResult(
            json = Json.encodeToString(backup),
            transactions = transactions.size,
            categories = categories.size,
            tags = tags.size,
            splits = splits.size,
            omittedSections = omitted.toMap()
        )
    }

    private fun prepareRows(): List<PortableTransaction> {
        val hashes = mutableSetOf<String>()
        return snapshot.transactions.mapIndexedNotNull { index, row ->
            val currency = row.currency.uppercase()
            val type = SharedTransactionType.entries.firstOrNull { it.name == row.transactionType.uppercase() }
            val hash = row.transactionHash?.takeIf { it.isNotBlank() } ?: "ios:$sourceId:${sourceRowIds[index]}"
            when {
                !CURRENCY.matches(currency) || type == null || row.amountMinor < 0 || row.category.isBlank() -> {
                    omit("invalid transactions")
                    null
                }
                !hashes.add(hash) -> {
                    omit("duplicate transaction identities")
                    null
                }
                else -> PortableTransaction(index.toLong() + 1, row, type, currency, hash, date(row.occurredAtEpochMillis))
            }
        }
    }

    private fun validTransfer(legs: List<PortableTransaction>): TransferRoute? {
        if (legs.size != 2 || legs.any { it.type != SharedTransactionType.TRANSFER }) return null
        val from = legs.singleOrNull { !it.row.isTransferIn } ?: return null
        val to = legs.singleOrNull { it.row.isTransferIn } ?: return null
        if (from.currency != to.currency || from.row.amountMinor != to.row.amountMinor || from.row.amountMinor <= 0) return null
        val fromAccount = from.row.account() ?: return null
        val toAccount = to.row.account() ?: return null
        return if (fromAccount != toAccount) TransferRoute(fromAccount, toAccount) else null
    }

    private fun transaction(tx: PortableTransaction, route: TransferRoute?) = buildJsonObject {
        val row = tx.row
        put("id", tx.id)
        put("amount", plain(row.amountMinor, tx.currency))
        put("merchantName", row.merchantName)
        put("category", row.category)
        put("transactionType", tx.type.name)
        put("dateTime", tx.dateTime)
        put("transactionHash", tx.hash)
        put("createdAt", tx.dateTime)
        put("updatedAt", tx.dateTime)
        put("currency", tx.currency)
        put("excludedFromAnalytics", row.excludedFromAnalytics)
        row.note?.let { put("description", it) }
        row.reference?.let { put("reference", it) }
        row.bankName?.let { put("bankName", it) }
        val account = if (route == null) row.accountLast4 else row.accountLast4.orEmpty()
        account?.let { put("accountNumber", it) }
        row.balanceAfterMinor?.let { put("balanceAfter", plain(it, tx.currency)) }

        if (row.isRefund && tx.type == SharedTransactionType.INCOME) {
            // Android nets refunds from budgetCategory (not transaction.category).
            put("budgetImpactType", "DEDUCT_SPENT")
            put("budgetCategory", row.category)
        } else if (row.isRefund) {
            omit("invalid refund flags")
        }
        if (route != null) {
            put("transferPairId", row.transferPairId)
            put("fromAccount", route.from.last4)
            put("fromBankName", route.from.bank)
            put("toAccount", route.to.last4)
            put("toBankName", route.to.bank)
        }
        if (row.reimbursementStatus != null) {
            val status = Reimbursements.parse(row.reimbursementStatus)
                ?.takeIf { Reimbursements.canCarry(tx.type.name) }
            if (status != null) put("reimbursementStatus", status) else omit("invalid reimbursement flags")
        }
        if (row.tripUid != null) omit("transaction trip links")
    }

    private fun categories(): List<JsonObject> {
        val unique = snapshot.categories.distinctBy { it.name }
        omit("duplicate categories", snapshot.categories.size - unique.size)
        return unique.mapIndexedNotNull { index, category ->
            if (category.name.isBlank() || category.colorHex.isBlank()) {
                omit("invalid categories")
                return@mapIndexedNotNull null
            }
            buildJsonObject {
                put("id", index.toLong() + 1)
                put("name", category.name)
                put("color", category.colorHex)
                put("isIncome", category.isIncome)
                put("isSystem", category.isSystem)
                put("displayOrder", category.displayOrder)
                put("createdAt", madeAt)
                put("updatedAt", madeAt)
            }
        }
    }

    private fun reportUnsupportedCollections() {
        omit("account balance checkpoints", snapshot.accounts.size)
        omit("budgets", snapshot.budgets.size)
        omit("savings goals", snapshot.goals.orEmpty().size)
        omit("loans", snapshot.loans.orEmpty().size)
        omit("trips", snapshot.trips.orEmpty().size)
        omit("subscriptions", snapshot.extras?.subscriptions.orEmpty().size)
        omit("cards", snapshot.extras?.cards.orEmpty().size)
        omit("rules", snapshot.extras?.rules.orEmpty().size)
        omit("recurring templates", snapshot.extras?.recurringTemplates.orEmpty().size)
        omit("merchant aliases", snapshot.extras?.merchantAliases.orEmpty().size)
    }

    private fun omit(section: String, count: Int = 1) {
        if (count > 0) omitted[section] = (omitted[section] ?: 0) + count
    }

    private fun date(epochMillis: Long): String {
        val date = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(zone).toString()
        // Match Android's ISO_LOCAL_DATE_TIME serializer even when Kotlin elides zero seconds.
        return if (date.substringAfter('T').length == 5) "$date:00" else date
    }

    /** Formats every Long, including a Long.MIN_VALUE account balance, without abs(amount) overflow. */
    private fun plain(amount: Long, currency: String): String {
        val factor = MinorUnits.factor(currency)
        val sign = if (amount < 0) "-" else ""
        val whole = (amount / factor).absoluteValue
        val fraction = (amount % factor).absoluteValue.toString().padStart(MinorUnits.digits(currency), '0')
        return "$sign$whole.$fraction"
    }

    private fun SharedBackupTransaction.account(): TransferAccount? =
        bankName?.takeIf { it.isNotBlank() }?.let { TransferAccount(it, accountLast4.orEmpty()) }

    private data class PortableTransaction(
        val id: Long,
        val row: SharedBackupTransaction,
        val type: SharedTransactionType,
        val currency: String,
        val hash: String,
        val dateTime: String
    )

    private data class TransferAccount(val bank: String, val last4: String)
    private data class TransferRoute(val from: TransferAccount, val to: TransferAccount)

    private companion object {
        val CURRENCY = Regex("[A-Z]{3}")
    }
}
