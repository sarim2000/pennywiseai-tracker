package com.pennywiseai.shared.data.local.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.pennywiseai.shared.data.backup.SharedBackupBillShare
import com.pennywiseai.shared.data.backup.SharedBackupCardStatementPayment
import com.pennywiseai.shared.data.backup.SharedBackupExtras
import com.pennywiseai.shared.data.backup.SharedBackupLinks
import com.pennywiseai.shared.data.backup.SharedBackupMergeResult
import com.pennywiseai.shared.data.backup.SharedBackupReceiptTarget
import com.pennywiseai.shared.data.backup.SharedBackupTables
import com.pennywiseai.shared.data.backup.SharedBackupTripExclusion
import com.pennywiseai.shared.data.backup.eligibleForAccounts
import com.pennywiseai.shared.data.backup.hasValidCardStatementPayments
import com.pennywiseai.shared.data.backup.supportedAndroidBackupRule
import com.pennywiseai.shared.data.backup.toManualBackup
import com.pennywiseai.shared.data.backup.validManualRates
import com.pennywiseai.shared.data.local.entity.SharedAccountBalanceEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedAccountCaptureAliasEntity.Companion.canonicalBank
import com.pennywiseai.shared.data.local.entity.SharedBillShareEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedCardStatementPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedExchangeRateEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanEntity
import com.pennywiseai.shared.data.local.entity.SharedLoanPaymentEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantMappingEntity
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.local.entity.SharedTagEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionSplitEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionTagEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionTagName
import com.pennywiseai.shared.data.local.entity.SharedTripEntity
import com.pennywiseai.shared.data.local.entity.SharedTripExclusionEntity
import com.pennywiseai.shared.data.local.entity.SharedTripMemberEntity
import com.pennywiseai.shared.data.local.entity.SharedTripMemberUid
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.domain.goals.InvalidGoalException
import com.pennywiseai.shared.domain.goals.SavingsGoals
import com.pennywiseai.shared.domain.loans.InvalidLoanException
import com.pennywiseai.shared.domain.loans.Loans
import com.pennywiseai.shared.domain.merchants.MerchantClassifier
import com.pennywiseai.shared.domain.money.BillShareRules
import com.pennywiseai.shared.domain.money.InvalidSplitException
import com.pennywiseai.shared.domain.money.LinkedMovementKind
import com.pennywiseai.shared.domain.money.LinkedMovements
import com.pennywiseai.shared.domain.money.TransactionSplits
import com.pennywiseai.shared.domain.tags.Tags
import com.pennywiseai.shared.domain.trips.InvalidTripException
import com.pennywiseai.shared.domain.trips.Trips

// Under SQLite's oldest bound-parameter limit (999).
private const val HASH_CHUNK = 500

/** Reads and replaces the backed-up collections (transactions with their split parts, tags and trip, goals with their contributions, loans with their payments, trips), each in one transaction. */
@Dao
abstract class SharedBackupDao {
    /** One consistent read, so an SMS landing mid-export can't leave the file half old, half new. */
    @Transaction
    internal open suspend fun read(): SharedBackupTables {
        val limits = budgetCategories().groupBy { it.budgetId }
        val transactions = transactions()
        val parts = liveSplits().groupBy { it.transactionId }
        val tags = tagNames().groupBy({ it.transactionId }, { it.name })
        val tripOf = tripMemberUids().associate { it.transactionId to it.uid }
        val contributions = goalContributions().groupBy { it.goalId }
        val payments = loanPayments().groupBy { it.loanId }
        val loanRows = loans()
        val loanUids = loanRows.associate { it.id to it.uid }
        val tripRows = trips()
        val tripUids = tripRows.associate { it.id to it.uid }
        val positions = transactions.mapIndexed { index, row -> row.id to index }.toMap()
        val billShares = allBillShares().map { share ->
            SharedBackupBillShare(
                share.uid, loanUids.getValue(share.loanId), share.amountMinor, share.currency,
                share.occurredAtEpochMillis, positions[share.transactionId]
            )
        }
        val excluded = tripExclusions().mapNotNull { row ->
            val uid = tripUids[row.groupId] ?: return@mapNotNull null
            val source = row.transactionId
            val item = if (source != null) {
                SharedBackupTripExclusion(sourceTransactionIndex = positions[source] ?: return@mapNotNull null)
            } else {
                SharedBackupTripExclusion(transactionHash = row.transactionKey.removePrefix("hash:"))
            }
            uid to item
        }.groupBy({ it.first }, { it.second })
        val balances = allBalances()
        val cards = cards()
        val cardsById = cards.associateBy { it.id }
        val statementPayments = allCardStatementPayments().mapNotNull { payment ->
            val source = positions[payment.transactionId] ?: return@mapNotNull null
            val card = cardsById.getValue(payment.cardId)
            SharedBackupCardStatementPayment(
                card.bankName, card.cardLast4, payment.currency, payment.statementDateEpochMillis,
                payment.amountMinor, source, positions[payment.counterpartTransactionId]
            )
        }
        return SharedBackupTables(
            categories = categories(),
            // Keep each checkpoint and its order. The last row's opening still
            // determines whether the ledger derives this account's balance.
            accounts = balances,
            budgets = budgets().map { it to limits[it.id].orEmpty() },
            transactions = transactions,
            transactionSplits = transactions.map { parts[it.id].orEmpty() },
            transactionTags = transactions.map { tags[it.id].orEmpty() },
            transactionTrips = transactions.map { tripOf[it.id] },
            trips = tripRows,
            tripExclusions = excluded,
            goals = goals().map { it to contributions[it.id].orEmpty() },
            loans = loanRows.map { it to payments[it.id].orEmpty() },
            extras = SharedBackupExtras(
                subscriptions = subscriptions(),
                rules = rules(),
                cards = cards,
                recurringTemplates = recurringTemplates(),
                merchantAliases = merchantAliases(),
                billShares = billShares.takeIf { it.isNotEmpty() },
                accountCaptureAliases = captureAliases().eligibleForAccounts(balances, cards),
                cardStatementPayments = statementPayments.takeIf { it.isNotEmpty() },
                merchantMappings = merchantMappings(),
                manualExchangeRates = manualExchangeRates().map { it.toManualBackup() }
            )
        )
    }

