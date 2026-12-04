package com.pennywiseai.shared.domain.usecase

import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.data.repository.SharedCategoryRepository
import com.pennywiseai.shared.data.repository.SharedMerchantMappingRepository
import com.pennywiseai.shared.data.repository.SharedRuleRepository
import com.pennywiseai.shared.data.repository.SharedTransactionRepository
import com.pennywiseai.shared.data.statement.SharedParsedStatementTransaction
import com.pennywiseai.shared.data.statement.SharedStatementCandidate
import com.pennywiseai.shared.data.statement.SharedStatementCandidate.Companion.MATCH_WINDOW
import com.pennywiseai.shared.data.statement.SharedStatementImportResult
import com.pennywiseai.shared.data.statement.SharedStatementParserFactory
import com.pennywiseai.shared.data.statement.SharedStatementPreview
import com.pennywiseai.shared.data.statement.SharedStatementPreviewRow
import com.pennywiseai.shared.data.statement.StatementRulesChanged
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.mapping.SharedCategoryMapping
import com.pennywiseai.shared.domain.merchants.MerchantClassifier
import com.pennywiseai.shared.domain.rules.RuleAccountIdentity
import com.pennywiseai.shared.domain.rules.RuleCalendarTime
import com.pennywiseai.shared.domain.rules.RuleTextEvidence
import com.pennywiseai.shared.domain.rules.SharedRuleEvaluator
import kotlinx.coroutines.flow.first
import kotlinx.datetime.TimeZone

