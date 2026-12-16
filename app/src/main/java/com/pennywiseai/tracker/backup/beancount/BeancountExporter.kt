package com.pennywiseai.tracker.backup.beancount

import android.content.Context
import com.pennywiseai.shared.data.bootstrap.DefaultCategoryData
import com.pennywiseai.tracker.data.backup.BackupReceipts
import com.pennywiseai.tracker.data.beancount.BeancountSerializer
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.domain.security.GpgEncryption
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BeancountExporter internal constructor(
    private val database: PennyWiseDatabase?,
    private val context: Context?,
    private val userPreferencesRepository: UserPreferencesRepository?,
    @Suppress("UNUSED_PARAMETER") marker: Any?
) {
    @Inject
    constructor(
        database: PennyWiseDatabase,
        @ApplicationContext context: Context,
        userPreferencesRepository: UserPreferencesRepository
    ) : this(database, context, userPreferencesRepository, null)

    constructor() : this(null, null, null, null)

    sealed class Result {
        data class Success(val file: File) : Result()
        data class Error(val message: String) : Result()
    }

    private val serializer = BeancountSerializer()

    /**
     * Exports transactions and account balances into standard Beancount format.
     * - If transactions have receipt photos:
     *   - With passphrase: produces a password-protected `.zip` (AES-256) containing `ledger.bean.gpg` and `receipts/`.
     *   - Without passphrase: produces an unencrypted `.zip` containing `ledger.bean` and `receipts/`.
     * - If transactions do NOT have receipt photos:
     *   - With passphrase: produces an OpenPGP symmetric encrypted `.bean.gpg` file.
     *   - Without passphrase: produces a `.bean` plaintext file.
     */
    suspend fun exportToFile(
        cacheDir: File,
        passphrase: String? = null,
        transactionsToExport: List<TransactionEntity>? = null,
        operatingCurrency: String? = null,
        includeReceipts: Boolean = false
    ): Result {
        val exportDir = if (cacheDir.name == "exports") cacheDir else File(cacheDir, "exports").apply { mkdirs() }
        if (database == null) {
            return exportPlaceholder(exportDir, passphrase)
        }
        return try {
            val transactions = if (transactionsToExport != null) {
                val winnerIds = transactionsToExport.map { it.id }.distinct()
                val linkedDuplicates = if (winnerIds.isNotEmpty()) {
                    winnerIds.chunked(500).flatMap { chunk ->
                        database.transactionDao().getDuplicatesForWinnerIds(chunk)
                    }
                } else emptyList()
                (transactionsToExport + linkedDuplicates).distinctBy { it.id }
            } else {
                database.transactionDao().getAllActiveTransactionsIncludingDuplicatesSync()
            }

            val balances = database.accountBalanceDao().getAllLatestBalancesOnce()
            val links = database.transactionLinkDao().getAllLinksSync()

            val allSplits = database.transactionSplitDao().getAllSplits().first().groupBy { it.transactionId }
            val allCrossRefs = database.tagDao().getAllCrossRefs()
            val allTags = database.tagDao().getAllTagsSync().associateBy { it.id }
            val tagsByTx = allCrossRefs.groupBy({ it.transactionId }, { allTags[it.tagId] }).mapValues { it.value.filterNotNull() }
            val allLocations = database.transactionLocationDao().getAllLocationsSync().associateBy { it.transactionId }
            val allGroups = database.transactionGroupDao().getAllGroups().first().associate { it.id to it.name }
            val allGoals = database.goalDao().getAllGoals()
            val allCategoryDefaults = DefaultCategoryData.ALL
                .filter { it.defaultTag != null }
                .associate { it.name to it.defaultTag!! }
                .toMutableMap()
            database.categoryDao().getAllCategoriesList()
                .filter { it.defaultTag != null }
                .forEach { allCategoryDefaults[it.name] = it.defaultTag!! }

            val resolvedCurrency = operatingCurrency
                ?: userPreferencesRepository?.baseCurrency?.first()
                ?: "INR"

            val exportContext = BeancountSerializer.ExportContext(
                transactions = transactions,
                balances = balances,
                links = links,
                splits = allSplits,
                tags = tagsByTx,
                locations = allLocations,
                groups = allGroups,
                goals = allGoals,
                categoryDefaultTags = allCategoryDefaults,
                operatingCurrency = resolvedCurrency
            )

            val content = serializer.serialize(exportContext)
            val rawBytes = content.toByteArray(Charsets.UTF_8)

            // Check for valid referenced receipt image files
            val filesDir = context?.filesDir
            val validReceiptFiles = if (filesDir != null) {
                transactions.mapNotNull { it.receiptPath }.distinct().mapNotNull { path ->
                    BackupReceipts.safeReceiptFile(filesDir, path)
                }.filter { it.isFile }
            } else emptyList()

            if (includeReceipts && validReceiptFiles.isNotEmpty()) {
                // Export as ZIP archive (bundle with receipts)
                val zipOutputFile = File.createTempFile("autocent_beancount_", ".zip", exportDir)
                if (zipOutputFile.exists()) zipOutputFile.delete()

                val zipFile = if (!passphrase.isNullOrBlank()) {
                    ZipFile(zipOutputFile, passphrase.toCharArray())
                } else {
                    ZipFile(zipOutputFile)
                }

                val zipParameters = ZipParameters().apply {
                    compressionMethod = CompressionMethod.DEFLATE
                    if (!passphrase.isNullOrBlank()) {
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                    }
                }

                if (!passphrase.isNullOrBlank()) {
                    // Encrypt ledger inside zip as ledger.bean.gpg
                    val encryptedBytes = GpgEncryption.encryptSymmetric(
                        data = rawBytes,
                        passphrase = passphrase.toCharArray(),
                        fileName = "ledger.bean"
                    )
                    val tempGpgFile = File.createTempFile("ledger_", ".bean.gpg", exportDir)
                    tempGpgFile.writeBytes(encryptedBytes)
                    val ledgerParams = ZipParameters(zipParameters).apply {
                        fileNameInZip = "ledger.bean.gpg"
                    }
                    zipFile.addFile(tempGpgFile, ledgerParams)
                    tempGpgFile.delete()
                } else {
                    val tempBeanFile = File.createTempFile("ledger_", ".bean", exportDir)
                    tempBeanFile.writeBytes(rawBytes)
                    val ledgerParams = ZipParameters(zipParameters).apply {
                        fileNameInZip = "ledger.bean"
                    }
                    zipFile.addFile(tempBeanFile, ledgerParams)
                    tempBeanFile.delete()
                }

                // Add receipt files under receipts/ directory
                for (receipt in validReceiptFiles) {
                    val receiptParams = ZipParameters(zipParameters).apply {
                        fileNameInZip = "receipts/${receipt.name}"
                    }
                    zipFile.addFile(receipt, receiptParams)
                }

                Result.Success(zipOutputFile)
            } else {
                // Export as standalone file
                if (!passphrase.isNullOrBlank()) {
                    val encryptedBytes = GpgEncryption.encryptSymmetric(
                        data = rawBytes,
                        passphrase = passphrase.toCharArray(),
                        fileName = "backup.bean"
                    )
                    val file = File.createTempFile("autocent_beancount_", ".bean.gpg", exportDir)
                    file.writeBytes(encryptedBytes)
                    Result.Success(file)
                } else {
                    val file = File.createTempFile("autocent_beancount_", ".bean", exportDir)
                    file.writeBytes(rawBytes)
                    Result.Success(file)
                }
            }
        } catch (e: Exception) {
            Result.Error(e.message ?: "Failed to generate Beancount export")
        }
    }

    /**
     * Exports a placeholder Beancount backup file for testing or fallback.
     */
    fun exportPlaceholder(
        cacheDir: File,
        passphrase: String? = null
    ): Result {
        return try {
            val exportDir = if (cacheDir.name == "exports") cacheDir else File(cacheDir, "exports").apply { mkdirs() }
            val content = "; ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} - Beancount Export Placeholder\n; Generated: ${java.time.Instant.now()}\n"
            val rawBytes = content.toByteArray(Charsets.UTF_8)

            if (!passphrase.isNullOrBlank()) {
                val encryptedBytes = GpgEncryption.encryptSymmetric(
                    data = rawBytes,
                    passphrase = passphrase.toCharArray(),
                    fileName = "backup.bean"
                )
                val file = File.createTempFile("autocent_beancount_", ".bean.gpg", exportDir)
                file.writeBytes(encryptedBytes)
                Result.Success(file)
            } else {
                val file = File.createTempFile("autocent_beancount_", ".bean", exportDir)
                file.writeBytes(rawBytes)
                Result.Success(file)
            }
        } catch (e: Exception) {
            Result.Error(e.message ?: "Failed to generate Beancount export")
        }
    }
}