    /**
     * Replaces categories, account balances, budgets, transactions and (when [tables] has them)
     * goals, loans and trips with [tables]. Any failing
     * row throws and rolls the whole restore back, so the database is either the backup or as it was.
     */
    @Transaction
    internal open suspend fun replace(tables: SharedBackupTables): List<Long> {
        validate(tables)
        // Every part, tag link and trip link hangs off a transaction this replaces (or off a
        // deleted marker, which has none to count). Removed here, not left to the cascade. Tags go
        // with their rows.
        deleteSplits()
        deleteTagLinks()
        deleteTags()
        deleteTripMembers()
        deleteRuleApplications()
        deleteCardStatementPayments()
        deleteLiveTransactions()
        // A deleted SMS row stays as a marker, so the same SMS isn't imported again. The backup
        // wins where it brings that row back.
        tables.transactions.mapNotNull { it.transactionHash }.chunked(HASH_CHUNK).forEach { deleteDeletedWithHash(it) }
        deleteBudgetCategories()
        deleteBudgets()
        deleteCaptureAliases()
        deleteBalances()
        deleteCategories()
        insertCategories(tables.categories)
        check(restoreCategoryParents(tables.categoryParents) == 0)
        insertBalances(tables.accounts)
        val aliases = tables.extras?.accountCaptureAliases.orEmpty()
        check(aliases.eligibleForAccounts(tables.accounts, tables.extras?.cards ?: cards()).size == aliases.size) {
            "This backup has an invalid bank capture route."
        }
        if (aliases.isNotEmpty()) insertCaptureAliases(aliases)
        tables.budgets.forEach { (budget, limits) ->
            val budgetId = insertBudget(budget)
            insertBudgetCategories(limits.map { it.copy(budgetId = budgetId) })
        }
        val ids = insertTransactions(tables.transactions)
        val linkedPositions = (tables.goalSourcePositions.values + tables.loanSourcePositions.values).distinct()
        val shares = tables.extras?.billShares.orEmpty()
        val reserved = shares.mapNotNull { share -> share.sourceTransactionIndex?.let { ids[it] to share.amountMinor } }
            .groupBy({ it.first }, { it.second })
        val planningLinks = SharedBackupLinks(
            linkedPositions.mapNotNull { position ->
                tables.transactions.getOrNull(position)?.let { position to it.copy(id = ids[position]) }
            }.toMap(),
            reserved
        )
        tables.transactionSplits.forEachIndexed { i, parts ->
            if (parts.isNotEmpty()) insertSplits(parts.map { it.copy(id = 0, transactionId = ids[i]) })
        }
        // One tag per name across the file, the first spelling kept.
        val tagIds = mutableMapOf<String, Long>()
        tables.transactionTags.forEachIndexed { i, names ->
            Tags.distinct(names).forEach { name ->
                val key = Tags.key(name) ?: return@forEach
                val tagId = tagIds.getOrPut(key) { insertTag(SharedTagEntity(name = name, nameKey = key, createdAtEpochMillis = tables.transactions[i].createdAtEpochMillis)) }
                insertTagLink(SharedTransactionTagEntity(transactionId = ids[i], tagId = tagId))
            }
        }
        // A backup made before trips has none to say: the trips here stay, with no rows.
        tables.trips?.let { trips ->
            deleteTrips()
            val tripIds = trips.associate { it.uid to insertTrip(it.copy(id = 0)) }
            tables.transactionTrips.forEachIndexed { i, uid ->
                val tripId = uid?.let { tripIds[it] } ?: return@forEachIndexed
                // A transfer isn't spending, so it is in no trip.
                if (Trips.canJoin(tables.transactions[i].transactionType)) insertTripMember(SharedTripMemberEntity(ids[i], tripId))
            }
            tables.tripExclusions.forEach { (uid, exclusions) ->
                val groupId = tripIds.getValue(uid)
                insertTripExclusions(exclusions.map { exclusion ->
                    val sourceId = exclusion.sourceTransactionIndex?.let { ids[it] }
                    SharedTripExclusionEntity(groupId, Trips.exclusionKey(sourceId ?: 0, exclusion.transactionHash), sourceId)
                })
            }
            if (tables.tripExclusions.isNotEmpty()) deleteExclusionsForExplicitMembers()
        }
        // A backup made before goals has none to say: the goals here stay.
        tables.goals?.let { goals ->
            // Contributions first, not left to the cascade.
            deleteGoalContributions()
            deleteGoals()
            goals.forEach { (goal, contributions) ->
                val goalId = insertGoal(goal.copy(id = 0))
                if (contributions.isNotEmpty()) insertGoalContributions(contributions.map { row ->
                    val source = planningLinks.sourceId(tables.goalSourcePositions[row.uid], LinkedMovementKind.GOAL, goal.currency, row.amountMinor)
                    row.copy(id = 0, goalId = goalId, transactionId = source)
                })
            }
        }
        // The same for loans.
        tables.loans?.let { loans ->
            // Payments first, not left to the cascade.
            deleteLoanPayments()
            deleteLoans()
            val loanIds = mutableMapOf<String, Long>()
            loans.forEach { (loan, payments) ->
                val loanId = insertLoan(loan.copy(id = 0))
                loanIds[loan.uid] = loanId
                val kind = LinkedMovements.loanRepaymentKind(loan.direction)
                if (payments.isNotEmpty()) insertLoanPayments(payments.map { row ->
                    val source = planningLinks.sourceId(tables.loanSourcePositions[row.uid], kind, loan.currency, row.amountMinor)
                    row.copy(id = 0, loanId = loanId, transactionId = source)
                })
            }
            if (shares.isNotEmpty()) insertBillShares(shares.map {
                SharedBillShareEntity(
                    it.uid, it.sourceTransactionIndex?.let { position -> ids[position] }, loanIds.getValue(it.loanUid),
                    it.amountMinor, it.currency, it.occurredAtEpochMillis
                )
            })
        }
        tables.extras?.subscriptions?.let {
            deleteSubscriptions()
            insertSubscriptions(it)
        }
        tables.extras?.manualExchangeRates?.let { rates ->
            deleteManualExchangeRates()
            if (rates.isNotEmpty()) upsertManualExchangeRates(rates.map { it.toEntity() })
        }
        tables.extras?.rules?.let {
            deleteRules()
            insertRules(it)
        }
        tables.extras?.cards?.let {
            deleteCards()
            insertCards(it)
        }
        val statementPayments = tables.extras?.cardStatementPayments.orEmpty()
        if (statementPayments.isNotEmpty()) {
            val cardIds = cards().associate { (it.bankName to it.cardLast4) to it.id }
            insertCardStatementPayments(statementPayments.map { payment ->
                SharedCardStatementPaymentEntity(
                    transactionId = ids[payment.sourceTransactionIndex],
                    cardId = cardIds.getValue(payment.cardBankName to payment.cardLast4),
                    statementDateEpochMillis = payment.statementDateEpochMillis,
                    amountMinor = payment.amountMinor,
                    currency = payment.currency,
                    counterpartTransactionId = payment.counterpartTransactionIndex?.let { ids[it] }
                )
            })
        }
        tables.extras?.recurringTemplates?.let {
            deleteRecurringTemplates()
            insertRecurringTemplates(it)
        }
        tables.extras?.merchantAliases?.let {
            deleteMerchantAliases()
            insertMerchantAliases(it)
        }
        tables.extras?.merchantMappings?.let {
            deleteMerchantMappings()
            insertMerchantMappings(it)
        }
        return ids
    }

