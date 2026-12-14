package com.pennywiseai.tracker.domain.usecase

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.mapper.BuiltinCategoryNames
import com.pennywiseai.tracker.utils.countedAmount
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionLocationRepository
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.LocationRuleChange
import com.pennywiseai.tracker.domain.model.rule.RuleApplication
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.domain.model.rule.applyTagActions
import com.pennywiseai.tracker.domain.model.rule.locationChange
import com.pennywiseai.tracker.domain.model.rule.tagChanges
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.service.RuleEngine
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.presentation.common.isCategoryNameCompatibleWithType
import com.pennywiseai.tracker.utils.LocationUtils
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import kotlinx.coroutines.flow.first

data class BatchApplyResult(
    val totalProcessed: Int,
    val totalUpdated: Int,
    val totalDeleted: Int = 0,
    val errors: List<String> = emptyList()
)

class ApplyRulesToPastTransactionsUseCase @Inject constructor(
    private val transactionRepository: TransactionRepository,
    private val ruleRepository: RuleRepository,
    private val ruleEngine: RuleEngine,
    private val tagRepository: TagRepository,
    private val transactionLocationRepository: TransactionLocationRepository,
    private val categoryRepository: CategoryRepository
) {
    /**
     * ADD_TAG / REMOVE_TAG live in the tag table, not on the row (#748).
     * @return true when a tag was actually added or removed.
     */
    private suspend fun persistTagActions(transactionId: Long, applications: List<RuleApplication>): Boolean {
        val (add, remove) = applications.tagChanges()
        if (add.isEmpty() && remove.isEmpty()) return false
        return tagRepository.applyTagChanges(transactionId, add, remove)
    }

    private suspend fun persistLocationAction(
        transactionId: Long,
        applications: List<RuleApplication>,
        locationsByTransaction: Map<Long, Pair<Double, Double>>
    ): Boolean {
        return when (val change = applications.locationChange()) {
            is LocationRuleChange.Set -> {
                val existing = locationsByTransaction[transactionId]
                if (existing == null || existing.first != change.latitude || existing.second != change.longitude) {
                    transactionLocationRepository.saveLocation(transactionId, change.latitude, change.longitude)
                    true
                } else {
                    false
                }
            }
            LocationRuleChange.Clear -> {
                if (locationsByTransaction.containsKey(transactionId)) {
                    transactionLocationRepository.deleteLocation(transactionId)
                    true
                } else {
                    false
                }
            }
            null -> false
        }
    }

    private suspend fun loadCategoryCompatibilityCheck(): (String, TransactionType) -> Boolean {
        val categoryMap = categoryRepository.getAllCategories().first().associateBy { it.name }
        return { categoryName, type -> isCategoryNameCompatibleWithType(categoryName, categoryMap, type) }
    }

    /**
     * Apply a specific rule to all past transactions
     */
    suspend fun applyRuleToAllTransactions(
        rule: TransactionRule,
        onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): BatchApplyResult {
        val allTransactions = transactionRepository.getAllTransactionsList()
        return processTransactionsWithRule(allTransactions, rule, onProgress)
    }

    /**
     * Apply a specific rule to uncategorized transactions only
     */
    suspend fun applyRuleToUncategorizedTransactions(
        rule: TransactionRule,
        onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): BatchApplyResult {
        val uncategorizedTransactions = transactionRepository.getUncategorizedTransactions()
        return processTransactionsWithRule(uncategorizedTransactions, rule, onProgress)
    }

    /**
     * Apply all active rules to all past transactions
     */
    suspend fun applyAllActiveRulesToTransactions(
        onProgress: (processed: Int, total: Int) -> Unit = { _, _ -> }
    ): BatchApplyResult {
        val activeRules = ruleRepository.getActiveRules()
        val allTransactions = transactionRepository.getAllTransactionsList()
        val locationsByTransaction = transactionLocationRepository.getAllLocationsMap()
        val compatibilityCheck = loadCategoryCompatibilityCheck()

        var totalUpdated = 0
        var totalDeleted = 0
        val errors = mutableListOf<String>()

        allTransactions.forEachIndexed { index, transaction ->
            onProgress(index + 1, allTransactions.size)

            try {
                // Skip already deleted or frozen transactions
                if (transaction.isDeleted || transactionRepository.isTransactionFrozen(transaction)) {
                    return@forEachIndexed
                }

                // Get SMS body if available
                val smsBody = transaction.smsBody
                val location = locationsByTransaction[transaction.id]

                // Check if any rule would block this transaction
                val blockingRule = ruleEngine.shouldBlockTransaction(
                    transaction = transaction,
                    smsText = smsBody,
                    rules = activeRules,
                    location = location
                )

                if (blockingRule != null) {
                    // Soft delete the transaction
                    val deletedTransaction = transaction.copy(isDeleted = true)
                    transactionRepository.updateTransaction(deletedTransaction)
                    totalDeleted++
                } else {
                    // Apply rules to transaction
                    val (ruleResult, rawApplications) = ruleEngine.evaluateRules(
                        transaction = transaction,
                        smsText = smsBody,
                        rules = activeRules,
                        location = location,
                        categoryCompatibilityCheck = compatibilityCheck
                    )

                    // A field change is real by construction; a tag action is recorded
                    // even when it changes nothing, so ask the tag write whether it did.
                    // Otherwise the completion count disagrees with the preview.
                    // A split bill (#346) keeps its type and currency; see SplitRules.keepSplitBill.
                    // A loan-linked row keeps its money direction (#876); see LoanMath.keepLoanDirection.
                    // What it undid isn't recorded as applied.
                    val updatedTransaction = com.pennywiseai.tracker.domain.loan.LoanMath.keepLoanDirection(transaction, com.pennywiseai.tracker.domain.loan.SplitRules.keepSplitBill(transaction, ruleResult))
                    val ruleApplications = rawApplications.landedOn(updatedTransaction, ruleResult)
                    val entityChanged = ruleApplications.isNotEmpty() && updatedTransaction != transaction
                    if (entityChanged) transactionRepository.updateTransaction(updatedTransaction)
                    var tagsChanged = persistTagActions(transaction.id, ruleApplications)
                    val ruleSetsNeedsOrWants = ruleApplications.tagChanges().first.any {
                        it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true)
                    }
                    if (!ruleSetsNeedsOrWants &&
                        !transaction.category.equals(updatedTransaction.category, ignoreCase = true) &&
                        updatedTransaction.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
                    ) {
                        transactionRepository.syncMandatoryCategoryTag(listOf(transaction.id), updatedTransaction.category)
                        tagsChanged = true
                    }
                    if (ruleSetsNeedsOrWants && !updatedTransaction.isTagReviewed) {
                        transactionRepository.markTagsReviewed(listOf(transaction.id))
                    }
                    val locationChanged = persistLocationAction(transaction.id, ruleApplications, locationsByTransaction)
                    if (entityChanged || tagsChanged || locationChanged) {
                        ruleRepository.saveRuleApplications(ruleApplications)
                        totalUpdated++
                    }
                }
            } catch (e: Exception) {
                errors.add("Error processing transaction ${transaction.id}: ${e.message}")
            }
        }

        return BatchApplyResult(
            totalProcessed = allTransactions.size,
            totalUpdated = totalUpdated,
            totalDeleted = totalDeleted,
            errors = errors
        )
    }

    private suspend fun processTransactionsWithRule(
        transactions: List<TransactionEntity>,
        rule: TransactionRule,
        onProgress: (processed: Int, total: Int) -> Unit
    ): BatchApplyResult {
        val locationsByTransaction = transactionLocationRepository.getAllLocationsMap()
        val compatibilityCheck = loadCategoryCompatibilityCheck()
        var totalUpdated = 0
        var totalDeleted = 0
        val errors = mutableListOf<String>()

        transactions.forEachIndexed { index, transaction ->
            onProgress(index + 1, transactions.size)

            try {
                // Skip already deleted or frozen transactions
                if (transaction.isDeleted || transactionRepository.isTransactionFrozen(transaction)) {
                    return@forEachIndexed
                }

                // Get SMS body if available
                val smsBody = transaction.smsBody
                val location = locationsByTransaction[transaction.id]

                // Check if this transaction should be blocked
                val shouldBlock = ruleEngine.shouldBlockTransaction(
                    transaction = transaction,
                    smsText = smsBody,
                    rules = listOf(rule),
                    location = location
                ) != null

                if (shouldBlock) {
                    // Soft delete the transaction
                    val deletedTransaction = transaction.copy(isDeleted = true)
                    transactionRepository.updateTransaction(deletedTransaction)
                    totalDeleted++
                } else {
                    // Apply regular rule actions
                    val (ruleResult, rawApplications) = ruleEngine.evaluateRules(
                        transaction = transaction,
                        smsText = smsBody,
                        rules = listOf(rule),
                        location = location,
                        categoryCompatibilityCheck = compatibilityCheck
                    )

                    // A field change is real by construction; a tag action is recorded
                    // even when it changes nothing, so ask the tag write whether it did.
                    // Otherwise the completion count disagrees with the preview.
                    // A split bill (#346) keeps its type and currency; see SplitRules.keepSplitBill.
                    // A loan-linked row keeps its money direction (#876); see LoanMath.keepLoanDirection.
                    // What it undid isn't recorded as applied.
                    val updatedTransaction = com.pennywiseai.tracker.domain.loan.LoanMath.keepLoanDirection(transaction, com.pennywiseai.tracker.domain.loan.SplitRules.keepSplitBill(transaction, ruleResult))
                    val ruleApplications = rawApplications.landedOn(updatedTransaction, ruleResult)
                    val entityChanged = ruleApplications.isNotEmpty() && updatedTransaction != transaction
                    if (entityChanged) transactionRepository.updateTransaction(updatedTransaction)
                    var tagsChanged = persistTagActions(transaction.id, ruleApplications)
                    val ruleSetsNeedsOrWants = ruleApplications.tagChanges().first.any {
                        it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true)
                    }
                    if (!ruleSetsNeedsOrWants &&
                        !transaction.category.equals(updatedTransaction.category, ignoreCase = true) &&
                        updatedTransaction.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
                    ) {
                        transactionRepository.syncMandatoryCategoryTag(listOf(transaction.id), updatedTransaction.category)
                        tagsChanged = true
                    }
                    if (ruleSetsNeedsOrWants && !updatedTransaction.isTagReviewed) {
                        transactionRepository.markTagsReviewed(listOf(transaction.id))
                    }
                    val locationChanged = persistLocationAction(transaction.id, ruleApplications, locationsByTransaction)
                    if (entityChanged || tagsChanged || locationChanged) {
                        ruleRepository.saveRuleApplications(ruleApplications)
                        totalUpdated++
                    }
                }
            } catch (e: Exception) {
                errors.add("Error processing transaction ${transaction.id}: ${e.message}")
            }
        }

        return BatchApplyResult(
            totalProcessed = transactions.size,
            totalUpdated = totalUpdated,
            totalDeleted = totalDeleted,
            errors = errors
        )
    }

    /**
     * Preview what would happen if a rule were applied (without actually applying).
     * Returns pairs of (original, modified) for affected transactions,
     * plus a count of how many would be blocked.
     */
    suspend fun previewRuleApplication(
        rule: TransactionRule,
        maxSamples: Int = 20
    ): DryRunResult {
        val allTransactions = transactionRepository.getAllTransactionsList()
        // One read for every transaction's tags rather than one query per row: the
        // preview has to compare a tag rule against what is already there, or a
        // transaction that already carries the tag is reported as an update.
        val tagsByTransaction = tagRepository.observeTransactionTagNames().first()
        val locationsByTransaction = transactionLocationRepository.getAllLocationsMap()
        val compatibilityCheck = loadCategoryCompatibilityCheck()
        val diffs = mutableListOf<TransactionDiff>()
        var totalMatched = 0
        var totalWouldBlock = 0

        for (transaction in allTransactions) {
            if (transaction.isDeleted) continue

            val smsBody = transaction.smsBody
            val location = locationsByTransaction[transaction.id]

            val wouldBlock = ruleEngine.shouldBlockTransaction(
                transaction = transaction,
                smsText = smsBody,
                rules = listOf(rule),
                location = location
            ) != null

            if (wouldBlock) {
                totalWouldBlock++
                totalMatched++
                if (diffs.size < maxSamples) {
                    diffs.add(TransactionDiff(original = transaction, modified = null, isBlock = true))
                }
                continue
            }

            val (ruleResult, rawApplications) = ruleEngine.evaluateRules(
                transaction = transaction,
                smsText = smsBody,
                rules = listOf(rule),
                location = location,
                categoryCompatibilityCheck = compatibilityCheck
            )
            // Preview what apply will really write: a split bill keeps its type (#346),
            // a loan-linked row its money direction (#876).
            val updated = com.pennywiseai.tracker.domain.loan.LoanMath.keepLoanDirection(transaction, com.pennywiseai.tracker.domain.loan.SplitRules.keepSplitBill(transaction, ruleResult))
            val applications = rawApplications.landedOn(updated, ruleResult)

            // A field change is a real change by construction (the engine only records
            // one when the value differs). A tag action is recorded unconditionally,
            // so diff it against the tags the row already has: adding a tag that is
            // already present is not an update.
            val existingTags = tagsByTransaction[transaction.id].orEmpty()
            val newTags = applications.applyTagActions(existingTags)
            val tagChanges = if (newTags === existingTags) emptyList() else {
                (newTags - existingTags.toSet()).map { "+" + it } +
                    (existingTags - newTags.toSet()).map { "-" + it }
            }
            val locationChangeText = when (val locChange = applications.locationChange()) {
                is LocationRuleChange.Set -> {
                    val oldLoc = location?.let { LocationUtils.formatCoordinates(it.first, it.second) }
                    val newLoc = LocationUtils.formatCoordinates(locChange.latitude, locChange.longitude)
                    if (oldLoc == newLoc) null else "${oldLoc ?: "None"} → $newLoc"
                }
                LocationRuleChange.Clear -> {
                    val oldLoc = location?.let { LocationUtils.formatCoordinates(it.first, it.second) }
                    if (oldLoc != null) "$oldLoc → Cleared" else null
                }
                null -> null
            }
            if (updated != transaction || tagChanges.isNotEmpty() || locationChangeText != null) {
                totalMatched++
                if (diffs.size < maxSamples) {
                    diffs.add(
                        TransactionDiff(
                            original = transaction,
                            modified = updated,
                            isBlock = false,
                            tagChanges = tagChanges,
                            locationChange = locationChangeText
                        )
                    )
                }
            }
        }

        return DryRunResult(
            totalScanned = allTransactions.count { !it.isDeleted },
            totalMatched = totalMatched,
            totalWouldBlock = totalWouldBlock,
            totalWouldUpdate = totalMatched - totalWouldBlock,
            samples = diffs
        )
    }
}

