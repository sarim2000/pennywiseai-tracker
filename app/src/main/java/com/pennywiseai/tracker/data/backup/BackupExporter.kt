package com.pennywiseai.tracker.data.backup

import android.content.Context
import android.os.Build
import com.pennywiseai.tracker.BuildConfig
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.SCHEMA_VERSION
import com.pennywiseai.tracker.data.database.entity.*
import com.pennywiseai.tracker.data.email.wasEmailUsed
import com.pennywiseai.tracker.data.preferences.AccountOrderStore
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.LearnedSendersStore
import com.pennywiseai.tracker.data.preferences.TaughtTemplatesStore
import com.pennywiseai.tracker.data.preferences.TrackedNotificationAppsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.webhook.WebhookPreferences
import com.pennywiseai.tracker.utils.appLanguageTags
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

// OutOfMemoryError isn't an Exception: without this, too many photos crash the app.
private const val TOO_LARGE = "Export failed: too many receipts for one backup. Turn off \"Include receipts\" and try again."

/** The children whose parent transaction is in [exportedIds] (live rows): a soft-deleted parent's children would only be skipped on import. */
internal fun <T> List<T>.forTransactions(exportedIds: Set<Long>, transactionIdOf: (T) -> Long?): List<T> =
    filter { transactionIdOf(it) in exportedIds }

/**
 * A deleted transaction as a backup carries it (#1690): a record that the user deleted
 * this SMS, so a rescan after a restore skips it (it matches on sms_body + sms_sender).
 * Its links go: nothing restores as attached to a deleted row, on any app version.
 */
internal fun TransactionEntity.asDeletedRecord(): TransactionEntity = copy(
    isDeleted = true,
    loanId = null,
    loanContribution = null,
    loanCredit = null,
    lentSharesTotal = null,
    receiptPath = null,
    groupId = null,
    transferPairId = null,
    reimbursementStatus = null,
    reimbursedById = null,
    refundedTotal = null,
    refundLinkedTotal = null
)