    private fun validate(tables: SharedBackupTables) {
        require(tables.extras?.manualExchangeRates.orEmpty().validManualRates()) { "This backup has invalid manual exchange rates." }
        validateBillShares(tables)
        require(tables.hasValidCardStatementPayments()) { "A card statement payment in this backup has an invalid source or card." }
        // A split that doesn't add up to its row is a damaged file: refuse it before writing anything.
        tables.transactions.forEachIndexed { i, row ->
            val parts = tables.transactionSplits.getOrNull(i).orEmpty().map { SharedTransactionSplit(it.category, it.amountMinor) }
            TransactionSplits.problem(row.amountMinor, parts)?.let { throw InvalidSplitException(it) }
        }
        // So is half a transfer, or two legs that don't move the same money one way.
        tables.transactions.filter { it.transferPairId != null }.groupBy { it.transferPairId }.values.forEach { legs ->
            val from = legs.singleOrNull { !it.isTransferIn }
            val to = legs.singleOrNull { it.isTransferIn }
            if (legs.size != 2 || from == null || to == null || from.amountMinor != to.amountMinor ||
                !from.currency.equals(to.currency, ignoreCase = true)
            ) {
                throw InvalidTransferException("A transfer in this backup is missing a side")
            }
        }
        // So is a goal that couldn't be saved as it is, or one left with less than nothing saved.
        tables.goals?.forEach { (goal, contributions) ->
            SavingsGoals.goalProblem(goal.name, goal.targetMinor, goal.currency, goal.alreadySavedMinor)?.let { throw InvalidGoalException(it) }
            if (contributions.any { it.amountMinor == 0L }) throw InvalidGoalException("A goal in this backup has an empty contribution")
            val saved = SavingsGoals.savedMinor(goal.alreadySavedMinor, contributions.map { it.amountMinor })
            SavingsGoals.savedProblem(saved)?.let { throw InvalidGoalException(it) }
        }
        // And a loan that couldn't be saved as it is, or one paid back past its amount.
        tables.loans?.forEach { (loan, payments) ->
            Loans.loanProblem(loan.personName, loan.direction, loan.amountMinor, loan.currency)?.let { throw InvalidLoanException(it) }
            if (payments.any { it.amountMinor <= 0L }) throw InvalidLoanException("A loan in this backup has an empty payment")
            Loans.remainingProblem(Loans.remainingMinor(loan.amountMinor, payments.map { it.amountMinor }))?.let { throw InvalidLoanException(it) }
        }
        // And a trip that couldn't be saved as it is, or a row in a trip the file doesn't have.
        // A file with no trips list at all can't name a trip either.
        val trips = tables.trips.orEmpty()
        trips.forEach {
            Trips.tripProblem(it.name, it.startEpochMillis, it.endEpochMillis, it.automaticAssignment)
                ?.let { problem -> throw InvalidTripException(problem) }
        }
        val enabled = trips.filter { it.automaticAssignment }.sortedBy { it.startEpochMillis }
        if (enabled.zipWithNext().any { (a, b) -> Trips.windowsOverlap(a.startEpochMillis, a.endEpochMillis, b.startEpochMillis, b.endEpochMillis) }) {
            throw InvalidTripException("Automatic trip windows overlap in this backup.")
        }
        val tripUids = tables.trips.orEmpty().map { it.uid }.toSet()
        if (tables.transactionTrips.any { it != null && it !in tripUids }) throw InvalidTripException("A transaction in this backup is in a trip it doesn't have")
        require(tables.tripExclusions.keys.all { it in tripUids })
        tables.tripExclusions.values.flatten().forEach { exclusion ->
            val hash = exclusion.transactionHash
            val position = exclusion.sourceTransactionIndex
            require(
                (hash != null && hash.isNotBlank() && position == null) ||
                    (hash == null && position != null && position in tables.transactions.indices)
            ) { "A trip exclusion in this backup is invalid." }
        }
    }

    private fun validateBillShares(tables: SharedBackupTables) {
        val rows = tables.extras?.billShares.orEmpty()
        if (rows.isEmpty()) return
        val loans = tables.loans.orEmpty().associate { it.first.uid to it.first }
        require(rows.map { it.uid }.distinct().size == rows.size) { "This backup contains duplicate bill shares." }
        rows.groupBy { it.loanUid }.forEach { (uid, shares) ->
            val loan = requireNotNull(loans[uid]) { "A bill share in this backup has no loan." }
            require(loan.direction == Loans.LENT && shares.all { it.currency == loan.currency && it.uid.isNotBlank() })
            require(BillShareRules.fitsPrincipal(loan.amountMinor, shares.map { it.amountMinor })) {
                "A bill in this backup allocates more than its loan principal."
            }
        }
        rows.filter { it.sourceTransactionIndex != null }.groupBy { checkNotNull(it.sourceTransactionIndex) }
            .forEach { (position, shares) ->
                val source = requireNotNull(tables.transactions.getOrNull(position)) { "A bill share has an invalid transaction source." }
                val hasParts = tables.transactionSplits.getOrNull(position).orEmpty().isNotEmpty()
                val problem = BillShareRules.sourceProblem(source.transactionType, hasParts, source.amountMinor)
                require(problem == null) { problem.orEmpty() }
                val people = shares.map { loans.getValue(it.loanUid).personName.trim().lowercase() }.distinct()
                require(people.size == shares.size && people.size <= BillShareRules.MAX_PEOPLE)
                require(shares.all { it.currency == source.currency } && BillShareRules.fitsPrincipal(source.amountMinor, shares.map { it.amountMinor })) {
                    "A bill in this backup allocates more than the transaction amount or mixes currencies."
                }
            }
        val billOriginLoans = rows.filter { it.loanUid == "bill:${it.uid}" }.mapTo(mutableSetOf()) { it.loanUid }
        tables.loans.orEmpty().filter { it.first.uid in billOriginLoans }.forEach { (_, payments) ->
            payments.forEach { payment ->
                val position = tables.loanSourcePositions[payment.uid]
                require(position == null || tables.transactionSplits.getOrNull(position).isNullOrEmpty()) {
                    "A bill repayment in this backup is split across categories."
                }
            }
        }
    }

    /** Incoming labels are resolved to the new or existing database IDs after all rows are present. */
    private suspend fun restoreCategoryParents(parentByName: Map<String, String>): Int {
        if (parentByName.isEmpty()) return 0
        val byName = categories().associateBy { it.name }
        var skipped = 0
        for ((childName, parentName) in parentByName) {
            val child = byName[childName]
            val parent = byName[parentName]
            if (child == null || parent == null || child.isSystem || child.id == parent.id ||
                parent.parentId != null || child.isIncome != parent.isIncome
            ) {
                skipped++
            } else {
                setCategoryParent(child.id, parent.id)
            }
        }
        return skipped
    }

