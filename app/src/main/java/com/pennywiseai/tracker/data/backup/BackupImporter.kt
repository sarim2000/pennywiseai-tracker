package com.pennywiseai.tracker.data.backup

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.sqlite.SQLiteException
import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.core.entitlement.LicenseRestorer
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.*
import com.pennywiseai.tracker.data.database.entity.builtinKey
import com.pennywiseai.tracker.data.database.rules.findUnlinkedTransferPairs
import com.pennywiseai.tracker.data.database.rules.signedAccountSum
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.email.markEmailUsed
import com.pennywiseai.tracker.data.preferences.AccountOrderStore
import com.pennywiseai.tracker.data.preferences.BankAccountMergeStore
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.LearnedSendersStore
import com.pennywiseai.tracker.data.preferences.TaughtTemplatesStore
import com.pennywiseai.tracker.data.preferences.TrackedNotificationAppsStore
import com.pennywiseai.tracker.data.preferences.UserPreferencesRepository
import com.pennywiseai.tracker.data.trip.demoteIfOverlapping
import com.pennywiseai.tracker.data.webhook.WebhookPreferences
import com.pennywiseai.tracker.utils.setAppLanguageTags
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.decodeFromStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BackupImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: PennyWiseDatabase,
    private val userPreferencesRepository: UserPreferencesRepository,
    private val licenseRestorer: LicenseRestorer,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val trackedNotificationAppsStore: TrackedNotificationAppsStore,
    private val learnedSendersStore: LearnedSendersStore,
    private val webhookPreferences: WebhookPreferences
) {

    /**
     * Import backup from a file URI. An encrypted backup needs its [passphrase]
     * (the caller clears the array afterwards); it's decrypted and parsed in full
     * before the database is touched.
     */
    suspend fun importBackup(
        uri: Uri,
        strategy: ImportStrategy = ImportStrategy.MERGE,
        passphrase: CharArray? = null
    ): ImportResult = withContext(Dispatchers.IO) {
        try {
            // Plaintext an earlier restore left behind when the app died mid-restore.
            DecryptedBackupFiles.sweep(context.cacheDir)
            // Read and parse the backup file
            val backup = readBackupFile(uri, passphrase).withCurrencyRebasedOpenings().withCurrencyChosenBackfilled()

            // Validate backup version
            if (!isCompatibleVersion(backup)) {
                return@withContext ImportResult.Error("Incompatible backup version")
            }

            // Before the rows, so a restore cut short can't leave them unmarked.
            if (backup.emailUsed) context.markEmailUsed()
            // Import based on strategy
            var result = try {
                when (strategy) {
                    ImportStrategy.REPLACE_ALL -> replaceAllData(backup)
                    ImportStrategy.MERGE -> mergeData(backup)
                }
            } catch (e: SQLiteException) {
                // Only here is "nothing was changed" true: the import transaction rolled back.
                // Raw SQLite text ("... code 1811") means nothing to the user; the log keeps it.
                Log.e("BackupImporter", "Import failed", e)
                return@withContext ImportResult.Error("${e.message}", R.string.settings_import_failed_database)
            }
            // A backup from before transfer_pair_id can hold pairs marked back then.
            if (result is ImportResult.Success) {
                val dao = database.transactionDao()
                findUnlinkedTransferPairs(dao.getUnlinkedTransfers()).forEach { (source, destination) ->
                    dao.linkTransferPair(UUID.randomUUID().toString(), listOf(source, destination))
                }
                // Restored goals and badges are history: the next visit records them without confetti.
                userPreferencesRepository.forgetCelebrationSeeds()
            }
            // Last, since it recreates the screens. Settings re-syncs workers and widgets.
            if (result is ImportResult.Success) {
                backup.preferences.settings?.appLanguage?.let { context.setAppLanguageTags(it) }
            }
            // Receipt photos (#839), after the DB commit: write only the files
            // a transaction now in the DB points at, so a merge restores the
            // photos of the rows it kept (row ids get remapped; paths don't).
            if (result is ImportResult.Success && backup.receipts.isNotEmpty()) {
                val referenced = database.transactionDao().getReceiptPaths().toHashSet()
                val restored = BackupReceipts.restore(context.filesDir, backup.receipts, referenced)
                Log.i("BackupImporter", "Restored ${restored.written} of ${backup.receipts.size} receipts")
                if (restored.skipped > 0) result = result.copy(skippedReceipts = restored.skipped)
            }
            result
        } catch (e: BackupCrypto.PassphraseRequiredException) {
            ImportResult.PassphraseRequired
        } catch (e: BackupCrypto.WrongPassphraseException) {
            ImportResult.WrongPassphrase
        } catch (e: BackupReadException) {
            Log.e("BackupImporter", "Import failed: ${e.message}")
            ImportResult.Error(context.getString(e.messageRes), e.messageRes)
        } catch (e: Exception) {
            Log.e("BackupImporter", "Import failed", e)
            ImportResult.Error("${e.message}")
        }
    }

    /**
     * Read and parse backup file
     */
    private suspend fun readBackupFile(uri: Uri, passphrase: CharArray?): PennyWiseBackup {
        return withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { decodeBackup(it, passphrase, context.cacheDir) }
                ?: throw Exception("Failed to read backup file")
        }
    }

    /**
     * Parses a plain or encrypted backup. An encrypted one is decrypted in full to a
     * private temp file under [cacheDir] first, so a wrong passphrase or a damaged file
     * fails here. With a [passphrase] the file must be encrypted: it was asked for one.
     */
    internal fun decodeBackup(input: InputStream, passphrase: CharArray?, cacheDir: File): PennyWiseBackup {
        val stream = input.buffered()
        val head = ByteArray(BackupCrypto.MAGIC_SIZE)
        stream.mark(head.size)
        var read = 0
        while (read < head.size) {
            val n = stream.read(head, read, head.size - read)
            if (n == -1) break
            read += n
        }
        stream.reset()
        // Streamed, so a large backup isn't also held as one big String.
        // backupJson tolerates missing keys (older backups → Kotlin
        // defaults) and unknown keys (newer backups → ignored). The
        // old Gson `normalized()` net is no longer needed because the
        // `= emptyList()` / field defaults on the models now actually
        // apply. See BackupSerializers + docs/backup-format.md.
        if (!BackupCrypto.isEncrypted(head)) {
            // Re-read for the passphrase but no longer encrypted: the file changed under us.
            if (passphrase != null) {
                throw BackupReadException(R.string.settings_backup_restore_not_encrypted, "Expected an encrypted backup")
            }
            return backupJson.decodeFromStream<PennyWiseBackup>(stream)
        }
        if (passphrase == null) throw BackupCrypto.PassphraseRequiredException()
        return DecryptedBackupFiles.withTempFile(cacheDir) { plain ->
            plain.outputStream().buffered().use { BackupCrypto.decrypt(stream, it, passphrase) }
            try {
                plain.inputStream().buffered().use { backupJson.decodeFromStream<PennyWiseBackup>(it) }
            } catch (e: Exception) {
                // Parser messages quote the input, here the decrypted backup: keep them out of logs and dialogs.
                throw BackupReadException(R.string.settings_backup_restore_unreadable, "Decrypted backup couldn't be parsed")
            }
        }
    }

    /** A failure whose [messageRes] and message carry no backup content, so both are safe to show and log. */
    internal class BackupReadException(@StringRes val messageRes: Int, reason: String) : IOException(reason)

    /**
     * Check if backup version is compatible. Accepts any `v1.x` backup; real
     * cross-version tolerance is handled by [backupJson], not by this gate.
     */
    private fun isCompatibleVersion(backup: PennyWiseBackup): Boolean {
        return backup.format.startsWith(PennyWiseBackup.COMPATIBLE_PREFIX)
    }

    /**
     * Insert each item, skipping (and counting via [onSkip]) any single row
     * that fails so one bad/corrupt record can't abort the entire restore.
     * Schema-drift safety (older backups missing newer columns) is already
     * handled upstream by [backupJson] defaults — this guards the rarer case
     * of a malformed row. A row whose parent isn't in the backup must be rejected
     * BEFORE the insert (`checkNotNull` / a membership check), never left to the
     * foreign key to throw: see [rethrowIfSql].
     */
    private inline fun <T> List<T>.insertEachCounting(
        onSkip: () -> Unit,
        action: (T) -> Unit
    ) {
        for (item in this) {
            try {
                action(item)
            } catch (e: Exception) {
                rethrowIfSql(e)
                Log.w("BackupImporter", "Skipped a row during import: ${e.message}")
                onSkip()
            }
        }
    }

    /**
     * An IGNORE insert (transactions, tags, categories) that hits a unique key returns
     * -1 and writes no row. That is a skipped row, never a parent: callers map an id
     * and count an import only for a real row id (> 0), so no child can later point
     * at id -1.
     */
    private fun rowOrSkip(insertedId: Long, what: String): Long =
        checkNotNull(insertedId.takeIf { it > 0L }) { "$what not inserted (duplicate key)" }

    /**
     * A failed DAO call inside the import transaction can't be skipped: Room's
     * AndroidSQLiteDriver runs it on the framework's nested transactions, where a
     * nested failure marks the outer transaction rollback-only, so the final
     * COMMIT silently becomes a ROLLBACK (#1513). Catching the exception only
     * hid it, and the import reported rows it never kept. Surface it instead, so
     * the whole import fails visibly.
     */
    private fun rethrowIfSql(e: Exception) {
        if (e is SQLiteException) throw e
    }

    /**
     * Replace all existing data with backup data
     */
    private suspend fun replaceAllData(backup: PennyWiseBackup): ImportResult {
        var importedTransactions = 0
        var importedCategories = 0
        var skippedRows = 0

        return database.withTransaction {
            // Clear existing data
            database.transactionDao().deleteAllTransactions()
            database.categoryDao().deleteAllCategories()
            database.cardDao().deleteAllCards()
            database.accountBalanceDao().deleteAllBalances()
            database.subscriptionDao().deleteAllSubscriptions()
            database.merchantMappingDao().deleteAllMappings()
            database.merchantAliasDao().deleteAllAliases()
            database.unrecognizedSmsDao().deleteAll()
            database.chatDao().deleteAllMessages()
            database.ruleDao().deleteAllRules()
            database.ruleApplicationDao().deleteAllApplications()
            database.budgetDao().deleteAllBudgets()
            database.exchangeRateDao().deleteAllRates()
            database.bankNotificationDao().deleteAllNotifications()
            database.loanDao().deleteAllLoans()
            database.transactionGroupDao().deleteAllGroups()
            database.budgetSnapshotDao().deleteAllGroupSnapshots()
            database.budgetSnapshotDao().deleteAllCategorySnapshots()
            // Cross-refs are cascade-deleted when transactions are cleared,
            // but tags live in their own table — clear both explicitly.
            database.tagDao().deleteAllCrossRefs()
            database.tagDao().deleteAllTags()
            database.recurringTransactionDao().deleteAll()
            database.goalDao().deleteAllGoals() // cascades goal_contributions
            // Note: budget categories and transaction splits are deleted via cascade (budget categories via budget deletion, transaction splits via transaction deletion)
            // Profiles aren't wiped here: Personal and Business are always there, and
            // importProfilesAndBuildMap drops the added ones the backup doesn't have.

            // Import loans / groups / profiles BEFORE transactions and
            // account balances so the foreign-key references on those
            // children (loan_id, group_id, profile_id) resolve.
            //
            // Loans & groups: both DAOs respect the explicit `id` field on
            // @Insert when non-zero, so backup IDs are preserved.
            // Profiles: explicit primary key, but local defaults (1, 2)
            // already exist — importProfilesAndBuildMap matches them and
            // returns a backup-id → final-local-id map so callers can
            // remap each entity's profileId field.
            backup.database.loans.insertEachCounting({ skippedRows++ }) { loan ->
                database.loanDao().insertLoan(loan)
            }
            val restoredGroupIds = mutableSetOf<Long>()
            backup.database.transactionGroups.insertEachCounting({ skippedRows++ }) { group ->
                database.transactionGroupDao().insertGroup(group)
                restoredGroupIds += group.id
            }
            // Groups keep their ids on a full restore, so no remap. An exclusion whose group is
            // not in the backup is skipped here: its foreign key would fail the whole restore (#1513).
            backup.database.tripExclusions.insertEachCounting({ skippedRows++ }) { exclusion ->
                check(exclusion.groupId in restoredGroupIds) { "Group ${exclusion.groupId} not in backup" }
                database.transactionGroupDao().insertTripExclusion(exclusion)
            }
            val profileIdMap = importProfilesAndBuildMap(backup.database.profiles, replace = true)

            // Older backups (pre-v1.1) didn't serialize loans / groups,
            // and profiles were never in v1.0 either. The transactions
            // inside such backups still carry loan_id / group_id /
            // profile_id values that point at entities we never restored.
            // When the user later creates a new loan/group/profile, Room
            // auto-assigns an ID that may silently collide with the
            // orphan pointer (ghost-linking unrelated transactions).
            // Strip orphan refs at import so those columns are NULL by
            // the time anything new is inserted; for profile_id we keep
            // Personal and Business, which every phone has.
            val backupLoanIds = backup.database.loans.map { it.id }.toSet()
            val backupGroupIds = backup.database.transactionGroups.map { it.id }.toSet()
            fun resolveProfileId(oldId: Long?): Long? = when {
                oldId == null -> null
                profileIdMap.containsKey(oldId) -> profileIdMap[oldId]
                // A masked backup lists no profiles, and its added ones may be other people here.
                oldId in SEEDED_PROFILE_IDS -> oldId
                else -> null
            }
            fun cleanTransaction(tx: TransactionEntity): TransactionEntity = tx.copy(
                loanId = tx.loanId?.takeIf { it in backupLoanIds },
                // Rebuilt from the shares that restore (#346), below.
                lentSharesTotal = null,
                groupId = tx.groupId?.takeIf { it in backupGroupIds },
                profileId = resolveProfileId(tx.profileId),
                // Relinked once every row is in (#1389), below.
                reimbursedById = null,
                // Rebuilt from the links that restore (#1525).
                refundedTotal = null,
                refundLinkedTotal = null
            )

            // Import all data
            backup.database.categories.insertEachCounting({ skippedRows++ }) { category ->
                rowOrSkip(database.categoryDao().insertCategory(category), "Category")
                importedCategories++
            }

            // Backup id → inserted id, so goal contributions only keep a
            // link to a transaction that actually restored.
            val restoredTransactionIds = HashMap<Long, Long>()
            val (deletedRows, liveRows) = backup.database.transactions.partition { it.isDeleted }
            liveRows.insertEachCounting({ skippedRows++ }) { transaction ->
                // A second row with the same hash is ignored (-1): skipped, and nothing maps to it.
                val newId = rowOrSkip(database.transactionDao().insertTransaction(cleanTransaction(transaction)), "Transaction")
                if (transaction.id != 0L) restoredTransactionIds[transaction.id] = newId
                importedTransactions++
            }
            reimbursementLinks(liveRows, restoredTransactionIds) { it in restoredTransactionIds }
                .insertEachCounting({ skippedRows++ }) { (id, paymentId) ->
                    database.transactionDao().setReimbursedById(id, paymentId)
                }
            restoreDeletedRecords(deletedRows, keepIds = true, ::resolveProfileId) { skippedRows++ }

            backup.database.cards.insertEachCounting({ skippedRows++ }) { card ->
                database.cardDao().insertCard(card)
            }

            backup.database.accountBalances.insertEachCounting({ skippedRows++ }) { balance ->
                // Remap profile_id the same way as transactions; fall back
                // to PERSONAL when the source profile didn't survive (the
                // column is non-null with a default of 1).
                val mappedProfileId = resolveProfileId(balance.profileId)
                    ?: ProfileEntity.PERSONAL_ID
                database.accountBalanceDao().insertBalance(
                    balance.copy(profileId = mappedProfileId)
                )
            }

            backup.database.subscriptions.insertEachCounting({ skippedRows++ }) { subscription ->
                database.subscriptionDao().insertSubscription(subscription)
            }

            backup.database.merchantMappings.insertEachCounting({ skippedRows++ }) { mapping ->
                database.merchantMappingDao().insertMapping(mapping)
            }

            backup.database.merchantAliases.insertEachCounting({ skippedRows++ }) { alias ->
                database.merchantAliasDao().insertOrUpdateAlias(alias)
            }

            backup.database.unrecognizedSms.insertEachCounting({ skippedRows++ }) { sms ->
                database.unrecognizedSmsDao().insert(sms)
            }

            backup.database.chatMessages.insertEachCounting({ skippedRows++ }) { message ->
                database.chatDao().insertMessage(message)
            }

            // Import new entities
            val restoredRuleIds = HashSet<String>()
            backup.database.rules.insertEachCounting({ skippedRows++ }) { rule ->
                database.ruleDao().insertRule(rule)
                restoredRuleIds += rule.id
            }
            // An application whose rule or transaction isn't in the backup (a deleted
            // transaction) is skipped and counted; its foreign key must never be hit.
            backup.database.ruleApplications.insertEachCounting({ skippedRows++ }) { application ->
                check(application.ruleId in restoredRuleIds) { "Rule not restored" }
                check(application.transactionId.toLongOrNull() in restoredTransactionIds) { "Transaction not restored" }
                database.ruleApplicationDao().insertApplication(application)
            }
            backup.database.exchangeRates.insertEachCounting({ skippedRows++ }) { rate ->
                database.exchangeRateDao().insertExchangeRate(rate)
            }
            val restoredBudgetIds = HashSet<Long>()
            backup.database.budgets.insertEachCounting({ skippedRows++ }) { budget ->
                // Only through the map: an id the backup has no profile for may be another profile's here.
                database.budgetDao().insertBudget(budget.withScope(budget.scope.remapped { profileIdMap[it] }))
                restoredBudgetIds += budget.id
            }
            backup.database.budgetCategories.insertEachCounting({ skippedRows++ }) { category ->
                check(category.budgetId in restoredBudgetIds) { "Budget not restored" }
                database.budgetDao().insertBudgetCategory(category)
            }
            backup.database.transactionSplits.insertEachCounting({ skippedRows++ }) { split ->
                check(split.transactionId in restoredTransactionIds) { "Transaction not restored" }
                database.transactionSplitDao().insertSplit(split)
            }
            backup.database.bankNotifications.insertEachCounting({ skippedRows++ }) { notification ->
                database.bankNotificationDao().insertOrReplace(notification)
            }

            // Tags + cross-refs: ids are preserved in REPLACE_ALL (so are
            // transaction ids), so insert tags first then the links. Insert
            // tags before cross-refs to satisfy the foreign keys.
            val restoredTagIds = HashSet<Long>()
            backup.database.tags.insertEachCounting({ skippedRows++ }) { tag ->
                // A second tag with the same name is ignored (-1): its cross-refs are skipped too.
                rowOrSkip(database.tagDao().insertTag(tag), "Tag")
                restoredTagIds += tag.id
            }
            backup.database.transactionTagCrossRefs.insertEachCounting({ skippedRows++ }) { ref ->
                check(ref.transactionId in restoredTransactionIds && ref.tagId in restoredTagIds) { "Transaction or tag not restored" }
                database.tagDao().insertCrossRef(ref)
            }

            // Recurring / scheduled manual transaction templates (#706).
            // Standalone table (no foreign keys); ids are preserved in
            // REPLACE_ALL like every other cleared table, but the source
            // profile_id is remapped so materialized transactions land under
            // the right local profile. (Greptile)
            backup.database.recurringTransactions.insertEachCounting({ skippedRows++ }) { recurring ->
                // Fall back to the default Personal profile (1) when the source
                // profile can't be mapped, rather than keeping a stale/invalid id;
                // give a fresh uid to any blank/legacy one.
                database.recurringTransactionDao().insert(
                    recurring.copy(
                        uid = stableUid(recurring),
                        profileId = resolveProfileId(recurring.profileId) ?: 1L
                    )
                )
            }

            // Goals (#914): ids preserved like every cleared table; goals go
            // before their contributions (FK). A link to a transaction that
            // didn't restore is cleared, keeping the money on the goal.
            val restoredGoalIds = HashSet<Long>()
            backup.database.goals.insertEachCounting({ skippedRows++ }) { goal ->
                // A profile that didn't restore leaves the goal listed in all of them, rather than out of sight.
                database.goalDao().insertGoal(goal.copy(uid = goal.uid.ifBlank { java.util.UUID.randomUUID().toString() }, profileId = profileIdMap[goal.profileId]))
                restoredGoalIds += goal.id
            }
            backup.database.goalContributions.insertEachCounting({ skippedRows++ }) { c ->
                check(c.goalId in restoredGoalIds) { "Goal not restored" }
                database.goalDao().insertContribution(
                    c.copy(
                        uid = c.uid.ifBlank { java.util.UUID.randomUUID().toString() },
                        transactionId = c.transactionId?.let { restoredTransactionIds[it] }
                    )
                )
            }

            // Split-bill shares (#346): loan ids are preserved here, transaction
            // ids go through the restored map; a share whose loan or bill
            // didn't restore is skipped. Then each bill's total is rebuilt.
            importLoanShares(backup.database.loanShares, { it.takeIf { id -> id in backupLoanIds } }, restoredTransactionIds) { skippedRows++ }
            importRefundLinks(backup.database.refundLinks, restoredTransactionIds, { true }) { skippedRows++ }

            // Profiles were already imported earlier (before transactions /
            // account balances) so foreign-key remapping could happen.

            try {
                database.budgetSnapshotDao().insertGroupSnapshots(backup.database.budgetMonthSnapshots)
            } catch (e: Exception) {
                rethrowIfSql(e)
                Log.w("BackupImporter", "Skipped snapshot batch: ${e.message}")
                skippedRows += backup.database.budgetMonthSnapshots.size
            }
            try {
                database.budgetSnapshotDao().insertCategorySnapshots(backup.database.budgetCategoryMonthSnapshots)
            } catch (e: Exception) {
                rethrowIfSql(e)
                Log.w("BackupImporter", "Skipped snapshot batch: ${e.message}")
                skippedRows += backup.database.budgetCategoryMonthSnapshots.size
            }

            // A backup from before counts_as_spending (#1830) restores every EMI unflagged.
            database.transactionDao().refreshAllCountsAsSpending()

            // Import preferences
            importPreferences(backup.preferences) { profileIdMap[it] }
            userPreferencesRepository.forgetMissingProfiles(database.profileDao().getAllProfiles().map { it.id }.toSet())

            ImportResult.Success(
                importedTransactions = importedTransactions,
                importedCategories = importedCategories,
                skippedDuplicates = 0,
                skippedRows = skippedRows
            )
        }
    }

    /**
     * Merge backup data with existing data
     */
    private suspend fun mergeData(backup: PennyWiseBackup): ImportResult {
        var importedTransactions = 0
        var importedCategories = 0
        var skippedDuplicates = 0
        var skippedRows = 0

        return database.withTransaction {
            // Get existing data for duplicate checking
            val existingTransactions = database.transactionDao()
                .getAllTransactions().first()
            val existingHashToIdMap = existingTransactions.associateBy({ it.transactionHash }, { it.id })
            val isPortableIPhoneBackup = backup.metadata.device == "iPhone"
            val priorAccountOwners = if (isPortableIPhoneBackup && backup.database.loans.isNotEmpty()) {
                accountOwners(database.accountBalanceDao().getEveryLatestBalanceOnce())
            } else emptyMap()

            val existingCategoryRows = database.categoryDao().getAllCategories().first()
            val existingCategories = existingCategoryRows.map { it.name }.toSet()

            // Import categories (merge by name). Rows get new local IDs, so a
            // sub-category's parent_id (#374) is remapped: parents go first and
            // old id → local id is tracked (an existing same-name category counts).
            val categoryIdMap = HashMap<Long, Long>()
            existingCategoryRows.forEach { local ->
                backup.database.categories.firstOrNull { it.name == local.name }?.let { categoryIdMap[it.id] = local.id }
            }
            val (topLevel, children) = backup.database.categories.partition { it.parentId == null }
            (topLevel + children).insertEachCounting({ skippedRows++ }) { category ->
                if (!existingCategories.contains(category.name)) {
                    // Generate new ID for imported category; parent remapped (or dropped if unknown).
                    // A built-in renamed in the backup ("Eating out" for "Food & Dining")
                    // whose built-in already exists here comes in as a plain user
                    // category, so two rows never claim the same built-in (#823).
                    val duplicatesBuiltin = category.builtinKey?.let { key ->
                        existingCategoryRows.any { it.builtinKey == key }
                    } == true
                    val newCategory = category.copy(
                        id = 0,
                        parentId = category.parentId?.let { categoryIdMap[it] },
                        isSystem = category.isSystem && !duplicatesBuiltin,
                        systemName = if (duplicatesBuiltin) null else category.systemName
                    )
                    val newId = rowOrSkip(database.categoryDao().insertCategory(newCategory), "Category")
                    categoryIdMap[category.id] = newId
                    importedCategories++
                }
            }

            // Import loans / groups BEFORE transactions so we can remap
            // TransactionEntity.loan_id and group_id to the new local IDs
            // (Room hands us fresh IDs because we insert with id = 0 in
            // merge mode). For older backups that don't carry these
            // entities at all, the maps stay empty and the corresponding
            // refs on transactions get stripped to NULL — preventing the
            // ghost-link bug where an old loan_id silently collides with
            // a future auto-generated loan ID.
            //
            // Dedup by an immutable composite key so a repeat MERGE of the
            // same backup maps each backup row to its already-imported
            // local row instead of inserting a ghost duplicate. We avoid
            // mutable fields (amount, note, status) so user edits between
            // imports don't break the match.
            val existingLoans = database.loanDao().getAllLoans().first()
            val existingLoanKeyToId = existingLoans.associate {
                Triple(it.personName, it.direction, it.createdAt) to it.id
            }
            val oldToNewLoanIdMap = mutableMapOf<Long, Long>()
            val insertedLoanIds = HashSet<Long>()
            val portableLoanIds = if (isPortableIPhoneBackup) backup.database.loans.groupingBy { it.id }.eachCount() else emptyMap()
            backup.database.loans.insertEachCounting({ skippedRows++ }) { loan ->
                if (isPortableIPhoneBackup) check(loan.id > 0 && portableLoanIds[loan.id] == 1) { "Ambiguous portable loan identity" }
                val key = Triple(loan.personName, loan.direction, loan.createdAt)
                val existingId = existingLoanKeyToId[key]
                val newId = existingId
                    ?: database.loanDao().insertLoan(loan.copy(id = 0)).also { insertedLoanIds += it }
                if (loan.id != 0L) oldToNewLoanIdMap[loan.id] = newId
            }

            val existingGroups = database.transactionGroupDao().getAllGroups().first()
            val existingGroupKeyToId = existingGroups.associate {
                (it.name to it.createdAt) to it.id
            }
            val oldToNewGroupIdMap = mutableMapOf<Long, Long>()
            // Trips kept so far (local ones, then each one imported): an imported trip overlapping
            // one of them comes in as an ordinary group, so a merge can't create two running trips.
            val keptTrips = existingGroups.filter { it.tripStart != null }.toMutableList()
            // Local ids of groups that are trips once the import is done.
            val tripGroupIds = existingGroups.filter { it.tripStart != null }.map { it.id }.toHashSet()
            backup.database.transactionGroups.insertEachCounting({ skippedRows++ }) { group ->
                val key = group.name to group.createdAt
                val existingId = existingGroupKeyToId[key]
                val newId = existingId ?: run {
                    val toInsert = demoteIfOverlapping(group.copy(id = 0), keptTrips)
                    database.transactionGroupDao().insertGroup(toInsert).also {
                        if (toInsert.tripStart != null) {
                            keptTrips += toInsert.copy(id = it)
                            tripGroupIds += it
                        }
                    }
                }
                if (group.id != 0L) oldToNewGroupIdMap[group.id] = newId
            }
            // A matched local trip takes the backup's exclusions too (a repeat is ignored).
            backup.database.tripExclusions.insertEachCounting({ skippedRows++ }) { exclusion ->
                // A group that didn't map is counted as skipped by insertEachCounting.
                val newId = checkNotNull(oldToNewGroupIdMap[exclusion.groupId]) { "Group ${exclusion.groupId} not restored" }
                // Only a group that is a trip after the import keeps exclusions; a demoted trip's
                // (this run or an earlier merge) are dropped on purpose and counted as skipped.
                check(newId in tripGroupIds) { "Group $newId is not a trip" }
                database.transactionGroupDao().insertTripExclusion(exclusion.copy(groupId = newId))
            }

            // Build profile id map up-front so transactions and account
            // balances can remap profile_id during insert (same hazard as
            // loans/groups — a stale backup profile_id can collide with a
            // future user-created profile and ghost-link transactions).
            val profileIdMap = importProfilesAndBuildMap(backup.database.profiles, replace = false)
            fun resolveProfileId(oldId: Long?): Long? = when {
                oldId == null -> null
                profileIdMap.containsKey(oldId) -> profileIdMap[oldId]
                // A masked backup lists no profiles, and its added ones may be other people here.
                oldId in SEEDED_PROFILE_IDS -> oldId
                else -> null
            }

            // Import transactions (skip duplicates by hash)
            // Build mapping from old transaction IDs to new IDs for split/application imports
            val oldToNewTransactionIdMap = mutableMapOf<Long, Long>()
            // Backup ids of the rows this merge inserted (not hash duplicates).
            val insertedTransactionIds = HashSet<Long>()

            val (deletedRows, liveRows) = backup.database.transactions.partition { it.isDeleted }
            liveRows.insertEachCounting({ skippedRows++ }) { transaction ->
                val localId = existingHashToIdMap[transaction.transactionHash]
                if (localId == null) {
                    val oldId = transaction.id
                    val matchingLoan = transaction.loanId?.let { oldToNewLoanIdMap[it] }
                    val loanId = matchingLoan?.takeUnless { isPortableIPhoneBackup }
                    if (isPortableIPhoneBackup && transaction.loanId != null && (matchingLoan == null || matchingLoan !in insertedLoanIds)) skippedRows++
                    val newTransaction = transaction.copy(
                        id = 0,
                        loanId = loanId,
                        loanContribution = transaction.loanContribution.takeIf { !isPortableIPhoneBackup || loanId != null },
                        loanCredit = transaction.loanCredit.takeIf { loanId != null },
                        // Rebuilt from the shares that restore (#346).
                        lentSharesTotal = null,
                        groupId = transaction.groupId?.let { oldToNewGroupIdMap[it] },
                        profileId = resolveProfileId(transaction.profileId),
                        // Relinked once every row is mapped (#1389), below.
                        reimbursedById = null,
                        // Rebuilt from the links that restore (#1525).
                        refundedTotal = null,
                        refundLinkedTotal = null
                    )
                    val newId = database.transactionDao().insertTransaction(newTransaction)
                    if (newId <= 0L) {
                        // Same hash as an earlier row of this backup: ignored, not imported, and
                        // left unmapped so no child or link can point at id -1.
                        skippedDuplicates++
                        return@insertEachCounting
                    }
                    // Track old ID -> new ID mapping directly from insert result
                    if (oldId != 0L) {
                        oldToNewTransactionIdMap[oldId] = newId
                        insertedTransactionIds += oldId
                    }
                    importedTransactions++
                } else {
                    // Also map IDs for duplicate transactions so splits/applications reference correct local ID
                    if (transaction.id != 0L) {
                        oldToNewTransactionIdMap[transaction.id] = localId
                    }
                    skippedDuplicates++
                }
            }
            // A matched local row keeps its own reimbursement; a new one links to
            // its payment, which may be a new row or a local duplicate.
            reimbursementLinks(liveRows, oldToNewTransactionIdMap) { it in insertedTransactionIds }
                .insertEachCounting({ skippedRows++ }) { (id, paymentId) ->
                    database.transactionDao().setReimbursedById(id, paymentId)
                }
            restoreDeletedRecords(deletedRows, keepIds = false, ::resolveProfileId) { skippedRows++ }
            // Import other entities with duplicate checking
            importCardsWithMerge(backup.database.cards) { skippedRows++ }
            importAccountBalancesWithMerge(
                backup.database.accountBalances, { resolveProfileId(it) }, oldToNewTransactionIdMap
            ) { skippedRows++ }
            val portableProfiles = if (isPortableIPhoneBackup && insertedLoanIds.isNotEmpty()) PortableLoanProfiles(
                archived = accountOwners(backup.database.accountBalances) { resolveProfileId(it) ?: ProfileEntity.PERSONAL_ID },
                before = priorAccountOwners,
                after = accountOwners(database.accountBalanceDao().getEveryLatestBalanceOnce()),
                newlyInserted = insertedTransactionIds,
                remap = ::resolveProfileId
            ) else null
            if (portableProfiles != null) {
                restorePortableLoanRepayments(backup.database, oldToNewLoanIdMap, insertedLoanIds, oldToNewTransactionIdMap, portableProfiles) {
                    skippedRows += it
                }
            }
            importSubscriptionsWithMerge(backup.database.subscriptions) { skippedRows++ }
            importRecurringTransactionsWithMerge(backup.database.recurringTransactions, { resolveProfileId(it) }) { skippedRows++ }
            importMerchantMappingsWithMerge(backup.database.merchantMappings) { skippedRows++ }
            importMerchantAliasesWithMerge(backup.database.merchantAliases) { skippedRows++ }
            // Unrecognised SMS and chat came back only in REPLACE_ALL (#1699). An SMS already here
            // (same sender and text, even one the user dismissed) is left as it is; a chat message
            // keeps its id, so a repeat MERGE adds nothing.
            backup.database.unrecognizedSms.insertEachCounting({ skippedRows++ }) { sms ->
                database.unrecognizedSmsDao().insert(sms.copy(id = 0))
            }
            backup.database.chatMessages.insertEachCounting({ skippedRows++ }) { message ->
                database.chatDao().insertMessage(message)
            }
            importGoalsWithMerge(
                backup.database.goals.map { it.copy(profileId = profileIdMap[it.profileId]) },
                backup.database.goalContributions, oldToNewTransactionIdMap
            ) { skippedRows++ }
            // Split-bill shares (#346): only onto a loan this merge inserted,
            // whose principal was sized with them; a matched local loan wins
            // as it is, like a local goal with the same uid, so a repeat
            // merge is a no-op. The bill may be new or local; see importLoanShares.
            importLoanShares(
                backup.database.loanShares,
                { old -> oldToNewLoanIdMap[old]?.takeIf { it in insertedLoanIds } },
                oldToNewTransactionIdMap,
                if (portableProfiles != null) portableBillGuard(backup.database, portableProfiles) else null
            ) { skippedRows++ }
            // Money back (#1525): a link between two matched local rows is the user's own already.
            importRefundLinks(
                backup.database.refundLinks, oldToNewTransactionIdMap, { it in insertedTransactionIds }
            ) { skippedRows++ }

            // Import new entities with correct ID mapping for splits and applications
            // Rules and budgets: skip if exists locally (merge semantics - don't overwrite local changes)
            importRulesWithMerge(backup.database.rules) { skippedRows++ }

            // Get existing rule application IDs to avoid duplicates on repeat MERGE
            val existingRuleAppIds = database.ruleApplicationDao().getAllApplications().first()
                .map { it.id }.toSet()
            val localRuleIds = database.ruleDao().getAllRules().first().mapTo(HashSet()) { it.id }
            backup.database.ruleApplications.insertEachCounting({ skippedRows++ }) { application ->
                // Skip if application already exists locally (preserves local rule applications)
                if (!existingRuleAppIds.contains(application.id)) {
                    // A transaction or rule that isn't here (deleted before the export) skips
                    // the row; the foreign key must never be hit (#1513).
                    check(application.ruleId in localRuleIds) { "Rule not restored" }
                    val mappedTransactionId = checkNotNull(
                        application.transactionId.toLongOrNull()?.let { oldToNewTransactionIdMap[it] }
                    ) { "Transaction not restored" }.toString()
                    val updatedApplication = application.copy(transactionId = mappedTransactionId)
                    database.ruleApplicationDao().insertApplication(updatedApplication)
                }
            }
            // Get existing rates once to avoid N+1 queries
            val existingRates = database.exchangeRateDao().getAllRatesFlow().first()
            backup.database.exchangeRates.insertEachCounting({ skippedRows++ }) { rate ->
                // Skip if currency pair already exists locally to preserve custom rates
                val existingPair = existingRates.find {
                    it.fromCurrency == rate.fromCurrency && it.toCurrency == rate.toCurrency
                }
                if (existingPair == null) {
                    database.exchangeRateDao().insertExchangeRate(rate)
                }
            }
            importBudgetsWithMerge(backup.database.budgets, backup.database.budgetCategories, { profileIdMap[it] }) { skippedRows++ }

            // Get existing split keys to avoid duplicates on repeat MERGE
            // A split is unique by (transaction_id, category, amount)
            val existingSplits = database.transactionSplitDao().getAllSplits().first()
            val existingSplitKeys = existingSplits.map { "${it.transactionId}|${it.category}|${it.amount}" }.toSet()
            backup.database.transactionSplits.insertEachCounting({ skippedRows++ }) { split ->
                // A split of a transaction that isn't here is skipped, never attached to a stranger.
                val mappedTransactionId = checkNotNull(oldToNewTransactionIdMap[split.transactionId]) { "Transaction not restored" }
                // Skip if split already exists locally (preserves local splits)
                val splitKey = "$mappedTransactionId|${split.category}|${split.amount}"
                if (!existingSplitKeys.contains(splitKey)) {
                    val updatedSplit = split.copy(id = 0, transactionId = mappedTransactionId)
                    database.transactionSplitDao().insertSplit(updatedSplit)
                }
            }
            backup.database.bankNotifications.insertEachCounting({ skippedRows++ }) { notification ->
                database.bankNotificationDao().insertOrReplace(notification)
            }

            // Tags: dedup by name (case-insensitive) like categories, then
            // remap the cross-refs' tag_id and transaction_id to their new
            // local ids. A ref is skipped if its transaction wasn't imported
            // (missing from the id map). insertCrossRef IGNOREs duplicates,
            // so a repeat MERGE is idempotent.
            val existingTagIdByName = database.tagDao().getAllTagsSync()
                .associate { it.name.lowercase() to it.id }
                .toMutableMap()
            val oldToNewTagIdMap = mutableMapOf<Long, Long>()
            backup.database.tags.insertEachCounting({ skippedRows++ }) { tag ->
                val key = tag.name.trim().lowercase()
                if (key.isNotEmpty()) {
                    val newId = existingTagIdByName[key]
                        ?: database.tagDao().insertTag(tag.copy(id = 0))
                            .also { id -> if (id > 0L) existingTagIdByName[key] = id }
                    rowOrSkip(newId, "Tag")
                    if (tag.id != 0L) oldToNewTagIdMap[tag.id] = newId
                }
            }
            backup.database.transactionTagCrossRefs.insertEachCounting({ skippedRows++ }) { ref ->
                val mappedTransactionId = checkNotNull(oldToNewTransactionIdMap[ref.transactionId]) { "Transaction not restored" }
                val mappedTagId = checkNotNull(oldToNewTagIdMap[ref.tagId]) { "Tag not restored" }
                database.tagDao().insertCrossRef(
                    ref.copy(transactionId = mappedTransactionId, tagId = mappedTagId)
                )
            }

            // Profiles were already imported earlier (before transactions /
            // account balances) so foreign-key remapping could happen.

            // Budget month snapshots: merge by (year, month) pair —
            // backup wins for any month the local DB also has so a stale
            // local snapshot doesn't double up with the imported one.
            if (backup.database.budgetMonthSnapshots.isNotEmpty() ||
                backup.database.budgetCategoryMonthSnapshots.isNotEmpty()
            ) {
                val groupByMonth = backup.database.budgetMonthSnapshots
                    .groupBy { it.year to it.month }
                val catByMonth = backup.database.budgetCategoryMonthSnapshots
                    .groupBy { it.year to it.month }
                val allMonths = (groupByMonth.keys + catByMonth.keys)
                allMonths.forEach { (year, month) ->
                    val groupSnapshots = (groupByMonth[year to month] ?: emptyList())
                        .map { it.copy(id = 0) }
                    val categorySnapshots = (catByMonth[year to month] ?: emptyList())
                        .map { it.copy(id = 0) }
                    try {
                        database.budgetSnapshotDao().replaceMonthSnapshots(
                            year = year,
                            month = month,
                            groupSnapshots = groupSnapshots,
                            categorySnapshots = categorySnapshots
                        )
                    } catch (e: Exception) {
                        rethrowIfSql(e)
                        Log.w("BackupImporter", "Skipped snapshot batch: ${e.message}")
                        skippedRows += groupSnapshots.size + categorySnapshots.size
                    }
                }
            }

            // A backup from before counts_as_spending (#1830) restores every EMI unflagged.
            database.transactionDao().refreshAllCountsAsSpending()

            // Import preferences (merge with existing)
            importPreferences(backup.preferences) { profileIdMap[it] }

            ImportResult.Success(
                importedTransactions = importedTransactions,
                importedCategories = importedCategories,
                skippedDuplicates = skippedDuplicates,
                skippedRows = skippedRows
            )
        }
    }

    /**
     * Android re-derives an open loan's balance from its linked repayments. A portable loan can
     * keep its paid total only if all the payment evidence survived this merge. A hash match lets
     * us complete a missing link, using the same amount the archive assigned to the loan.
     */
    private suspend fun restorePortableLoanRepayments(
        snapshot: DatabaseSnapshot,
        loanIdMap: Map<Long, Long>,
        insertedLoanIds: MutableSet<Long>,
        transactionIdMap: Map<Long, Long>,
        profiles: PortableLoanProfiles,
        onSkipped: (Int) -> Unit
    ) {
        if (insertedLoanIds.isEmpty()) return
        val transactionDao = database.transactionDao()
        val loanDao = database.loanDao()
        val linked = snapshot.transactions.filter { it.loanId != null }.groupBy { it.loanId }
        val ids = snapshot.transactions.groupingBy { it.id }.eachCount()
        val hashes = snapshot.transactions.groupingBy { it.transactionHash }.eachCount()
        val otherAllocations = snapshot.goalContributions.mapNotNullTo(mutableSetOf()) { it.transactionId }
        snapshot.transactionSplits.mapTo(otherAllocations) { it.transactionId }
        snapshot.loanShares.mapTo(otherAllocations) { it.transactionId }
        for (loan in snapshot.loans) {
            val localLoanId = loanIdMap[loan.id]?.takeIf { it in insertedLoanIds } ?: continue
            val sources = linked[loan.id].orEmpty()
            val matched = mutableListOf<Pair<TransactionEntity, BigDecimal>>()
            var paid = BigDecimal.ZERO
            var verified = 0
            for (source in sources) {
                val amount = source.loanContribution ?: source.amount
                if (source.id <= 0 || ids[source.id] != 1 || hashes[source.transactionHash] != 1 ||
                    amount.signum() <= 0 || amount > source.amount || source.id in otherAllocations
                ) continue
                val local = transactionIdMap[source.id]?.let { transactionDao.getTransactionById(it) } ?: continue
                if (!profiles.matches(source, local) || !sameRepayment(source, local, loan)) continue
                if (local.loanId != null || local.loanContribution != null || local.lentSharesTotal != null ||
                    loanDao.getSharesForTransaction(local.id).isNotEmpty() ||
                    database.goalDao().getContributionsForTransaction(local.id).isNotEmpty() ||
                    database.transactionSplitDao().hasSplits(local.id) ||
                    transactionDao.observeReimbursedBy(local.id).first().isNotEmpty() ||
                    database.refundLinkDao().hasLinks(local.id)
                ) continue
                matched += local to amount
                paid += amount
                verified++
            }

            if (verified != sources.size || paid.compareTo(loan.originalAmount - loan.remainingAmount) != 0) {
                // A settled loan can keep its recorded zero, but partial evidence would misstate
                // its settlement and bill history. An open one would have its debt inflated.
                insertedLoanIds.remove(localLoanId)
                if (loan.status == LoanStatus.ACTIVE) loanDao.deleteLoan(loan.copy(id = localLoanId))
                onSkipped(sources.size + if (loan.status == LoanStatus.ACTIVE) 1 else 0)
            } else {
                for ((local, amount) in matched) {
                    transactionDao.updateTransaction(local.copy(
                        loanId = localLoanId,
                        loanContribution = amount.takeIf { it.compareTo(local.amount) != 0 },
                        updatedAt = LocalDateTime.now()
                    ))
                }
            }
        }
    }

    private fun sameRepayment(source: TransactionEntity, local: TransactionEntity, loan: LoanEntity): Boolean {
        val type = if (loan.direction == LoanDirection.LENT) TransactionType.INCOME else TransactionType.EXPENSE
        return !source.isDeleted && !local.isDeleted && source.transactionHash.isNotBlank() &&
            source.transactionHash == local.transactionHash && source.transactionType == type && local.transactionType == type &&
            source.currency.equals(loan.currency, ignoreCase = true) &&
            source.currency.equals(local.currency, ignoreCase = true) && source.amount.compareTo(local.amount) == 0 &&
            source.budgetImpactType != BudgetImpactType.DEDUCT_SPENT && local.budgetImpactType != BudgetImpactType.DEDUCT_SPENT &&
            source.reimbursementStatus == null && local.reimbursementStatus == null &&
            source.reimbursedById == null && local.reimbursedById == null &&
            source.transferPairId == null && local.transferPairId == null
    }

    private class PortableLoanProfiles(
        val archived: Map<Pair<String, String>, Long?>,
        val before: Map<Pair<String, String>, Long?>,
        val after: Map<Pair<String, String>, Long?>,
        val newlyInserted: Set<Long>,
        val remap: (Long) -> Long?
    ) {
        private fun inherited(row: TransactionEntity, owners: Map<Pair<String, String>, Long?>): Long? {
            val bank = row.bankName ?: return ProfileEntity.PERSONAL_ID
            val number = row.accountNumber ?: return ProfileEntity.PERSONAL_ID
            val key = bank to number
            return if (key in owners) owners[key] else ProfileEntity.PERSONAL_ID
        }

        fun matches(source: TransactionEntity, local: TransactionEntity): Boolean {
            val expected = if (source.profileId == null) inherited(source, archived) else remap(source.profileId)
            val current = local.profileId ?: inherited(local, after)
            val previous = local.profileId ?: inherited(local, before)
            return expected != null && expected == current && (source.id in newlyInserted || previous == expected)
        }
    }

    private fun accountOwners(
        balances: List<AccountBalanceEntity>,
        remap: (Long) -> Long = { it }
    ): Map<Pair<String, String>, Long?> =
        balances.groupBy { it.bankName to it.accountLast4 }.mapValues { (_, rows) ->
            val newest = rows.maxOf { it.timestamp }
            rows.filter { it.timestamp == newest }.map { remap(it.profileId) }.distinct().singleOrNull()
        }

    private fun portableBillGuard(
        snapshot: DatabaseSnapshot,
        profiles: PortableLoanProfiles
    ): suspend (LoanShareEntity, TransactionEntity, LoanEntity) -> Boolean {
        val bills = snapshot.transactions.groupBy { it.id }
        val hashes = snapshot.transactions.groupingBy { it.transactionHash }.eachCount()
        val allocated = snapshot.goalContributions.mapNotNullTo(mutableSetOf()) { it.transactionId }
        snapshot.transactionSplits.mapTo(allocated) { it.transactionId }
        snapshot.transactions.mapNotNullTo(allocated) { it.reimbursedById }
        return guard@{ share, local, loan ->
            val source = bills[share.transactionId]?.singleOrNull() ?: return@guard false
            if (source.id <= 0 || source.transactionHash.isBlank() || hashes[source.transactionHash] != 1 ||
                source.transactionHash != local.transactionHash || !profiles.matches(source, local) ||
                source.isDeleted || local.isDeleted || !com.pennywiseai.tracker.domain.loan.SplitRules.isBill(source.transactionType) ||
                local.transactionType != source.transactionType || loan.direction != LoanDirection.LENT ||
                !source.currency.equals(local.currency, true) || source.amount.compareTo(local.amount) != 0 ||
                source.loanId != null || source.loanContribution != null || local.loanContribution != null ||
                source.budgetImpactType == BudgetImpactType.DEDUCT_SPENT || local.budgetImpactType == BudgetImpactType.DEDUCT_SPENT ||
                source.reimbursementStatus != null || local.reimbursementStatus != null ||
                source.reimbursedById != null || local.reimbursedById != null ||
                source.transferPairId != null || local.transferPairId != null || source.id in allocated
            ) return@guard false
            !database.transactionSplitDao().hasSplits(local.id) &&
                database.goalDao().getContributionsForTransaction(local.id).isEmpty() &&
                database.transactionDao().observeReimbursedBy(local.id).first().isEmpty()
        }
    }

    private val MERGED_PREFIX = "MERGED_"

    /**
     * Deleted transactions (#1690) go in as deleted records, after the live rows, so a
     * rescan still knows the user deleted that SMS. Never counted and never mapped, so no
     * child, link, goal or balance row attaches to one in either mode. A full restore keeps
     * the id, like every row; a merge takes a new one. A hash already here is ignored (-1):
     * a repeat merge adds nothing. A merge also skips an SMS this phone already has a row
     * for, live or deleted: that row covers the rescan, and deleting it later would write
     * the hash the record holds.
     */
    internal suspend fun restoreDeletedRecords(
        rows: List<TransactionEntity>,
        keepIds: Boolean,
        resolveProfileId: (Long?) -> Long?,
        onSkip: () -> Unit
    ) {
        rows.insertEachCounting(onSkip) { row ->
            val body = row.smsBody
            if (!keepIds && body != null &&
                database.transactionDao().getAnyBySmsBetween(body, row.smsSender, row.dateTime, row.dateTime) != null
            ) return@insertEachCounting
            // A merged record's hash leaves the form a delete on this phone writes (DELETED_<id>_<hash>),
            // so no local row's later delete can collide with it, whatever its id or edited date.
            val hash = if (keepIds || row.transactionHash.startsWith(MERGED_PREFIX)) row.transactionHash else MERGED_PREFIX + row.transactionHash
            database.transactionDao().insertTransaction(
                row.asDeletedRecord().copy(id = if (keepIds) row.id else 0, profileId = resolveProfileId(row.profileId), transactionHash = hash)
            )
        }
    }

    /**
     * Import cards with duplicate checking
     */
    private suspend fun importCardsWithMerge(cards: List<CardEntity>, onSkip: () -> Unit) {
        val existingCards = database.cardDao().getAllCards().first()
        val existingCardKeys = existingCards.map { "${it.bankName}_${it.cardLast4}" }.toSet()

        cards.insertEachCounting(onSkip) { card ->
            val key = "${card.bankName}_${card.cardLast4}"
            if (!existingCardKeys.contains(key)) {
                val newCard = card.copy(id = 0)
                database.cardDao().insertCard(newCard)
            }
        }
    }

    /**
     * Import account balances with duplicate checking.
     * @param resolveProfileId remaps the source profile_id to its final local
     *   id (handles name-based dedup + orphan stripping). Caller passes a
     *   closure that already knows about the current profile map.
     */
    private suspend fun importAccountBalancesWithMerge(
        balances: List<AccountBalanceEntity>,
        resolveProfileId: (Long?) -> Long?,
        oldToNewTransactionIdMap: Map<Long, Long>,
        onSkip: () -> Unit
    ) {
        // Every row comes in as history. Where this phone already has a row at that account and
        // time, the backup's row still brings the account's settings, but the figure stays the phone's.
        balances.insertEachCounting(onSkip) { balance ->
            // Not known here (a masked backup lists no profiles): an account this phone has stays put.
            val mappedProfileId = resolveProfileId(balance.profileId)
                ?: database.accountBalanceDao().getLatestBalance(balance.bankName, balance.accountLast4)?.profileId
                ?: ProfileEntity.PERSONAL_ID
            val newBalance = balance.remappedForMerge(mappedProfileId, oldToNewTransactionIdMap)
            val local = database.accountBalanceDao()
                .getBalanceAtOrBefore(newBalance.bankName, newBalance.accountLast4, newBalance.timestamp)
                ?.takeIf { it.timestamp == newBalance.timestamp }
            database.accountBalanceDao().insertBalance(newBalance.keepingLedgerOf(local))
        }
    }

    /**
     * Import subscriptions with duplicate checking
     */
    private suspend fun importSubscriptionsWithMerge(subscriptions: List<SubscriptionEntity>, onSkip: () -> Unit) {
        val existingSubscriptions = database.subscriptionDao().getAllSubscriptions().first()
        val existingKeys = existingSubscriptions.map { "${it.merchantName}_${it.amount}" }.toSet()

        subscriptions.insertEachCounting(onSkip) { subscription ->
            val key = "${subscription.merchantName}_${subscription.amount}"
            if (!existingKeys.contains(key)) {
                val newSubscription = subscription.copy(id = 0)
                database.subscriptionDao().insertSubscription(newSubscription)
            }
        }
    }

    /**
     * A stable uid for a template: the real one, or — for a blank/legacy uid —
     * a deterministic content-derived id so re-importing the same legacy row is
     * idempotent (same content → same uid → deduped), while distinct legacy rows
     * still get distinct uids. New templates always carry a real uid.
     */
    private fun stableUid(t: RecurringTransactionEntity): String = t.uid.ifEmpty {
        "legacy:" + listOf(
            t.merchantName,
            t.amount.stripTrailingZeros().toPlainString(),
            t.currency,
            t.category,
            t.transactionType,
            t.frequency,
            t.dayOfMonth,
            t.dayOfWeek,
            t.bankName,
            t.accountLast4,
            t.note,
            t.profileId
        ).joinToString("|")
    }

    /**
     * Import recurring / scheduled manual transaction templates with duplicate
     * checking (#706). The dedup key covers every schedule-distinguishing field
     * (merchant, amount, currency, category, type, frequency, day-of-month/week,
     * profile), so a repeat MERGE of the same backup doesn't stack duplicates
     * while genuinely distinct templates are never collapsed (Greptile). The
     * source profile_id is remapped so materialized transactions land under the
     * right local profile, and a fresh id avoids colliding with local rows.
     */
    private suspend fun importRecurringTransactionsWithMerge(
        recurring: List<RecurringTransactionEntity>,
        resolveProfileId: (Long?) -> Long?,
        onSkip: () -> Unit
    ) {
        // Dedup on the stable [RecurringTransactionEntity.uid], not on mutable
        // content: a repeated restore of the same backup can't duplicate a
        // template (same uid), while genuinely distinct templates always have
        // distinct uids and are always kept. A blank/legacy uid gets a fresh one
        // so it still inserts.
        val seenUids = database.recurringTransactionDao().getAll().first()
            .map { it.uid }.filter { it.isNotEmpty() }.toMutableSet()

        recurring.insertEachCounting(onSkip) { template ->
            val uid = stableUid(template)
            if (seenUids.add(uid)) {
                database.recurringTransactionDao().insert(
                    template.copy(
                        id = 0,
                        uid = uid,
                        // Fall back to the default Personal profile (1) when unmapped,
                        // so a template never restores under a stale/invalid id.
                        profileId = resolveProfileId(template.profileId) ?: 1L
                    )
                )
            }
        }
    }

    /**
     * Goals + contributions (#914). Goals dedup on their stable uid (a local
     * goal with the same uid wins, like other merges); contributions dedup on
     * theirs, so a repeat MERGE is idempotent while new contributions made on
     * another device still come in. goal_id is remapped to the local goal, and
     * transaction_id through [transactionIdMap] (new + duplicate-by-hash rows);
     * an unmapped link is cleared so the money stays on the goal. Finally each
     * touched transaction's shares are capped to its amount, since local and
     * backup contributions could now both claim it.
     *
     * A uid match whose currency differs (an empty goal may change currency on
     * one device) keeps the local goal, and that goal's backup contributions
     * are skipped and counted: amounts are never converted implicitly.
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun importGoalsWithMerge(
        goals: List<GoalEntity>,
        contributions: List<GoalContributionEntity>,
        transactionIdMap: Map<Long, Long>,
        onSkip: () -> Unit
    ) {
        if (goals.isEmpty() && contributions.isEmpty()) return
        val dao = database.goalDao()
        val localGoalByUid = dao.getAllGoals().associateBy { it.uid }.toMutableMap()
        val goalIdMap = HashMap<Long, Long>()
        val otherCurrencyGoalIds = HashSet<Long>()
        goals.insertEachCounting(onSkip) { goal ->
            val uid = goal.uid.ifBlank { java.util.UUID.randomUUID().toString() }
            val local = localGoalByUid[uid]
            when {
                local == null -> {
                    val newId = dao.insertGoal(goal.copy(id = 0, uid = uid))
                    localGoalByUid[uid] = goal.copy(id = newId, uid = uid)
                    goalIdMap[goal.id] = newId
                }
                local.currency == goal.currency -> goalIdMap[goal.id] = local.id
                else -> otherCurrencyGoalIds += goal.id
            }
        }

        val seenUids = dao.getAllContributions().mapTo(HashSet()) { it.uid }
        val touchedTransactions = HashSet<Long>()
        contributions.insertEachCounting(onSkip) { c ->
            check(c.goalId !in otherCurrencyGoalIds) { "Goal ${c.goalId} is in another currency on this device" }
            val goalId = checkNotNull(goalIdMap[c.goalId]) { "Goal ${c.goalId} not in backup" }
            val uid = c.uid.ifBlank { java.util.UUID.randomUUID().toString() }
            if (seenUids.add(uid)) {
                // A row with money back linked (#1525) can't hold a goal share: a merge can map
                // the backup's row onto one here. The contribution keeps its amount, unattached.
                val transactionId = c.transactionId?.let { transactionIdMap[it] }
                    ?.takeUnless { database.refundLinkDao().hasLinks(it) }
                dao.insertContribution(c.copy(id = 0, uid = uid, goalId = goalId, transactionId = transactionId))
                transactionId?.let(touchedTransactions::add)
            }
        }
        touchedTransactions.forEach { id ->
            val amount = database.transactionDao().getTransactionById(id)?.amount ?: return@forEach
            val capped = com.pennywiseai.tracker.data.repository.GoalRules.capContributions(
                dao.getContributionsForTransaction(id), amount, LocalDateTime.now()
            )
            if (capped.isNotEmpty()) dao.updateContributions(capped)
        }
    }

    /**
     * Import merchant mappings with merge
     */
    private suspend fun importMerchantMappingsWithMerge(mappings: List<MerchantMappingEntity>, onSkip: () -> Unit) {
        mappings.insertEachCounting(onSkip) { mapping ->
            database.merchantMappingDao().insertMapping(mapping)
        }
    }

    /**
     * Import merchant aliases with merge. Aliases are keyed by merchant_name
     * (the PK), so a REPLACE insert lets a backup's alias overwrite any local
     * one for the same merchant — matching how merchant mappings merge.
     */
    private suspend fun importMerchantAliasesWithMerge(aliases: List<MerchantAliasEntity>, onSkip: () -> Unit) {
        aliases.insertEachCounting(onSkip) { alias ->
            database.merchantAliasDao().insertOrUpdateAlias(alias)
        }
    }

    /**
     * Import rules with merge semantics - skip if exists locally
     */
    private suspend fun importRulesWithMerge(rules: List<RuleEntity>, onSkip: () -> Unit) {
        val existingRuleIds = database.ruleDao().getAllRules().first().map { it.id }.toSet()

        rules.insertEachCounting(onSkip) { rule ->
            if (!existingRuleIds.contains(rule.id)) {
                database.ruleDao().insertRule(rule)
            }
        }
    }

    /**
     * Import budgets and budget categories with merge semantics - skip if exists locally
     */
    private suspend fun importBudgetsWithMerge(
        budgets: List<BudgetEntity>,
        budgetCategories: List<BudgetCategoryEntity>,
        resolveProfileId: (Long?) -> Long?,
        onSkip: () -> Unit
    ) {
        val existingBudgetNames = database.budgetDao().getAllBudgets().first().map { it.name }.toSet()

        budgets.insertEachCounting(onSkip) { budget ->
            // Nested transaction, not an isolated savepoint: a failing category marks the
            // outer one rollback-only, so it must propagate (rethrowIfSql), never be caught.
            if (!existingBudgetNames.contains(budget.name)) database.withTransaction {
                // Use the return value from insertBudget to get the new ID directly
                // instead of querying (which would miss inactive budgets)
                val newBudgetId = database.budgetDao().insertBudget(budget.withScope(budget.scope.remapped(resolveProfileId)).copy(id = 0))

                // Import categories for this budget using the returned ID
                budgetCategories.filter { it.budgetId == budget.id }.forEach { category ->
                    val updatedCategory = category.copy(id = 0, budgetId = newBudgetId)
                    database.budgetDao().insertBudgetCategory(updatedCategory)
                }
            }
        }
        // A category whose budget isn't in the backup is never reached above: count it.
        val backupBudgetIds = budgets.mapTo(HashSet()) { it.id }
        budgetCategories.forEach { if (it.budgetId !in backupBudgetIds) onSkip() }
    }

    /**
     * Insert backup profiles and return a `backup-id → local-id` map so other
     * tables (transactions, account balances) can rewrite their profile_id
     * column to point at the surviving local profile.
     *
     *  1. Personal (1) and Business (2) map to themselves by id: they can be renamed, so matching
     *     them by name would bring a renamed one back as a second profile. A full restore
     *     ([replace]) takes the backup's name and colour; a merge keeps this phone's.
     *  2. An added profile with an added local one's name (ignoring case) is that profile.
     *  3. Otherwise it is inserted under its own id, or a fresh one if a local profile has that id
     *     or a local budget still names it for a profile that was deleted.
     */
    private suspend fun importProfilesAndBuildMap(
        profiles: List<ProfileEntity>,
        replace: Boolean
    ): Map<Long, Long> {
        if (profiles.isEmpty()) return emptyMap()

        val dao = database.profileDao()
        val (seeded, added) = dao.getAllProfiles().partition { it.id in SEEDED_PROFILE_IDS }
        val addedByName = added.associateBy { it.name.trim().lowercase() }
        val takenIds = (seeded + added).map { it.id }.toMutableSet()
        var nextId = maxOf(dao.highestUsedId(), profiles.maxOf { it.id }) + 1

        val map = mutableMapOf<Long, Long>()
        for (profile in profiles) {
            // Personal and Business are the same two everywhere, whatever they are called.
            if (profile.id in SEEDED_PROFILE_IDS) {
                if (profile.id !in takenIds) dao.insert(profile) else if (replace) dao.update(profile)
                takenIds += profile.id
                map[profile.id] = profile.id
                continue
            }
            val matched = addedByName[profile.name.trim().lowercase()]
            if (matched != null && replace) dao.update(profile.copy(id = matched.id))
            val finalId = matched?.id
                ?: (if (profile.id in takenIds || dao.countBudgets(profile.id) > 0) nextId++ else profile.id).also {
                    dao.insert(profile.copy(id = it))
                    takenIds += it
                }
            map[profile.id] = finalId
        }
        // A full restore leaves what the backup had. Everything filed under these is already gone.
        if (replace) added.filter { it.id !in map.values }.forEach { dao.deleteById(it.id) }
        return map
    }

    /**
     * Split-bill shares (#346). A share is restored only onto a loan this
     * import inserted ([loanIdFor]; its principal was sized with the share)
     * and onto its bill ([transactionIdMap]: new, or an existing one with the
     * same hash) while that bill can still take it: an unlinked expense in the
     * loan's currency, room left in its amount, not already split with that
     * person, under the people limit. Otherwise it is skipped and counted.
     *
     * Loans are never changed here: a skipped share's debt stays on its
     * restored loan, as a loan-linked bill's does, so a restore can't erase
     * money someone owes. Every touched bill's total is then rebuilt.
     */
    private suspend fun importLoanShares(
        shares: List<LoanShareEntity>,
        loanIdFor: (Long) -> Long?,
        transactionIdMap: Map<Long, Long>,
        portableBillGuard: (suspend (LoanShareEntity, TransactionEntity, LoanEntity) -> Boolean)? = null,
        onSkip: () -> Unit
    ) {
        if (shares.isEmpty()) return
        val dao = database.loanDao()
        val touched = HashSet<Long>()
        shares.insertEachCounting(onSkip) { share ->
            val loanId = checkNotNull(loanIdFor(share.loanId)) { "Loan ${share.loanId} not restored" }
            val transactionId = checkNotNull(transactionIdMap[share.transactionId]) { "Transaction ${share.transactionId} not restored" }
            val bill = checkNotNull(database.transactionDao().getTransactionById(transactionId)) { "Transaction $transactionId missing" }
            val loan = checkNotNull(dao.getLoanById(loanId)) { "Loan $loanId missing" }
            check(portableBillGuard?.invoke(share, bill, loan) != false) { "Portable bill no longer matches the archive" }
            check(com.pennywiseai.tracker.domain.loan.SplitRules.isBill(bill.transactionType) && bill.loanId == null) { "Bill $transactionId can't be split" }
            // A merge can map the bill onto a row here that has money back linked (#1525).
            check(!database.refundLinkDao().hasLinks(transactionId)) { "Bill $transactionId has money back linked" }
            check(bill.currency.equals(loan.currency, ignoreCase = true)) { "Share currency differs from its bill" }
            val existing = dao.getSharesForTransaction(transactionId)
            check(existing.size < com.pennywiseai.tracker.domain.loan.SplitRules.MAX_PEOPLE) { "Bill $transactionId is full" }
            check(existing.none {
                val person = dao.getLoanById(it.loanId)?.personName
                if (portableBillGuard != null) person?.trim().equals(loan.personName.trim(), ignoreCase = true)
                else person == loan.personName
            }) { "Bill $transactionId is already split with that person" }
            val taken = existing.fold(java.math.BigDecimal.ZERO) { sum, s -> sum + s.amount }
            check(share.amount.signum() > 0 && taken + share.amount <= bill.amount) { "Shares would exceed bill $transactionId" }
            dao.insertShare(share.copy(id = 0, loanId = loanId, transactionId = transactionId))
            touched += transactionId
        }
        touched.forEach { database.transactionDao().syncLentSharesTotal(it) }
    }

    /**
     * Money back (#1525). Each backed-up link goes onto its two rows ([idMap]) when at least
     * one of them is new to this device ([restored]; a link between two matched local rows is
     * already the user's own) and it still passes the rules [RefundLinkDao.link] applies;
     * otherwise it is skipped and counted. Old reimbursement links (#1389) restore as they
     * were: like the migration, a restore never turns them into money back.
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun importRefundLinks(
        links: List<RefundLinkEntity>,
        idMap: Map<Long, Long>,
        restored: (Long) -> Boolean,
        onSkip: () -> Unit
    ) {
        val dao = database.refundLinkDao()
        links.insertEachCounting(onSkip) { link ->
            val purchaseId = checkNotNull(idMap[link.purchaseId]) { "Purchase ${link.purchaseId} not restored" }
            val refundId = checkNotNull(idMap[link.refundId]) { "Refund ${link.refundId} not restored" }
            if (!restored(link.purchaseId) && !restored(link.refundId)) return@insertEachCounting
            check(dao.link(purchaseId, listOf(refundId to link.amount)).isNotEmpty()) { "Link $purchaseId ← $refundId breaks a money-back rule" }
        }
    }

    /**
     * Import user preferences
     */
    @androidx.annotation.VisibleForTesting
    internal suspend fun importPreferences(
        preferences: PreferencesSnapshot,
        profileId: (Long) -> Long? = { it }
    ) {
        // Theme preferences
        preferences.theme.isDarkThemeEnabled?.let {
            userPreferencesRepository.updateDarkTheme(it)
        }
        userPreferencesRepository.updateDynamicColor(preferences.theme.isDynamicColorEnabled)
        preferences.theme.hiddenNavTabs?.let {
            userPreferencesRepository.updateHiddenNavTabs(it.toSet())
        }

        // SMS preferences
        userPreferencesRepository.updateHasSkippedSmsPermission(preferences.sms.hasSkippedSmsPermission)
        userPreferencesRepository.updateSmsScanMonths(preferences.sms.smsScanMonths)
        // Only enable custom-date mode when a paired date is present. A flag-without-date
        // state would leave a "Scan from a custom start date" subtitle while the limited-data
        // banner is suppressed (TransactionsViewModel can't resolve a start date).
        val restoredCustomDate = preferences.sms.smsScanCustomDate
        restoredCustomDate?.let {
            userPreferencesRepository.updateSmsScanCustomDate(it)
        }
        userPreferencesRepository.updateSmsScanUseCustomDate(
            preferences.sms.smsScanUseCustomDate && restoredCustomDate != null
        )
        preferences.sms.lastScanTimestamp?.let {
            userPreferencesRepository.updateLastScanTimestamp(it)
        }
        preferences.sms.lastScanPeriod?.let {
            userPreferencesRepository.updateLastScanPeriod(it)
        }

        // Developer preferences
        userPreferencesRepository.updateDeveloperMode(preferences.developer.isDeveloperModeEnabled)
        preferences.developer.systemPrompt?.let {
            userPreferencesRepository.updateSystemPrompt(it)
        }

        // App preferences
        BankAccountMergeStore(context)
            .restore(preferences.app.bankAccountMerges)
        BankAccountMergeStore(context)
            .restoreNumberless(preferences.app.numberlessAccounts)
        userPreferencesRepository.updateHasShownScanTutorial(preferences.app.hasShownScanTutorial)
        preferences.app.firstLaunchTime?.let {
            userPreferencesRepository.updateFirstLaunchTime(it)
        }
        userPreferencesRepository.updateHasShownReviewPrompt(preferences.app.hasShownReviewPrompt)
        // Additive: a restore can start ignoring an account but never silently
        // un-ignores one the user set up on this device (#826).
        if (preferences.app.ignoredAccounts.isNotEmpty()) {
            ignoredAccountsStore.replaceAll(
                ignoredAccountsStore.keys() + preferences.app.ignoredAccounts
            )
        }
        // The backup's order wins; one without an order leaves this device's alone.
        if (preferences.app.accountOrder.isNotEmpty()) {
            AccountOrderStore(context).replaceAll(preferences.app.accountOrder)
        }
        preferences.app.lastReviewPromptTime?.let {
            userPreferencesRepository.updateLastReviewPromptTime(it)
        }
        // Additive, like ignored accounts: a restore never brings back a suggestion
        // dismissed on this device.
        userPreferencesRepository.addDismissedRecurringSuggestions(preferences.app.dismissedRecurringSuggestions)
        TaughtTemplatesStore(context).restore(preferences.app.taughtTemplates)

        // Like the license: fills in a missing UPI ID, never replaces one set here (#346).
        preferences.app.upiId?.takeIf { com.pennywiseai.tracker.domain.loan.UpiRequest.isValidUpiId(it) }?.let { id ->
            if (userPreferencesRepository.upiId.first() == null) userPreferencesRepository.setUpiId(id)
        }

        // Every other setting: after the sections above, so the
        // backup's value wins where both carry one.
        preferences.settings?.let { settings ->
            userPreferencesRepository.restoreSettings(settings, profileId)
            settings.webhookIntervalHours?.takeIf { it in 1..24 }?.let { webhookPreferences.setInterval(it) }
            settings.trackedNotificationApps?.let { trackedNotificationAppsStore.replaceAll(it.toSet()) }
            settings.learnedSenders?.let { learnedSendersStore.restore(it) }
        }

        // A license in the backup only overrides when this install has none —
        // never clobber a key the user already activated here.
        preferences.app.licenseKey?.let { key ->
            if (userPreferencesRepository.storedLicense.first() == null) {
                licenseRestorer.restore(key, preferences.app.licenseInstanceId)
            }
        }
    }
}

