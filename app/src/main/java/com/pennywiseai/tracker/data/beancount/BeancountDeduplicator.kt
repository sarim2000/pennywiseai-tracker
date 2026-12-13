package com.pennywiseai.tracker.data.beancount

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class BeancountDeduplicator @Inject constructor() {

    sealed class MatchResult {
        data class New(val candidate: TransactionEntity) : MatchResult()
        data class DuplicateToUpdate(val existing: TransactionEntity, val updated: TransactionEntity, val changesDescription: List<String>) : MatchResult()
        data class UnchangedDuplicate(val existing: TransactionEntity) : MatchResult()
    }

    data class CandidateData(
        val date: LocalDate,
        val time: LocalTime?,
        val payee: String,
        val category: String,
        val transactionType: TransactionType,
        val amount: BigDecimal,
        val currency: String,
        val bankName: String,
        val accountNumber: String?,
        val reference: String?,
        val description: String?,
        val smsSender: String?,
        val smsBody: String?,
        val metadata: Map<String, String>,
        val tags: Set<String>,
        val excludedFromAnalytics: Boolean = false,
        val isRecurring: Boolean = false,
        val profileId: Long? = null,
        val isDuplicate: Boolean = false
    )

    fun matchCandidate(
        candidate: CandidateData,
        existingTransactions: List<TransactionEntity>
    ): MatchResult {
        // 1. Tier 1: Explicit ID or Hash match
        val explicitId = candidate.metadata["id"]?.toLongOrNull() ?: candidate.metadata["pennywise_id"]?.toLongOrNull()
        if (explicitId != null) {
            val matched = existingTransactions.firstOrNull { it.id == explicitId }
            if (matched != null) return evaluateMerge(matched, candidate)
        }

        val explicitHash = candidate.metadata["transaction_hash"]
            ?: candidate.metadata["pennywise_hash"]
            ?: candidate.metadata["hash"]
        if (!explicitHash.isNullOrBlank()) {
            val matched = existingTransactions.firstOrNull { it.transactionHash == explicitHash }
            if (matched != null) return evaluateMerge(matched, candidate)
        }

        val uuid = candidate.metadata["uuid"] ?: candidate.metadata["import_uuid"]
        if (!uuid.isNullOrBlank()) {
            val matched = existingTransactions.firstOrNull {
                it.transactionHash == uuid || it.transactionHash == "IMPORT_$uuid"
            }
            if (matched != null) return evaluateMerge(matched, candidate)
        }

        // 2. Tier 2: Payment Network Reference (12-digit UPI / IMPS UTR)
        val netRef = candidate.reference
            ?: candidate.metadata["networkReferenceId"]
            ?: candidate.metadata["ref"]
            ?: candidate.metadata["rrn"]
            ?: candidate.metadata["utr"]
            ?: candidate.metadata["upi_ref"]

        if (!netRef.isNullOrBlank() && netRef.length >= 10) {
            val matched = existingTransactions.firstOrNull { existing ->
                if ((existing.duplicateOfId != null) != candidate.isDuplicate) return@firstOrNull false
                if (existing.reference.isNullOrBlank()) return@firstOrNull false
                if (existing.reference != netRef) return@firstOrNull false
                if (existing.amount.compareTo(candidate.amount) != 0) return@firstOrNull false
                if (!existing.currency.equals(candidate.currency, ignoreCase = true)) return@firstOrNull false

                val candidateDateTime = LocalDateTime.of(candidate.date, candidate.time ?: LocalTime.MIDNIGHT)
                val hoursDiff = abs(Duration.between(candidateDateTime, existing.dateTime).toHours())
                hoursDiff <= 48
            }
            if (matched != null) return evaluateMerge(matched, candidate)
        }

        // 3. Tier 3: Heuristic Content Match
        val heuristicMatched = existingTransactions.firstOrNull { existing ->
            if ((existing.duplicateOfId != null) != candidate.isDuplicate) return@firstOrNull false
            // Amount & currency must match exactly
            if (existing.amount.compareTo(candidate.amount) != 0) return@firstOrNull false
            if (!existing.currency.equals(candidate.currency, ignoreCase = true)) return@firstOrNull false

            // Date within +/- 1 day
            val dayDiff = abs(ChronoUnit.DAYS.between(candidate.date, existing.dateTime.toLocalDate()))
            if (dayDiff > 1) return@firstOrNull false

            // Bank account check
            val bankMatches = accountsMatch(candidate.accountNumber, existing.accountNumber) &&
                (candidate.bankName.isBlank() || existing.bankName.isNullOrBlank() || existing.bankName.equals(candidate.bankName, ignoreCase = true))
            if (!bankMatches) return@firstOrNull false

            // Merchant / Payee similarity
            isMerchantSimilar(candidate.payee, existing.merchantName)
        }

        if (heuristicMatched != null) {
            return evaluateMerge(heuristicMatched, candidate)
        }

        // No match found -> Brand New Transaction
        val candidateDateTime = LocalDateTime.of(candidate.date, candidate.time ?: LocalTime.MIDNIGHT)
        val candidateHash = candidate.metadata["hash"]
            ?: candidate.metadata["transaction_hash"]
            ?: candidate.metadata["pennywise_hash"]
            ?: generateDeterministicHash(candidateDateTime, candidate.amount, candidate.currency, candidate.payee)
        val newEntity = TransactionEntity(
            id = 0,
            amount = candidate.amount,
            merchantName = candidate.payee.ifBlank { "Unknown" },
            category = candidate.category.ifBlank { "General" },
            transactionType = candidate.transactionType,
            dateTime = candidateDateTime,
            description = candidate.description,
            smsBody = candidate.smsBody,
            bankName = candidate.bankName.ifBlank { null },
            smsSender = candidate.smsSender,
            accountNumber = candidate.accountNumber,
            reference = candidate.reference,
            transactionHash = candidateHash,
            currency = candidate.currency,
            excludedFromAnalytics = candidate.excludedFromAnalytics,
            isRecurring = candidate.isRecurring,
            profileId = candidate.profileId,
            createdAt = LocalDateTime.now(),
            updatedAt = LocalDateTime.now()
        )
        return MatchResult.New(newEntity)
    }

    private fun evaluateMerge(
        existing: TransactionEntity,
        candidate: CandidateData
    ): MatchResult {
        val changes = mutableListOf<String>()

        var newMerchant = existing.merchantName
        if (candidate.payee.isNotBlank() && (existing.merchantName.isBlank() || existing.merchantName.equals("Unknown", ignoreCase = true))) {
            newMerchant = candidate.payee
            changes.add("Merchant: '${existing.merchantName}' -> '$newMerchant'")
        }

        var newDescription = existing.description
        if (!candidate.description.isNullOrBlank() && candidate.description != existing.description) {
            newDescription = candidate.description
            changes.add("Note: '$newDescription'")
        }

        var newReference = existing.reference
        if (!candidate.reference.isNullOrBlank() && existing.reference.isNullOrBlank()) {
            newReference = candidate.reference
            changes.add("Reference: '$newReference'")
        }

        var newSmsSender = existing.smsSender
        if (!candidate.smsSender.isNullOrBlank() && existing.smsSender.isNullOrBlank()) {
            newSmsSender = candidate.smsSender
            changes.add("SMS Sender: '$newSmsSender'")
        }

        var newSmsBody = existing.smsBody
        if (!candidate.smsBody.isNullOrBlank() && existing.smsBody.isNullOrBlank()) {
            newSmsBody = candidate.smsBody
            changes.add("SMS Body added")
        }

        var newExcluded = existing.excludedFromAnalytics
        if (candidate.excludedFromAnalytics && !existing.excludedFromAnalytics) {
            newExcluded = true
            changes.add("Excluded from analytics: true")
        }

        var newRecurring = existing.isRecurring
        if (candidate.isRecurring && !existing.isRecurring) {
            newRecurring = true
            changes.add("Status: Recurring")
        }

        var newProfileId = existing.profileId
        if (candidate.profileId != null && existing.profileId != candidate.profileId) {
            newProfileId = candidate.profileId
            changes.add("Classification updated")
        }

        if (changes.isEmpty()) {
            return MatchResult.UnchangedDuplicate(existing)
        }

        val updatedEntity = existing.copy(
            merchantName = newMerchant,
            description = newDescription,
            reference = newReference,
            smsSender = newSmsSender,
            smsBody = newSmsBody,
            excludedFromAnalytics = newExcluded,
            isRecurring = newRecurring,
            profileId = newProfileId,
            updatedAt = LocalDateTime.now()
        )
        return MatchResult.DuplicateToUpdate(existing, updatedEntity, changes)
    }

    private fun accountsMatch(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return true
        return a == b
    }

    private fun isMerchantSimilar(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return true
        val cleanA = a.lowercase().trim()
        val cleanB = b.lowercase().trim()
        if (cleanA == cleanB) return true
        if (cleanA.contains(cleanB) || cleanB.contains(cleanA)) return true

        // Check token overlap
        val tokensA = cleanA.split(" ", "-", "_").filter { it.length > 2 }
        val tokensB = cleanB.split(" ", "-", "_").filter { it.length > 2 }
        return tokensA.any { it in tokensB }
    }

    private fun generateDeterministicHash(
        dateTime: LocalDateTime,
        amount: BigDecimal,
        currency: String,
        payee: String
    ): String {
        val raw = "BEANCOUNT_${dateTime}_${amount.toPlainString()}_${currency}_$payee"
        return java.security.MessageDigest.getInstance("MD5")
            .digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