    /** The local copy wins identity conflicts, including tombstones for deleted SMS transactions. */
    @Transaction
    internal open suspend fun mergeAndroid(
        tables: SharedBackupTables,
        receiptPositions: List<Int> = emptyList()
    ): SharedBackupMergeResult {
        validate(tables)
        val counts = MergeCounts()
        val categoryNames = categories().mapTo(mutableSetOf()) { it.name }
        val newCategories = tables.categories.filter { categoryNames.add(it.name).also { added -> if (!added) counts.existing++ } }
        if (newCategories.isNotEmpty()) {
            insertCategories(newCategories)
            val addedNames = newCategories.mapTo(mutableSetOf()) { it.name }
            counts.skipped += restoreCategoryParents(tables.categoryParents.filterKeys { it in addedNames })
        }

        val localAccounts = latestBalances().associateBy { it.bankName to it.accountLast4 }
        val newAccounts = mergeAccounts(tables.accounts, localAccounts, counts)
        if (newAccounts.isNotEmpty()) insertBalances(newAccounts)

        val budgetKeys = budgets().mapTo(mutableSetOf()) { it.mergeKey() }
        var insertedBudgets = 0
        tables.budgets.forEach { (budget, limits) ->
            if (budgetKeys.add(budget.mergeKey())) {
                val id = insertBudget(budget)
                insertBudgetCategories(limits.map { it.copy(budgetId = id) })
                insertedBudgets++
            } else {
                counts.existing++
            }
        }

        val tripIds = trips().associate { it.uid to it.id }.toMutableMap()
        var insertedTrips = 0
        tables.trips.orEmpty().forEach { trip ->
            if (trip.uid in tripIds) {
                counts.existing++
            } else {
                tripIds[trip.uid] = insertTrip(trip.copy(automaticAssignment = false))
                insertedTrips++
            }
        }

        val insertedTransactions = mergeTransactions(tables, tripIds, counts)
        tables.tripExclusions.forEach { (uid, exclusions) ->
            val groupId = tripIds.getValue(uid)
            val mapped = exclusions.mapNotNull { exclusion ->
                val hash = exclusion.transactionHash ?: exclusion.sourceTransactionIndex?.let { tables.transactions[it].transactionHash }
                if (hash.isNullOrBlank()) {
                    counts.skipped++
                    null
                } else {
                    SharedTripExclusionEntity(groupId, Trips.exclusionKey(0, hash))
                }
            }
            insertTripExclusions(mapped)
        }
        if (tables.tripExclusions.isNotEmpty()) deleteExclusionsForExplicitMembers()
        // Some existing iPhone accounts are derived from their ledger. New rows on
        // those accounts move their balances once, without touching reported snapshots.
        updateManualBalances(localAccounts, insertedTransactions)
        val subscriptionKeys = subscriptions().mapTo(mutableSetOf()) { it.mergeKey() }
        val newSubscriptions = tables.extras?.subscriptions.orEmpty().filter {
            subscriptionKeys.add(it.mergeKey()).also { added -> if (!added) counts.existing++ }
        }
        if (newSubscriptions.isNotEmpty()) insertSubscriptions(newSubscriptions)
        val newRules = mergeAndroidRules(tables.extras?.rules.orEmpty(), counts)
        val cardKeys = cards().mapTo(mutableSetOf()) { it.bankName to it.cardLast4 }
        val newCards = tables.extras?.cards.orEmpty().filter {
            cardKeys.add(it.bankName to it.cardLast4).also { added -> if (!added) counts.existing++ }
        }
        if (newCards.isNotEmpty()) insertCards(newCards)
        clearShadowedCaptureAliases(newAccounts, newCards)
        val recurringKeys = recurringTemplates().mapTo(mutableSetOf()) { it.uid }
        val newRecurringTemplates = tables.extras?.recurringTemplates.orEmpty().filter {
            recurringKeys.add(it.uid).also { added -> if (!added) counts.existing++ }
        }.map { it.copy(isActive = false) }
        if (newRecurringTemplates.isNotEmpty()) insertRecurringTemplates(newRecurringTemplates)
        val aliasKeys = merchantAliases().mapTo(mutableSetOf()) { it.merchantKey }
        val newAliases = tables.extras?.merchantAliases.orEmpty().filter {
            aliasKeys.add(it.merchantKey).also { added -> if (!added) counts.existing++ }
        }
        if (newAliases.isNotEmpty()) insertMerchantAliases(newAliases)
        val mappingKeys = merchantMappings().mapTo(mutableSetOf()) { MerchantClassifier.key(it.merchantName) }
        val newMappings = tables.extras?.merchantMappings.orEmpty().sortedWith(
            compareByDescending<SharedMerchantMappingEntity> { it.updatedAtEpochMillis }.thenBy { it.merchantName }
        ).filter {
            mappingKeys.add(MerchantClassifier.key(it.merchantName)).also { added -> if (!added) counts.existing++ }
        }
        if (newMappings.isNotEmpty()) insertMerchantMappings(newMappings)
        val incomingRates = tables.extras?.manualExchangeRates.orEmpty()
        val addedRates = if (incomingRates.isEmpty()) emptyList() else {
            val pairs = allExchangeRates().mapTo(mutableSetOf()) { it.fromCurrency to it.toCurrency }
            incomingRates.filter { rates -> pairs.add(rates.pair).also { if (!it) counts.existing++ } }
        }
        if (addedRates.isNotEmpty()) upsertManualExchangeRates(addedRates.map { it.toEntity() })
        val planning = mergePlanning(tables, counts)
        return SharedBackupMergeResult(
            transactions = insertedTransactions.size,
            categories = newCategories.size,
            accounts = newAccounts.size,
            budgets = insertedBudgets,
            goals = planning.goals,
            loans = planning.loans,
            trips = insertedTrips,
            subscriptions = newSubscriptions.size,
            cards = newCards.size,
            existingRows = counts.existing,
            skippedRows = counts.skipped,
            recurringTemplates = newRecurringTemplates.size,
            merchantAliases = newAliases.size,
            unlinkedMovements = counts.unlinkedMovements,
            receiptTransactions = resolveLiveTransactions(tables, receiptPositions)
                .map { (position, row) -> SharedBackupReceiptTarget(position, row.id) },
            billShares = planning.billShares,
            merchantMappings = newMappings.size,
            rules = newRules,
            manualExchangeRates = addedRates.size
        )
    }

    private suspend fun mergeAndroidRules(incoming: List<SharedRuleEntity>, counts: MergeCounts): Int {
        if (incoming.isEmpty()) return 0
        val local = rules()
        val ids = local.mapTo(mutableSetOf()) { it.id }
        val names = local.mapTo(mutableSetOf()) { it.name.trim().lowercase() }
        val duplicates = incoming.groupingBy { it.id }.eachCount()
        val accepted = incoming.sortedWith(compareBy({ it.priority }, { it.createdAtEpochMillis }, { it.id })).mapNotNull { source ->
            val nameKey = source.name.trim().lowercase()
            val supported = source.supportedAndroidBackupRule()
            when {
                duplicates[source.id] != 1 || supported == null -> {
                    counts.skipped++
                    null
                }
                source.id in ids || nameKey in names -> {
                    counts.existing++
                    null
                }
                else -> {
                    ids.add(source.id)
                    names.add(nameKey)
                    supported
                }
            }
        }
        if (accepted.isNotEmpty()) insertRules(accepted)
        return accepted.size
    }

