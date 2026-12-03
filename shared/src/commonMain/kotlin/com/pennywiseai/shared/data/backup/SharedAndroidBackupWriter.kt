package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.domain.money.TransactionSplits
import com.pennywiseai.shared.domain.reimbursements.Reimbursements
import com.pennywiseai.shared.domain.tags.Tags
import com.pennywiseai.shared.domain.usecase.TaughtBankSms
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class SharedAndroidBackupWriteResult(
    val json: String? = null,
    val transactions: Int = 0,
    val categories: Int = 0,
    val tags: Int = 0,
    val splits: Int = 0,
    val omittedSections: Map<String, Int> = emptyMap(),
    val error: String? = null,
    val receipts: Int = 0,
    val planningSections: Map<String, Int> = emptyMap(),
    val adjustedBudgetBucketLabels: Int = 0
)

/** A bounded, platform-validated attachment at a zero-based source transaction position. */
data class SharedAndroidExportReceipt(val transactionIndex: Int, val isPdf: Boolean, val dataBase64: String)

/** The portable ledger subset of Android's real v1.3 backup. Restore by merging on Android. */
object SharedAndroidBackupWriter {
    fun encode(
        export: SharedBackupExport,
        sourceId: String,
        timeZoneId: String,
        madeAtEpochMillis: Long
    ): SharedAndroidBackupWriteResult = encodeWithReceipts(export, sourceId, timeZoneId, madeAtEpochMillis, emptyList(), 0)

