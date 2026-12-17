package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Update
import com.pennywiseai.shared.SharedRuleItem
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity.Companion.canonicalBank
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity.Companion.eligibleSuffix
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedCardStatementPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleApplicationEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionSplitEntity
import com.pennywiseai.shared.data.local.entity.SharedTripEntity
import com.pennywiseai.shared.data.local.entity.SharedTripMemberEntity
import com.pennywiseai.shared.data.local.entity.accountSupportsLowBalanceAlert
import com.pennywiseai.shared.data.model.SharedTransaction
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.repository.mapper.toDomain
import com.pennywiseai.shared.data.repository.mapper.toEntity
import com.pennywiseai.shared.data.statement.SharedStatementBalanceCheck
import com.pennywiseai.shared.data.statement.SharedStatementCandidate
import com.pennywiseai.shared.data.statement.StatementRulesChanged
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.cards.CardCreditCorrectionPlan
import com.pennywiseai.shared.domain.cards.CardCreditEvidence
import com.pennywiseai.shared.domain.cards.CardStatementPaymentChangeException
import com.pennywiseai.shared.domain.cards.CardStatementPayments
import com.pennywiseai.shared.domain.cards.CardStatementSettings
import com.pennywiseai.shared.domain.cards.ReportedCardCredit
import com.pennywiseai.shared.domain.money.InvalidSplitException
import com.pennywiseai.shared.domain.money.LinkedMovements
import com.pennywiseai.shared.domain.money.LinkedSourceChangeException
import com.pennywiseai.shared.domain.money.MoneyTotals
import com.pennywiseai.shared.domain.money.RecurringCadence
import com.pennywiseai.shared.domain.money.RecurringSchedule
import com.pennywiseai.shared.domain.money.SplitParentChangeException
import com.pennywiseai.shared.domain.money.SubscriptionCharge
import com.pennywiseai.shared.domain.money.SubscriptionRecognition
import com.pennywiseai.shared.domain.money.TransactionSplits
import com.pennywiseai.shared.domain.reimbursements.Reimbursements
import com.pennywiseai.shared.domain.rules.RuleAccountIdentity
import com.pennywiseai.shared.domain.rules.RuleCalendarTime
import com.pennywiseai.shared.domain.rules.RuleTextEvidence
import com.pennywiseai.shared.domain.rules.SharedRuleApplicationDraft
import com.pennywiseai.shared.domain.rules.SharedRuleEvaluator
import com.pennywiseai.shared.domain.trips.Trips
import com.pennywiseai.shared.domain.usecase.AiSmsValidator
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.json.Json
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val TRANSFER = "TRANSFER"
private const val RETAINED_RULE_APPLICATIONS = 500

private sealed interface ReminderPaymentEvidence {
    data object Absent : ReminderPaymentEvidence
    data object RequiresReview : ReminderPaymentEvidence
    data class Matched(val charge: SubscriptionCharge) : ReminderPaymentEvidence
}

/**
 * Every transaction write, with the balance of each manual account it touches re-derived in the
 * same database transaction.
 *
 * A manual account is one the user opened in the app: its latest balance row carries an opening
 * balance, and its balance is that opening plus its live transactions in the account's own
 * currency (income in, everything else out). A transfer leg moves its own account in or out; a
 * lone TRANSFER (no pair, as stored before v6 or read from an SMS) has no direction and doesn't count.
 * Because the figure is derived, a repeated delete or a retried write can't move it twice.
 * An account whose latest row has no opening (an SMS snapshot newer than the user's figure, or
 * anything stored before v4) keeps the balance it was given: nothing here rewrites it. A credit
 * card keeps its opening but isn't re-derived (its balance is owed, so spending raises it), so
 * switching its type back resumes following.
 */
@Dao
abstract class SharedLedgerDao {

    /**
     * [opensAccount]: a manual add, so an account named on the row that has no balance yet opens at 0.
     * [resolvesUnrecognizedSmsId]: the waiting bank text this row was added from, removed in the
     * same write. If it's already gone (added or dismissed a moment ago), nothing is saved.
     * [sourceSmsBody]: an automatic import consumes any copy of the message held for manual review.
     */
    @Transaction
    internal open suspend fun insert(
        row: SharedTransactionEntity,
        opensAccount: Boolean,
        now: Long,
        resolvesUnrecognizedSmsId: Long?,
        sourceSmsBody: String?,
        application: SharedRuleApplicationDraft? = null,
        reportedCredit: ReportedCardCredit? = null,
        tagDao: SharedTagDao? = null
    ): Long {
        if (sourceSmsBody != null && hasTransactionHash(AiSmsValidator.aiTransactionHash(sourceSmsBody))) {
            throw DuplicateSmsTransactionException()
        }
        if (resolvesUnrecognizedSmsId != null && deleteUnrecognizedSms(resolvesUnrecognizedSmsId) == 0) {
            throw UnrecognizedSmsGoneException()
        }
        if (opensAccount) requireAccountCurrency(row)
        if (opensAccount) openIfMissing(row, now)
        val id = insertRow(row)
        // Roll back a pending review deletion or account creation on a hash collision.
        if (id == -1L) throw DuplicateSmsTransactionException()
        if (reportedCredit != null) recordReportedCardCredit(reportedCredit, now)
        tagCapturedRow(application, id, now, tagDao)
        if (application != null && ruleById(application.ruleId) != null) {
            recordRuleApplication(application, id, now)
            trimRuleApplications()
        }
        if (sourceSmsBody != null) deleteUnrecognizedSmsByBody(sourceSmsBody)
        rederive(row.bankName, row.accountLast4, now, userWrite = opensAccount)
        if (Trips.automaticCandidate(row.transactionType, row.excludedFromAnalytics)) {
            val zone = TimeZone.currentSystemDefault()
            val trip = activeAutomaticTrips(Trips.storedDay(now, zone)).singleOrNull()
            if (trip != null) addToAutomaticTrip(row, id, trip, zone)
        }
        return id
    }

    @Transaction
    internal open suspend fun insertAll(rows: List<SharedTransactionEntity>, now: Long) {
        insertRows(rows)
        rows.map { it.bankName to it.accountLast4 }.distinct().forEach { (bank, last4) -> rederive(bank, last4, now, userWrite = false) }
    }

    /** Recheck authoritative duplicates and save selected rows and affected balances in one write. */
    @Transaction
    internal open suspend fun commitStatement(candidates: List<SharedStatementCandidate>, now: Long, tagDao: SharedTagDao? = null): Int {
        val rules = activeStatementRules()
        val blocked = candidates.filterTo(mutableSetOf()) { it.isBlockedBy(rules) }
        if (blocked.isNotEmpty()) throw StatementRulesChanged(blocked)
        val affectedAccounts = mutableSetOf<Pair<String, String>>()
        val zone = TimeZone.currentSystemDefault()
        val trip = activeAutomaticTrips(Trips.storedDay(now, zone)).singleOrNull()
        val existingRules = candidates.mapNotNull { it.application?.ruleId }.distinct().filter { ruleById(it) != null }.toSet()
        var recordedApplication = false
        var inserted = 0
        for (candidate in candidates) {
            val transaction = candidate.transaction
            val legacy = candidate.legacyHash
            if (legacy != null && hasTransactionHash(legacy)) continue
            val reference = candidate.trustedReference
            if (reference != null && statementReferenceRows(reference).any { candidate.matchesReference(it.toDomain()) }) continue
            val row = transaction.toEntity()
            val id = insertRow(row)
            if (id == -1L) continue
            inserted++
            val application = candidate.application
            tagCapturedRow(application, id, now, tagDao)
            if (application != null && application.ruleId in existingRules) {
                recordRuleApplication(application, id, now)
                recordedApplication = true
            }
            if (trip != null) addToAutomaticTrip(row, id, trip, zone)
            val bank = transaction.bankName ?: continue
            val last4 = transaction.accountLast4.orEmpty()
            if (last4.isNotEmpty() && balanceRows(bank, last4) == 0) {
                insertBalance(
                    SharedAccountBalanceEntity(
                        bankName = bank,
                        accountLast4 = last4,
                        timestampEpochMillis = transaction.occurredAtEpochMillis,
                        balanceMinor = 0,
                        currency = transaction.currency,
                        createdAtEpochMillis = now
                    )
                )
                deleteCaptureAliasesFrom(canonicalBank(bank), last4)
            }
            affectedAccounts += bank to last4
        }
        if (recordedApplication) trimRuleApplications()
        for ((bank, last4) in affectedAccounts) rederive(bank, last4, now, userWrite = false)
        return inserted
    }

    /** The same write connection owns the trip and the newly inserted row in this profile. */
    private suspend fun addToAutomaticTrip(row: SharedTransactionEntity, id: Long, trip: SharedTripEntity, zone: TimeZone) {
        if (!Trips.automaticCandidate(row.transactionType, row.excludedFromAnalytics)) return
        val day = Trips.storedDay(row.occurredAtEpochMillis, zone)
        if (!Trips.dayInWindow(trip.startEpochMillis, trip.endEpochMillis, day)) return
        if (hasTripExclusion(trip.id, Trips.exclusionKey(id, row.transactionHash))) return
        insertAutomaticTripMember(SharedTripMemberEntity(id, trip.id))
    }