    private suspend fun clearShadowedCaptureAliases(accounts: List<SharedAccountBalanceEntity>, cards: List<SharedCardEntity>) {
        if (accounts.isEmpty() && cards.isEmpty()) return
        val sources = captureAliases().map { it.sourceBank to it.sourceLast4 }.toSet()
        if (sources.isEmpty()) return
        val recreated = accounts.mapTo(mutableSetOf()) { canonicalBank(it.bankName) to it.accountLast4 }
        cards.mapTo(recreated) { canonicalBank(it.bankName) to it.cardLast4 }
        for ((bank, last4) in sources.intersect(recreated)) deleteCaptureAliasesFrom(bank, last4)
    }

    private fun mergeAccounts(
        incoming: List<SharedAccountBalanceEntity>,
        local: Map<Pair<String, String>, SharedAccountBalanceEntity>,
        counts: MergeCounts
    ): List<SharedAccountBalanceEntity> {
        return incoming.groupBy { it.bankName to it.accountLast4 }.flatMap { (key, history) ->
            if (key in local) {
                counts.existing += history.size
                emptyList()
            } else {
                val latest = history.maxBy { it.timestampEpochMillis }
                val compatible = history.filter { it.currency == latest.currency && it.isCreditCard == latest.isCreditCard }
                    .distinctBy { it.timestampEpochMillis to it.balanceMinor }
                counts.skipped += history.size - compatible.size
                compatible.sortedBy { it.timestampEpochMillis }
            }
        }
    }

    private suspend fun mergeTransactions(
        tables: SharedBackupTables,
        tripIds: Map<String, Long>,
        counts: MergeCounts
    ): List<SharedTransactionEntity> {
        val incoming = tables.transactions
        val hashCounts = incoming.mapNotNull { it.transactionHash }.groupingBy { it }.eachCount()
        val hashes = hashCounts.keys.toList()
        val seenHashes = hashes.chunked(HASH_CHUNK).flatMap { existingTransactionHashes(it) }.toMutableSet()
        val pairGroups = incoming.filter { it.transferPairId != null }.groupBy { it.transferPairId }
        val incomingPairIds = pairGroups.keys.filterNotNull()
        val seenPairs = incomingPairIds.chunked(HASH_CHUNK).flatMap { existingTransferPairs(it) }.toSet()
        // An already-edited or deleted leg must not cause the other leg to appear on its own.
        val blockedPairs = pairGroups.filter { (pair, legs) ->
            pair in seenPairs || legs.any { leg ->
                leg.transactionHash.isNullOrBlank() || leg.transactionHash in seenHashes || hashCounts[leg.transactionHash] != 1
            }
        }.keys

        val candidates = incoming.indices.filter { i ->
            val row = incoming[i]
            val hash = row.transactionHash
            when {
                hash.isNullOrBlank() -> { counts.skipped++; false }
                hash in seenHashes -> { counts.existing++; false }
                row.transferPairId in blockedPairs -> { counts.skipped++; false }
                else -> seenHashes.add(hash)
            }
        }
        if (candidates.isEmpty()) return emptyList()
        val rows = candidates.map { incoming[it] }
        val ids = insertTransactions(rows)
        val localTags = allTags().associate { it.nameKey to it.id }.toMutableMap()
        candidates.forEachIndexed { index, inputIndex ->
            val id = ids[index]
            val parts = tables.transactionSplits.getOrNull(inputIndex).orEmpty()
            if (parts.isNotEmpty()) insertSplits(parts.map { it.copy(transactionId = id) })
            tables.transactionTags.getOrNull(inputIndex).orEmpty().forEach { name ->
                val key = Tags.key(name) ?: return@forEach
                val tagId = localTags.getOrPut(key) {
                    insertTag(SharedTagEntity(name = name, nameKey = key, createdAtEpochMillis = rows[index].createdAtEpochMillis))
                }
                insertTagLink(SharedTransactionTagEntity(transactionId = id, tagId = tagId))
            }
            val groupId = tables.transactionTrips.getOrNull(inputIndex)?.let { tripIds[it] }
            if (groupId != null && Trips.canJoin(rows[index].transactionType)) {
                insertTripMember(SharedTripMemberEntity(id, groupId))
            }
        }
        return rows
    }

    private suspend fun updateManualBalances(
        accounts: Map<Pair<String, String>, SharedAccountBalanceEntity>,
        inserted: List<SharedTransactionEntity>
    ) {
        inserted.groupBy { it.bankName to it.accountLast4.orEmpty() }.forEach { (key, rows) ->
            val bankName = key.first ?: return@forEach
            val account = accounts[bankName to key.second] ?: return@forEach
            if (account.openingBalanceMinor == null || account.isCreditCard) return@forEach
            val relevant = rows.filter { account.currency.equals(it.currency, ignoreCase = true) }
            val balance = relevant.fold(account.balanceMinor) { current, row ->
                val change = when (row.transactionType) {
                    "INCOME" -> row.amountMinor
                    "TRANSFER" -> when {
                        row.transferPairId == null -> 0
                        row.isTransferIn -> row.amountMinor
                        else -> -row.amountMinor
                    }
                    else -> -row.amountMinor
                }
                val next = current + change
                check((current xor next) and (change xor next) >= 0) { "Balance out of range" }
                next
            }
            if (balance != account.balanceMinor) {
                setMergedBalance(account.id, balance, maxOf(account.timestampEpochMillis, relevant.maxOf { it.occurredAtEpochMillis }))
            }
        }
    }

    private suspend fun mergePlanning(tables: SharedBackupTables, counts: MergeCounts): MergedPlanning {
        val incomingLoans = tables.loans.orEmpty()
        val incomingShares = tables.extras?.billShares.orEmpty()
        val positions = tables.goalSourcePositions.values + tables.loanSourcePositions.values +
            incomingShares.mapNotNull { it.sourceTransactionIndex }
        val sources = resolveLiveTransactions(tables, positions)
        val localLoans = if (incomingLoans.isEmpty() && incomingShares.isEmpty()) emptyList() else loans()
        val localPayments = if (sources.isEmpty() && incomingLoans.none { it.second.isNotEmpty() }) emptyList() else loanPayments()
        val loanUids = localLoans.mapTo(mutableSetOf()) { it.uid }
        val paymentUids = localPayments.mapTo(mutableSetOf()) { it.uid }
        val incomingPaymentCounts = incomingLoans.flatMap { it.second }.groupingBy { it.uid }.eachCount()
        val newLoans = mutableListOf<Pair<SharedLoanEntity, List<SharedLoanPaymentEntity>>>()
        for ((loan, payments) in incomingLoans) {
            when {
                !loanUids.add(loan.uid) -> counts.existing++
                // Keeping a loan while dropping any of its payments would inflate what is still owed.
                payments.any { it.uid in paymentUids || incomingPaymentCounts[it.uid] != 1 } -> counts.skipped += 1 + payments.size
                else -> newLoans.add(loan.copy(id = insertLoan(loan)) to payments)
            }
        }

        val localShares = if (sources.isEmpty() && incomingShares.isEmpty()) emptyList() else allBillShares()
        val allocated = mutableMapOf<Long, MutableList<Long>>()
        if (sources.isNotEmpty()) {
            fun allocate(id: Long?, minor: Long) {
                if (id != null) allocated.getOrPut(id) { mutableListOf() }.add(minor)
            }
            goalContributions().forEach { allocate(it.transactionId, it.amountMinor) }
            localPayments.forEach { allocate(it.transactionId, it.amountMinor) }
            localShares.forEach { allocate(it.transactionId, it.amountMinor) }
            allCardStatementPayments().forEach { payment ->
                allocate(payment.transactionId, payment.amountMinor)
                allocate(payment.counterpartTransactionId, payment.amountMinor)
            }
        }
        val mergedShares = mergeBillShares(tables, sources, localLoans, newLoans.map { it.first }, localShares, allocated, counts)
        val planningLinks = SharedBackupLinks(sources, allocated) { counts.unlinkedMovements++ }
        val mergedGoals = mergeGoals(tables, counts, planningLinks)
        for ((loan, payments) in newLoans) {
            val kind = LinkedMovements.loanRepaymentKind(loan.direction)
            val mapped = payments.map { row ->
                val source = planningLinks.sourceId(tables.loanSourcePositions[row.uid], kind, loan.currency, row.amountMinor)
                row.copy(loanId = loan.id, transactionId = source)
            }
            if (mapped.isNotEmpty()) insertLoanPayments(mapped)
        }
        return MergedPlanning(mergedGoals, newLoans.size, mergedShares)
    }

