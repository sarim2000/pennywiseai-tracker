package com.pennywiseai.tracker.aiaccess

import com.pennywiseai.tracker.billing.EntitlementGate
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.BudgetRepository
import com.pennywiseai.tracker.data.repository.GoalRepository
import com.pennywiseai.tracker.data.repository.LoanRepository
import com.pennywiseai.tracker.data.repository.ProfileRepository
import com.pennywiseai.tracker.data.repository.RecurringTransactionRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionLinkRepository
import com.pennywiseai.tracker.data.repository.TransactionLocationRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/** Runs a tool call that arrived from the relay and returns an MCP tool result. Read-only. */
@Singleton
class AiTools @Inject constructor(
    private val transactions: TransactionRepository,
    private val balances: AccountBalanceRepository,
    private val subscriptions: SubscriptionRepository,
    private val entitlementGate: EntitlementGate,
    private val links: TransactionLinkRepository,
    private val locations: TransactionLocationRepository,
    private val tags: TagRepository,
    private val trackingOnlyAccountsStore: TrackingOnlyAccountsStore,
    private val ignoredAccountsStore: IgnoredAccountsStore,
    private val budgetRepository: BudgetRepository,
    private val goalRepository: GoalRepository,
    private val loanRepository: LoanRepository,
    private val transactionGroups: TransactionGroupRepository,
    private val profiles: ProfileRepository,
    private val recurringTransactions: RecurringTransactionRepository,
    private val demoModeManager: DemoModeManager,
) {
    suspend fun call(name: String, args: JsonObject): JsonObject {
        if (!entitlementGate.isProEntitled.value) {
            return error("AI access is part of PennyWise Pro, which isn't active on this phone. Renew Pro in PennyWise to continue.")
        }
        return try {
            val body = when (name) {
                "search_transactions" -> {
                    val all = inRange(args) ?: return error("Give from and to as YYYY-MM-DD.")
                    val tagMap = tags.observeTransactionTagNames().first()
                    val locMap = locations.getAllLocationsMap()
                    val linkMap = links.observeLinkedSummaryMap().first()
                    val splitsMap = transactions.observeAllSplits().first().groupBy { it.transactionId }
                    val groupMap = transactionGroups.getAllGroups().first().associate { it.id to it.name }
                    val (profileMap, accountProfileMap) = loadProfileContext()
                    val trackingOnly = trackingOnlyAccountsStore.keys()
                    val ignored = ignoredAccountsStore.keys()

                    AiToolLogic.searchTransactions(
                        all = all,
                        query = args.string("query"),
                        category = args.string("category"),
                        type = args.string("type"),
                        limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 50,
                        account = args.string("account"),
                        offset = args["offset"]?.jsonPrimitive?.intOrNull ?: 0,
                        sort = args.string("sort"),
                        tag = args.string("tag"),
                        group = args.string("group"),
                        profile = args.string("profile"),
                        latitude = args["latitude"]?.jsonPrimitive?.doubleOrNull,
                        longitude = args["longitude"]?.jsonPrimitive?.doubleOrNull,
                        radiusMeters = args["radius_meters"]?.jsonPrimitive?.doubleOrNull,
                        includeExcluded = args["include_excluded"]?.jsonPrimitive?.booleanOrNull ?: false,
                        tagMap = tagMap,
                        locationMap = locMap,
                        linkedSummaryMap = linkMap,
                        splitsMap = splitsMap,
                        groupMap = groupMap,
                        profileMap = profileMap,
                        accountProfileMap = accountProfileMap,
                        trackingOnlyKeys = trackingOnly,
                        ignoredKeys = ignored
                    )
                }
                "spending_summary" -> {
                    val all = inRange(args) ?: return error("Give from and to as YYYY-MM-DD.")
                    val linkMap = links.observeLinkedSummaryMap().first()
                    val tagMap = tags.observeTransactionTagNames().first()
                    val splitsMap = transactions.observeAllSplits().first().groupBy { it.transactionId }
                    val groupMap = transactionGroups.getAllGroups().first().associate { it.id to it.name }
                    val (profileMap, accountProfileMap) = loadProfileContext()
                    val trackingOnly = trackingOnlyAccountsStore.keys()
                    val ignored = ignoredAccountsStore.keys()

                    AiToolLogic.spendingSummary(
                        all = all,
                        groupBy = args.string("group_by") ?: "category",
                        type = args.string("type") ?: "EXPENSE",
                        account = args.string("account"),
                        category = args.string("category"),
                        tag = args.string("tag"),
                        group = args.string("group"),
                        profile = args.string("profile"),
                        linkedSummaryMap = linkMap,
                        tagMap = tagMap,
                        splitsMap = splitsMap,
                        groupMap = groupMap,
                        profileMap = profileMap,
                        accountProfileMap = accountProfileMap,
                        trackingOnlyKeys = trackingOnly,
                        ignoredKeys = ignored
                    )
                }
                "list_accounts" -> {
                    val trackingOnly = trackingOnlyAccountsStore.keys()
                    val ignored = ignoredAccountsStore.keys()
                    val profileMap = profiles.getAllProfiles().associate { it.id to it.name }
                    AiToolLogic.accounts(
                        balances = balances.getAllLatestBalances().first(),
                        trackingOnlyKeys = trackingOnly,
                        ignoredKeys = ignored,
                        includeTrackingOnly = args["include_tracking_only"]?.jsonPrimitive?.booleanOrNull ?: false,
                        profileMap = profileMap
                    )
                }
                "list_subscriptions" -> {
                    val activeSubs = subscriptions.getActiveSubscriptions().first()
                    val activeRecurring = recurringTransactions.getActive().first()
                    AiToolLogic.subscriptions(activeSubs, activeRecurring)
                }
                "get_financial_plan" -> {
                    val activeBudgets = budgetRepository.getCurrentBudgets().first()
                    val budgetItems = activeBudgets.map { b ->
                        val spending = budgetRepository.getBudgetSpending(b).first()
                        val cats = if (b.includeAllCategories) emptyList() else budgetRepository.getCategoriesForBudget(b.id).first().map { it.categoryName }
                        BudgetPlanItem(
                            name = b.name,
                            period = b.periodType.name,
                            startDate = b.startDate.toString(),
                            endDate = b.endDate.toString(),
                            limit = b.limitAmount,
                            spent = spending.totalSpent,
                            remaining = spending.remaining,
                            percentage = spending.percentageUsed,
                            currency = b.currency,
                            categories = cats
                        )
                    }
                    val activeGoals = goalRepository.observeActiveGoals().first()
                    val goalItems = activeGoals.map { g ->
                        val pct = if (g.goal.targetAmount > BigDecimal.ZERO) {
                            (g.saved.toFloat() / g.goal.targetAmount.toFloat() * 100f).coerceIn(0f, 100f)
                        } else 0f
                        GoalPlanItem(
                            name = g.goal.name,
                            target = g.goal.targetAmount,
                            saved = g.saved,
                            remaining = g.left,
                            percentage = pct,
                            currency = g.goal.currency,
                            dueDate = g.goal.dueDate.toString(),
                            status = g.status.name
                        )
                    }
                    val activeLoans = loanRepository.getActiveLoans().first()
                    val loanItems = activeLoans.map { l ->
                        LoanPlanItem(
                            counterparty = l.personName,
                            direction = l.direction.name,
                            principal = l.originalAmount,
                            remaining = l.remainingAmount,
                            currency = l.currency,
                            status = l.status.name
                        )
                    }
                    AiToolLogic.financialPlan(budgetItems, goalItems, loanItems)
                }
                else -> return error("PennyWise doesn't know the tool $name.")
            }
            text(body.toString(), isError = false)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            error("PennyWise couldn't read that just now. Try again.")
        }
    }

    private suspend fun loadProfileContext(): Pair<Map<Long, String>, Map<String, Long>> {
        val profileMap = profiles.getAllProfiles().associate { it.id to it.name }
        val accountProfileMap = balances.getAllLatestBalances().first().mapNotNull { b ->
            val last4 = b.accountLast4.takeUnless { it == AccountBalanceEntity.WALLET_ACCOUNT_MARKER }
            AiToolLogic.accountKey(b.bankName, last4)?.let { key -> key to b.profileId }
        }.toMap()
        return profileMap to accountProfileMap
    }

    private suspend fun inRange(args: JsonObject): List<com.pennywiseai.tracker.data.database.entity.TransactionEntity>? {
        val from = args.date("from") ?: return null
        val to = args.date("to") ?: return null
        return if (to.isBefore(from)) null else transactions.getTransactionsBetweenDates(from, to).first()
    }

    private fun JsonObject.date(key: String): LocalDate? =
        string(key)?.let { try { LocalDate.parse(it) } catch (_: DateTimeParseException) { null } }

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun error(message: String) = text(message, isError = true)

    private fun text(s: String, isError: Boolean) = buildJsonObject {
        putJsonArray("content") { add(buildJsonObject { put("type", "text"); put("text", s) }) }
        put("isError", isError)
    }
}