@Singleton
class BackupExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: PennyWiseDatabase,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val trackedNotificationAppsStore: TrackedNotificationAppsStore,
    private val learnedSendersStore: LearnedSendersStore,
    private val webhookPreferences: WebhookPreferences
) {

    /**
     * Export complete app data to a backup file. With a [passphrase] the file is
     * encrypted ([BackupCrypto]); the caller clears the array afterwards.
     */
    suspend fun exportBackup(
        privacy: ExportPrivacy = ExportPrivacy.FULL,
        includeReceipts: Boolean = false,
        passphrase: CharArray? = null
    ): ExportResult {
        return try {
            val (backup, skippedReceipts) = createBackup(privacy, includeReceipts)
            val file = createBackupFile()
            try {
                withContext(Dispatchers.IO) {
                    // Plaintext a restore left behind when the app died mid-restore.
                    DecryptedBackupFiles.sweep(context.cacheDir)
                    // Streamed so the photos aren't held twice more as one big JSON string,
                    // and an encrypted backup's JSON is never written out in plain.
                    file.outputStream().buffered().use { out ->
                        if (passphrase == null) {
                            backupJson.encodeToStream(backup, out)
                        } else {
                            BackupCrypto.encrypt(out, passphrase) { backupJson.encodeToStream(backup, it) }
                        }
                    }
                }
            } catch (e: Throwable) {
                file.delete() // don't leave a partial backup in cache
                throw e
            }
            ExportResult.Success(file, skippedReceipts)
        } catch (e: Exception) {
            ExportResult.Error("Export failed: ${e.message}")
        } catch (e: OutOfMemoryError) {
            // Turning receipts off is only advice when they were on.
            ExportResult.Error(TOO_LARGE, R.string.settings_export_too_large.takeIf { includeReceipts })
        }
    }

    /** Creates the backup, and counts the PDF receipts too large to go in it. */
    private suspend fun createBackup(privacy: ExportPrivacy, includeReceipts: Boolean): Pair<PennyWiseBackup, Int> {
        // Get all database data
        val transactions = database.transactionDao().getAllTransactions().first()
        // FULL only: the other modes redact sms_body, the one thing the rescan matches on.
        val deletedSmsRecords = if (privacy == ExportPrivacy.FULL) {
            database.transactionDao().getDeletedSmsTransactions().map { it.asDeletedRecord() }
        } else emptyList()
        val categories = database.categoryDao().getAllCategories().first()
        val cards = database.cardDao().getAllCards().first()
        val accountBalances = database.accountBalanceDao().getAllBalances().first()
        val subscriptions = database.subscriptionDao().getAllSubscriptions().first()
        val merchantMappings = database.merchantMappingDao().getAllMappings().first()
        val merchantAliases = database.merchantAliasDao().getAllAliases().first()
        val unrecognizedSms = database.unrecognizedSmsDao().getAllUnrecognizedSms().first()
        val chatMessages = database.chatDao().getAllMessages().first()
        val rules = database.ruleDao().getAllRules().first()
        val ruleApplications = database.ruleApplicationDao().getAllApplications().first()
        val exchangeRates = database.exchangeRateDao().getAllRatesFlow().first()
        val budgets = database.budgetDao().getAllBudgets().first()
        val budgetCategories = database.budgetDao().getAllBudgetCategories().first()
        val transactionSplits = database.transactionSplitDao().getAllSplits().first()
        val bankNotifications = database.bankNotificationDao().getAllNotifications().first()
        val loans = database.loanDao().getAllLoans().first()
        val transactionGroups = database.transactionGroupDao().getAllGroups().first()
        val tripExclusions = database.transactionGroupDao().getAllTripExclusions()
        val profiles = database.profileDao().getAllProfiles()
        val budgetMonthSnapshots = database.budgetSnapshotDao().getAllGroupSnapshots()
        val budgetCategoryMonthSnapshots = database.budgetSnapshotDao().getAllCategorySnapshots()
        val tags = database.tagDao().getAllTagsSync()
        val transactionTagCrossRefs = database.tagDao().getAllCrossRefs()
        val recurringTransactions = database.recurringTransactionDao().getAll().first()
        val goals = database.goalDao().getAllGoals()
        val goalContributions = database.goalDao().getAllContributions()
        val loanShares = database.loanDao().getAllShares()
        val refundLinks = database.refundLinkDao().getAllLinks()

        // Get preferences from repository
        val prefs = userPreferencesRepository.userPreferences.first()
        // Free text the user wrote: FULL only, like every other piece of PII.
        val systemPrompt = if (privacy == ExportPrivacy.FULL) userPreferencesRepository.getSystemPrompt().first() else null
        val full = privacy == ExportPrivacy.FULL
        val settings = userPreferencesRepository.exportSettings(full).copy(
            webhookIntervalHours = webhookPreferences.intervalHours.first(),
            appLanguage = context.appLanguageTags(),
            trackedNotificationApps = if (full) trackedNotificationAppsStore.all().sorted() else null,
            learnedSenders = if (full) learnedSendersStore.raw().toSortedMap() else null
        )
        val firstLaunchTime = userPreferencesRepository.getFirstLaunchTime().first()
        val hasShownReviewPrompt = userPreferencesRepository.getHasShownReviewPrompt().first()
        val lastReviewPromptTime = userPreferencesRepository.getLastReviewPromptTime().first()
        // The license is a bearer credential: it only rides along in FULL
        // exports (the user's own restore file), never in masked/anonymous
        // ones meant for sharing.
        val storedLicense = if (privacy == ExportPrivacy.FULL) {
            userPreferencesRepository.storedLicense.first()
        } else {
            null
        }
        val lastScanTimestamp = userPreferencesRepository.getLastScanTimestamp().first()
        val lastScanPeriod = userPreferencesRepository.getLastScanPeriod().first()
        val smsScanUseCustomDate = userPreferencesRepository.getSmsScanUseCustomDate()
        val smsScanCustomDate = userPreferencesRepository.getSmsScanCustomDate()

        // Calculate statistics
        val dateRange = if (transactions.isNotEmpty()) {
            DateRange(
                earliest = transactions.minOf { it.dateTime }.toString(),
                latest = transactions.maxOf { it.dateTime }.toString()
            )
        } else null

        // Apply privacy settings if needed
        val finalTransactions = when (privacy) {
            ExportPrivacy.FULL -> transactions
            ExportPrivacy.MASKED -> transactions.map { it.copy(
                smsBody = "[REDACTED]",
                accountNumber = it.accountNumber?.takeLast(4)?.let { "****$it" }
            ) }
            ExportPrivacy.ANONYMOUS -> transactions.map { it.copy(
                merchantName = "Merchant",
                description = null,
                smsBody = "[REDACTED]",
                accountNumber = "****",
                paysCard = null
            ) }
        }

        // Determine what's actually exported based on privacy mode
        // Rules are included in all modes as they contain no PII
        val exportedRules = rules
        val exportedExchangeRates = if (privacy == ExportPrivacy.FULL) exchangeRates else emptyList()
        val exportedBudgets = if (privacy == ExportPrivacy.FULL) budgets else emptyList()
        val exportedBudgetCategories = if (privacy == ExportPrivacy.FULL) budgetCategories else emptyList()
        // Live rows only: children of a soft-deleted transaction would be skipped on import.
        val exportedTransactionIds = finalTransactions.mapTo(HashSet()) { it.id }
        val exportedTransactionSplits = if (privacy == ExportPrivacy.FULL) {
            transactionSplits.forTransactions(exportedTransactionIds) { it.transactionId }
        } else emptyList()
        val exportedBankNotifications = if (privacy == ExportPrivacy.FULL) bankNotifications else emptyList()
        val exportedRuleApplications = if (privacy == ExportPrivacy.FULL) {
            ruleApplications.forTransactions(exportedTransactionIds) { it.transactionId.toLongOrNull() }
        } else emptyList()
        // Loans / groups / profiles / budget snapshots: kept on FULL only, like
        // every other relational table; in MASKED/ANONYMOUS the transaction
        // references are stripped to "Merchant" anyway so re-attaching them is
        // not useful.
        val exportedLoans = if (privacy == ExportPrivacy.FULL) loans else emptyList()
        val exportedTransactionGroups = if (privacy == ExportPrivacy.FULL) transactionGroups else emptyList()
        val exportedTripExclusions = if (privacy == ExportPrivacy.FULL) tripExclusions else emptyList()
        val exportedProfiles = if (privacy == ExportPrivacy.FULL) profiles else emptyList()
        val exportedBudgetMonthSnapshots = if (privacy == ExportPrivacy.FULL) budgetMonthSnapshots else emptyList()
        val exportedBudgetCategoryMonthSnapshots = if (privacy == ExportPrivacy.FULL) budgetCategoryMonthSnapshots else emptyList()
        // Aliases carry raw merchant names (UPI VPAs, store names) + the user's
        // custom labels — exactly what MASKED/ANONYMOUS is meant to hide (#583).
        val exportedMerchantAliases = if (privacy == ExportPrivacy.FULL) merchantAliases else emptyList()
        // Tags are user-defined labels (no PII), so tag names are kept in all modes;
        // the cross-refs point at transaction ids that only survive a FULL export.
        val exportedTags = tags
        val exportedTransactionTagCrossRefs = if (privacy == ExportPrivacy.FULL) {
            transactionTagCrossRefs.forTransactions(exportedTransactionIds) { it.transactionId }
        } else emptyList()
        // Recurring templates carry raw merchant names + notes, so they're kept
        // on FULL only — same treatment as loans / other relational tables.
        val exportedRecurringTransactions = if (privacy == ExportPrivacy.FULL) recurringTransactions else emptyList()
        // Goals carry user-written names and notes, and contributions point at
        // transaction ids: FULL only, like loans / recurring templates (#914).
        val exportedGoals = if (privacy == ExportPrivacy.FULL) goals else emptyList()
        val exportedGoalContributions = if (privacy == ExportPrivacy.FULL) goalContributions else emptyList()
        // Split-bill shares (#346) point at loans and transaction ids: FULL only, like loans.
        // Only shares whose bill is a live row of the backup: a soft-deleted bill isn't, and
        // its debt stays on the exported loan's principal, as for loan-linked bills.
        val exportedLoanShares = if (privacy == ExportPrivacy.FULL) {
            loanShares.forTransactions(exportedTransactionIds) { it.transactionId }
        } else emptyList()
        // Money back (#1525): ids and amounts only, so every mode keeps them, as it keeps
        // reimbursedById: without them a restore would count each linked pair at its gross
        // again. Both ends must be live rows of the backup, or the link would restore half.
        val exportedRefundLinks = refundLinks.filter { it.purchaseId in exportedTransactionIds && it.refundId in exportedTransactionIds }
        // Receipt photos (#839): only when the caller opts in, and only in FULL
        // exports — a photo of a bill is exactly what masking is meant to hide.
        val collectedReceipts = if (includeReceipts && privacy == ExportPrivacy.FULL) {
            withContext(Dispatchers.IO) {
                BackupReceipts.collect(context.filesDir, finalTransactions.mapNotNull { it.receiptPath })
            }
        } else BackupReceipts.Collected(emptyList(), skipped = 0)
        val exportedReceipts = collectedReceipts.receipts

        return PennyWiseBackup(
            metadata = BackupMetadata(
                exportId = UUID.randomUUID().toString(),
                appVersion = BuildConfig.VERSION_NAME,
                databaseVersion = SCHEMA_VERSION,
                device = "${Build.MANUFACTURER} ${Build.MODEL}",
                androidVersion = Build.VERSION.SDK_INT,
                statistics = BackupStatistics(
                    totalTransactions = finalTransactions.size,
                    totalCategories = categories.size,
                    totalCards = cards.size,
                    totalSubscriptions = subscriptions.size,
                    totalRules = exportedRules.size,
                    totalRuleApplications = exportedRuleApplications.size,
                    totalExchangeRates = exportedExchangeRates.size,
                    totalBudgets = exportedBudgets.size,
                    totalBudgetCategories = exportedBudgetCategories.size,
                    totalTransactionSplits = exportedTransactionSplits.size,
                    totalBankNotifications = exportedBankNotifications.size,
                    totalLoans = exportedLoans.size,
                    totalTransactionGroups = exportedTransactionGroups.size,
                    totalTripExclusions = exportedTripExclusions.size,
                    totalProfiles = exportedProfiles.size,
                    totalBudgetMonthSnapshots = exportedBudgetMonthSnapshots.size,
                    totalBudgetCategoryMonthSnapshots = exportedBudgetCategoryMonthSnapshots.size,
                    totalMerchantAliases = merchantAliases.size,
                    totalRecurringTransactions = exportedRecurringTransactions.size,
                    totalReceipts = exportedReceipts.size,
                    totalGoals = exportedGoals.size,
                    totalGoalContributions = exportedGoalContributions.size,
                    totalLoanShares = exportedLoanShares.size,
                    totalRefundLinks = exportedRefundLinks.size,
                    dateRange = dateRange
                )
            ),
            database = DatabaseSnapshot(
                // Counts, date range, children and receipts above cover the live rows only.
                transactions = finalTransactions + deletedSmsRecords,
                categories = categories,
                cards = cards,
                accountBalances = accountBalances,
                subscriptions = subscriptions,
                merchantMappings = merchantMappings,
                merchantAliases = exportedMerchantAliases,
                unrecognizedSms = if (privacy == ExportPrivacy.FULL) unrecognizedSms else emptyList(),
                chatMessages = if (privacy == ExportPrivacy.FULL) chatMessages else emptyList(),
                rules = exportedRules,
                ruleApplications = exportedRuleApplications,
                exchangeRates = exportedExchangeRates,
                budgets = exportedBudgets,
                budgetCategories = exportedBudgetCategories,
                transactionSplits = exportedTransactionSplits,
                bankNotifications = exportedBankNotifications,
                loans = exportedLoans,
                transactionGroups = exportedTransactionGroups,
                tripExclusions = exportedTripExclusions,
                profiles = exportedProfiles,
                budgetMonthSnapshots = exportedBudgetMonthSnapshots,
                budgetCategoryMonthSnapshots = exportedBudgetCategoryMonthSnapshots,
                tags = exportedTags,
                transactionTagCrossRefs = exportedTransactionTagCrossRefs,
                recurringTransactions = exportedRecurringTransactions,
                goals = exportedGoals,
                goalContributions = exportedGoalContributions,
                loanShares = exportedLoanShares,
                refundLinks = exportedRefundLinks
            ),
            preferences = PreferencesSnapshot(
                theme = ThemePreferences(
                    isDarkThemeEnabled = prefs.isDarkThemeEnabled,
                    isDynamicColorEnabled = prefs.isDynamicColorEnabled,
                    hiddenNavTabs = prefs.hiddenNavTabs.toList()
                ),
                sms = SmsPreferences(
                    hasSkippedSmsPermission = prefs.hasSkippedSmsPermission,
                    smsScanMonths = prefs.smsScanMonths,
                    lastScanTimestamp = lastScanTimestamp,
                    lastScanPeriod = lastScanPeriod,
                    smsScanUseCustomDate = smsScanUseCustomDate,
                    smsScanCustomDate = smsScanCustomDate
                ),
                developer = DeveloperPreferences(
                    isDeveloperModeEnabled = prefs.isDeveloperModeEnabled,
                    systemPrompt = systemPrompt
                ),
                app = AppPreferences(
                    hasShownScanTutorial = prefs.hasShownScanTutorial,
                    firstLaunchTime = firstLaunchTime,
                    hasShownReviewPrompt = hasShownReviewPrompt,
                    lastReviewPromptTime = lastReviewPromptTime,
                    licenseKey = storedLicense?.key,
                    licenseInstanceId = storedLicense?.instanceId,
                    // Bank name + last four, so it identifies accounts the same
                    // way the licence key identifies a person — FULL only, or a
                    // masked export would leak what the mode exists to hide.
                    ignoredAccounts = if (privacy == ExportPrivacy.FULL) {
                        ignoredAccountsStore.keys().sorted()
                    } else {
                        emptyList()
                    },
                    accountOrder = if (privacy == ExportPrivacy.FULL) {
                        AccountOrderStore(context).keys()
                    } else emptyList(),
                    bankAccountMerges = if (privacy == ExportPrivacy.FULL) {
                        BankAccountMergeStore(context).mappings()
                    } else emptyMap(),
                    numberlessAccounts = if (privacy == ExportPrivacy.FULL) {
                        BankAccountMergeStore(context).numberlessAccounts()
                    } else emptyMap(),
                    upiId = if (privacy == ExportPrivacy.FULL) userPreferencesRepository.upiId.first() else null,
                    dismissedRecurringSuggestions = if (privacy == ExportPrivacy.FULL) {
                        userPreferencesRepository.dismissedRecurringSuggestions.first().sorted()
                    } else emptyList(),
                    taughtTemplates = if (privacy == ExportPrivacy.FULL) {
                        TaughtTemplatesStore(context).exported()
                    } else emptyList()
                ),
                settings = settings
            ),
            emailUsed = context.wasEmailUsed(),
            receipts = exportedReceipts
        ) to collectedReceipts.skipped
    }

    /**
     * Create backup file in cache directory
     */
    private fun createBackupFile(): File {
        val exportDir = File(context.cacheDir, "backups")
        if (!exportDir.exists()) {
            exportDir.mkdirs()
        }

        val timestamp = LocalDateTime.now().format(
            DateTimeFormatter.ofPattern("yyyy_MM_dd_HHmmss")
        )
        // Unique per call: a folder backup and a manual export in the same second must
        // not share (and then delete) one file.
        return File.createTempFile("PennyWise_Backup_${timestamp}_", ".pennywisebackup", exportDir)
    }
}
