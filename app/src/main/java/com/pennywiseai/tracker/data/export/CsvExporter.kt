package com.pennywiseai.tracker.data.export

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.opencsv.CSVWriter
import com.pennywiseai.tracker.data.database.dao.AccountBalanceDao
import com.pennywiseai.tracker.data.database.dao.GoalDao
import com.pennywiseai.tracker.data.database.dao.ProfileDao
import com.pennywiseai.tracker.data.database.dao.TagDao
import com.pennywiseai.tracker.data.database.dao.TransactionGroupDao
import com.pennywiseai.tracker.data.database.dao.TransactionLinkDao
import com.pennywiseai.tracker.data.database.dao.TransactionSplitDao
import com.pennywiseai.tracker.data.database.entity.GoalContributionEntity
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionGroupEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileWriter
import java.math.BigDecimal
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CsvExporter @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val tagDao: TagDao,
    private val transactionSplitDao: TransactionSplitDao,
    private val transactionGroupDao: TransactionGroupDao,
    private val goalDao: GoalDao,
    private val transactionLinkDao: TransactionLinkDao,
    private val accountBalanceDao: AccountBalanceDao,
    private val profileDao: ProfileDao
) {
    companion object {
        private const val PROVIDER_AUTHORITY = ".fileprovider"
        private const val EXPORT_DIR = "exports"
        val CSV_HEADER = arrayOf(
            "ID",
            "Date",
            "Time",
            "Merchant",
            "Category",
            "Type",
            "Amount",
            "Currency",
            "Bank",
            "Account",
            "Balance After",
            "Status",
            "Classification",
            "Tags",
            "Group",
            "Goal",
            "Linked ID",
            "Linked Amount",
            "Description",
            "SMS Body"
        )

        // Date and time formatters
        private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        private val fileNameFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    }

    internal data class LinkedOffset(val linkedTxnId: Long, val linkedAmount: BigDecimal)

    internal data class ExportMetadata(
        val tagsByTxnId: Map<Long, List<String>> = emptyMap(),
        val splitsByTxnId: Map<Long, List<TransactionSplitEntity>> = emptyMap(),
        val groupsById: Map<Long, TransactionGroupEntity> = emptyMap(),
        val goalsById: Map<Long, GoalEntity> = emptyMap(),
        val goalContributionsByTxnId: Map<Long, List<GoalContributionEntity>> = emptyMap(),
        val linksByTxnId: Map<Long, List<LinkedOffset>> = emptyMap(),
        val profilesById: Map<Long, ProfileEntity> = emptyMap(),
        val accountProfiles: Map<Pair<String, String>, Long> = emptyMap(),
        val dbIdToExportId: Map<Long, Int> = emptyMap()
    )

    internal suspend fun loadMetadata(transactions: List<TransactionEntity>): ExportMetadata {
        val tagsByTxnId: Map<Long, List<String>> = try {
            tagDao.getAllTransactionTagPairs().first()
                .groupBy({ it.transactionId }, { it.name })
        } catch (_: Exception) {
            emptyMap()
        }

        val splitsByTxnId: Map<Long, List<TransactionSplitEntity>> = try {
            transactionSplitDao.getAllSplits().first()
                .groupBy { it.transactionId }
        } catch (_: Exception) {
            emptyMap()
        }

        val groupsById: Map<Long, TransactionGroupEntity> = try {
            transactionGroupDao.getAllGroups().first()
                .associateBy { it.id }
        } catch (_: Exception) {
            emptyMap()
        }

        val goalsById: Map<Long, GoalEntity> = try {
            goalDao.getAllGoals().associateBy { it.id }
        } catch (_: Exception) {
            emptyMap()
        }

        val goalContributionsByTxnId: Map<Long, List<GoalContributionEntity>> = try {
            goalDao.getAllContributions()
                .filter { it.transactionId != null }
                .groupBy { it.transactionId!! }
        } catch (_: Exception) {
            emptyMap()
        }

        val linksByTxnId = HashMap<Long, MutableList<LinkedOffset>>()
        try {
            val allLinks = transactionLinkDao.getAllLinksSync()
            for (link in allLinks) {
                linksByTxnId.getOrPut(link.expenseId) { mutableListOf() }
                    .add(LinkedOffset(link.incomeId, link.expenseAmount))
                linksByTxnId.getOrPut(link.incomeId) { mutableListOf() }
                    .add(LinkedOffset(link.expenseId, link.incomeAmount))
            }
        } catch (_: Exception) {
            // ignore
        }

        val profilesById: Map<Long, ProfileEntity> = try {
            profileDao.getAllProfiles().associateBy { it.id }
        } catch (_: Exception) {
            emptyMap()
        }

        val accountProfiles = HashMap<Pair<String, String>, Long>()
        try {
            val balances = accountBalanceDao.getAllLatestBalancesOnce()
            for (bal in balances) {
                val bank = bal.bankName
                val acc = bal.accountLast4
                if (bank.isNotBlank() && acc.isNotBlank()) {
                    accountProfiles[bank to acc] = bal.profileId
                }
            }
        } catch (_: Exception) {
            // ignore
        }

        val dbIdToExportId = transactions.mapIndexed { index, txn ->
            txn.id to (index + 1)
        }.toMap()

        return ExportMetadata(
            tagsByTxnId = tagsByTxnId,
            splitsByTxnId = splitsByTxnId,
            groupsById = groupsById,
            goalsById = goalsById,
            goalContributionsByTxnId = goalContributionsByTxnId,
            linksByTxnId = linksByTxnId,
            profilesById = profilesById,
            accountProfiles = accountProfiles,
            dbIdToExportId = dbIdToExportId
        )
    }

    /**
     * Exports transactions to CSV file with progress updates.
     * If [passphrase] is provided, packages the CSV into a password-protected ZIP (AES-256).
     * @param transactions List of transactions to export
     * @param fileName Optional custom filename (without extension)
     * @param passphrase Optional passphrase to protect export
     * @return Flow emitting progress updates and final Uri
     */
    fun exportTransactions(
        transactions: List<TransactionEntity>,
        fileName: String? = null,
        passphrase: String? = null
    ): Flow<ExportResult> = flow {
        emit(ExportResult.Progress(0f, "Preparing export..."))

        try {
            // Prepare export directory
            val exportDir = File(context.cacheDir, EXPORT_DIR)
            if (!exportDir.exists()) {
                exportDir.mkdirs()
            }

            // Clean up old export files (older than 24 hours)
            cleanOldExports(exportDir)

            // Generate filename
            val timestamp = LocalDateTime.now().format(fileNameFormatter)
            val finalFileName = fileName ?: "transactions_$timestamp"
            val file = File(exportDir, "$finalFileName.csv")

            emit(ExportResult.Progress(0.1f, "Loading transaction metadata..."))
            val metadata = loadMetadata(transactions)

            emit(ExportResult.Progress(0.2f, "Creating CSV file..."))

            // Write CSV using OpenCSV for proper escaping
            FileWriter(file).use { fileWriter ->
                CSVWriter(fileWriter).use { csvWriter ->
                    csvWriter.writeNext(CSV_HEADER)

                    // Write transactions with progress updates
                    val totalTransactions = transactions.size
                    transactions.forEachIndexed { index, transaction ->
                        csvWriter.writeNext(transaction.toCsvRow(index + 1, metadata))

                        // Update progress (20% to 90% for writing)
                        val progress = 0.2f + (0.7f * (index + 1) / totalTransactions)
                        if (index % 100 == 0 || index == totalTransactions - 1) {
                            emit(ExportResult.Progress(
                                progress,
                                "Exporting ${index + 1} of $totalTransactions transactions..."
                            ))
                        }
                    }
                }
            }

            emit(ExportResult.Progress(0.95f, "Finalizing export..."))

            val finalFileToShare = if (!passphrase.isNullOrBlank()) {
                val zipFile = File(exportDir, "$finalFileName.zip")
                if (zipFile.exists()) zipFile.delete()
                val zip = ZipFile(zipFile, passphrase.toCharArray())
                val params = ZipParameters().apply {
                    isEncryptFiles = true
                    encryptionMethod = EncryptionMethod.AES
                    aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                    compressionMethod = CompressionMethod.DEFLATE
                }
                zip.addFile(file, params)
                file.delete()
                zipFile
            } else {
                file
            }

            // Generate content URI for sharing
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}$PROVIDER_AUTHORITY",
                finalFileToShare
            )

            emit(ExportResult.Progress(1.0f, "Export complete!"))
            emit(ExportResult.Success(
                uri = uri,
                fileName = finalFileToShare.name,
                transactionCount = transactions.size,
                fileSizeBytes = finalFileToShare.length()
            ))

        } catch (e: Exception) {
            emit(ExportResult.Error(
                message = "Failed to export transactions: ${e.message}",
                exception = e
            ))
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Exports transactions directly to file (blocking version for simple use cases)
     */
    suspend fun exportTransactionsToFile(
        transactions: List<TransactionEntity>,
        fileName: String? = null
    ): Uri = withContext(Dispatchers.IO) {
        val exportDir = File(context.cacheDir, EXPORT_DIR)
        if (!exportDir.exists()) {
            exportDir.mkdirs()
        }

        val timestamp = LocalDateTime.now().format(fileNameFormatter)
        val finalFileName = fileName ?: "transactions_$timestamp"
        val file = File(exportDir, "$finalFileName.csv")

        val metadata = loadMetadata(transactions)

        FileWriter(file).use { fileWriter ->
            CSVWriter(fileWriter).use { csvWriter ->
                csvWriter.writeNext(CSV_HEADER)

                // Write transactions
                transactions.forEachIndexed { index, transaction ->
                    csvWriter.writeNext(transaction.toCsvRow(index + 1, metadata))
                }
            }
        }

        FileProvider.getUriForFile(
            context,
            "${context.packageName}$PROVIDER_AUTHORITY",
            file
        )
    }

    /**
     * Cleans up old export files older than 24 hours
     */
    private fun cleanOldExports(exportDir: File) {
        val oneDayAgo = System.currentTimeMillis() - (24 * 60 * 60 * 1000)
        exportDir.listFiles()?.forEach { file ->
            if (file.lastModified() < oneDayAgo) {
                file.delete()
            }
        }
    }

    internal fun TransactionEntity.toCsvRow(
        exportId: Int,
        metadata: ExportMetadata
    ): Array<String> {
        val splits = metadata.splitsByTxnId[id].orEmpty()
        val categoryStr = if (splits.size > 1) {
            splits.joinToString(" | ") { "${it.category} (${it.amount})" }
        } else if (splits.size == 1) {
            splits[0].category
        } else {
            category
        }

        val statusStr = if (isRecurring) "Recurring" else "One-time"

        val accountDefaultProfile = if (bankName != null && accountNumber != null) {
            metadata.accountProfiles[bankName to accountNumber]
        } else {
            null
        }
        val effectiveProfileId = profileId ?: accountDefaultProfile ?: ProfileEntity.PERSONAL_ID
        val classificationStr = metadata.profilesById[effectiveProfileId]?.name
            ?: if (effectiveProfileId == ProfileEntity.BUSINESS_ID) "Business" else "Personal"

        val tagsStr = metadata.tagsByTxnId[id].orEmpty().joinToString(", ")
        val groupStr = groupId?.let { metadata.groupsById[it]?.name } ?: ""

        val goalContributions = metadata.goalContributionsByTxnId[id].orEmpty()
        val goalStr = goalContributions.joinToString(", ") { c ->
            val name = metadata.goalsById[c.goalId]?.name ?: "Goal"
            "$name (${c.amount})"
        }

        val links = metadata.linksByTxnId[id].orEmpty()
        val linkedIdStr = links.joinToString(", ") { l ->
            metadata.dbIdToExportId[l.linkedTxnId]?.toString() ?: "#${l.linkedTxnId} (external)"
        }
        val linkedAmountStr = links.joinToString(", ") { l ->
            l.linkedAmount.toString()
        }

        return arrayOf(
            exportId.toString(),
            dateTime.format(dateFormatter),
            dateTime.format(timeFormatter),
            merchantName,
            categoryStr,
            transactionType.exportLabel(),
            amount.toString(),
            currency,
            bankName ?: "",
            accountNumber ?: "",
            balanceAfter?.toString() ?: "",
            statusStr,
            classificationStr,
            tagsStr,
            groupStr,
            goalStr,
            linkedIdStr,
            linkedAmountStr,
            description ?: "",
            smsBody ?: ""
        )
    }

    private fun TransactionType.exportLabel(): String = when (this) {
        TransactionType.INCOME -> "Income"
        TransactionType.EXPENSE -> "Expense"
        TransactionType.CREDIT -> "Credit Card"
        TransactionType.TRANSFER -> "Transfer"
        TransactionType.INVESTMENT -> "Investment"
    }
}

/**
 * Sealed class representing export results
 */
sealed class ExportResult {
    data class Progress(
        val progress: Float, // 0.0 to 1.0
        val message: String
    ) : ExportResult()

    data class Success(
        val uri: Uri,
        val fileName: String,
        val transactionCount: Int,
        val fileSizeBytes: Long
    ) : ExportResult()

    data class Error(
        val message: String,
        val exception: Exception? = null
    ) : ExportResult()
}