/**
 * The reimbursement links (#1389) to write once a restore's transactions are in, as
 * (local row id, local payment id). Rows are inserted without the link, because the
 * payment it names may come later in the file and its id changes in a MERGE. [idMap]
 * maps backup ids to local ids; [restored] says which backup rows this import inserted.
 * A link whose payment didn't come through is dropped: the row stays reimbursed, unlinked.
 */
internal fun reimbursementLinks(
    transactions: List<TransactionEntity>,
    idMap: Map<Long, Long>,
    restored: (Long) -> Boolean,
): List<Pair<Long, Long>> = transactions.mapNotNull { tx ->
    val paymentId = tx.reimbursedById ?: return@mapNotNull null
    if (!restored(tx.id)) return@mapNotNull null
    val id = idMap[tx.id] ?: return@mapNotNull null
    val payment = idMap[paymentId] ?: return@mapNotNull null
    (id to payment).takeIf { id != payment }
}

/**
 * A backup from before schema 74 holds manual openings back-solved with rows in other
 * currencies counted. MIGRATION_73_74 moved the live ones once; this moves the restored
 * ones the same way, in memory before anything is written, so the balance the backup
 * showed is the one shown after the restore. Same rows, same sum: each account's first
 * opening, shifted by its live rows (and transfers naming it) in another currency.
 */