    fun encodeWithReceipts(
        export: SharedBackupExport,
        sourceId: String,
        timeZoneId: String,
        madeAtEpochMillis: Long,
        receipts: List<SharedAndroidExportReceipt>,
        omittedReceipts: Int,
        taughtTemplates: String = ""
    ): SharedAndroidBackupWriteResult {
        val ids = export.transactionIds
        val snapshot = export.snapshot
        if (!UUID.matches(sourceId) || ids.size != snapshot.transactions.size || ids.any { it <= 0 } || ids.toSet().size != ids.size) {
            return SharedAndroidBackupWriteResult(error = "Couldn't establish a stable identity for this iPhone ledger.")
        }
        return try {
            val zone = TimeZone.of(timeZoneId)
            PortableLedger(snapshot, ids, sourceId.lowercase(), zone, madeAtEpochMillis).encode(receipts, omittedReceipts, taughtTemplates)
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

    fun encode(receipts: List<SharedAndroidExportReceipt>, omittedReceipts: Int, taughtTemplates: String): SharedAndroidBackupWriteResult {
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
        val planning = SharedAndroidPlanningExport(snapshot, zone, madeAt, exported.mapTo(mutableSetOf()) { it.id }, ::omit)
        val planningSections = planning.sections()
        val templates = Json.parseToJsonElement(TaughtBankSms.validatedCatalog(taughtTemplates)) as JsonArray
        val linkedReceipts = linkReceipts(exported, receipts)
        omit("receipts", omittedReceipts + (receipts.size - linkedReceipts.size))
        val transactions = exported.map { transaction(it, transfers[it.row.transferPairId], linkedReceipts[it.id]?.first, planning) }
        val categories = categories()
        val repaymentCount = planning.loanRepaymentCount
        val backup = buildJsonObject {
            put("_format", "PennyWise Backup v1.3")
            val warning = "Contains sensitive financial data. Merge this partial iPhone ledger into Android without overlapping edited records."
            val loanWarning = if (repaymentCount > 0) {
                " Android needs the original repayment transactions to restore loan links. Older versions link new transactions only."
            } else ""
            put("_warning", warning + loanWarning)
            put("_created", madeAt)
            put("metadata", buildJsonObject {
                put("device", "iPhone")
                put("statistics", buildJsonObject {
                    put("total_transactions", transactions.size)
                    put("total_categories", categories.size)
                    put("total_transaction_splits", splits.size)
                    put("total_receipts", linkedReceipts.size)
                    planningSections.forEach { (section, rows) -> put("total_$section", rows.size) }
                })
            })
            put("database", buildJsonObject {
                put("transactions", JsonArray(transactions))
                put("categories", JsonArray(categories))
                put("transaction_splits", JsonArray(splits))
                put("tags", JsonArray(tags))
                put("transaction_tag_cross_refs", JsonArray(tagLinks))
                planningSections.forEach { (section, rows) -> put(section, JsonArray(rows)) }
            })
            if (linkedReceipts.isNotEmpty()) {
                put("receipts", JsonArray(linkedReceipts.values.map { (path, data) ->
                    buildJsonObject {
                        put("path", path)
                        put("data_base64", data)
                    }
                }))
            }
            if (templates.isNotEmpty()) {
                put("preferences", buildJsonObject {
                    put("app", buildJsonObject { put("taught_templates", templates) })
                })
            }
        }
        return SharedAndroidBackupWriteResult(
            json = Json.encodeToString(backup),
            transactions = transactions.size,
            categories = categories.size,
            tags = tags.size,
            splits = splits.size,
            omittedSections = omitted.toMap(),
            receipts = linkedReceipts.size,
            planningSections = buildMap {
                planningSections.forEach { (section, rows) -> put(section, rows.size) }
                if (repaymentCount > 0) put("loan_repayment_links", repaymentCount)
                if (templates.isNotEmpty()) put("bank_message_templates", templates.size)
            },
            adjustedBudgetBucketLabels = planning.adjustedBudgetBucketLabels
        )
    }

    private fun linkReceipts(
        exported: List<PortableTransaction>,
        receipts: List<SharedAndroidExportReceipt>
    ): Map<Long, Pair<String, String>> {
        if (receipts.isEmpty()) return emptyMap()
        val exportedIds = exported.mapTo(mutableSetOf()) { it.id }
        return buildMap {
            receipts.groupBy { it.transactionIndex }.forEach { (index, entries) ->
                val id = index.toLong() + 1
                val entry = entries.singleOrNull() ?: return@forEach
                if (id !in exportedIds || entry.dataBase64.length !in 4..MAX_RECEIPT_BASE64) return@forEach
                val suffix = if (entry.isPdf) "pdf" else "jpg"
                put(id, "receipts/receipt_ios_${sourceId}_${sourceRowIds[index]}.$suffix" to entry.dataBase64)
            }
        }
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

    private fun transaction(
        tx: PortableTransaction,
        route: TransferRoute?,
        receiptPath: String?,
        planning: SharedAndroidPlanningExport
    ) = buildJsonObject {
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
        receiptPath?.let { put("receiptPath", it) }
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
        row.tripUid?.let { uid ->
            val id = planning.transactionGroup(uid)
            if (id != null) put("groupId", id) else omit("transaction trip links")
        }
        planning.loanRepayment(tx.id)?.let { repayment ->
            put("loanId", repayment.loanId)
            put("loanContribution", plain(repayment.amountMinor, tx.currency))
        }
    }

    private fun categories(): List<JsonObject> {
        val unique = snapshot.categories.distinctBy { it.name }
        omit("duplicate categories", snapshot.categories.size - unique.size)
        val included = unique.filter { it.name.isNotBlank() && it.colorHex.isNotBlank() }
        omit("invalid categories", unique.size - included.size)
        val ids = included.mapIndexed { index, category -> category.name to index.toLong() + 1 }.toMap()
        val parents = included.validCategoryParents()
        omit("invalid category hierarchy", included.count { it.parentName != null } - parents.size)
        return included.map { category ->
            buildJsonObject {
                put("id", ids.getValue(category.name))
                put("name", category.name)
                put("color", category.colorHex)
                put("isIncome", category.isIncome)
                put("isSystem", category.isSystem)
                put("displayOrder", category.displayOrder)
                parents[category.name]?.let { put("parentId", ids.getValue(it)) }
                put("createdAt", madeAt)
                put("updatedAt", madeAt)
            }
        }
    }

    private fun omit(section: String, count: Int = 1) {
        if (count > 0) omitted[section] = (omitted[section] ?: 0) + count
    }

    private fun date(epochMillis: Long): String = androidLocalMoment(epochMillis, zone)

    private fun plain(amount: Long, currency: String): String = androidPlainMinor(amount, currency)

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