    private suspend fun mergeBillShares(
        tables: SharedBackupTables,
        sources: Map<Int, SharedTransactionEntity>,
        localLoans: List<SharedLoanEntity>,
        newLoans: List<SharedLoanEntity>,
        localShares: List<SharedBillShareEntity>,
        allocated: MutableMap<Long, MutableList<Long>>,
        counts: MergeCounts
    ): Int {
        val incoming = tables.extras?.billShares.orEmpty()
        if (incoming.isEmpty()) return 0
        val localShareUids = localShares.mapTo(mutableSetOf()) { it.uid }
        val localPeople = localLoans.associate { it.id to it.personName.trim().lowercase() }
        val people = mutableMapOf<Long, MutableList<String>>()
        for (share in localShares) {
            val transactionId = share.transactionId ?: continue
            val person = localPeople.getValue(share.loanId)
            people.getOrPut(transactionId) { mutableListOf() }.add(person)
        }
        val newByUid = newLoans.associateBy { it.uid }
        val remaining = newLoans.associate { it.id to it.amountMinor }.toMutableMap()
        val hashes = tables.transactions.mapNotNull { it.transactionHash }.groupingBy { it }.eachCount()
        val splits = if (sources.isEmpty()) emptySet() else liveSplits().mapTo(mutableSetOf()) { it.transactionId }
        val added = mutableListOf<SharedBillShareEntity>()
        for (share in incoming) {
            if (share.uid in localShareUids) {
                counts.existing++
                continue
            }
            val loan = newByUid[share.loanUid]
            val position = share.sourceTransactionIndex
            val source = position?.let(sources::get)
            val hash = source?.transactionHash
            if (loan == null || position == null || source == null ||
                hash == null || hashes[hash] != 1 || source.amountMinor != tables.transactions[position].amountMinor ||
                source.isRefund || !source.currency.equals(share.currency, ignoreCase = true) ||
                !loan.currency.equals(share.currency, ignoreCase = true) || share.amountMinor > remaining.getValue(loan.id) ||
                BillShareRules.sourceProblem(source.transactionType, source.id in splits, source.amountMinor) != null
            ) {
                counts.skipped++
                continue
            }

            val name = loan.personName.trim().lowercase()
            val recipients = people.getOrPut(source.id) { mutableListOf() }
            val movements = allocated.getOrPut(source.id) { mutableListOf() }
            val available = LinkedMovements.availableMinor(source.amountMinor, movements)
            if (BillShareRules.shareProblem(share.amountMinor, available, name in recipients, recipients.size) != null) {
                counts.skipped++
                continue
            }
            added.add(SharedBillShareEntity(share.uid, source.id, loan.id, share.amountMinor, loan.currency, share.occurredAtEpochMillis))
            recipients.add(name)
            movements.add(share.amountMinor)
            remaining[loan.id] = remaining.getValue(loan.id) - share.amountMinor
        }
        if (added.isNotEmpty()) insertBillShares(added)
        return added.size
    }

    private suspend fun resolveLiveTransactions(tables: SharedBackupTables, positions: List<Int>): Map<Int, SharedTransactionEntity> {
        val hashes = positions.distinct().mapNotNull { position ->
            tables.transactions.getOrNull(position)?.transactionHash?.let { position to it }
        }
        if (hashes.isEmpty()) return emptyMap()
        val byHash = hashes.map { it.second }.distinct().chunked(HASH_CHUNK)
            .flatMap { liveTransactionsForHashes(it) }.associateBy { it.transactionHash }
        return hashes.mapNotNull { (position, hash) -> byHash[hash]?.let { position to it } }.toMap()
    }

    private suspend fun mergeGoals(tables: SharedBackupTables, counts: MergeCounts, planningLinks: SharedBackupLinks): Int {
        val localGoals = goals().associateBy { it.uid }.toMutableMap()
        val localContributions = goalContributions().groupBy { it.goalId }.toMutableMap()
        val contributionUids = localContributions.values.flatten().mapTo(mutableSetOf()) { it.uid }
        var inserted = 0
        tables.goals.orEmpty().forEach { (goal, contributions) ->
            val target = localGoals[goal.uid]?.also { counts.existing++ } ?: goal.copy(id = insertGoal(goal)).also {
                localGoals[it.uid] = it
                inserted++
            }
            val eligible = contributions.filter {
                if (it.uid in contributionUids) {
                    counts.existing++
                    false
                } else true
            }
            val distinct = eligible.distinctBy { it.uid }
            counts.skipped += eligible.size - distinct.size
            val current = localContributions[target.id].orEmpty()
            val saved = SavingsGoals.savedMinor(target.alreadySavedMinor, (current + distinct).map { it.amountMinor })
            if (!goal.currency.equals(target.currency, ignoreCase = true) || SavingsGoals.savedProblem(saved) != null) {
                counts.skipped += distinct.size
            } else if (distinct.isNotEmpty()) {
                val mapped = distinct.map { row ->
                    val source = planningLinks.sourceId(tables.goalSourcePositions[row.uid], LinkedMovementKind.GOAL, target.currency, row.amountMinor)
                    row.copy(goalId = target.id, transactionId = source)
                }
                insertGoalContributions(mapped)
                localContributions[target.id] = current + mapped
                contributionUids += mapped.map { it.uid }
            }
        }
        return inserted
    }

    private data class MergedPlanning(val goals: Int, val loans: Int, val billShares: Int)

    private class MergeCounts(var existing: Int = 0, var skipped: Int = 0, var unlinkedMovements: Int = 0)