    @Query(
        """
        SELECT * FROM shared_transaction_groups
        WHERE automatic_assignment = 1 AND start_epoch_millis <= :today
          AND (end_epoch_millis IS NULL OR end_epoch_millis >= :today)
        LIMIT 2
        """
    )
    protected abstract suspend fun activeAutomaticTrips(today: Long): List<SharedTripEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM shared_trip_exclusions WHERE group_id = :tripId AND transaction_key = :key)")
    protected abstract suspend fun hasTripExclusion(tripId: Long, key: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertAutomaticTripMember(row: SharedTripMemberEntity)

    @Query("SELECT * FROM shared_transactions WHERE reference = :reference")
    internal abstract suspend fun statementReferenceRows(reference: String): List<SharedTransactionEntity>

    @Query("SELECT * FROM shared_transaction_rules WHERE is_active = 1")
    protected abstract suspend fun activeStatementRules(): List<SharedRuleEntity>

    @Transaction
    internal open suspend fun checkStatementBalance(
        row: SharedTransaction,
        ruleSubject: SharedRuleEvaluator.Subject = SharedRuleEvaluator.Subject(
            row.merchantName, row.bankName, row.category, row.transactionType.name,
            ruleLocalTimestamp = RuleCalendarTime.storedOrDate(row.ruleLocalTimestamp, row.occurredAtEpochMillis, TimeZone.currentSystemDefault()),
            accountKey = RuleAccountIdentity.ledgerKey(row.bankName, row.accountLast4, row.transactionHash)
        )
    ): SharedStatementBalanceCheck? {
        val bank = row.bankName ?: return null
        val last4 = row.accountLast4.orEmpty()
        val reported = row.balanceAfterMinor ?: return null
        val latest = latestBalance(bank, last4)?.takeIf { it.currency.equals(row.currency, true) } ?: return null
        val canApply = !latest.isCreditCard && latest.balanceMinor != reported &&
            (latest.openingBalanceMinor != null || latest.timestampEpochMillis <= row.occurredAtEpochMillis) &&
            !hasLaterTransactions(bank, last4, latest.currency, row.occurredAtEpochMillis)
        return SharedStatementBalanceCheck(
            bank, last4, row.currency, row.occurredAtEpochMillis, reported, latest.balanceMinor, canApply, latest.timestampEpochMillis,
            ruleSubject, RuleTextEvidence.localNote(row.note)
        )
    }

    /** Change only the account the user reviewed, and only if newer activity has not made the statement stale. */
    @Transaction
    internal open suspend fun applyStatementBalance(check: SharedStatementBalanceCheck, now: Long): Boolean {
        if (!check.canApply) return false
        if (SharedRuleEvaluator.blocksBankCapture(activeStatementRules(), check.ruleSubject, check.ruleText)) return false
        val account = latestBalance(check.bankName, check.accountLast4)
            ?.takeIf {
                !it.isCreditCard && it.currency.equals(check.currency, true) &&
                    it.balanceMinor == check.recordedBalanceMinor && it.timestampEpochMillis == check.recordedTimestamp
            } ?: return false
        if (hasLaterTransactions(check.bankName, check.accountLast4, check.currency, check.statementTimestamp)) return false
        if (account.openingBalanceMinor == null) {
            if (account.timestampEpochMillis > check.statementTimestamp) return false
            insertBalance(
                account.copy(
                    id = 0,
                    balanceMinor = check.statementBalanceMinor,
                    timestampEpochMillis = check.statementTimestamp,
                    createdAtEpochMillis = now
                )
            )
        } else {
            val opening = check.statementBalanceMinor.minusExact(signedSum(check.bankName, check.accountLast4, check.currency))
            updateBalance(
                account.copy(balanceMinor = check.statementBalanceMinor, openingBalanceMinor = opening, timestampEpochMillis = now)
            )
        }
        return true
    }

    @Query("""
        SELECT EXISTS(
            SELECT 1 FROM shared_transactions
            WHERE is_deleted = 0 AND bank_name = :bank AND COALESCE(account_last4, '') = :last4
                AND UPPER(currency) = UPPER(:currency) AND occurred_at_epoch_millis > :after
        )
    """)
    protected abstract suspend fun hasLaterTransactions(bank: String, last4: String, currency: String, after: Long): Boolean

    /**
     * Re-derives the account the row left as well as the one it is on now. A transfer leg keeps
     * its pair: only its labels can change here, the money is edited through [updateTransfer].
     */
    @Transaction
    internal open suspend fun update(edited: SharedTransactionEntity, opensAccount: Boolean, now: Long) {
        val old = byId(edited.id)
        // A copy read before a delete would bring the row back, and its amount into the balance.
        if (old?.isDeleted == true) throw TransactionGoneException()
        // Pair fields are only ever written by the transfer writes, and the reimbursement status by
        // its own write (a stale copy can't undo a "paid back"). A row edited into income or a
        // transfer isn't money out anymore, so it stops being a reimbursable expense.
        val row = edited.copy(
            transferPairId = old?.transferPairId,
            isTransferIn = old?.isTransferIn ?: false,
            reimbursementStatus = old?.reimbursementStatus?.takeIf { Reimbursements.canCarry(edited.transactionType) }
        )
        if (old?.transferPairId != null) {
            // A stale copy of a deleted side would bring back half a transfer.
            if (old.isDeleted) throw TransactionGoneException()
            if (!keepsLeg(old, row)) throw TransferPairChangeException()
        }
        // Only a move opens an account: editing an SMS row in place must not add a zero one beside it.
        val moved = old == null || old.bankName != row.bankName || old.accountLast4.orEmpty() != row.accountLast4.orEmpty()
        if (old != null && (moved || old.amountMinor != row.amountMinor || !old.currency.equals(row.currency, true) ||
                old.occurredAtEpochMillis != row.occurredAtEpochMillis || old.transactionType != row.transactionType ||
                old.isRefund != row.isRefund) && hasCardStatementLink(row.id)
        ) {
            throw CardStatementPaymentChangeException()
        }
        // An unrelated edit keeps what it had: an SMS row in a foreign currency stays on its card.
        if (opensAccount && (moved || !row.currency.equals(old?.currency, ignoreCase = true))) requireAccountCurrency(row)
        if (opensAccount && moved) openIfMissing(row, now)
        // The parts were sized to the stored amount, in its currency (they have none of their own).
        if (old != null && (old.amountMinor != row.amountMinor || !old.currency.equals(row.currency, ignoreCase = true)) &&
            splitCount(row.id) > 0
        ) {
            throw SplitParentChangeException()
        }
        if (old != null && (
                old.amountMinor != row.amountMinor || old.currency != row.currency ||
                    old.transactionType != row.transactionType || old.isRefund != row.isRefund
                ) && !LinkedMovements.canKeepSource(
                old.transactionType, row.transactionType, old.currency, row.currency,
                row.amountMinor, row.isRefund, movementAmounts(row.id)
            )
        ) {
            throw LinkedSourceChangeException()
        }
        updateRow(row)
        // A transfer isn't spending, so it can't stay in a trip (Trips.canJoin).
        if (row.transactionType == TRANSFER) deleteTripLink(row.id)
        if (old != null && moved) rederive(old.bankName, old.accountLast4, now, userWrite = opensAccount)
        rederive(row.bankName, row.accountLast4, now, userWrite = opensAccount)
    }

    /**
     * A second delete of the same row finds it already gone and changes nothing. The row stays (as
     * a marker), so the ON DELETE CASCADE of splits, tags and trips never runs: its parts, tag links
     * and trip link are removed here, and a tag nothing else carries goes with them.
     * Deleting either leg of a transfer deletes both, so no account is left with half of it.
     */
    @Transaction
    internal open suspend fun softDelete(id: Long, now: Long) {
        val old = byId(id)?.takeUnless { it.isDeleted } ?: return
        val rows = old.transferPairId?.let { liveLegs(it) }?.takeIf { it.isNotEmpty() } ?: listOf(old)
        softDeleteRows(rows, now)
    }

    @Query("SELECT * FROM shared_transaction_rules WHERE id = :id")
    protected abstract suspend fun ruleById(id: String): SharedRuleEntity?

    // Use the tag DAO from this ledger's database while the insert's write transaction is active.
    private suspend fun tagCapturedRow(application: SharedRuleApplicationDraft?, id: Long, now: Long, tagDao: SharedTagDao?) {
        val names = application?.newTags.orEmpty()
        if (names.isNotEmpty()) checkNotNull(tagDao).setTags(id, names, now)
    }

    @OptIn(ExperimentalUuidApi::class)
    private suspend fun recordRuleApplication(application: SharedRuleApplicationDraft, transactionId: Long, now: Long) {
        insertRuleApplication(
            SharedRuleApplicationEntity(
                id = Uuid.random().toString(),
                ruleId = application.ruleId,
                ruleName = application.ruleName.take(120),
                transactionId = transactionId,
                fieldsModifiedJson = Json.encodeToString(application.fields),
                appliedAtEpochMillis = now
            )
        )
    }

    @Insert
    protected abstract suspend fun insertRuleApplication(application: SharedRuleApplicationEntity)

    @Query(
        """
        DELETE FROM shared_rule_applications WHERE id IN (
            SELECT id FROM shared_rule_applications ORDER BY applied_at_epoch_millis DESC, rowid DESC
            LIMIT -1 OFFSET $RETAINED_RULE_APPLICATIONS
        )
        """
    )
    protected abstract suspend fun trimRuleApplications()

    @Query("DELETE FROM shared_rule_applications WHERE transaction_id = :transactionId")
    protected abstract suspend fun deleteRuleApplications(transactionId: Long)

    @Query("SELECT name FROM shared_transaction_rules")
    protected abstract suspend fun ruleNames(): List<String>

    @Insert
    protected abstract suspend fun insertImportedRule(rule: SharedRuleEntity)

    @Transaction
    internal open suspend fun mergeImportedRules(rules: List<SharedRuleItem>, now: Long): Int {
        val names = ruleNames().map { it.trim().lowercase() }.toMutableSet()
        var count = 0
        for (rule in rules) {
            val name = rule.name.trim()
            if (!names.add(name.lowercase())) continue
            insertImportedRule(
                SharedRuleEntity(
                    id = rule.id,
                    name = name,
                    priority = rule.priority,
                    conditionsJson = rule.conditionsJson,
                    actionsJson = rule.actionsJson,
                    isActive = rule.isEnabled,
                    isSystemTemplate = false,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now
                )
            )
            count++
        }
        return count
    }

    @Transaction
    internal open suspend fun applyHistoricalCategoryRule(rule: SharedRuleItem, ids: List<Long>, now: Long): Int {
        val current = ruleById(rule.id)
        require(
            current?.isActive == true && current.conditionsJson == rule.conditionsJson && current.actionsJson == rule.actionsJson
        ) { "The rule changed. Open a new preview." }
        val application = SharedRuleApplicationDraft(current.id, current.name, listOf("CATEGORY"))
        val zone = TimeZone.currentSystemDefault()
        var changed = 0
        for (chunk in ids.distinct().chunked(500)) {
            val splitIds = selectedSplitIds(chunk).toSet()
            for (row in selectedLiveRows(chunk)) {
                if (row.transactionType == TRANSFER || row.id in splitIds) continue
                val subject = SharedRuleEvaluator.Subject(
                    row.merchantName, row.bankName, row.category, row.transactionType, row.amountMinor, row.currency,
                    RuleCalendarTime.storedOrDate(row.ruleLocalTimestamp, row.occurredAtEpochMillis, zone),
                    accountKey = RuleAccountIdentity.ledgerKey(row.bankName, row.accountLast4, row.transactionHash)
                )
                val category = SharedRuleEvaluator.historicalCategory(rule, subject, row.note) ?: continue
                require(categoryExists(category)) { "The rule's category no longer exists." }
                updateRow(row.copy(category = category, updatedAtEpochMillis = now))
                recordRuleApplication(application, row.id, now)
                changed++
            }
        }
        if (changed > 0) trimRuleApplications()
        return changed
    }

    @Transaction
    internal open suspend fun bulkEdit(
        ids: List<Long>,
        action: SharedBulkTransactionAction,
        category: String?,
        now: Long
    ): SharedBulkTransactionResult {
        val selected = ids.distinct()
        val rows = selected.chunked(500).flatMap { selectedLiveRows(it) }
        if (action == SharedBulkTransactionAction.DELETE) {
            val pairs = rows.mapNotNull { it.transferPairId }.distinct()
            val deleted = (rows + pairs.flatMap { liveLegs(it) }).distinctBy { it.id }
            softDeleteRows(deleted, now)
            return SharedBulkTransactionResult(deleted.size, selected.size - rows.size, deleted.map { it.id })
        }

        val eligible = if (action == SharedBulkTransactionAction.CATEGORY) {
            require(!category.isNullOrBlank() && categoryExists(category)) { "Choose an existing category" }
            val splitIds = selected.chunked(500).flatMap { selectedSplitIds(it) }.toSet()
            rows.filter { it.transactionType != TRANSFER && it.id !in splitIds }
        } else {
            rows.filter { it.transactionType != TRANSFER }
        }
        val changed = when (action) {
            SharedBulkTransactionAction.CATEGORY -> eligible.mapNotNull { row ->
                if (row.category == category) null else row.copy(category = checkNotNull(category), updatedAtEpochMillis = now)
            }
            SharedBulkTransactionAction.INCLUDE_ANALYTICS, SharedBulkTransactionAction.EXCLUDE_ANALYTICS -> {
                val excluded = action == SharedBulkTransactionAction.EXCLUDE_ANALYTICS
                eligible.mapNotNull { row ->
                    if (row.excludedFromAnalytics == excluded) null else row.copy(excludedFromAnalytics = excluded, updatedAtEpochMillis = now)
                }
            }
            SharedBulkTransactionAction.DELETE -> error("Delete has already been handled")
        }
        for (row in changed) updateRow(row)
        return SharedBulkTransactionResult(changed.size, selected.size - eligible.size)
    }

    private suspend fun softDeleteRows(rows: List<SharedTransactionEntity>, now: Long) {
        if (rows.isEmpty()) return
        rows.forEach {
            markDeleted(it.id, now)
            deleteCardStatementDebit(it.id)
            clearCardStatementCounterpart(it.id)
            deleteRuleApplications(it.id)
            deleteSplits(it.id)
            deleteTagLinks(it.id)
            deleteTripLink(it.id)
            unlinkGoalMovements(it.id)
            unlinkLoanMovements(it.id)
            unlinkBillShares(it.id)
        }
        deleteUnusedTags()
        rows.map { it.bankName to it.accountLast4.orEmpty() }.distinct().forEach { (bank, last4) ->
            rederive(bank, last4, now, userWrite = true)
        }
    }

    internal suspend fun missingReceiptTransactions(ids: List<Long>): List<Long> {
        val live = ids.chunked(500).flatMap { existingLiveIds(it) }.toSet()
        return ids.filterNot(live::contains)
    }

    /**
     * Saves both legs of a new transfer, or neither. False (and nothing written) when this pair id
     * was saved before, even if it has since been deleted: a repeated save is a retry, not a second
     * transfer.
     */
    @Transaction
    internal open suspend fun insertTransfer(from: SharedTransactionEntity, to: SharedTransactionEntity, now: Long): Boolean {
        val pairId = requirePair(from, to)
        if (pairRows(pairId) > 0) return false
        requireTransferAccount(from)
        requireTransferAccount(to)
        insertRow(from)
        insertRow(to)
        rederive(from.bankName, from.accountLast4, now, userWrite = true)
        rederive(to.bankName, to.accountLast4, now, userWrite = true)
        return true
    }

    /**
     * Rewrites both live legs of [from]'s pair with [from] and [to] (amount, date, note, accounts),
     * re-deriving every account either leg was or is on. TransactionGoneException when the pair
     * isn't whole any more.
     */
    @Transaction
    internal open suspend fun updateTransfer(from: SharedTransactionEntity, to: SharedTransactionEntity, now: Long) {
        val pairId = requirePair(from, to)
        val legs = liveLegs(pairId)
        val oldFrom = legs.singleOrNull { !it.isTransferIn }
        val oldTo = legs.singleOrNull { it.isTransferIn }
        if (legs.size != 2 || oldFrom == null || oldTo == null) throw TransactionGoneException()
        requireTransferAccount(from)
        requireTransferAccount(to)
        // A leg's parts were sized to its stored amount, as in [update] (both legs carry the same money).
        if ((oldFrom.amountMinor != from.amountMinor || !oldFrom.currency.equals(from.currency, ignoreCase = true)) &&
            legs.any { splitCount(it.id) > 0 }
        ) {
            throw SplitParentChangeException()
        }
        updateRow(from.copy(id = oldFrom.id, createdAtEpochMillis = oldFrom.createdAtEpochMillis))
        updateRow(to.copy(id = oldTo.id, createdAtEpochMillis = oldTo.createdAtEpochMillis))
        listOf(oldFrom, oldTo, from, to)
            .map { it.bankName to it.accountLast4.orEmpty() }
            .distinct()
            .forEach { (bank, last4) -> rederive(bank, last4, now, userWrite = true) }
    }

    /**
     * Replaces a live row's split parts with [parts], or removes its split when [parts] is empty.
     * The check runs against the row as stored at write time. No balance moves: a split only
     * changes which categories the amount counts in.
     */
    @Transaction
    internal open suspend fun replaceSplits(id: Long, parts: List<SharedTransactionSplit>, now: Long) {
        val row = byId(id)?.takeUnless { it.isDeleted } ?: throw TransactionGoneException()
        require(parts.isEmpty() || !hasBillShares(id)) { "This bill has person shares. Its category must stay together." }
        require(parts.isEmpty() || !hasBillRepayment(id)) { "Unlink the bill repayment before splitting this transaction by category." }
        require(parts.isEmpty() || !hasCardStatementLink(id)) { "Unlink the card statement payment before splitting this transaction." }
        TransactionSplits.problem(row.amountMinor, parts)?.let { throw InvalidSplitException(it) }
        deleteSplits(id)
        insertSplits(parts.map { SharedTransactionSplitEntity(transactionId = id, category = it.category.trim(), amountMinor = it.amountMinor, createdAtEpochMillis = now) })
    }

    /**
     * Add or edit an account: [row]'s balance is what it holds now. An account that is (or will
     * be) manual stores the opening that gives that balance after its transactions, and keeps its
     * one row, edited in place. An account whose latest balance was reported gets a plain
     * snapshot, as before. A new figure stays the latest even if the clock reads earlier than
     * what's stored; an unchanged one keeps its time, so a bank balance after it still wins.
     */
    @Transaction
    internal open suspend fun saveAccount(row: SharedAccountBalanceEntity) {
        writeAccount(row)
    }

    @Transaction
    internal open suspend fun editAccount(oldBank: String, row: SharedAccountBalanceEntity) {
        val existing = requireNotNull(latestBalance(oldBank, row.accountLast4)) { "The account no longer exists." }
        if (oldBank != row.bankName) {
            require(!hasAccountActivity(row.bankName, row.accountLast4, "")) { "An account with those details already exists." }
            require(latestBalance(row.bankName, row.accountLast4) == null) { "An account with those details already exists." }
            renameBalanceRows(oldBank, row.bankName, row.accountLast4)
            moveAccountRows(oldBank, row.accountLast4, row.bankName, row.accountLast4)
            renameLinkedCards(oldBank, row.bankName, row.accountLast4)
            moveRecurringAccount(oldBank, row.accountLast4, row.bankName, row.accountLast4)
        }
        if (!existing.currency.equals(row.currency, ignoreCase = true)) {
            require(!hasAccountActivity(row.bankName, row.accountLast4, row.currency)) {
                "The currency of an account with transactions cannot be changed."
            }
        }
        writeAccount(row)
        if (oldBank != row.bankName && !existing.isCreditCard && !row.isCreditCard && existing.currency.equals(row.currency, true)) {
            moveCaptureAliasTargets(existing, row)
        } else if (!existing.currency.equals(row.currency, true) || row.isCreditCard) {
            deleteCaptureAliasesTo(oldBank, row.accountLast4)
        }
    }

    @Transaction
    internal open suspend fun mergeAccounts(
        sourceBank: String, sourceLast4: String, targetBank: String, targetLast4: String,
        routeFutureMessages: Boolean = false
    ) {
        require(sourceBank != targetBank || sourceLast4 != targetLast4) { "Choose two different accounts." }
        val source = requireNotNull(latestBalance(sourceBank, sourceLast4)) { "The source account no longer exists." }
        val target = requireNotNull(latestBalance(targetBank, targetLast4)) { "The destination account no longer exists." }
        require(!source.isCreditCard && !target.isCreditCard && source.currency.equals(target.currency, ignoreCase = true)) {
            "Choose two bank accounts in the same currency."
        }
        val alias = SharedAccountCaptureAliasEntity(
            canonicalBank(source.bankName), source.accountLast4, source.currency.uppercase(), target.bankName, target.accountLast4
        )
        if (routeFutureMessages) {
            require(alias.isWellFormed()) { "These accounts do not have distinct bank message identities." }
            require(accountBanksWithSuffix(sourceLast4).none { it != sourceBank && canonicalBank(it) == alias.sourceBank }) {
                "The source bank message identity is still in use."
            }
            require(cardBanksWithSuffix(sourceLast4).none { canonicalBank(it) == alias.sourceBank }) {
                "A card shares the source account suffix."
            }
        }
        require(!hasLinkedTransferBetween(sourceBank, sourceLast4, targetBank, targetLast4)) {
            "These accounts are linked by a transfer."
        }
        require(sourceBank == targetBank || !hasLinkedCards(sourceBank, sourceLast4)) {
            "Unlink cards from the source account before merging across banks."
        }
        if (target.openingBalanceMinor != null) {
            require(!hasAccountActivity(sourceBank, sourceLast4, target.currency)) {
                "The source contains transactions in another currency."
            }
        }
        moveAccountRows(sourceBank, sourceLast4, targetBank, targetLast4)
        moveRecurringAccount(sourceBank, sourceLast4, targetBank, targetLast4)
        moveSubscriptionAccount(sourceBank, sourceLast4, targetBank, targetLast4, currentTimeMillis())
        if (sourceBank == targetBank) moveLinkedCards(sourceBank, sourceLast4, targetLast4)
        deleteBalanceRows(sourceBank, sourceLast4)
        moveCaptureAliasTargets(source, target)
        if (routeFutureMessages) insertCaptureAlias(alias)
        // Match Android's duplicate repair: preserve the destination balance and its history.
        if (target.openingBalanceMinor != null) writeAccount(target)
    }

    private suspend fun writeAccount(row: SharedAccountBalanceEntity) {
        val existing = latestBalance(row.bankName, row.accountLast4)
        val threshold = existing?.lowBalanceThresholdMinor?.takeIf {
            existing.currency.equals(row.currency, true) && accountSupportsLowBalanceAlert(row.isCreditCard, row.accountType)
        }
        // Recreating an account gives its own identity priority permanently.
        deleteCaptureAliasesFrom(canonicalBank(row.bankName), row.accountLast4)
        val newest = maxOf(row.timestampEpochMillis, existing?.timestampEpochMillis ?: row.timestampEpochMillis)
        if (existing != null && existing.openingBalanceMinor == null) {
            insertBalance(row.copy(timestampEpochMillis = newest, openingBalanceMinor = null, lowBalanceThresholdMinor = threshold))
            return
        }
        val opening = row.balanceMinor.minusExact(signedSum(row.bankName, row.accountLast4, row.currency))
        if (existing == null) {
            insertBalance(row.copy(openingBalanceMinor = opening))
        } else {
            val unchanged = row.balanceMinor == existing.balanceMinor && row.currency.equals(existing.currency, ignoreCase = true)
            updateBalance(
                row.copy(
                    id = existing.id,
                    timestampEpochMillis = if (unchanged) existing.timestampEpochMillis else newest,
                    createdAtEpochMillis = existing.createdAtEpochMillis,
                    openingBalanceMinor = opening,
                    lowBalanceThresholdMinor = threshold
                )
            )
        }
    }

    @Transaction
    internal open suspend fun deleteManagedAccount(bank: String, last4: String) {
        deleteBalanceRows(bank, last4)
        deleteCaptureAliasesTo(bank, last4)
        deleteCaptureAliasesFrom(canonicalBank(bank), last4)
    }

    @Transaction
    internal open suspend fun renameAccountKeepingCaptureAliases(oldBank: String, newBank: String, last4: String) {
        if (oldBank == newBank) return
        val source = latestBalance(oldBank, last4)
        renameBalanceRows(oldBank, newBank, last4)
        moveAccountRows(oldBank, last4, newBank, last4)
        val target = latestBalance(newBank, last4)
        if (source != null && target != null && source.isCreditCard == target.isCreditCard &&
            source.currency.equals(target.currency, true)
        ) {
            moveSubscriptionAccount(oldBank, last4, newBank, last4, currentTimeMillis())
        }
        if (source != null && target != null && !source.isCreditCard && !target.isCreditCard &&
            source.currency.equals(target.currency, true)
        ) {
            moveCaptureAliasTargets(source, target)
        } else {
            deleteCaptureAliasesTo(oldBank, last4)
        }
        deleteCaptureAliasesFrom(canonicalBank(newBank), last4)
    }

    @Query(
        """
        UPDATE shared_subscriptions SET bank_name = :newBank, account_last4 = :newLast4,
            updated_at_epoch_millis = MAX(updated_at_epoch_millis + 1, :now)
        WHERE bank_name = :oldBank AND account_last4 = :oldLast4
        """
    )
    protected abstract suspend fun moveSubscriptionAccount(oldBank: String, oldLast4: String, newBank: String, newLast4: String, now: Long)

    @Transaction
    internal open suspend fun routeBankAccountCapture(bank: String, last4: String, currency: String): SharedAccountCaptureAliasEntity? {
        if (!eligibleSuffix(last4)) return null
        val canonical = canonicalBank(bank)
        val route = captureAlias(canonical, last4, currency.uppercase()) ?: return null
        val target = latestBalance(route.targetBank, route.targetLast4) ?: return null
        if (target.isCreditCard || !target.currency.equals(route.currency, true) ||
            accountBanksWithSuffix(last4).any { canonicalBank(it) == canonical } ||
            cardBanksWithSuffix(last4).any { canonicalBank(it) == canonical }
        ) return null
        return route
    }

    private suspend fun moveCaptureAliasTargets(source: SharedAccountBalanceEntity, target: SharedAccountBalanceEntity) {
        val previous = captureAliasesTo(source.bankName, source.accountLast4)
        deleteCaptureAliasesTo(source.bankName, source.accountLast4)
        for (alias in previous) {
            val moved = alias.copy(targetBank = target.bankName, targetLast4 = target.accountLast4)
            if (moved.isWellFormed() && moved.currency.equals(target.currency, true)) insertCaptureAlias(moved)
        }
    }

    @Query("SELECT * FROM shared_account_capture_aliases WHERE source_bank = :bank AND source_last4 = :last4 AND currency = :currency")
    protected abstract suspend fun captureAlias(bank: String, last4: String, currency: String): SharedAccountCaptureAliasEntity?

    @Query("SELECT * FROM shared_account_capture_aliases WHERE target_bank = :bank AND target_last4 = :last4")
    protected abstract suspend fun captureAliasesTo(bank: String, last4: String): List<SharedAccountCaptureAliasEntity>

    @Query("DELETE FROM shared_account_capture_aliases WHERE target_bank = :bank AND target_last4 = :last4")
    protected abstract suspend fun deleteCaptureAliasesTo(bank: String, last4: String)

    @Query("DELETE FROM shared_account_capture_aliases WHERE source_bank = :bank AND source_last4 = :last4")
    protected abstract suspend fun deleteCaptureAliasesFrom(bank: String, last4: String)

    @Query("SELECT DISTINCT bank_name FROM shared_account_balances WHERE account_last4 = :last4")
    protected abstract suspend fun accountBanksWithSuffix(last4: String): List<String>

    @Query("SELECT DISTINCT bank_name FROM shared_cards WHERE card_last4 = :last4")
    protected abstract suspend fun cardBanksWithSuffix(last4: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertCaptureAlias(alias: SharedAccountCaptureAliasEntity)

    @Query("""
        SELECT EXISTS(SELECT 1 FROM shared_transactions WHERE is_deleted = 0 AND bank_name = :bank
        AND COALESCE(account_last4, '') = :last4 AND UPPER(currency) != UPPER(:expectedCurrency))
    """)
    protected abstract suspend fun hasAccountActivity(bank: String, last4: String, expectedCurrency: String): Boolean

    @Query("""
        SELECT EXISTS(SELECT 1 FROM shared_transactions a JOIN shared_transactions b ON a.transfer_pair_id = b.transfer_pair_id
        WHERE a.is_deleted = 0 AND b.is_deleted = 0 AND a.bank_name = :sourceBank AND COALESCE(a.account_last4, '') = :sourceLast4
        AND b.bank_name = :targetBank AND COALESCE(b.account_last4, '') = :targetLast4)
    """)
    protected abstract suspend fun hasLinkedTransferBetween(sourceBank: String, sourceLast4: String, targetBank: String, targetLast4: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM shared_cards WHERE bank_name = :bank AND account_last4 = :last4)")
    protected abstract suspend fun hasLinkedCards(bank: String, last4: String): Boolean

    @Query("UPDATE shared_account_balances SET bank_name = :target WHERE bank_name = :source AND account_last4 = :last4")
    protected abstract suspend fun renameBalanceRows(source: String, target: String, last4: String)

    @Query("DELETE FROM shared_account_balances WHERE bank_name = :bank AND account_last4 = :last4")
    protected abstract suspend fun deleteBalanceRows(bank: String, last4: String)

    @Query("""
        UPDATE shared_transactions SET bank_name = :targetBank, account_last4 = NULLIF(:targetLast4, '')
        WHERE bank_name = :sourceBank AND COALESCE(account_last4, '') = :sourceLast4
    """)
    protected abstract suspend fun moveAccountRows(sourceBank: String, sourceLast4: String, targetBank: String, targetLast4: String)

    @Query("""
        UPDATE shared_recurring_templates SET bank_name = :targetBank, account_last4 = NULLIF(:targetLast4, '')
        WHERE bank_name = :sourceBank AND COALESCE(account_last4, '') = :sourceLast4
    """)
    protected abstract suspend fun moveRecurringAccount(sourceBank: String, sourceLast4: String, targetBank: String, targetLast4: String)

    @Query("UPDATE shared_cards SET bank_name = :target WHERE bank_name = :source AND (account_last4 = :last4 OR card_last4 = :last4)")
    protected abstract suspend fun renameLinkedCards(source: String, target: String, last4: String)

    @Query("UPDATE shared_cards SET account_last4 = :targetLast4 WHERE bank_name = :bank AND account_last4 = :sourceLast4")
    protected abstract suspend fun moveLinkedCards(bank: String, sourceLast4: String, targetLast4: String)

    internal suspend fun planCardCreditCorrection(
        evidence: CardCreditEvidence,
        transaction: SharedTransactionEntity?,
        now: Long
    ): CardCreditCorrectionPlan? {
        val row = transaction?.takeUnless { it.isDeleted } ?: return null
        if (row.transactionHash != evidence.transactionHash ||
            (evidence.expectedTransactionId != null && row.id != evidence.expectedTransactionId) ||
            !row.bankName.equals(evidence.credit.bankName, true) || row.accountLast4 != evidence.credit.cardLast4 ||
            row.transactionType != evidence.transactionType || !row.currency.equals(evidence.transactionCurrency, true) ||
            row.amountMinor != evidence.transactionAmountMinor || row.isRefund || row.transferPairId != null ||
            row.occurredAtEpochMillis !in 1L..now
        ) return null

        val legacy = evidence.legacyAvailabilityMinor?.takeIf { it == row.balanceAfterMinor }
        val linked = if (legacy == null) emptyList() else balanceCheckpointsOwnedBy(row.id)
        val wrong = linked.singleOrNull()?.takeIf {
            it.bankName == row.bankName && it.accountLast4 == row.accountLast4 && it.currency.equals(row.currency, true) &&
                it.timestampEpochMillis == row.occurredAtEpochMillis && it.balanceMinor == legacy && it.openingBalanceMinor == null
        }
        val clearLegacy = legacy?.takeIf { linked.isEmpty() || wrong != null }
        val credit = evidence.credit.copy(reportedAtEpochMillis = row.occurredAtEpochMillis)
        val cards = matchingCardIdentities(credit.bankName, credit.cardLast4)
        val card = cards.singleOrNull()
        val accountNames = matchingCardAccountNames(credit.bankName, credit.cardLast4)
        val surviving = accountNames.singleOrNull()?.let { latestBalanceIgnoring(it, credit.cardLast4, wrong?.id) }
        val canUseCard = cards.size <= 1 && (card == null ||
            (card.isActive && card.cardType == "CREDIT" && card.currency.equals(credit.currency, true)))
        val canUseAccount = accountNames.size <= 1 &&
            (surviving == null || (surviving.isCreditCard && surviving.currency.equals(credit.currency, true)))
        val routeExists = card == null && hasCaptureAliasFrom(canonicalBank(credit.bankName), credit.cardLast4)
        // A ledger date can be edited, so replacing a report requires the independently
        // owned checkpoint. An untouched row can fill an empty observation.
        val previousReportAt = card?.reportedAvailableCreditAtEpochMillis
        val created = row.createdAtEpochMillis
        val untouchedCapture = created == row.updatedAtEpochMillis && row.occurredAtEpochMillis <= created
        // Older iOS writers stored the start of the second for an otherwise untouched capture.
        // Accept this evidence only for a genuinely empty observation, never a replacement.
        val truncatedCapture = created == row.updatedAtEpochMillis && created > 0 && created % 1_000L == 0L &&
            row.occurredAtEpochMillis - created in 1L..999L && card?.reportedAvailableCreditMinor == null
        val canDateObservation = if (previousReportAt == null) wrong != null || untouchedCapture || truncatedCapture
        else wrong != null && previousReportAt < credit.reportedAtEpochMillis
        val save = canUseCard && canUseAccount && !routeExists && canDateObservation
        if (clearLegacy == null && !save) return null
        return CardCreditCorrectionPlan(row.id, credit, clearLegacy, wrong, surviving, card, save)
    }

    /** The caller rechecked the reviewed plan on this write connection. */
    internal suspend fun applyCardCreditCorrection(plan: CardCreditCorrectionPlan, now: Long) {
        plan.legacyBalanceMinor?.let {
            check(clearLegacyBalanceProjection(plan.transactionId, it) == 1) { "The transaction changed. Review the message again." }
        }
        plan.checkpoint?.let {
            check(deleteOwnedBalanceCheckpoint(it.id, plan.transactionId) == 1) { "The balance changed. Review the message again." }
        }
        if (plan.saveObservation) {
            recordReportedCardCredit(plan.credit, now)
            val saved = matchingCardIdentities(plan.credit.bankName, plan.credit.cardLast4).singleOrNull()?.reportedCredit
            check(saved != null && saved.availableMinor == plan.credit.availableMinor &&
                saved.reportedAtEpochMillis == plan.credit.reportedAtEpochMillis
            ) { "The card changed. Review the message again." }
        }
    }

    @Query("SELECT * FROM shared_account_balances WHERE transaction_id = :transactionId")
    protected abstract suspend fun balanceCheckpointsOwnedBy(transactionId: Long): List<SharedAccountBalanceEntity>

    @Query("""
        SELECT * FROM shared_account_balances WHERE bank_name = :bank AND account_last4 = :last4
            AND (:ignoredId IS NULL OR id != :ignoredId)
        ORDER BY timestamp_epoch_millis DESC, id DESC LIMIT 1
    """)
    protected abstract suspend fun latestBalanceIgnoring(bank: String, last4: String, ignoredId: Long?): SharedAccountBalanceEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM shared_account_capture_aliases WHERE source_bank = :bank AND source_last4 = :last4)")
    protected abstract suspend fun hasCaptureAliasFrom(bank: String, last4: String): Boolean

    @Query("UPDATE shared_transactions SET balance_after_minor = NULL WHERE id = :id AND balance_after_minor = :expected")
    protected abstract suspend fun clearLegacyBalanceProjection(id: Long, expected: Long): Int

    @Query("DELETE FROM shared_account_balances WHERE id = :id AND transaction_id = :transactionId")
    protected abstract suspend fun deleteOwnedBalanceCheckpoint(id: Long, transactionId: Long): Int

    /** Writes only from a confirmed bank capture inside its transaction. */
    internal suspend fun recordReportedCardCredit(credit: ReportedCardCredit, now: Long) {
        if (credit.availableMinor < 0 || credit.reportedAtEpochMillis !in 1L..now) return
        val cards = matchingCardIdentities(credit.bankName, credit.cardLast4)
        val accountNames = matchingCardAccountNames(credit.bankName, credit.cardLast4)
        if (cards.size > 1 || accountNames.size > 1) return
        val card = cards.singleOrNull()
        val account = accountNames.singleOrNull()?.let { latestBalance(it, credit.cardLast4) }
        if (card != null) {
            if (card.cardType != "CREDIT" || !card.isActive || !card.currency.equals(credit.currency, true)) return
            if ((card.reportedAvailableCreditAtEpochMillis ?: 0) >= credit.reportedAtEpochMillis) return
        }
        if (account != null && (!account.isCreditCard || !account.currency.equals(credit.currency, true))) return
        val updated = (card ?: SharedCardEntity(
            bankName = account?.bankName ?: credit.bankName, cardLast4 = credit.cardLast4, currency = credit.currency,
            createdAtEpochMillis = now, updatedAtEpochMillis = now
        )).copy(
            reportedAvailableCreditMinor = credit.availableMinor,
            reportedAvailableCreditAtEpochMillis = credit.reportedAtEpochMillis,
            updatedAtEpochMillis = now
        )
        if (card == null) {
            insertManagedCard(updated)
            deleteCaptureAliasesFrom(canonicalBank(updated.bankName), updated.cardLast4)
        } else {
            updateManagedCard(updated)
        }
    }

    @Query("SELECT * FROM shared_cards WHERE LOWER(TRIM(bank_name)) = LOWER(TRIM(:bank)) AND card_last4 = :last4")
    protected abstract suspend fun matchingCardIdentities(bank: String, last4: String): List<SharedCardEntity>

    @Query(
        "SELECT DISTINCT bank_name FROM shared_account_balances " +
            "WHERE LOWER(TRIM(bank_name)) = LOWER(TRIM(:bank)) AND account_last4 = :last4"
    )
    protected abstract suspend fun matchingCardAccountNames(bank: String, last4: String): List<String>

    @Transaction
    internal open suspend fun writeManagedCard(
        id: Long?, cardLast4: String, cardType: String, bank: String, last4: String?,
        active: Boolean, now: Long, selectedCurrency: String? = null
    ) {
        val current = id?.let { requireNotNull(managedCardById(it)) { "The card no longer exists." } }
        val existing = managedCardByIdentity(bank, cardLast4)
        require(existing == null || existing.id == id) { "A card with those details already exists." }
        val account = last4?.let { requireNotNull(latestBalance(bank, it)) { "The linked account no longer exists." } }
        require(account?.isCreditCard != true) { "Choose a bank account for this link." }
        val creditAccount = latestBalance(bank, cardLast4)?.takeIf { cardType == "CREDIT" && it.isCreditCard }
        val currency = account?.currency ?: creditAccount?.currency ?: selectedCurrency ?: current?.currency ?: "INR"
        if (current != null && (current.bankName != bank || current.cardLast4 != cardLast4 || current.cardType != cardType ||
                !current.currency.equals(currency, true))
        ) {
            require(!hasCardStatementPayments(current.id)) { "Unlink this card’s statement payments before changing its identity." }
        }
        if (current != null && !current.currency.equals(currency, ignoreCase = true)) {
            require(current.lastBalanceMinor == null && current.creditLimitMinor == null && current.statementAmountMinor == null) {
                "Clear the recorded card amounts before changing its currency."
            }
        }
        val reportedCredit = current?.takeIf {
            cardType == "CREDIT" && it.currency.equals(currency, true) &&
                it.bankName.equals(bank, true) && it.cardLast4 == cardLast4
        }?.reportedCredit
        val updated = SharedCardEntity(
            id = current?.id ?: 0L, cardLast4 = cardLast4, cardType = cardType, bankName = bank,
            accountLast4 = last4, isActive = active, lastBalanceMinor = current?.lastBalanceMinor,
            currency = currency,
            createdAtEpochMillis = current?.createdAtEpochMillis ?: now, updatedAtEpochMillis = now,
            reportedAvailableCreditMinor = reportedCredit?.availableMinor,
            reportedAvailableCreditAtEpochMillis = reportedCredit?.reportedAtEpochMillis
        ).withStatementSettings(current?.statementSettings?.takeIf { cardType == "CREDIT" } ?: CardStatementSettings())
        if (current == null) insertManagedCard(updated) else updateManagedCard(updated)
        deleteCaptureAliasesFrom(canonicalBank(bank), cardLast4)
    }

    @Transaction
    internal open suspend fun writeCardStatement(
        bank: String, last4: String, expectedCurrency: String, settings: CardStatementSettings, now: Long
    ) {
        settings.problem()?.let { throw IllegalArgumentException(it) }
        val card = managedCardByIdentity(bank, last4)
        require(card == null || card.cardType == "CREDIT") { "Choose a credit card." }
        val account = latestBalance(bank, last4)?.takeIf { it.isCreditCard }
        val currency = account?.currency ?: card?.currency ?: throw IllegalArgumentException("The credit card no longer exists.")
        require(currency.equals(expectedCurrency, ignoreCase = true)) { "The card currency changed. Open the card again." }
        if (card == null) {
            if (settings.hasSettings) {
                insertManagedCard(
                    SharedCardEntity(
                        cardLast4 = last4, bankName = bank, currency = currency,
                        createdAtEpochMillis = now, updatedAtEpochMillis = now
                    ).withStatementSettings(settings)
                )
            }
        } else {
            require(card.currency.equals(currency, true) || !hasCardStatementPayments(card.id)) {
                "Unlink this card’s statement payments before changing its currency."
            }
            val updated = card.copy(
                currency = currency,
                lastBalanceMinor = card.lastBalanceMinor?.takeIf { card.currency == currency },
                reportedAvailableCreditMinor = card.reportedAvailableCreditMinor?.takeIf { card.currency.equals(currency, true) },
                reportedAvailableCreditAtEpochMillis = card.reportedAvailableCreditAtEpochMillis?.takeIf { card.currency.equals(currency, true) },
                updatedAtEpochMillis = now
            )
            updateManagedCard(updated.withStatementSettings(settings))
        }
    }

    @Query("SELECT * FROM shared_card_statement_payments ORDER BY statement_date_epoch_millis DESC, transaction_id DESC")
    internal abstract suspend fun cardStatementPayments(): List<SharedCardStatementPaymentEntity>

    @Query(
        """
        SELECT * FROM shared_transactions WHERE is_deleted = 0 AND (
            id IN (SELECT transaction_id FROM shared_card_statement_payments) OR
            id IN (SELECT counterpart_transaction_id FROM shared_card_statement_payments)
        )
        """
    )
    internal abstract suspend fun cardStatementPaymentTransactions(): List<SharedTransactionEntity>

    @Query(
        """
        SELECT * FROM shared_transactions
        WHERE is_deleted = 0 AND transaction_type = 'EXPENSE' AND is_refund = 0 AND amount_minor > 0
          AND reimbursement_status IS NULL AND transfer_pair_id IS NULL AND bank_name IS NOT NULL
          AND currency = :currency COLLATE NOCASE AND occurred_at_epoch_millis BETWEEN :from AND :through
          AND (:query = '' OR INSTR(LOWER(merchant_name), LOWER(:query)) > 0 OR INSTR(LOWER(bank_name), LOWER(:query)) > 0)
          AND NOT EXISTS(SELECT 1 FROM shared_transaction_splits WHERE transaction_id = shared_transactions.id)
          AND NOT EXISTS(SELECT 1 FROM shared_goal_contributions WHERE transaction_id = shared_transactions.id)
          AND NOT EXISTS(SELECT 1 FROM shared_loan_payments WHERE transaction_id = shared_transactions.id)
          AND NOT EXISTS(SELECT 1 FROM shared_bill_shares WHERE transaction_id = shared_transactions.id)
          AND NOT EXISTS(SELECT 1 FROM shared_card_statement_payments WHERE transaction_id = shared_transactions.id
              OR counterpart_transaction_id = shared_transactions.id)
        ORDER BY occurred_at_epoch_millis DESC, id DESC LIMIT 150
        """
    )
    internal abstract suspend fun cardStatementDebitCandidates(currency: String, from: Long, through: Long, query: String): List<SharedTransactionEntity>

    @Transaction
    internal open suspend fun linkCardStatementPayment(
        cardId: Long,
        statementDateEpochMillis: Long,
        transactionId: Long,
        expectedAmountMinor: Long,
        counterpartTransactionId: Long?,
        now: Long,
        zone: TimeZone
    ) {
        val card = requireNotNull(managedCardById(cardId)) { "This card no longer exists." }
        require(card.isActive && card.cardType == "CREDIT" && card.statementDateEpochMillis == statementDateEpochMillis &&
            (card.statementAmountMinor ?: 0L) > 0L) { "The statement changed. Review it again." }
        val start = requireNotNull(CardStatementPayments.firstPaymentAt(statementDateEpochMillis, zone))
        val debit = requireNotNull(byId(transactionId)) { "This transaction no longer exists." }
        require(CardStatementPayments.isPayerDebit(debit, card) && debit.amountMinor == expectedAmountMinor &&
            debit.occurredAtEpochMillis in start..now) { "Choose an unchanged debit dated after the statement." }
        val source = debit.bankName?.let { latestBalance(it, debit.accountLast4.orEmpty()) }
        require(source != null && CardStatementPayments.payerAccount(debit, source)) { "Choose a debit from a tracked paying account." }

        val link = SharedCardStatementPaymentEntity(debit.id, card.id, statementDateEpochMillis, debit.amountMinor, card.currency, counterpartTransactionId)
        if (cardStatementLinkForDebit(transactionId) == link) return
        requireUnallocatedCardPaymentSource(transactionId)
        if (counterpartTransactionId != null) {
            val receipt = requireNotNull(byId(counterpartTransactionId)) { "The card receipt no longer exists." }
            require(receipt.occurredAtEpochMillis in start..now && CardStatementPayments.isPossibleCounterpart(debit, receipt, card)) {
                "Choose a matching receipt posted after the statement closed."
            }
            requireUnallocatedCardPaymentSource(receipt.id)
        }
        insertCardStatementPayment(link)
    }

    private suspend fun requireUnallocatedCardPaymentSource(id: Long) {
        require(!hasCardStatementLink(id) && splitCount(id) == 0 && movementAmounts(id).isEmpty()) {
            "This transaction already has an allocation or a split."
        }
    }

    @Query("DELETE FROM shared_card_statement_payments WHERE card_id = :cardId AND transaction_id = :transactionId")
    internal abstract suspend fun unlinkCardStatementPayment(cardId: Long, transactionId: Long): Int

    @Query("SELECT * FROM shared_card_statement_payments WHERE transaction_id = :id")
    protected abstract suspend fun cardStatementLinkForDebit(id: Long): SharedCardStatementPaymentEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM shared_card_statement_payments WHERE transaction_id = :id OR counterpart_transaction_id = :id)")
    protected abstract suspend fun hasCardStatementLink(id: Long): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM shared_card_statement_payments WHERE card_id = :cardId)")
    protected abstract suspend fun hasCardStatementPayments(cardId: Long): Boolean

    @Insert
    protected abstract suspend fun insertCardStatementPayment(row: SharedCardStatementPaymentEntity)

    @Query("DELETE FROM shared_card_statement_payments WHERE transaction_id = :id")
    protected abstract suspend fun deleteCardStatementDebit(id: Long)

    @Query("UPDATE shared_card_statement_payments SET counterpart_transaction_id = NULL WHERE counterpart_transaction_id = :id")
    protected abstract suspend fun clearCardStatementCounterpart(id: Long)

    @Query("SELECT * FROM shared_cards WHERE id = :id")
    protected abstract suspend fun managedCardById(id: Long): SharedCardEntity?

    @Query("SELECT * FROM shared_cards WHERE bank_name = :bank AND card_last4 = :last4")
    protected abstract suspend fun managedCardByIdentity(bank: String, last4: String): SharedCardEntity?

    @Insert
    protected abstract suspend fun insertManagedCard(card: SharedCardEntity)

    @Update
    protected abstract suspend fun updateManagedCard(card: SharedCardEntity)

    /** The pair id, after checking [from] and [to] are its out and in legs, for the same money. */
    private fun requirePair(from: SharedTransactionEntity, to: SharedTransactionEntity): String {
        val pairId = from.transferPairId
        require(
            pairId != null && to.transferPairId == pairId && !from.isTransferIn && to.isTransferIn &&
                from.transactionType == TRANSFER && to.transactionType == TRANSFER && from.amountMinor > 0 &&
                from.amountMinor == to.amountMinor && from.currency.equals(to.currency, ignoreCase = true)
        ) { "Not the two legs of one transfer" }
        if (from.bankName == to.bankName && from.accountLast4.orEmpty() == to.accountLast4.orEmpty()) {
            throw InvalidTransferException("Pick two different accounts")
        }
        return pairId
    }

    /** An edit of one leg on its own leaves what the pair agrees on: type, amount, currency, date and account. */
    private fun keepsLeg(old: SharedTransactionEntity, row: SharedTransactionEntity): Boolean =
        row.transactionType == old.transactionType && row.amountMinor == old.amountMinor &&
            row.currency.equals(old.currency, ignoreCase = true) && row.occurredAtEpochMillis == old.occurredAtEpochMillis &&
            row.bankName == old.bankName && row.accountLast4.orEmpty() == old.accountLast4.orEmpty()

    /** A leg's account is one the user has, not a card (its balance is what's owed), in the transfer's currency. */
    private suspend fun requireTransferAccount(leg: SharedTransactionEntity) {
        val account = leg.bankName?.let { latestBalance(it, leg.accountLast4.orEmpty()) }
            ?: throw InvalidTransferException("Pick two of your accounts")
        if (account.isCreditCard) throw InvalidTransferException("A transfer moves money between accounts, not cards")
        if (!account.currency.equals(leg.currency, ignoreCase = true)) {
            throw InvalidTransferException("Both accounts need to be in the same currency")
        }
    }

    /**
     * A manual account's balance only follows rows in its own currency, so a manual write that
     * would put a row in another currency on one is refused rather than silently left out. A card
     * doesn't follow its rows, so a purchase abroad on one is fine.
     */
    private suspend fun requireAccountCurrency(row: SharedTransactionEntity) {
        val bank = row.bankName ?: return
        val account = latestBalance(bank, row.accountLast4.orEmpty()) ?: return
        if (account.openingBalanceMinor == null || account.isCreditCard) return
        if (!account.currency.equals(row.currency, ignoreCase = true)) throw AccountCurrencyMismatchException(account.currency)
    }

    /**
     * Opens the account at 0 before [row] lands on it. Rows already on it (SMS rows with no
     * balance, or ones left by a deleted account) are folded into the opening, as [saveAccount]
     * does, so only what is added from now on moves it.
     */
    private suspend fun openIfMissing(row: SharedTransactionEntity, now: Long) {
        val bank = row.bankName ?: return
        val last4 = row.accountLast4.orEmpty()
        if (balanceRows(bank, last4) > 0) return
        insertBalance(
            SharedAccountBalanceEntity(
                bankName = bank,
                accountLast4 = last4,
                timestampEpochMillis = now,
                balanceMinor = 0L,
                currency = row.currency,
                createdAtEpochMillis = now,
                openingBalanceMinor = 0L.minusExact(signedSum(bank, last4, row.currency))
            )
        )
        deleteCaptureAliasesFrom(canonicalBank(bank), last4)
    }

    /**
     * Only a write the user made that changes the figure moves "Last updated" to [now]. An SMS
     * import stores its reported balance (stamped with the message time) right after its
     * transaction, so stamping the derived row with the import time, or with a note edit, would
     * hide the bank's figure behind it.
     */
    private suspend fun rederive(bankName: String?, accountLast4: String?, now: Long, userWrite: Boolean) {
        val bank = bankName ?: return
        val last4 = accountLast4.orEmpty()
        val account = latestBalance(bank, last4) ?: return
        val opening = account.openingBalanceMinor ?: return
        if (account.isCreditCard) return
        val balance = opening.plusExact(signedSum(bank, last4, account.currency))
        if (balance == account.balanceMinor) return
        val timestamp = if (userWrite) maxOf(account.timestampEpochMillis, now) else account.timestampEpochMillis
        setBalance(account.id, balance, timestamp)
    }

    // A figure that can't be stored fails the write (and rolls it back) rather than wrapping.
    private fun Long.plusExact(other: Long): Long {
        val result = this + other
        if ((this xor result) and (other xor result) < 0) throw ArithmeticException("Balance out of range")
        return result
    }

    private fun Long.minusExact(other: Long): Long {
        val result = this - other
        if ((this xor other) and (this xor result) < 0) throw ArithmeticException("Balance out of range")
        return result
    }

    /**
     * Completes one explicitly confirmed occurrence. The old due date is checked
     * inside the write so a stale sheet or retry cannot move the schedule twice.
     * An optional expense uses the stable occurrence hash even after a soft delete.
     */
    @Transaction
    internal open suspend fun completeBill(
        id: Long,
        expectedDue: Long,
        nextDue: Long?,
        confirmedAmount: Long,
        confirmedCurrency: String,
        logExpense: Boolean,
        now: Long?,
        expectedCreated: Long? = null,
        expectedRevision: Long? = null,
        isAuthorized: () -> Boolean = { true }
    ): Boolean {
        val bill = subscriptionById(id) ?: return false
        val processedAt = now ?: currentTimeMillis()
        if (!isAuthorized() || !bill.isExpense || !MoneyTotals.isActiveSubscription(bill.state) || bill.nextPaymentEpochMillis != expectedDue ||
            (expectedCreated != null && bill.createdAtEpochMillis != expectedCreated) ||
            (expectedRevision != null && bill.updatedAtEpochMillis != expectedRevision) ||
            bill.amountMinor != confirmedAmount || bill.currency != confirmedCurrency) return false
        if (expectedRevision == null && !SubscriptionRecognition.canMarkManuallyPaid(
                bill.nextPaymentEpochMillis, bill.lastPaidAtEpochMillis, bill.billingCadence, processedAt, TimeZone.currentSystemDefault()
            )
        ) return false
        if (nextDue != null && nextDue <= expectedDue) return false
        if (logExpense && bill.amountMinor <= 0) return false
        // A bank transaction can arrive between opening the reminder and the click.
        // Check under the same writer lock as the payment and ordinary reconciliation.
        val evidence = if (expectedRevision != null) reminderPaymentEvidence(bill, processedAt) else ReminderPaymentEvidence.Absent
        if (evidence == ReminderPaymentEvidence.RequiresReview) return false
        val postedPayment = (evidence as? ReminderPaymentEvidence.Matched)?.charge
        if (logExpense && postedPayment == null) {
            insertRow(
                SharedTransactionEntity(
                    amountMinor = bill.amountMinor,
                    merchantName = bill.merchantName,
                    category = bill.category ?: "Others",
                    transactionType = "EXPENSE",
                    occurredAtEpochMillis = processedAt,
                    currency = bill.currency,
                    transactionHash = "bill:$id:${bill.createdAtEpochMillis}:$expectedDue"
                )
            )
        }
        check(isAuthorized()) { "Bill confirmation ended." }
        advanceSubscription(id, nextDue, processedAt, postedPayment?.occurredAtEpochMillis ?: processedAt)
        check(isAuthorized()) { "Bill confirmation ended." }
        return true
    }

    /** Skipping moves exactly one scheduled cycle and leaves the payment history alone. */
    @Transaction
    internal open suspend fun skipBill(
        id: Long,
        expectedDue: Long,
        expectedCreated: Long,
        expectedRevision: Long,
        now: Long?,
        expectedNext: Long? = null,
        isAuthorized: () -> Boolean
    ): Boolean {
        val bill = subscriptionById(id) ?: return false
        val processedAt = now ?: currentTimeMillis()
        if (!isAuthorized() || !bill.isExpense || !MoneyTotals.isActiveSubscription(bill.state) ||
            bill.nextPaymentEpochMillis != expectedDue || bill.createdAtEpochMillis != expectedCreated ||
            bill.updatedAtEpochMillis != expectedRevision) return false
        if (reminderPaymentEvidence(bill, processedAt) != ReminderPaymentEvidence.Absent) return false
        val next = SubscriptionRecognition.nextDue(bill, TimeZone.currentSystemDefault()) ?: return false
        if (next <= expectedDue || (expectedNext != null && next != expectedNext) || !isAuthorized()) return false
        skipSubscriptionCycle(id, next, processedAt)
        check(isAuthorized()) { "Bill confirmation ended." }
        return true
    }

    @Query(
        "UPDATE shared_subscriptions SET next_payment_epoch_millis = :nextDue, " +
            "updated_at_epoch_millis = MAX(updated_at_epoch_millis + 1, :now) WHERE id = :id"
    )
    protected abstract suspend fun skipSubscriptionCycle(id: Long, nextDue: Long, now: Long)

    private suspend fun reminderPaymentEvidence(bill: SharedSubscriptionEntity, now: Long): ReminderPaymentEvidence {
        val zone = TimeZone.currentSystemDefault()
        val candidates = exactPostedSubscriptionCharges(SubscriptionRecognition.lookbackStart(now, zone), now, bill.amountMinor)
            .filter { SubscriptionRecognition.duePayment(bill, it, zone) }
        if (candidates.isEmpty()) return ReminderPaymentEvidence.Absent
        if (!bill.automaticallyMatch || candidates.size > 1) return ReminderPaymentEvidence.RequiresReview
        val charge = SubscriptionRecognition.reviewablePayment(bill, subscriptionsForChargeMatching(), candidates, zone)
            ?: return ReminderPaymentEvidence.RequiresReview
        return ReminderPaymentEvidence.Matched(charge)
    }

    @Query(POSTED_CHARGES + "AND t.amount_minor = :amount AND t.occurred_at_epoch_millis BETWEEN :since AND :now")
    protected abstract suspend fun exactPostedSubscriptionCharges(since: Long, now: Long, amount: Long): List<SubscriptionCharge>

    @Query("SELECT * FROM shared_subscriptions")
    protected abstract suspend fun subscriptionsForChargeMatching(): List<SharedSubscriptionEntity>

    @Query("SELECT * FROM shared_subscriptions WHERE id = :id LIMIT 1")
    protected abstract suspend fun subscriptionById(id: Long): SharedSubscriptionEntity?

    @Query(
        "UPDATE shared_subscriptions SET next_payment_epoch_millis = :nextDue, " +
            "last_paid_at_epoch_millis = :paidAt, updated_at_epoch_millis = MAX(updated_at_epoch_millis + 1, :now) WHERE id = :id"
    )
    protected abstract suspend fun advanceSubscription(id: Long, nextDue: Long?, now: Long, paidAt: Long)

    /**
     * The schedule cursor and the generated ledger entry commit together. A retry,
     * a restored row, or an occurrence a user deleted cannot make a second entry.
     */
    @Transaction
    internal open suspend fun materializeRecurring(uid: String, today: LocalDate, timeZone: TimeZone, now: Long): Boolean {
        val template = recurringByUid(uid)?.takeIf { it.isActive } ?: return false
        val firstDue = SharedRecurringTemplateEntity.canonicalDate(template.nextDueDate)
        check(firstDue != null && template.valid())
        val cadence = RecurringCadence.valueOf(template.cadence)
        val occurrence = RecurringSchedule.due(firstDue, today, cadence, template.dayOfMonth) ?: return false
        val hash = "recurring:$uid:${occurrence.due}"
        val inserted = if (hasTransactionHash(hash)) {
            false
        } else {
            val bankName = template.bankName
            if (bankName != null) {
                val account = latestBalance(bankName, template.accountLast4.orEmpty())
                check(account != null && !account.isCreditCard && account.currency == template.currency)
            }
            val row = SharedTransactionEntity(
                amountMinor = template.amountMinor,
                merchantName = template.merchantName,
                category = template.category,
                transactionType = template.transactionType,
                occurredAtEpochMillis = occurrence.due.atStartOfDayIn(timeZone).toEpochMilliseconds(),
                note = template.note,
                currency = template.currency,
                transactionHash = hash,
                bankName = bankName,
                accountLast4 = template.accountLast4,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now
            )
            val didInsert = insertRow(row) != -1L
            if (didInsert) rederive(bankName, template.accountLast4, now, userWrite = true)
            didInsert
        }
        advanceRecurring(uid, occurrence.next.toString(), maxOf(now, template.updatedAtEpochMillis + 1))
        return inserted
    }

    @Query("SELECT * FROM shared_recurring_templates WHERE uid = :uid")
    protected abstract suspend fun recurringByUid(uid: String): SharedRecurringTemplateEntity?

    @Query("UPDATE shared_recurring_templates SET next_due_date = :nextDue, updated_at_epoch_millis = :now WHERE uid = :uid")
    protected abstract suspend fun advanceRecurring(uid: String, nextDue: String, now: Long)

    @Query("DELETE FROM shared_unrecognized_sms WHERE id = :id")
    protected abstract suspend fun deleteUnrecognizedSms(id: Long): Int

    @Query("DELETE FROM shared_unrecognized_sms WHERE sms_body = :body")
    protected abstract suspend fun deleteUnrecognizedSmsByBody(body: String)

    @Query("SELECT EXISTS(SELECT 1 FROM shared_transactions WHERE transaction_hash = :hash)")
    protected abstract suspend fun hasTransactionHash(hash: String): Boolean

    @Query("SELECT * FROM shared_transactions WHERE id = :id LIMIT 1")
    internal abstract suspend fun byId(id: Long): SharedTransactionEntity?

    @Query(
        """
        SELECT amount_minor FROM shared_goal_contributions WHERE transaction_id = :id
        UNION ALL
        SELECT amount_minor FROM shared_loan_payments WHERE transaction_id = :id
        UNION ALL
        SELECT amount_minor FROM shared_bill_shares WHERE transaction_id = :id
        UNION ALL
        SELECT amount_minor FROM shared_card_statement_payments WHERE transaction_id = :id OR counterpart_transaction_id = :id
        """
    )
    internal abstract suspend fun movementAmounts(id: Long): List<Long>

    @Query(
        """
        SELECT transaction_id AS transactionId, amount_minor AS amountMinor FROM shared_goal_contributions WHERE transaction_id IS NOT NULL
        UNION ALL
        SELECT transaction_id AS transactionId, amount_minor AS amountMinor FROM shared_loan_payments WHERE transaction_id IS NOT NULL
        UNION ALL
        SELECT transaction_id AS transactionId, amount_minor AS amountMinor FROM shared_bill_shares WHERE transaction_id IS NOT NULL
        UNION ALL
        SELECT transaction_id AS transactionId, amount_minor AS amountMinor FROM shared_card_statement_payments
        UNION ALL
        SELECT counterpart_transaction_id AS transactionId, amount_minor AS amountMinor FROM shared_card_statement_payments
        WHERE counterpart_transaction_id IS NOT NULL
        """
    )
    internal abstract suspend fun movementAllocations(): List<SharedMovementAllocation>

    @Query("UPDATE shared_goal_contributions SET transaction_id = NULL WHERE transaction_id = :id")
    protected abstract suspend fun unlinkGoalMovements(id: Long)

    @Query("UPDATE shared_loan_payments SET transaction_id = NULL WHERE transaction_id = :id")
    protected abstract suspend fun unlinkLoanMovements(id: Long)

    @Query("UPDATE shared_bill_shares SET transaction_id = NULL WHERE transaction_id = :id")
    protected abstract suspend fun unlinkBillShares(id: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM shared_bill_shares WHERE transaction_id = :id)")
    protected abstract suspend fun hasBillShares(id: Long): Boolean

    @Query(
        """
        SELECT EXISTS(SELECT 1 FROM shared_loan_payments p INNER JOIN shared_loans l ON l.id = p.loan_id
        INNER JOIN shared_bill_shares s ON s.loan_id = l.id AND l.uid = 'bill:' || s.uid
        WHERE p.transaction_id = :id)
        """
    )
    protected abstract suspend fun hasBillRepayment(id: Long): Boolean

    @Query("SELECT * FROM shared_transactions WHERE is_deleted = 0 AND id IN (:ids)")
    protected abstract suspend fun selectedLiveRows(ids: List<Long>): List<SharedTransactionEntity>

    @Query("SELECT id FROM shared_transactions WHERE is_deleted = 0 AND id IN (:ids)")
    protected abstract suspend fun existingLiveIds(ids: List<Long>): List<Long>

    @Query("SELECT DISTINCT transaction_id FROM shared_transaction_splits WHERE transaction_id IN (:ids)")
    protected abstract suspend fun selectedSplitIds(ids: List<Long>): List<Long>

    @Query("SELECT EXISTS(SELECT 1 FROM shared_categories WHERE name = :name)")
    protected abstract suspend fun categoryExists(name: String): Boolean

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertRow(row: SharedTransactionEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertRows(rows: List<SharedTransactionEntity>)

    @Update
    protected abstract suspend fun updateRow(row: SharedTransactionEntity)

    @Query("UPDATE shared_transactions SET is_deleted = 1, updated_at_epoch_millis = :now WHERE id = :id")
    protected abstract suspend fun markDeleted(id: Long, now: Long)

    @Query("DELETE FROM shared_transaction_splits WHERE transaction_id = :id")
    protected abstract suspend fun deleteSplits(id: Long)

    @Insert
    protected abstract suspend fun insertSplits(rows: List<SharedTransactionSplitEntity>)

    @Query("DELETE FROM shared_transaction_tags WHERE transaction_id = :id")
    protected abstract suspend fun deleteTagLinks(id: Long)

    @Query("DELETE FROM shared_tags WHERE id NOT IN (SELECT tag_id FROM shared_transaction_tags)")
    protected abstract suspend fun deleteUnusedTags()

    @Query("DELETE FROM shared_transaction_group_members WHERE transaction_id = :id")
    protected abstract suspend fun deleteTripLink(id: Long)

    @Query("SELECT COUNT(*) FROM shared_transaction_splits WHERE transaction_id = :id")
    internal abstract suspend fun splitCount(id: Long): Int

    // A transaction with no last four belongs to the account stored with "" (manual add's key).
    @Query("""
        SELECT COALESCE(SUM(CASE
            WHEN transaction_type = 'INCOME' THEN amount_minor
            WHEN transaction_type = 'TRANSFER' AND is_transfer_in = 1 THEN amount_minor
            ELSE -amount_minor
        END), 0)
        FROM shared_transactions
        WHERE is_deleted = 0
          AND (transaction_type != 'TRANSFER' OR transfer_pair_id IS NOT NULL)
          AND bank_name = :bankName
          AND COALESCE(account_last4, '') = :accountLast4
          AND UPPER(currency) = UPPER(:currency)
    """)
    protected abstract suspend fun signedSum(bankName: String, accountLast4: String, currency: String): Long

    @Query("SELECT * FROM shared_transactions WHERE transfer_pair_id = :pairId AND is_deleted = 0 ORDER BY id")
    protected abstract suspend fun liveLegs(pairId: String): List<SharedTransactionEntity>

    // Deleted legs too: a pair id saved once is never saved again.
    @Query("SELECT COUNT(*) FROM shared_transactions WHERE transfer_pair_id = :pairId")
    protected abstract suspend fun pairRows(pairId: String): Int

    @Query("SELECT COUNT(*) FROM shared_account_balances WHERE bank_name = :bankName AND account_last4 = :accountLast4")
    protected abstract suspend fun balanceRows(bankName: String, accountLast4: String): Int

    @Query("""
        SELECT * FROM shared_account_balances
        WHERE bank_name = :bankName AND account_last4 = :accountLast4
        ORDER BY timestamp_epoch_millis DESC, id DESC
        LIMIT 1
    """)
    protected abstract suspend fun latestBalance(bankName: String, accountLast4: String): SharedAccountBalanceEntity?

    @Query("UPDATE shared_account_balances SET balance_minor = :balanceMinor, timestamp_epoch_millis = :timestamp WHERE id = :id")
    protected abstract suspend fun setBalance(id: Long, balanceMinor: Long, timestamp: Long)

    @Insert
    protected abstract suspend fun insertBalance(row: SharedAccountBalanceEntity): Long

    @Update
    protected abstract suspend fun updateBalance(row: SharedAccountBalanceEntity)
}

