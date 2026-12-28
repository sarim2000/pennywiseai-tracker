package com.pennywiseai.tracker.data.csv

import android.content.Context
import android.net.Uri
import android.util.Log
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.data.statement.ImportRules
import com.pennywiseai.tracker.data.statement.ImportRulesSource
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Imports historical transactions from a CSV in PennyWise's own export format
 * (see [CsvTransactionImporter]). Opens the picked [Uri] via the ContentResolver,
 * parses it, dedups the parsed rows against what's already in the DB (by the
 * deterministic import hash) and inserts the rest. A row without a category
 * of its own ("Others") gets the learned merchant category and the user's
 * rules; block rules apply to every row. A manual account's balance follows
 * its new rows.
 *
 * Free feature (onboarding/migration) — not gated behind Pro.
 */
@Singleton
class ImportCsvUseCase @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val importer: CsvTransactionImporter,
    private val transactionRepository: TransactionRepository,
    private val userPreferencesRepository: CurrencyPreferences,
    private val importRules: ImportRulesSource,
    private val database: PennyWiseDatabase,
    private val accountBalanceRepository: AccountBalanceRepository
) {

    sealed class Result {
        data class Success(
            val imported: Int,
            val skippedDuplicate: Int,
            val failed: Int,
            val blockedByRules: Int = 0
        ) : Result()

        data class Error(val message: String) : Result()
    }

    suspend fun execute(uri: Uri): Result = withContext(Dispatchers.IO) {
        try {
            val baseCurrency = userPreferencesRepository.baseCurrency.first()
            val parseResult = context.contentResolver.openInputStream(uri)?.use { inputStream ->
                BufferedReader(InputStreamReader(inputStream)).use { reader ->
                    importer.parse(reader, baseCurrency)
                }
            } ?: return@withContext Result.Error("Failed to read the selected file")

            // A structural problem (e.g. wrong file / missing required columns)
            // yields no rows and a reason — surface it instead of a bare "Imported 0".
            if (parseResult.transactions.isEmpty() && parseResult.failureReasons.isNotEmpty()) {
                return@withContext Result.Error(parseResult.failureReasons.first())
            }

            // Dedup against existing rows: by hash (a row this file or an older import
            // of it stored, even if edited since) and by content (an SMS or hand-added
            // entry, #1804) — batch queries for the whole file, not a per-row lookup.
            // Rows the file repeats are separate entries: each needs its own match in
            // the app to be skipped. The
            // lookups, the rules and the write share one transaction: a row saved
            // meanwhile is a duplicate, and a rule deleted meanwhile can't be
            // recorded against the new rows (its history row would break the batch).
            val parsed = parseResult.transactions
            val (imported, skippedDuplicate, blocked) = if (parsed.isEmpty()) Triple(0, 0, 0) else database.withTransaction {
                // Stored hash -> that row's bank. The hash from before #1804 has no bank in
                // it: it marks a duplicate only when the stored row's bank is this row's.
                val stored = transactionRepository
                    .getBanksByHash(parsed.flatMap { listOf(it.transactionHash, CsvTransactionImporter.legacyHash(it)) })
                // How many entries the app holds under each content key, in the file's days.
                val inApp = transactionRepository
                    .getImportMatchKeys(parsed.minOf { it.dateTime }, parsed.maxOf { it.dateTime })
                    .groupingBy { it }.eachCount().toMutableMap()
                val toInsert = mutableListOf<TransactionEntity>()
                val oldHashesUsed = HashSet<String>()
                var duplicates = 0

                for (transaction in parsed) {
                    val key = CsvTransactionImporter.contentKey(transaction)
                    val matches = inApp[key] ?: 0
                    // Whichever way a row is found, it uses up its content match too, so a twin after it still imports.
                    if (matches > 0) inApp[key] = matches - 1
                    // An old hash stands for the one row stored under it: the older import kept one of a file's twins.
                    val old = CsvTransactionImporter.legacyHash(transaction)
                    val storedBefore1804 = old in stored &&
                        CsvTransactionImporter.bankKey(stored[old]) == CsvTransactionImporter.bankKey(transaction.bankName) &&
                        oldHashesUsed.add(old)
                    if (matches > 0 || storedBefore1804 || transaction.transactionHash in stored) {
                        duplicates++
                        continue
                    }
                    toInsert.add(transaction)
                }

                val (kept, blockedCount) = applyRules(toInsert, importRules.load())
                val rows = kept.map { it.entity }
                // A manual account's opening is pinned before its rows land, so the
                // recompute adds them instead of absorbing them into the opening.
                accountBalanceRepository.pinManualOpenings(*rows.toTypedArray())
                val ids = if (rows.isEmpty()) emptyList() else transactionRepository.insertTransactions(rows)
                ids.zip(kept).forEach { (id, row) -> importRules.record(id, row.applications) }
                // A row the database ignored (-1: its hash is already there) is a duplicate.
                val inserted = ids.zip(rows).filter { (id, _) -> id != -1L }.map { (_, row) -> row }
                accountBalanceRepository.recomputeManualBalances(inserted)
                Triple(inserted.size, duplicates + ids.count { it == -1L }, blockedCount)
            }

            Result.Success(
                imported = imported,
                skippedDuplicate = skippedDuplicate,
                failed = parseResult.failedCount,
                blockedByRules = blocked
            )
        } catch (e: Exception) {
            Log.e("ImportCsvUseCase", "CSV import failed", e)
            // The caller shows a plain message; an exception's text is not one.
            throw e
        }
    }

    internal companion object {
        /** The rows [rules] keep, and how many they blocked. The file's own category wins. */
        fun applyRules(rows: List<TransactionEntity>, rules: ImportRules): Pair<List<ImportRules.Outcome.Kept>, Int> {
            var blocked = 0
            // Others under either name: a file exported after the user renamed it carries the new one.
            val others = com.pennywiseai.tracker.data.database.entity.BuiltinCategoryNames.current(CsvTransactionImporter.DEFAULT_CATEGORY)
            val uncategorized = setOf(CsvTransactionImporter.DEFAULT_CATEGORY, others)
            val kept = rows.mapNotNull { raw ->
                // Rules and the saved row see it under its current name, as a blank cell already is.
                val row = if (raw.category in uncategorized) raw.copy(category = others) else raw
                when (val outcome = rules.apply(row, categorize = row.category == others)) {
                    ImportRules.Outcome.Blocked -> null.also { blocked++ }
                    is ImportRules.Outcome.Kept -> outcome
                }
            }
            return kept to blocked
        }
    }
}
