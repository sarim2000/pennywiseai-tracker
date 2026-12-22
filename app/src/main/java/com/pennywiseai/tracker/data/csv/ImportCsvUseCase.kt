package com.pennywiseai.tracker.data.csv

import android.content.Context
import android.net.Uri
import android.util.Log
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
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
 * deterministic import hash) and inserts the rest.
 *
 * Free feature (onboarding/migration) — not gated behind Pro.
 */
@Singleton
class ImportCsvUseCase @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val importer: CsvTransactionImporter,
    private val transactionRepository: TransactionRepository,
    private val userPreferencesRepository: UserPreferencesRepository
) {

    sealed class Result {
        data class Success(
            val imported: Int,
            val skippedDuplicate: Int,
            val failed: Int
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

            // Dedup against existing rows: by hash (even if edited since) and by content
            // (so importing an export skips SMS and hand-added entries, #1804). Repeated
            // rows inside the same file are kept as separate entries.
            val parsed = parseResult.transactions
            val toInsert = mutableListOf<TransactionEntity>()
            var skippedDuplicate = 0

            if (parsed.isNotEmpty()) {
                val stored = transactionRepository.getBanksByHash(
                    parsed.flatMap { listOf(it.transactionHash, CsvTransactionImporter.legacyHash(it)) }
                )
                val inApp = transactionRepository
                    .getImportMatchKeys(parsed.minOf { it.dateTime }, parsed.maxOf { it.dateTime })
                    .groupingBy { it }.eachCount().toMutableMap()
                val oldHashesUsed = HashSet<String>()

                for (transaction in parsed) {
                    val key = CsvTransactionImporter.contentKey(transaction)
                    val matches = inApp[key] ?: 0
                    if (matches > 0) inApp[key] = matches - 1
                    val old = CsvTransactionImporter.legacyHash(transaction)
                    val storedBefore1804 = old in stored &&
                        CsvTransactionImporter.bankKey(stored[old]) == CsvTransactionImporter.bankKey(transaction.bankName) &&
                        oldHashesUsed.add(old)
                    if (matches > 0 || storedBefore1804 || transaction.transactionHash in stored) {
                        skippedDuplicate++
                        continue
                    }
                    toInsert.add(transaction)
                }
            }

            if (toInsert.isNotEmpty()) {
                transactionRepository.insertTransactions(toInsert)
            }

            Result.Success(
                imported = toInsert.size,
                skippedDuplicate = skippedDuplicate,
                failed = parseResult.failedCount
            )
        } catch (e: Exception) {
            Log.e("ImportCsvUseCase", "CSV import failed", e)
            Result.Error("Import failed: ${e.message}")
        }
    }
}