data class DryRunResult(
    val totalScanned: Int,
    val totalMatched: Int,
    val totalWouldBlock: Int,
    val totalWouldUpdate: Int,
    val samples: List<TransactionDiff>
)

data class TransactionDiff(
    val original: TransactionEntity,
    val modified: TransactionEntity?,
    val isBlock: Boolean,
    /** Tag actions the rule would apply, as "+Name" / "-Name" (tags aren't on the entity). */
    val tagChanges: List<String> = emptyList(),
    /** Location change preview, e.g. "12.97160, 77.59460" or "Cleared". */
    val locationChange: String? = null
)

/**
 * These rule applications as they actually landed: when a split bill's guard
 * ([com.pennywiseai.tracker.domain.loan.SplitRules.keepSplitBill]) turned
 * [raw] into [kept], the type or amount change it undid isn't recorded, and an
 * application left with nothing is dropped.
 */
internal fun List<RuleApplication>.landedOn(kept: TransactionEntity, raw: TransactionEntity): List<RuleApplication> {
    if (kept == raw) return this
    val typeUndone = kept.transactionType != raw.transactionType
    val amountUndone = kept.amount.compareTo(raw.amount) != 0
    return mapNotNull { app ->
        val mods = app.fieldsModified.filterNot {
            (typeUndone && it.field == TransactionField.TYPE) || (amountUndone && it.field == TransactionField.AMOUNT)
        }
        if (mods.isEmpty()) null else app.copy(fieldsModified = mods)
    }
}

/** Blank, or Others under its current name; rows counting for nothing are skipped. */
fun TransactionEntity.awaitsCategoryForRules(): Boolean =
    (category.isBlank() || category == BuiltinCategoryNames.current("Others")) && countedAmount().signum() > 0