internal data class SharedMovementAllocation(val transactionId: Long, val amountMinor: Long)

enum class SharedBulkTransactionAction {
    CATEGORY,
    INCLUDE_ANALYTICS,
    EXCLUDE_ANALYTICS,
    DELETE
}

data class SharedBulkTransactionResult(
    val affected: Int,
    val skipped: Int,
    val deletedTransactionIds: List<Long> = emptyList()
)

/** A manual write named an account the user keeps in [accountCurrency], in another currency. */
class AccountCurrencyMismatchException(val accountCurrency: String) :
    IllegalArgumentException("This account is in $accountCurrency")

/** A transfer that can't be saved as asked: [message] says why, in words for the user. */
class InvalidTransferException(message: String) : IllegalArgumentException(message)

/** An edit of one transfer leg on its own that would change the money the pair moves. */
class TransferPairChangeException :
    IllegalArgumentException("This is one side of a transfer. Edit it as a transfer to change its amount, date or accounts.")

/** The row a write named was deleted, or never existed. */
// The message is also a key in iosApp's Localizable.xcstrings (split sheet): reword both together.
class TransactionGoneException : IllegalStateException("This transaction was deleted")

/** The bank text a row was being added from was already added or dismissed. */
class UnrecognizedSmsGoneException : IllegalStateException("This message was already added or dismissed")

/** A live or deleted row already carries this message's fingerprint. */
internal class DuplicateSmsTransactionException : IllegalStateException()