internal fun PennyWiseBackup.withCurrencyRebasedOpenings(): PennyWiseBackup {
    if (metadata.databaseVersion >= CURRENCY_FILTERED_SCHEMA) return this
    val live = database.transactions.filterNot { it.isDeleted }
    val transfers = live.filter { it.transactionType == TransactionType.TRANSFER }
    val firstOpenings = database.accountBalances
        .filter { it.sourceType == "OPENING" }
        .groupBy { it.bankName to it.accountLast4 }
        .values.map { rows -> rows.minBy { it.timestamp } }
    if (firstOpenings.isEmpty()) return this
    val balances = database.accountBalances.map { row ->
        if (firstOpenings.none { it === row }) return@map row
        val foreign = signedAccountSum(
            row.bankName,
            row.accountLast4,
            direct = live.filter { it.bankName == row.bankName && it.accountNumber == row.accountLast4 },
            transfers = transfers.filter { it.fromAccount == row.accountLast4 || it.toAccount == row.accountLast4 }
        ) { it.currency != row.currency }
        if (foreign.signum() == 0) row else row.copy(balance = row.balance + foreign)
    }
    return copy(database = database.copy(accountBalances = balances))
}

/**
 * A backup from before schema 81 has no currency_chosen: its hand-made accounts get the flag
 * MIGRATION_80_81 gave them (same rule as `BACKFILL_CURRENCY_CHOSEN`), or a card's
 * currency is lost again (#1865). In memory before anything is written, so only the backup's
 * own accounts are read, and the flag lands in the same transaction as the rows.
 */
