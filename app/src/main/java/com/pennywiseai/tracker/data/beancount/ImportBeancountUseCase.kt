package com.pennywiseai.tracker.data.beancount

import android.content.Context
import android.net.Uri
import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.database.entity.TagEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionLocationEntity
import com.pennywiseai.tracker.data.database.entity.TransactionTagCrossRef
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.domain.security.GpgEncryption
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.StringReader
import java.math.BigDecimal
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ImportBeancountUseCase @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: PennyWiseDatabase,
    private val beancountParser: BeancountParser,
    private val categoryResolver: BeancountCategoryResolver,
    private val accountResolver: BeancountAccountResolver,
    private val deduplicator: BeancountDeduplicator,
    private val linkResolver: BeancountLinkResolver
) {

    data class BeancountReviewItem(
        val itemId: String = UUID.randomUUID().toString(),
        val beancountTx: BeancountTransaction,
        val matchResult: BeancountDeduplicator.MatchResult,
        val resolvedCategory: String,
        val resolvedBank: String,
        val resolvedLast4: String?,
        val inferredType: TransactionType,
        val amount: BigDecimal,
        val currency: String,
        val tagsToAdd: Set<String>,
        val location: TransactionLocationEntity?,
        val isSelected: Boolean = true,
        val hasExplicitClassification: Boolean = true,
        val isDuplicate: Boolean = false,
        val duplicateOfHash: String? = null
    )

    sealed class PreviewResult {
        data class Success(
            val items: List<BeancountReviewItem>,
            val newCount: Int,
            val updateCount: Int,
            val unchangedCount: Int,
            val totalParsed: Int,
            val balancesParsed: Int
        ) : PreviewResult()

        data class NeedPassphrase(val uriString: String) : PreviewResult()
        data class Error(val message: String) : PreviewResult()
    }

    sealed class CommitResult {
        data class Success(val insertedCount: Int, val updatedCount: Int, val linksCount: Int) : CommitResult()
        data class Error(val message: String) : CommitResult()
    }

    suspend fun parseAndAnalyze(
        uri: Uri,
        passphrase: String? = null
    ): PreviewResult = withContext(Dispatchers.IO) {
        try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return@withContext PreviewResult.Error("Could not open file")

            val isEncrypted = GpgEncryption.isPgpEncrypted(bytes)
            val plaintextBytes = if (isEncrypted) {
                if (passphrase.isNullOrBlank()) {
                    return@withContext PreviewResult.NeedPassphrase(uri.toString())
                }
                try {
                    GpgEncryption.decryptSymmetric(bytes, passphrase.toCharArray())
                } catch (e: Exception) {
                    return@withContext PreviewResult.Error("Failed to decrypt: incorrect passphrase or corrupted data")
                }
            } else {
                bytes
            }

            val ledger = beancountParser.parse(StringReader(plaintextBytes.toString(Charsets.UTF_8)))
            val existingTxns = database.transactionDao().getAllActiveTransactionsIncludingDuplicatesSync()

            val allCurrencies = ledger.transactions.flatMap { tx ->
                tx.postings.mapNotNull { it.currency }.filter { it.isNotBlank() }
            }
            val ledgerModeCurrency = allCurrencies.groupingBy { it }
                .eachCount()
                .maxByOrNull { it.value }?.key
                ?: "INR"

            val reviewItems = mutableListOf<BeancountReviewItem>()
            var newCount = 0
            var updateCount = 0
            var unchangedCount = 0

            for (tx in ledger.transactions) {
                val inferred = inferTransactionDetails(tx, ledgerModeCurrency)
                val resolvedCat = categoryResolver.resolveCategory(
                    beancountAccount = inferred.categoryAccount,
                    narrationHint = tx.narration,
                    defaultIsIncome = (inferred.type == TransactionType.INCOME),
                    defaultIsInvestment = (inferred.type == TransactionType.INVESTMENT),
                    createIfMissing = false
                )

                val resolvedAcc = accountResolver.resolveAccount(
                    accountPath = inferred.bankAccount,
                    currency = inferred.currency,
                    createIfMissing = false
                )

                val isDirectiveDuplicate = tx.metadata["is_duplicate"].equals("true", ignoreCase = true) ||
                    tx.metadata["duplicate"].equals("true", ignoreCase = true)
                val norm = BeancountMetadataMapper.normalize(
                    metadata = tx.metadata,
                    directiveDate = tx.date,
                    isDirectiveExcluded = tx.metadata["excluded_from_analytics"].equals("true", ignoreCase = true) ||
                        tx.tags.any { it.equals("Excluded", ignoreCase = true) },
                    isDirectiveDuplicate = isDirectiveDuplicate
                )

                val location = if (norm.latitude != null && norm.longitude != null) {
                    val acc = tx.metadata["sms_locAccuracy"]?.toFloatOrNull()
                    TransactionLocationEntity(
                        id = 0,
                        transactionId = 0,
                        latitude = norm.latitude,
                        longitude = norm.longitude,
                        accuracy = acc
                    )
                } else null

                // Extract tags (including NEEDS and WANTS from account prefix, explicit tag, or category default)
                val rawTags = tx.tags.map { it.trim() }.toMutableSet()
                val hasExplicitNeeds = rawTags.any { it.equals("NEEDS", ignoreCase = true) }
                val hasExplicitWants = rawTags.any { it.equals("WANTS", ignoreCase = true) }
                val hasExplicitClassification =
                    inferred.hasNeedsPrefix || inferred.hasWantsPrefix || hasExplicitNeeds || hasExplicitWants

                if (inferred.hasNeedsPrefix) {
                    rawTags.removeAll { it.equals("WANTS", ignoreCase = true) }
                    rawTags.add("NEEDS")
                } else if (inferred.hasWantsPrefix) {
                    rawTags.removeAll { it.equals("NEEDS", ignoreCase = true) }
                    rawTags.add("WANTS")
                } else if (hasExplicitNeeds) {
                    rawTags.removeAll { it.equals("WANTS", ignoreCase = true) }
                    rawTags.add("NEEDS")
                } else if (hasExplicitWants) {
                    rawTags.removeAll { it.equals("NEEDS", ignoreCase = true) }
                    rawTags.add("WANTS")
                } else if (inferred.type in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                    val existingCat = database.categoryDao().getCategoryByName(resolvedCat)
                    val seed = DefaultCategoryData.ALL.firstOrNull { it.name.equals(resolvedCat, ignoreCase = true) }
                    val defTag = existingCat?.defaultTag ?: seed?.defaultTag ?: "WANTS"
                    rawTags.add(defTag)
                }

                val hasNeeds = rawTags.any { it.equals("NEEDS", ignoreCase = true) }
                val hasWants = rawTags.any { it.equals("WANTS", ignoreCase = true) }
                val allTags = rawTags.filterNot { it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true) }.toMutableSet()
                if (hasNeeds) {
                    allTags.add("NEEDS")
                } else if (hasWants) {
                    allTags.add("WANTS")
                } else if (inferred.type in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)) {
                    val existingCat = database.categoryDao().getCategoryByName(resolvedCat)
                    val seed = DefaultCategoryData.ALL.firstOrNull { it.name.equals(resolvedCat, ignoreCase = true) }
                    val defTag = existingCat?.defaultTag ?: seed?.defaultTag ?: "WANTS"
                    allTags.add(defTag)
                }

                val candidateDate = norm.parsedDate ?: tx.date

                val candidateData = BeancountDeduplicator.CandidateData(
                    date = candidateDate,
                    time = norm.parsedTime,
                    payee = tx.payee,
                    category = resolvedCat,
                    transactionType = inferred.type,
                    amount = inferred.amount,
                    currency = inferred.currency,
                    bankName = resolvedAcc.bankName,
                    accountNumber = resolvedAcc.accountLast4,
                    reference = norm.reference,
                    description = norm.finalDescription,
                    smsSender = norm.smsSender,
                    smsBody = norm.smsBody,
                    metadata = tx.metadata,
                    tags = allTags,
                    excludedFromAnalytics = norm.excludedFromAnalytics,
                    isRecurring = norm.isRecurring,
                    profileId = norm.profileId,
                    isDuplicate = norm.isDuplicate
                )

                val match = deduplicator.matchCandidate(candidateData, existingTxns)
                when (match) {
                    is BeancountDeduplicator.MatchResult.New -> newCount++
                    is BeancountDeduplicator.MatchResult.DuplicateToUpdate -> updateCount++
                    is BeancountDeduplicator.MatchResult.UnchangedDuplicate -> unchangedCount++
                }

                reviewItems.add(
                    BeancountReviewItem(
                        beancountTx = tx,
                        matchResult = match,
                        resolvedCategory = resolvedCat,
                        resolvedBank = resolvedAcc.bankName,
                        resolvedLast4 = resolvedAcc.accountLast4,
                        inferredType = inferred.type,
                        amount = inferred.amount,
                        currency = inferred.currency,
                        tagsToAdd = allTags,
                        location = location,
                        isSelected = match !is BeancountDeduplicator.MatchResult.UnchangedDuplicate,
                        hasExplicitClassification = hasExplicitClassification,
                        isDuplicate = norm.isDuplicate,
                        duplicateOfHash = norm.duplicateOfHash
                    )
                )
            }

            PreviewResult.Success(
                items = reviewItems,
                newCount = newCount,
                updateCount = updateCount,
                unchangedCount = unchangedCount,
                totalParsed = ledger.transactions.size,
                balancesParsed = ledger.balances.size
            )
        } catch (e: Exception) {
            PreviewResult.Error(e.message ?: "Failed to parse Beancount file")
        }
    }

    suspend fun commitImport(
        selectedItems: List<BeancountReviewItem>
    ): CommitResult = withContext(Dispatchers.IO) {
        try {
            database.withTransaction {
                val activeFreezePeriods = database.freezePeriodDao().getEnabledSync()
                fun isTimestampFrozen(ts: java.time.LocalDateTime): Boolean =
                    activeFreezePeriods.any { !ts.isBefore(it.startDateTime) && !ts.isAfter(it.endDateTime) }
                val transactionContexts = mutableListOf<BeancountLinkResolver.TransactionContext>()
                val hashToTxId = database.transactionDao().getAllActiveTransactionsIncludingDuplicatesSync()
                    .associate { it.transactionHash to it.id }
                    .toMutableMap()
                val orderedItems = selectedItems.filterNot { it.isDuplicate } + selectedItems.filter { it.isDuplicate }
                var inserted = 0
                var updated = 0

                for (item in orderedItems) {
                    val finalTx: TransactionEntity
                    val resolvedDuplicateOfId = if (item.isDuplicate) {
                        item.duplicateOfHash?.let { hashToTxId[it] }
                    } else null
                    when (val match = item.matchResult) {
                        is BeancountDeduplicator.MatchResult.New -> {
                            categoryResolver.resolveCategory(
                                beancountAccount = item.resolvedCategory,
                                narrationHint = item.beancountTx.narration,
                                defaultIsIncome = (item.inferredType == TransactionType.INCOME),
                                defaultIsInvestment = (item.inferredType == TransactionType.INVESTMENT),
                                createIfMissing = true
                            )
                            accountResolver.resolveAccount(
                                accountPath = "Assets:Bank:${item.resolvedBank}:${item.resolvedLast4 ?: "General"}",
                                currency = item.currency,
                                createIfMissing = true
                            )
                            val isExcluded = item.beancountTx.metadata["excluded_from_analytics"].equals("true", ignoreCase = true) ||
                                item.beancountTx.metadata["excluded"].equals("true", ignoreCase = true) ||
                                item.beancountTx.tags.any { it.equals("Excluded", ignoreCase = true) }

                            val candidate = match.candidate.copy(
                                category = item.resolvedCategory,
                                bankName = item.resolvedBank,
                                accountNumber = item.resolvedLast4,
                                transactionType = item.inferredType,
                                excludedFromAnalytics = isExcluded,
                                isRecurring = match.candidate.isRecurring,
                                profileId = match.candidate.profileId,
                                duplicateOfId = resolvedDuplicateOfId,
                                isTagReviewed = item.isDuplicate ||
                                    item.hasExplicitClassification ||
                                    item.inferredType !in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
                            )
                            if (isTimestampFrozen(candidate.dateTime)) {
                                continue
                            }
                            val newId = database.transactionDao().insertTransaction(candidate)
                            finalTx = candidate.copy(id = newId)
                            hashToTxId[finalTx.transactionHash] = newId
                            inserted++
                        }
                        is BeancountDeduplicator.MatchResult.DuplicateToUpdate -> {
                            if (match.existing.isFrozen || isTimestampFrozen(match.existing.dateTime)) {
                                continue
                            }
                            val updatedWithDup = if (resolvedDuplicateOfId != null && match.updated.duplicateOfId == null) {
                                match.updated.copy(duplicateOfId = resolvedDuplicateOfId)
                            } else {
                                match.updated
                            }
                            database.transactionDao().updateTransaction(updatedWithDup)
                            finalTx = updatedWithDup
                            hashToTxId[finalTx.transactionHash] = finalTx.id
                            updated++
                        }
                        is BeancountDeduplicator.MatchResult.UnchangedDuplicate -> {
                            finalTx = match.existing
                            hashToTxId[finalTx.transactionHash] = finalTx.id
                        }
                    }

                    // Insert Location if present and missing
                    if (item.location != null) {
                        val existingLoc = database.transactionLocationDao().getLocationForTransactionSync(finalTx.id)
                        if (existingLoc == null) {
                            database.transactionLocationDao().insertLocation(item.location.copy(transactionId = finalTx.id))
                        }
                    }

                    // Insert Tags and Groups
                    for (tagName in item.tagsToAdd) {
                        if (tagName.startsWith("group:", ignoreCase = true)) {
                            val groupRawName = tagName.substringAfter("group:").replace('_', ' ').trim()
                            if (groupRawName.isNotBlank()) {
                                val allGroups = database.transactionGroupDao().getAllGroups().first()
                                val existingGroup = allGroups.firstOrNull { it.name.equals(groupRawName, ignoreCase = true) }
                                val groupId = existingGroup?.id ?: database.transactionGroupDao().insertGroup(
                                    com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity(name = groupRawName)
                                )
                                database.transactionGroupDao().linkTransaction(finalTx.id, groupId)
                            }
                            continue
                        }
                        val cleanTag = tagName.trim().replace(Regex("""[^a-zA-Z0-9_-]"""), "")
                        if (cleanTag.isNotBlank()) {
                            val existingTag = database.tagDao().getTagByName(cleanTag)
                            val tagId = existingTag?.id ?: database.tagDao().insertTag(TagEntity(id = 0, name = cleanTag))
                            database.tagDao().insertCrossRef(TransactionTagCrossRef(transactionId = finalTx.id, tagId = tagId))
                        }
                    }

                    // Restore splits from metadata if present (e.g. excluded transaction with splits)
                    val splitsMeta = item.beancountTx.metadata["splits"]
                    if (!splitsMeta.isNullOrBlank()) {
                        val parts = splitsMeta.split("|")
                        for (part in parts) {
                            val colonIdx = part.lastIndexOf(':')
                            if (colonIdx != -1) {
                                val splitCat = part.substring(0, colonIdx).trim()
                                val amtPart = part.substring(colonIdx + 1).trim()
                                val amt = try { BigDecimal(amtPart) } catch (e: Exception) { BigDecimal.ZERO }
                                if (amt > BigDecimal.ZERO && splitCat.isNotBlank()) {
                                    database.transactionSplitDao().insertSplit(
                                        com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity(
                                            id = 0,
                                            transactionId = finalTx.id,
                                            category = splitCat,
                                            amount = amt
                                        )
                                    )
                                }
                            }
                        }
                    }

                    transactionContexts.add(BeancountLinkResolver.TransactionContext(item.beancountTx, finalTx))
                }

                // Resolve and insert links & splits
                val resolvedLinks = linkResolver.resolveLinks(transactionContexts)
                for (link in resolvedLinks.linksToInsert) {
                    val existingLinks = database.transactionLinkDao().getLinksForExpenseSync(link.expenseId)
                    if (existingLinks.none { it.incomeId == link.incomeId }) {
                        database.transactionLinkDao().insertLink(link)
                    }
                }

                for (split in resolvedLinks.splitsToInsert) {
                    database.transactionSplitDao().insertSplit(split)
                }

                CommitResult.Success(
                    insertedCount = inserted,
                    updatedCount = updated,
                    linksCount = resolvedLinks.linksToInsert.size
                )
            }
        } catch (e: Exception) {
            CommitResult.Error(e.message ?: "Failed to commit Beancount import")
        }
    }

    internal data class InferredDetails(
        val type: TransactionType,
        val categoryAccount: String,
        val bankAccount: String,
        val amount: BigDecimal,
        val currency: String,
        val hasNeedsPrefix: Boolean,
        val hasWantsPrefix: Boolean
    )

    internal fun inferTransactionDetails(tx: BeancountTransaction, defaultCurrency: String = "INR"): InferredDetails {
        val postings = tx.postings

        val expensePostings = postings.filter { it.account.startsWith("Expenses:", ignoreCase = true) }
        val incomePostings = postings.filter { it.account.startsWith("Income:", ignoreCase = true) }
        val invPostings = postings.filter { it.account.startsWith("Assets:Investments:", ignoreCase = true) }
        val bankPostings = postings.filter {
            it.account.startsWith("Assets:Bank", ignoreCase = true) ||
                it.account.startsWith("Liabilities:CreditCard", ignoreCase = true) ||
                it.account.startsWith("Assets:Cash", ignoreCase = true)
        }
        val receivablePostings = postings.filter { it.account.startsWith("Assets:Receivables", ignoreCase = true) }

        val primaryExpense = expensePostings.firstOrNull()
        val hasNeeds = primaryExpense?.account?.split(":")?.any { it.equals("Needs", ignoreCase = true) } == true
        val hasWants = primaryExpense?.account?.split(":")?.any { it.equals("Wants", ignoreCase = true) } == true

        val explicitAmount = tx.metadata["amount"]?.let { runCatching { BigDecimal(it) }.getOrNull() }

        val type: TransactionType
        val categoryAccount: String
        val bankAccount: String
        val amount: BigDecimal
        val currency: String

        if (expensePostings.isNotEmpty()) {
            val isCreditCard = bankPostings.firstOrNull()?.account?.startsWith("Liabilities:CreditCard", ignoreCase = true) == true
            type = if (isCreditCard) TransactionType.CREDIT else TransactionType.EXPENSE
            categoryAccount = expensePostings.first().account
            bankAccount = bankPostings.firstOrNull()?.account ?: "Assets:Bank:General"

            // Total split amount: if multiple expense legs exist, sum them so parent holds the total amount
            val totalExpenseAmount = expensePostings.fold(BigDecimal.ZERO) { acc, p ->
                acc + (p.amount?.abs() ?: BigDecimal.ZERO)
            } + receivablePostings.fold(BigDecimal.ZERO) { acc, p ->
                acc + (p.amount?.abs() ?: BigDecimal.ZERO)
            }
            amount = explicitAmount ?: bankPostings.firstOrNull()?.amount?.abs() ?: totalExpenseAmount
            currency = expensePostings.first().currency ?: bankPostings.firstOrNull()?.currency ?: defaultCurrency
        } else if (invPostings.isNotEmpty()) {
            type = TransactionType.INVESTMENT
            categoryAccount = invPostings.first().account
            bankAccount = bankPostings.firstOrNull()?.account ?: "Assets:Bank:General"
            amount = explicitAmount ?: bankPostings.firstOrNull()?.amount?.abs() ?: invPostings.first().amount?.abs() ?: BigDecimal.ZERO
            currency = invPostings.first().currency ?: defaultCurrency
        } else if (incomePostings.isNotEmpty()) {
            type = TransactionType.INCOME
            categoryAccount = incomePostings.first().account
            bankAccount = bankPostings.firstOrNull()?.account ?: "Assets:Bank:General"
            val totalIncomeAmount = incomePostings.fold(BigDecimal.ZERO) { acc, p ->
                acc + (p.amount?.abs() ?: BigDecimal.ZERO)
            } + receivablePostings.fold(BigDecimal.ZERO) { acc, p ->
                acc + (p.amount?.abs() ?: BigDecimal.ZERO)
            }
            amount = explicitAmount ?: bankPostings.firstOrNull()?.amount?.abs() ?: totalIncomeAmount
            currency = incomePostings.first().currency ?: bankPostings.firstOrNull()?.currency ?: defaultCurrency
        } else if (bankPostings.size >= 2) {
            type = TransactionType.TRANSFER
            categoryAccount = "Transfer"
            bankAccount = bankPostings.first().account
            amount = explicitAmount ?: bankPostings.first().amount?.abs() ?: BigDecimal.ZERO
            currency = bankPostings.first().currency ?: defaultCurrency
        } else if (receivablePostings.isNotEmpty()) {
            val isBankCredit = bankPostings.any { (it.amount ?: BigDecimal.ZERO) > BigDecimal.ZERO }
            val totalRecAmount = receivablePostings.fold(BigDecimal.ZERO) { acc, p ->
                acc + (p.amount?.abs() ?: BigDecimal.ZERO)
            }
            if (isBankCredit) {
                // Incoming refund / reimbursement deposit
                type = TransactionType.INCOME
                categoryAccount = "Income:Refunds:General"
                bankAccount = bankPostings.firstOrNull()?.account ?: "Assets:Bank:General"
                amount = explicitAmount ?: bankPostings.firstOrNull()?.amount?.abs() ?: totalRecAmount
                currency = bankPostings.firstOrNull()?.currency ?: defaultCurrency
            } else {
                type = TransactionType.EXPENSE
                val catLeaf = if (tx.narration.isNotBlank()) tx.narration.trim() else "General"
                categoryAccount = "Expenses:Wants:$catLeaf"
                bankAccount = bankPostings.firstOrNull()?.account ?: "Assets:Bank:General"
                amount = explicitAmount ?: bankPostings.firstOrNull()?.amount?.abs() ?: totalRecAmount
                currency = bankPostings.firstOrNull()?.currency ?: defaultCurrency
            }
        } else {
            // General fallback: inspect bank posting direction
            val bankPosting = bankPostings.firstOrNull()
            if (bankPosting != null && (bankPosting.amount ?: BigDecimal.ZERO) > BigDecimal.ZERO) {
                // Money entering bank -> INCOME
                type = TransactionType.INCOME
                categoryAccount = "Income:General"
                bankAccount = bankPosting.account
                amount = explicitAmount ?: bankPosting.amount?.abs() ?: BigDecimal.ZERO
                currency = bankPosting.currency ?: defaultCurrency
            } else if (bankPosting != null) {
                // Money leaving bank -> EXPENSE
                type = TransactionType.EXPENSE
                categoryAccount = "Expenses:Wants:General"
                bankAccount = bankPosting.account
                amount = explicitAmount ?: bankPosting.amount?.abs() ?: BigDecimal.ZERO
                currency = bankPosting.currency ?: defaultCurrency
            } else {
                type = TransactionType.EXPENSE
                categoryAccount = "Expenses:Wants:General"
                bankAccount = "Assets:Bank:General"
                amount = explicitAmount ?: postings.firstOrNull()?.amount?.abs() ?: BigDecimal.ZERO
                currency = postings.firstOrNull()?.currency ?: defaultCurrency
            }
        }

        val finalHasNeeds = hasNeeds || categoryAccount.split(":").any { it.equals("Needs", ignoreCase = true) }
        val finalHasWants = hasWants || categoryAccount.split(":").any { it.equals("Wants", ignoreCase = true) }

        return InferredDetails(
            type = type,
            categoryAccount = categoryAccount,
            bankAccount = bankAccount,
            amount = amount,
            currency = currency,
            hasNeedsPrefix = finalHasNeeds,
            hasWantsPrefix = finalHasWants
        )
    }
}