    private data class BudgetMergeKey(val name: String, val currency: String, val groupType: String)

    private fun SharedBudgetEntity.mergeKey() = BudgetMergeKey(name.trim().lowercase(), currency.uppercase(), groupType.uppercase())

    private data class SubscriptionMergeKey(
        val merchant: String, val bank: String, val currency: String, val mandate: String, val direction: String
    )

    private fun SharedSubscriptionEntity.mergeKey() = if (umn.isNullOrBlank()) {
        SubscriptionMergeKey(merchantName.trim().lowercase(), bankName.orEmpty().trim().lowercase(), currency.uppercase(), "", direction)
    } else {
        SubscriptionMergeKey("", bankName.orEmpty().trim().lowercase(), currency.uppercase(), umn.trim(), direction)
    }

    @Query("SELECT * FROM shared_categories ORDER BY display_order ASC, name ASC")
    protected abstract suspend fun categories(): List<SharedCategoryEntity>

    @Query("UPDATE shared_categories SET parent_id = :parentId WHERE id = :id")
    protected abstract suspend fun setCategoryParent(id: Long, parentId: Long)

    @Query("SELECT * FROM shared_account_balances ORDER BY bank_name, account_last4, timestamp_epoch_millis, id")
    protected abstract suspend fun allBalances(): List<SharedAccountBalanceEntity>

    @Query("SELECT * FROM shared_account_capture_aliases ORDER BY source_bank, source_last4, currency")
    protected abstract suspend fun captureAliases(): List<SharedAccountCaptureAliasEntity>

    @Query("DELETE FROM shared_account_capture_aliases")
    protected abstract suspend fun deleteCaptureAliases()

    @Query("DELETE FROM shared_account_capture_aliases WHERE source_bank = :bank AND source_last4 = :last4")
    protected abstract suspend fun deleteCaptureAliasesFrom(bank: String, last4: String)

    @Insert
    protected abstract suspend fun insertCaptureAliases(aliases: List<SharedAccountCaptureAliasEntity>)

    // Each account's latest snapshot, the newer id winning a tie on time.
    @Query("""
        SELECT * FROM shared_account_balances b
        WHERE b.id = (
            SELECT b2.id FROM shared_account_balances b2
            WHERE b2.bank_name = b.bank_name AND b2.account_last4 = b.account_last4
            ORDER BY b2.timestamp_epoch_millis DESC, b2.id DESC
            LIMIT 1
        )
        ORDER BY b.bank_name, b.account_last4
    """)
    protected abstract suspend fun latestBalances(): List<SharedAccountBalanceEntity>

    @Query("SELECT * FROM shared_budgets ORDER BY updated_at_epoch_millis DESC")
    protected abstract suspend fun budgets(): List<SharedBudgetEntity>

    @Query("SELECT * FROM shared_budget_categories")
    protected abstract suspend fun budgetCategories(): List<SharedBudgetCategoryEntity>

    @Query("SELECT * FROM shared_transactions WHERE is_deleted = 0 ORDER BY occurred_at_epoch_millis DESC")
    protected abstract suspend fun transactions(): List<SharedTransactionEntity>

    @Query("SELECT transaction_hash FROM shared_transactions WHERE transaction_hash IN (:hashes)")
    protected abstract suspend fun existingTransactionHashes(hashes: List<String>): List<String>

    @Query("SELECT * FROM shared_transactions WHERE is_deleted = 0 AND transaction_hash IN (:hashes)")
    protected abstract suspend fun liveTransactionsForHashes(hashes: List<String>): List<SharedTransactionEntity>

    @Query("SELECT DISTINCT transfer_pair_id FROM shared_transactions WHERE transfer_pair_id IN (:ids)")
    protected abstract suspend fun existingTransferPairs(ids: List<String>): List<String>

    @Query("SELECT * FROM shared_tags")
    protected abstract suspend fun allTags(): List<SharedTagEntity>

    @Query("SELECT * FROM shared_subscriptions ORDER BY updated_at_epoch_millis DESC, id DESC")
    protected abstract suspend fun subscriptions(): List<SharedSubscriptionEntity>

    @Query("SELECT * FROM shared_transaction_rules ORDER BY priority, created_at_epoch_millis, id")
    protected abstract suspend fun rules(): List<SharedRuleEntity>

    @Query("SELECT * FROM shared_cards ORDER BY updated_at_epoch_millis DESC, id DESC")
    protected abstract suspend fun cards(): List<SharedCardEntity>

    @Query("SELECT * FROM shared_recurring_templates ORDER BY uid")
    protected abstract suspend fun recurringTemplates(): List<SharedRecurringTemplateEntity>

    @Query("SELECT * FROM shared_merchant_aliases ORDER BY merchant_key")
    protected abstract suspend fun merchantAliases(): List<SharedMerchantAliasEntity>

    @Query("DELETE FROM shared_merchant_aliases")
    protected abstract suspend fun deleteMerchantAliases()

    @Insert
    protected abstract suspend fun insertMerchantAliases(rows: List<SharedMerchantAliasEntity>)

    @Query("SELECT * FROM shared_merchant_mappings ORDER BY merchant_name")
    protected abstract suspend fun merchantMappings(): List<SharedMerchantMappingEntity>

    @Query("DELETE FROM shared_merchant_mappings")
    protected abstract suspend fun deleteMerchantMappings()

    @Insert
    protected abstract suspend fun insertMerchantMappings(rows: List<SharedMerchantMappingEntity>)

    @Query("SELECT * FROM shared_exchange_rates WHERE is_custom_rate = 1 ORDER BY from_currency, to_currency")
    protected abstract suspend fun manualExchangeRates(): List<SharedExchangeRateEntity>

    @Query("SELECT * FROM shared_exchange_rates")
    protected abstract suspend fun allExchangeRates(): List<SharedExchangeRateEntity>

    @Query("DELETE FROM shared_exchange_rates WHERE is_custom_rate = 1")
    protected abstract suspend fun deleteManualExchangeRates()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun upsertManualExchangeRates(rows: List<SharedExchangeRateEntity>)

    @Query("DELETE FROM shared_subscriptions")
    protected abstract suspend fun deleteSubscriptions()

    @Query("DELETE FROM shared_transaction_rules")
    protected abstract suspend fun deleteRules()

    @Query("DELETE FROM shared_cards")
    protected abstract suspend fun deleteCards()

    @Query("DELETE FROM shared_recurring_templates")
    protected abstract suspend fun deleteRecurringTemplates()

    @Insert
    protected abstract suspend fun insertSubscriptions(rows: List<SharedSubscriptionEntity>)

    @Insert
    protected abstract suspend fun insertRules(rows: List<SharedRuleEntity>)

    @Insert
    protected abstract suspend fun insertCards(rows: List<SharedCardEntity>)

    @Query("SELECT * FROM shared_card_statement_payments ORDER BY transaction_id")
    protected abstract suspend fun allCardStatementPayments(): List<SharedCardStatementPaymentEntity>