internal fun PennyWiseBackup.withCurrencyChosenBackfilled(): PennyWiseBackup {
    if (metadata.databaseVersion >= CURRENCY_CHOSEN_SCHEMA) return this
    val handMade = database.accountBalances.groupBy { it.bankName to it.accountLast4 }
        .filterValues { rows -> rows.none { it.smsSource != null } && rows.any { it.sourceType == "MANUAL" || it.sourceType == "OPENING" } }
        .keys
    if (handMade.isEmpty()) return this
    val balances = database.accountBalances.map { if ((it.bankName to it.accountLast4) in handMade) it.copy(currencyChosen = true) else it }
    return copy(database = database.copy(accountBalances = balances))
}

/** Every install has these two, under these ids. */
private val SEEDED_PROFILE_IDS = setOf(ProfileEntity.PERSONAL_ID, ProfileEntity.BUSINESS_ID)

/** The schema that records a currency the user chose (MIGRATION_80_81). */
private const val CURRENCY_CHOSEN_SCHEMA = 81

/** The schema whose manual balances count only rows in the account's currency (MIGRATION_73_74). */
private const val CURRENCY_FILTERED_SCHEMA = 74

/**
 * A merged balance row that lands on a row this phone already has (same account and time):
 * the account's settings (profile, alias, type, card days) come from the backup, as
 * before, but the figure and its transaction stay the phone's. The phone's row agrees with the
 * phone's own transactions; the backup's copy of one was skipped as a duplicate, and taking its
 * figure would drop a live transaction from the balance (#1718). A limit only the backup has is kept.
 */