internal class ImportStatementUseCase(
    private val transactionRepository: SharedTransactionRepository,
    private val ruleRepository: SharedRuleRepository?,
    private val merchantMappingRepository: SharedMerchantMappingRepository?,
    private val categoryRepository: SharedCategoryRepository?,
    private val references: suspend (String) -> List<SharedTransaction>,
    private val write: suspend (List<SharedStatementCandidate>, Long) -> Int
) {
    suspend fun previewText(statementText: String): SharedStatementPreview {
        val parser = SharedStatementParserFactory.getParser(statementText)
            ?: return SharedStatementPreview(emptyList(), "Unsupported PDF statement layout.")
        val rows = parser.parse(statementText)
        val invalid = (parser.recognizedRows(statementText, rows.size) - rows.size).coerceAtLeast(0)
        if (rows.isEmpty()) return SharedStatementPreview(emptyList(), "No readable transactions found in the statement.", invalid)
        return previewRows(rows, invalidRows = invalid)
    }

    suspend fun previewRows(
        rows: List<SharedParsedStatementTransaction>,
        invalidRows: Int
    ): SharedStatementPreview {
        val rules = ruleRepository?.observeRules()?.first().orEmpty()
        val categoryKinds = categoryRepository?.observeCategories()?.first().orEmpty().associate { it.name to it.isIncome }
        val prepared = mutableListOf<SharedStatementPreviewRow>()
        val occurrences = mutableMapOf<String, Int>()
        val documentReferences = mutableMapOf<String, MutableList<SharedTransaction>>()
        val now = currentTimeMillis()
        val zone = TimeZone.currentSystemDefault()

        for (parsed in rows.filter { it.amountMinor > 0 }) {
            val currency = parsed.currency.uppercase()
            val merchant = parsed.merchant?.takeIf { it.isNotBlank() } ?: "Unknown Merchant"
            val reference = parsed.reference?.trim()?.takeIf { it.length >= 6 && it.any { char -> char in '0'..'9' } }
            val hashKey = fingerprint(parsed, currency, merchant)
            val occurrence = occurrences.getOrElse(hashKey) { 0 } + 1
            occurrences[hashKey] = occurrence
            val legacyHash = parsed.takeIf { it.usesLegacyPdfHash && occurrence == 1 }?.run {
                "${rawText.take(120)}|$amountMinor|$timestampEpochMillis".hashCode().toString()
            }

            // An exported category is the user's existing choice. For a statement,
            // use the learned mapping first and then the user's active rules.
            val originalCategory = parsed.category ?: merchantMappingRepository?.getByMerchant(merchant)?.category
                ?.takeIf { MerchantClassifier.canApply(merchant, categoryKinds[it], parsed.transactionType.name) }
                ?: SharedCategoryMapping.determineCategory(merchant, parsed.transactionType.name)
            val ruleLocalTimestamp = RuleCalendarTime.storedOrDate(parsed.ruleLocalTimestamp, parsed.timestampEpochMillis, zone)
            val subject = SharedRuleEvaluator.Subject(
                merchant, parsed.bankName, originalCategory, parsed.transactionType.name, parsed.amountMinor, currency, ruleLocalTimestamp,
                accountKey = RuleAccountIdentity.ledgerKey(parsed.bankName, parsed.accountLast4)
            )
            val text = RuleTextEvidence.localNote(parsed.note)
            val blocked = SharedRuleEvaluator.blocksBankCapture(rules, subject, text)
            val adjustment = if (blocked || parsed.preserveClassification) null else SharedRuleEvaluator.firstMatch(rules, subject, text)
            val type = adjustment?.transactionType?.let { raw -> SharedTransactionType.entries.firstOrNull { it.name == raw } }
                ?: parsed.transactionType
            val category = adjustment?.category ?: originalCategory

            val transaction = SharedTransaction(
                amountMinor = parsed.amountMinor,
                merchantName = merchant,
                category = category,
                transactionType = type,
                occurredAtEpochMillis = parsed.timestampEpochMillis,
                note = parsed.note,
                currency = currency,
                transactionHash = "statement2:$hashKey:$occurrence",
                reference = reference ?: parsed.reference,
                bankName = parsed.bankName,
                accountLast4 = parsed.accountLast4,
                balanceAfterMinor = parsed.balanceAfterMinor,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
                ruleLocalTimestamp = ruleLocalTimestamp
            )
            val candidate = SharedStatementCandidate(
                transaction, legacyHash, parsed.transactionType.name, reference, adjustment?.application(subject, transaction),
                ruleSubject = subject, blockedAtPreview = blocked
            )
            if (blocked) {
                // Keep the source occurrence and position. A blocked row cannot reserve a reference
                // that would hide a later eligible row in the same document.
                prepared += SharedStatementPreviewRow(prepared.size, candidate, false, false, parsed.sourceRow)
                continue
            }
            val existingReferences = if (reference == null) emptyList() else references(reference)
            val confirmed = transactionRepository.getByHash(checkNotNull(transaction.transactionHash)) != null ||
                (legacyHash != null && transactionRepository.getByHash(legacyHash) != null) ||
                existingReferences.any(candidate::matchesReference) ||
                (reference != null && documentReferences[reference].orEmpty().any(candidate::matchesReference))
            val possible = !confirmed && (
                // Older GPay imports gave rows the import date instead of the payment date.
                existingReferences.any(candidate::samePayment) ||
                    transactionRepository.getByAmountAndDate(
                        parsed.amountMinor,
                        currency,
                        parsed.timestampEpochMillis - MATCH_WINDOW,
                        parsed.timestampEpochMillis + MATCH_WINDOW
                    ).any { existing ->
                        !existing.isDeleted && existing.normalizedMerchant() == transaction.normalizedMerchant() &&
                            candidate.matchesReference(existing) &&
                            (reference == null || existing.reference.isNullOrBlank())
                    }
                )

            prepared += SharedStatementPreviewRow(prepared.size, candidate, confirmed, possible, parsed.sourceRow)
            if (reference != null) documentReferences.getOrPut(reference) { mutableListOf() }.add(transaction)
        }

        return SharedStatementPreview(prepared, invalidRows = invalidRows + rows.size - prepared.size)
    }

    suspend fun commit(preview: SharedStatementPreview, selectedIndices: List<Int>): SharedStatementImportResult {
        val selected = selectedIndices.toHashSet()
        val candidates = preview.rows.filter { it.index in selected && !it.isDuplicate && !it.isBlocked }.map { it.candidate }
        if (candidates.isEmpty()) return SharedStatementImportResult.Error("Select a transaction to import.")
        return try {
            val imported = write(candidates, currentTimeMillis())
            SharedStatementImportResult.Success(imported, candidates.size - imported, candidates.size)
        } catch (changed: StatementRulesChanged) {
            SharedStatementImportResult.RulesChanged(preview.withBlockedRows(changed.blocked))
        }

        return SharedStatementPreview(prepared, invalidRows = invalidRows + rows.size - prepared.size)
    }

    private fun fingerprint(parsed: SharedParsedStatementTransaction, currency: String, merchant: String): String {
        val fields = listOf(
            currency, parsed.amountMinor.toString(), parsed.transactionType.name,
            parsed.timestampEpochMillis.toString(), merchant,
            parsed.bankName.orEmpty(), parsed.accountLast4.orEmpty(),
            parsed.reference.orEmpty(), parsed.note.orEmpty()
        )
        // Length-delimit each field so strings containing separators can't collide structurally.
        // The occurrence number keeps distinct records with identical visible fields.
        var hash = 14695981039346656037uL
        for (byte in fields.joinToString("") { "${it.length}:$it" }.encodeToByteArray()) {
            hash = (hash xor byte.toUByte().toULong()) * 1099511628211uL
        }
        return hash.toString(16)
    }

    private fun SharedTransaction.normalizedMerchant(): String =
        merchantName.lowercase().filter { it.isLetterOrDigit() }
}