    @Query("DELETE FROM shared_card_statement_payments")
    protected abstract suspend fun deleteCardStatementPayments()

    @Insert
    protected abstract suspend fun insertCardStatementPayments(rows: List<SharedCardStatementPaymentEntity>)

    @Insert
    protected abstract suspend fun insertRecurringTemplates(rows: List<SharedRecurringTemplateEntity>)

    @Query("UPDATE shared_account_balances SET balance_minor = :balance, timestamp_epoch_millis = :timestamp WHERE id = :id")
    protected abstract suspend fun setMergedBalance(id: Long, balance: Long, timestamp: Long)

    @Query(
        """
        SELECT s.* FROM shared_transaction_splits s
        INNER JOIN shared_transactions t ON t.id = s.transaction_id
        WHERE t.is_deleted = 0
        ORDER BY s.id
    """
    )
    protected abstract suspend fun liveSplits(): List<SharedTransactionSplitEntity>

    @Query("SELECT * FROM shared_goals ORDER BY created_at_epoch_millis DESC, id DESC")
    protected abstract suspend fun goals(): List<SharedGoalEntity>

    @Query("SELECT * FROM shared_goal_contributions ORDER BY occurred_at_epoch_millis ASC, id ASC")
    protected abstract suspend fun goalContributions(): List<SharedGoalContributionEntity>

    @Query("DELETE FROM shared_goal_contributions")
    protected abstract suspend fun deleteGoalContributions()

    @Query("DELETE FROM shared_goals")
    protected abstract suspend fun deleteGoals()

    @Insert
    protected abstract suspend fun insertGoal(row: SharedGoalEntity): Long

    @Insert
    protected abstract suspend fun insertGoalContributions(rows: List<SharedGoalContributionEntity>)

    @Query("SELECT * FROM shared_loans ORDER BY created_at_epoch_millis DESC, id DESC")
    protected abstract suspend fun loans(): List<SharedLoanEntity>

    @Query("SELECT * FROM shared_loan_payments ORDER BY occurred_at_epoch_millis ASC, id ASC")
    protected abstract suspend fun loanPayments(): List<SharedLoanPaymentEntity>

    @Query("DELETE FROM shared_loan_payments")
    protected abstract suspend fun deleteLoanPayments()

    @Query("DELETE FROM shared_loans")
    protected abstract suspend fun deleteLoans()

    @Insert
    protected abstract suspend fun insertLoan(row: SharedLoanEntity): Long

    @Insert
    protected abstract suspend fun insertLoanPayments(rows: List<SharedLoanPaymentEntity>)

    @Query("DELETE FROM shared_transaction_splits")
    protected abstract suspend fun deleteSplits()

    @Query(
        """
        SELECT x.transaction_id AS transaction_id, t.name AS name FROM shared_transaction_tags x
        INNER JOIN shared_tags t ON t.id = x.tag_id
        ORDER BY t.name_key
    """
    )
    protected abstract suspend fun tagNames(): List<SharedTransactionTagName>

    @Query("DELETE FROM shared_transaction_tags")
    protected abstract suspend fun deleteTagLinks()

    @Query("DELETE FROM shared_tags")
    protected abstract suspend fun deleteTags()

    @Insert
    protected abstract suspend fun insertTag(row: SharedTagEntity): Long

    @Insert
    protected abstract suspend fun insertTagLink(row: SharedTransactionTagEntity)

    @Query("SELECT * FROM shared_transaction_groups ORDER BY created_at_epoch_millis DESC, id DESC")
    protected abstract suspend fun trips(): List<SharedTripEntity>

    @Query("SELECT * FROM shared_bill_shares ORDER BY occurred_at_epoch_millis, uid")
    protected abstract suspend fun allBillShares(): List<SharedBillShareEntity>

    @Insert
    protected abstract suspend fun insertBillShares(rows: List<SharedBillShareEntity>)

    @Query("SELECT * FROM shared_trip_exclusions ORDER BY group_id, transaction_key")
    protected abstract suspend fun tripExclusions(): List<SharedTripExclusionEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertTripExclusions(rows: List<SharedTripExclusionEntity>)

    @Query(
        """
        DELETE FROM shared_trip_exclusions WHERE EXISTS (
            SELECT 1 FROM shared_transaction_group_members m
            INNER JOIN shared_transactions t ON t.id = m.transaction_id
            WHERE m.group_id = shared_trip_exclusions.group_id
              AND (t.id = shared_trip_exclusions.transaction_id OR shared_trip_exclusions.transaction_key = 'hash:' || t.transaction_hash)
        )
        """
    )
    protected abstract suspend fun deleteExclusionsForExplicitMembers()

    @Query(
        """
        SELECT m.transaction_id AS transaction_id, g.uid AS uid FROM shared_transaction_group_members m
        INNER JOIN shared_transaction_groups g ON g.id = m.group_id
    """
    )
    protected abstract suspend fun tripMemberUids(): List<SharedTripMemberUid>

    @Query("DELETE FROM shared_transaction_group_members")
    protected abstract suspend fun deleteTripMembers()

    @Query("DELETE FROM shared_rule_applications")
    protected abstract suspend fun deleteRuleApplications()

    @Query("DELETE FROM shared_transaction_groups")
    protected abstract suspend fun deleteTrips()

    @Insert
    protected abstract suspend fun insertTrip(row: SharedTripEntity): Long

    @Insert
    protected abstract suspend fun insertTripMember(row: SharedTripMemberEntity)

    // Soft-deleted rows with a hash stay: SMS and statement import read them as "the user removed this".
    @Query("DELETE FROM shared_transactions WHERE is_deleted = 0 OR transaction_hash IS NULL")
    protected abstract suspend fun deleteLiveTransactions()

    @Query("DELETE FROM shared_transactions WHERE is_deleted = 1 AND transaction_hash IN (:hashes)")
    protected abstract suspend fun deleteDeletedWithHash(hashes: List<String>)

    @Query("DELETE FROM shared_budget_categories")
    protected abstract suspend fun deleteBudgetCategories()

    @Query("DELETE FROM shared_budgets")
    protected abstract suspend fun deleteBudgets()

    @Query("DELETE FROM shared_account_balances")
    protected abstract suspend fun deleteBalances()

    @Query("DELETE FROM shared_categories")
    protected abstract suspend fun deleteCategories()

    // Plain inserts (ABORT): a duplicate name, hash or limit fails the restore instead of overwriting.
    @Insert
    protected abstract suspend fun insertCategories(rows: List<SharedCategoryEntity>)

    @Insert
    protected abstract suspend fun insertBalances(rows: List<SharedAccountBalanceEntity>)

    @Insert
    protected abstract suspend fun insertBudget(row: SharedBudgetEntity): Long

    @Insert
    protected abstract suspend fun insertBudgetCategories(rows: List<SharedBudgetCategoryEntity>)

    @Insert
    protected abstract suspend fun insertTransactions(rows: List<SharedTransactionEntity>): List<Long>

    @Insert
    protected abstract suspend fun insertSplits(rows: List<SharedTransactionSplitEntity>)
}