internal fun AccountBalanceEntity.keepingLedgerOf(local: AccountBalanceEntity?): AccountBalanceEntity =
    if (local == null) {
        this
    } else {
        copy(
            id = local.id,
            balance = local.balance,
            // A figure never changes currency: the phone's balance stays in the phone's currency.
            currency = local.currency,
            creditLimit = local.creditLimit ?: creditLimit.takeIf { currency == local.currency },
            // The backup's card bill is an amount too: only in its own currency.
            cardBillAmount = if (currency == local.currency) cardBillAmount else local.cardBillAmount,
            cardBillAsOf = if (currency == local.currency) cardBillAsOf else local.cardBillAsOf,
            // A pick of another currency isn't a pick of the phone's.
            currencyChosen = if (currency == local.currency) currencyChosen || local.currencyChosen else local.currencyChosen,
            transactionId = local.transactionId,
            smsSource = local.smsSource,
            sourceType = local.sourceType,
            createdAt = local.createdAt
        )
    }

/**
 * A backed-up balance row as a merge inserts it: a new id, the local profile, and the
 * transaction link through the old-to-local map. A link whose transaction didn't restore
 * is dropped, never kept as the backup's id, which may be another local transaction's.
 */
internal fun AccountBalanceEntity.remappedForMerge(
    profileId: Long,
    oldToNewTransactionIdMap: Map<Long, Long>
): AccountBalanceEntity = copy(
    id = 0,
    profileId = profileId,
    transactionId = transactionId?.let { oldToNewTransactionIdMap[it] }
)
