package com.pennywiseai.tracker.aiaccess

import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.entity.parentNameOf
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.demo.DemoModeManager
import com.pennywiseai.tracker.data.mapper.BuiltinCategoryNames
import com.pennywiseai.tracker.data.preferences.IgnoredAccountsStore
import com.pennywiseai.tracker.data.preferences.TrackingOnlyAccountsStore
import com.pennywiseai.tracker.data.repository.AccountBalanceRepository
import com.pennywiseai.tracker.data.repository.BudgetRepository
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.GoalRepository
import com.pennywiseai.tracker.data.repository.LoanRepository
import com.pennywiseai.tracker.data.repository.MerchantAliasRepository
import com.pennywiseai.tracker.data.repository.MerchantMappingRepository
import com.pennywiseai.tracker.data.repository.ProfileRepository
import com.pennywiseai.tracker.data.repository.RecurringTransactionRepository
import com.pennywiseai.tracker.data.repository.SubscriptionRepository
import com.pennywiseai.tracker.data.repository.TagRepository
import com.pennywiseai.tracker.data.repository.TransactionGroupRepository
import com.pennywiseai.tracker.data.repository.TransactionLinkRepository
import com.pennywiseai.tracker.data.repository.TransactionLocationRepository
import com.pennywiseai.tracker.data.repository.TransactionRepository
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.domain.repository.RuleRepository
import com.pennywiseai.tracker.domain.usecase.ApplyRulesToPastTransactionsUseCase
import com.pennywiseai.tracker.domain.usecase.LearnCategoryUseCase
import com.pennywiseai.tracker.domain.usecase.awaitsCategoryForRules
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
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

/** A refusal to report as a tool error (`isError: true`), not as data. */
internal class Refused(message: String) : Exception(message)

/**
 * Runs MCP tool calls from the relay or approved on-device proposals.
 * Direct calls enforce [AiWriteAccess.allowed]; approved proposals run through [executeApprovedWrite].
 * All writes refuse while Demo Mode is active and respect Freeze Periods and mandatory NEEDS/WANTS tags.
 */
@Singleton
class AiTools @Inject constructor(
    private val transactions: TransactionRepository,
    private val balances: AccountBalanceRepository,
    private val subscriptions: SubscriptionRepository,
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
    private val categories: CategoryRepository,
    private val mappings: MerchantMappingRepository,
    private val aliases: MerchantAliasRepository,
    private val rules: RuleRepository,
    private val applyRulesToPast: ApplyRulesToPastTransactionsUseCase,
    private val database: PennyWiseDatabase,
    private val writeAccess: AiWriteAccess,
    private val budgetsGoals: AiBudgetsGoals,
    private val demoModeManager: DemoModeManager,
) {
    private val ruleLock = Mutex()

    suspend fun call(name: String, args: JsonObject): JsonObject {
        if (name in WRITE_TOOLS && !writeAccess.allowed.value) {
            return error(WRITES_OFF)
        }
        return dispatch(name, args, bypassWriteMode = false)
    }

    /** Executes a staged proposal explicitly approved by the user in-app. */
    suspend fun executeApprovedWrite(name: String, args: JsonObject): JsonObject {
        if (name !in WRITE_TOOLS) return error("Tool \"$name\" is not an approved write operation.")
        if (writeAccess.mode.value == AiWriteMode.READ_ONLY) {
            return error("AI access is set to Read-only.")
        }
        return dispatch(name, args, bypassWriteMode = true)
    }

    private suspend fun dispatch(name: String, args: JsonObject, bypassWriteMode: Boolean): JsonObject {
        if (name in WRITE_TOOLS && demoModeManager.isDemoActive) {
            return error(DEMO_MODE_WRITE_REFUSED)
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
                        tag = null,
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
                        ignoredKeys = ignored,
                        aliases = aliases.getAllAliasesAsMap(),
                        tagsFilter = args.strings("tag"),
                        excludeCategories = args.strings("exclude_categories"),
                        excludeTags = args.strings("exclude_tags"),
                        subCategories = subCategoriesByParent(),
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
                        tag = null,
                        group = args.string("group"),
                        profile = args.string("profile"),
                        linkedSummaryMap = linkMap,
                        tagMap = tagMap,
                        splitsMap = splitsMap,
                        groupMap = groupMap,
                        profileMap = profileMap,
                        accountProfileMap = accountProfileMap,
                        trackingOnlyKeys = trackingOnly,
                        ignoredKeys = ignored,
                        limit = args["limit"]?.jsonPrimitive?.intOrNull,
                        aliases = aliases.getAllAliasesAsMap(),
                        tagsFilter = args.strings("tag"),
                        excludeCategories = args.strings("exclude_categories"),
                        excludeTags = args.strings("exclude_tags"),
                        subCategories = subCategoriesByParent(),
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
                "get_financial_plan" -> buildFinancialPlan()
                "list_categories" -> AiToolLogic.categories(categories.getVisibleCategories().first())
                "list_rules" -> return text(AiToolLogic.listRules(rules.getAllRules().first()), isError = false)
                "list_budgets" -> budgetsGoals.listBudgets()
                "list_goals" -> budgetsGoals.listGoals()
                "create_budget" -> lockedWrite(bypassWriteMode) { budgetsGoals.createBudget(args) }
                "update_budget" -> lockedWrite(bypassWriteMode) { budgetsGoals.updateBudget(args) }
                "delete_budget" -> lockedWrite(bypassWriteMode) { budgetsGoals.deleteBudget(args) }
                "create_goal" -> lockedWrite(bypassWriteMode) { budgetsGoals.createGoal(args) }
                "update_goal" -> lockedWrite(bypassWriteMode) { budgetsGoals.updateGoal(args) }
                "delete_goal" -> lockedWrite(bypassWriteMode) { budgetsGoals.deleteGoal(args) }
                "categorize_merchants" -> categorizeMerchants(
                    args["mappings"] as? JsonArray ?: return error("Give mappings as a list of {merchant, category}."),
                    bypassWriteMode
                )
                "set_merchant_aliases" -> setAliases(
                    args["aliases"] as? JsonArray ?: return error("Give aliases as a list of {merchant, alias}."),
                    bypassWriteMode
                )
                "update_transactions" -> updateTransactions(
                    args["updates"] as? JsonArray ?: return error("Give updates as a list of {id, category?, tags?, excluded_from_analytics?}."),
                    bypassWriteMode
                )
                "create_category" -> createCategory(
                    name = args.string("name")?.trim() ?: return error("Give the category a name."),
                    isIncome = args["is_income"]?.jsonPrimitive?.booleanOrNull ?: false,
                    bypassWriteMode = bypassWriteMode
                )
                "create_rule" -> createRule(args, bypassWriteMode)
                "update_rule" -> updateRule(args, bypassWriteMode)
                "preview_rule" -> previewRule(args)
                "delete_rule" -> deleteRule(
                    args.string("id") ?: return error("Give the id of the rule, from list_rules."),
                    bypassWriteMode
                )
                else -> return error("${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} doesn't know the tool $name.")
            }
            text(body.toString(), isError = false)
        } catch (e: Refused) {
            error(e.message!!)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            error(if (name in WRITE_TOOLS) "${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} couldn't save that just now. Try again." else "${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} couldn't read that just now. Try again.")
        }
    }

    private suspend fun buildFinancialPlan(): JsonObject {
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
        return AiToolLogic.financialPlan(budgetItems, goalItems, loanItems)
    }

    private fun findCategory(name: String?, all: List<CategoryEntity>): CategoryEntity? =
        name?.trim()?.let { n -> all.firstOrNull { it.name.equals(n, ignoreCase = true) } }

    private suspend fun categorizeMerchants(items: JsonArray, bypassWriteMode: Boolean): JsonObject {
        if (items.size > MAX_BATCH) throw Refused("Send at most $MAX_BATCH at a time.")
        val others = BuiltinCategoryNames.current("Others")
        val all = categories.getAllCategories().first()
        return lockedWrite(bypassWriteMode) {
            val results = items.map { item ->
                val o = item as? JsonObject ?: JsonObject(emptyMap())
                val merchant = o.string("merchant")?.trim()
                val category = findCategory(o.string("category"), all)
                val fromName = o.string("from_category")
                val from = if (fromName == null) others else findCategory(fromName, all)?.name
                val problem = when {
                    merchant == null -> "merchant is missing"
                    LearnCategoryUseCase.isPlaceholderMerchant(merchant) -> "\"$merchant\" names a payment channel, not a payee, so it can't be remembered"
                    category == null -> "No category named \"${o.string("category")}\". Use list_categories, or create_category first."
                    from == null -> "No category named \"$fromName\" to move past transactions out of. Nothing was changed for this merchant."
                    else -> null
                }
                if (problem != null || merchant == null || category == null || from == null) {
                    return@map buildJsonObject { put("merchant", merchant); put("error", problem) }
                }
                val kinds = if (category.isIncome) listOf(TransactionType.INCOME) else listOf(TransactionType.EXPENSE, TransactionType.CREDIT)
                val moved = database.withTransaction {
                    mappings.setMapping(merchant, category.name)
                    // DAO query already excludes is_frozen = 1 and active freeze_periods.
                    val movableIds = transactions.getMovableMerchantRowIds(merchant, from, kinds)
                    val count = transactions.moveCategory(movableIds, from, category.name)
                    if (!category.isIncome && !category.isInvestment && movableIds.isNotEmpty()) {
                        transactions.syncMandatoryCategoryTag(movableIds, category.name)
                    }
                    count
                }
                buildJsonObject {
                    put("merchant", merchant)
                    put("category", category.name)
                    put("past_transactions_moved", moved)
                }
            }
            buildJsonObject { put("results", JsonArray(results)) }
        }
    }

    private suspend fun updateTransactions(items: JsonArray, bypassWriteMode: Boolean): JsonObject {
        if (items.size > MAX_BATCH) throw Refused("Send at most $MAX_BATCH updates at a time. Nothing was changed.")
        return lockedWrite(bypassWriteMode) {
            val seen = mutableSetOf<Long>()
            val existingTags = tags.observeAllTagNames().first().map { tagKey(it) }.toSet()
            val newTags = mutableSetOf<String>()
            val results = try {
                database.withTransaction {
                    items.map { item ->
                        val o = item as? JsonObject
                        val idValue = o?.get("id") as? JsonPrimitive
                        val rawId = idValue?.takeIf { it.isString }?.content?.trim()
                        val id = rawId?.takeIf { r -> r.isNotEmpty() && r.all { it in '0'..'9' } }?.toLongOrNull()?.takeIf { it.toString() == rawId }
                        val outcome = try {
                            when {
                                !bypassWriteMode && !writeAccess.allowed.value ->
                                    "refused" to "Changes from AI apps were turned off while this ran. Nothing more was changed."
                                o == null -> "refused" to "each update must be an object"
                                idValue != null && !idValue.isString -> "refused" to "id must be a string, the one from search_transactions"
                                rawId.isNullOrEmpty() -> "refused" to "id is missing; use the id from search_transactions"
                                id == null -> "refused" to "not found"
                                !seen.add(id) -> "refused" to "duplicate id in this call"
                                else -> updateOne(id, o, existingTags, newTags)
                            }
                        } catch (e: Refused) {
                            "refused" to e.message!!
                        }
                        buildJsonObject {
                            if (rawId != null && rawId.length <= 20) put("id", rawId)
                            put("result", outcome.first)
                            outcome.second?.let { put("reason", it) }
                        }
                    }
                }
            } catch (e: Refused) {
                throw e
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                throw Refused("A database error interrupted the update, so nothing was changed.")
            }
            buildJsonObject { put("results", JsonArray(results)) }
        }
    }

    private suspend fun updateOne(
        id: Long,
        o: JsonObject,
        existingTags: Set<String>,
        newTags: MutableSet<String>
    ): Pair<String, String?> {
        o.keys.firstOrNull { it !in UPDATE_KEYS }?.let {
            throw Refused("\"$it\" cannot be edited; only ${UPDATE_KEYS.joinToString(", ")}")
        }
        if (o.keys.none { it != "id" }) throw Refused("send at least one of category, tags or excluded_from_analytics")

        val categoryName = if ("category" in o) {
            o.string("category")?.trim() ?: throw Refused("category must be a category name from list_categories")
        } else null

        val wantedTags = if ("tags" in o) {
            val raw = o["tags"] as? JsonArray ?: throw Refused("tags must be a list of tag names")
            if (raw.size > MAX_TAGS) throw Refused("at most $MAX_TAGS tags per transaction")
            raw.map {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.takeIf(::isName)
                    ?: throw Refused("each tag must be a non-empty name")
            }.also { list ->
                if (list.any { it.length > MAX_TAG_LENGTH }) throw Refused("a tag name can be at most $MAX_TAG_LENGTH characters")
            }
        } else null

        val excluded = if ("excluded_from_analytics" in o) {
            (o["excluded_from_analytics"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                ?: throw Refused("excluded_from_analytics must be true or false")
        } else null

        val txn = transactions.getTransactionById(id)?.takeIf { !it.isDeleted && it.duplicateOfId == null }
            ?: throw Refused("not found")
        if (transactions.isTransactionFrozen(txn, bypassDemo = true)) {
            throw Refused("this transaction is in a frozen period and cannot be changed")
        }

        val category = categoryName?.let {
            findCategory(it, categories.getAllCategories().first()) ?: throw Refused(NO_CATEGORY.format(it))
        }
        val categoryChanges = category != null && !txn.category.equals(category.name, ignoreCase = true)
        if (categoryChanges) {
            if (category!!.isHidden) throw Refused(NO_CATEGORY.format(category.name))
            if (category.isIncome != (txn.transactionType == TransactionType.INCOME)) {
                throw Refused("\"${category.name}\" is an ${if (category.isIncome) "income" else "expense"} category and doesn't fit this ${txn.transactionType.name} transaction")
            }
            if (transactions.hasSplits(txn.id)) throw Refused("this transaction is split across categories; change it in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME}")
        }

        val wantedKeys = wantedTags?.distinctBy { it.lowercase() }?.map { tagKey(it) }?.toSet()
        val tagsChange = wantedKeys != null && wantedKeys != tags.getTagNamesForTransaction(txn.id).map { tagKey(it) }.toSet()
        val excludedChanges = excluded != null && excluded != txn.excludedFromAnalytics
        if (!categoryChanges && !tagsChange && !excludedChanges) return "unchanged" to null

        if (tagsChange) {
            val fresh = wantedKeys!!.filter { it !in existingTags && it !in newTags }
            if (newTags.size + fresh.size > MAX_NEW_TAGS) throw Refused("this call would create more than $MAX_NEW_TAGS new tags")
            newTags += fresh
        }

        if (categoryChanges) transactions.updateCategory(txn.id, category!!.name)
        if (tagsChange) {
            tags.setTagsForTransaction(txn.id, wantedTags!!)
            if (txn.transactionType in listOf(TransactionType.EXPENSE, TransactionType.CREDIT) &&
                wantedTags.none { it.equals("NEEDS", ignoreCase = true) || it.equals("WANTS", ignoreCase = true) }
            ) {
                transactions.syncMandatoryCategoryTag(listOf(txn.id), category?.name ?: txn.category)
            }
        }
        if (excludedChanges) transactions.setExcludedFromAnalytics(txn.id, excluded!!)
        return "updated" to null
    }

    private suspend fun setAliases(items: JsonArray, bypassWriteMode: Boolean): JsonObject {
        if (items.size > MAX_BATCH) throw Refused("Send at most $MAX_BATCH at a time.")
        return lockedWrite(bypassWriteMode) {
            val results = items.map { item ->
                val o = item as? JsonObject ?: JsonObject(emptyMap())
                val merchant = o.string("merchant")?.trim()
                val alias = (o["alias"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                when {
                    merchant == null -> buildJsonObject { put("error", "merchant is missing") }
                    alias == null -> buildJsonObject { put("merchant", merchant); put("error", "alias must be a string; use \"\" to remove it") }
                    alias.isEmpty() -> {
                        aliases.removeAlias(merchant)
                        buildJsonObject { put("merchant", merchant); put("alias", null as String?) }
                    }
                    else -> {
                        aliases.setAlias(merchant, alias)
                        buildJsonObject { put("merchant", merchant); put("alias", alias) }
                    }
                }
            }
            buildJsonObject { put("results", JsonArray(results)) }
        }
    }

    private suspend fun createCategory(name: String, isIncome: Boolean, bypassWriteMode: Boolean): JsonObject {
        if (name.isEmpty()) throw Refused("Give the category a name.")
        return lockedWrite(bypassWriteMode) {
            findCategory(name, categories.getAllCategories().first())?.let {
                throw Refused("A category named \"${it.name}\" already exists.")
            }
            categories.createCategory(name, DEFAULT_CATEGORY_COLOR, isIncome)
            buildJsonObject { put("created", name); put("kind", if (isIncome) "income" else "expense") }
        }
    }

    private suspend fun createRule(args: JsonObject, bypassWriteMode: Boolean): JsonObject {
        refuseDryRun(args)
        val rule = try {
            AiToolLogic.ruleFrom(args)
        } catch (e: IllegalArgumentException) {
            throw Refused(e.message ?: "That rule isn't valid.")
        }
        val mode = applyMode(args, "none")
        if (mode != "none") AiToolLogic.pastApplyRefusal(rule)?.let { throw Refused(it) }
        return lockedWrite(bypassWriteMode) {
            checkNewName(rule)
            rules.insertRule(rule)
            buildJsonObject {
                put("created", rule.name)
                putPastResult(rule, mode)
            }
        }
    }

    private suspend fun updateRule(args: JsonObject, bypassWriteMode: Boolean): JsonObject {
        refuseDryRun(args)
        val id = args.string("id") ?: throw Refused("Give the id of the rule, from list_rules.")
        val mode = applyMode(args, "none")
        return lockedWrite(bypassWriteMode) {
            val updated = updatedRule(id, args)
            if (mode != "none") AiToolLogic.pastApplyRefusal(updated)?.let { throw Refused(it) }
            rules.updateRule(updated)
            buildJsonObject {
                put("updated", updated.name)
                putPastResult(updated, mode)
            }
        }
    }

    private suspend fun updatedRule(id: String, args: JsonObject): TransactionRule {
        val existing = rules.getRuleById(id) ?: throw Refused("No rule with id \"$id\". Use list_rules for the current ids.")
        if (existing.isSystemTemplate) throw Refused("\"${existing.name}\" is a built-in rule, which can't be changed from here. It can be switched off or edited in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} → Rules.")
        if (existing.actions.any { it.actionType == ActionType.BLOCK }) throw Refused("\"${existing.name}\" blocks transactions, so it can only be changed in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} → Rules.")
        val updated = try {
            AiToolLogic.ruleUpdated(existing, args)
        } catch (e: IllegalArgumentException) {
            if ("conditions" !in args && "actions" !in args) throw Refused("This rule uses a condition that can't be written from here. Edit it in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} → Rules.")
            throw Refused(e.message ?: "That rule isn't valid.")
        }
        if (rules.getAllRules().first().any { it.id != id && it.name.equals(updated.name, ignoreCase = true) }) throw Refused("A rule named \"${updated.name}\" already exists.")
        return updated
    }

    private suspend fun checkNewName(rule: TransactionRule) {
        if (rules.getAllRules().first().any { it.name.equals(rule.name, ignoreCase = true) }) throw Refused("A rule named \"${rule.name}\" already exists.")
    }

    private suspend fun previewRule(args: JsonObject): JsonObject {
        val mode = applyMode(args, "uncategorized")
        if (mode == "none") throw Refused("Give apply_to_past as uncategorized or all; with none there is nothing to preview.")
        val id = args.string("id")
        return ruleLock.withLock { previewLocked(id, args, mode) }
    }

    private suspend fun previewLocked(id: String?, args: JsonObject, mode: String): JsonObject {
        val rule = if (id != null) updatedRule(id, args) else {
            val new = try {
                AiToolLogic.ruleFrom(args)
            } catch (e: IllegalArgumentException) {
                throw Refused(e.message ?: "That rule isn't valid.")
            }
            checkNewName(new)
            new
        }
        AiToolLogic.pastApplyRefusal(rule)?.let { throw Refused(it) }
        val preview = applyRulesToPast.previewRuleApplication(rule, maxSamples = if (mode == "all") 0 else Int.MAX_VALUE)
        val count = if (mode == "all") preview.totalWouldUpdate else preview.samples.count { !it.isBlock && it.original.awaitsCategoryForRules() }
        return buildJsonObject {
            put("rule", rule.name)
            put("past_transactions_would_update", count)
            put("apply_to_past", mode)
        }
    }

    private fun refuseDryRun(args: JsonObject) {
        if ("dry_run" in args) throw Refused("dry_run isn't supported. Use preview_rule to count what a rule would change. Nothing was changed.")
    }

    private suspend fun deleteRule(id: String, bypassWriteMode: Boolean): JsonObject = lockedWrite(bypassWriteMode) {
        val rule = rules.getRuleById(id) ?: throw Refused("No rule with id \"$id\". It may already be deleted; use list_rules for the current ids.")
        if (rule.isSystemTemplate) throw Refused("\"${rule.name}\" is a built-in rule, which can't be deleted. It can be switched off in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} → Rules.")
        if (rule.actions.any { it.actionType == ActionType.BLOCK }) throw Refused("\"${rule.name}\" blocks transactions, so it can only be deleted in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} → Rules.")
        rules.deleteRule(id)
        buildJsonObject { put("deleted", rule.name) }
    }

    private suspend fun <T> lockedWrite(bypassWriteMode: Boolean, block: suspend () -> T): T = ruleLock.withLock {
        if (demoModeManager.isDemoActive) throw Refused(DEMO_MODE_WRITE_REFUSED)
        if (!bypassWriteMode && !writeAccess.allowed.value) throw Refused(WRITES_OFF)
        block()
    }

    private fun applyMode(args: JsonObject, default: String) = try {
        AiToolLogic.applyToPast(args, default)
    } catch (e: IllegalArgumentException) {
        throw Refused(e.message!!)
    }

    private suspend fun JsonObjectBuilder.putPastResult(rule: TransactionRule, mode: String) {
        if (mode == "none") return
        val r = try {
            if (mode == "all") applyRulesToPast.applyRuleToAllTransactions(rule) else applyRulesToPast.applyRuleToUncategorizedTransactions(rule)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            put("past_error", "The rule was saved, but applying it to past transactions failed. Use preview_rule to see what is left.")
            return
        }
        put("past_transactions_updated", r.totalUpdated)
        if (r.errors.isNotEmpty()) putJsonArray("past_errors") { r.errors.take(20).forEach { add(it) } }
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

    private suspend fun subCategoriesByParent(): Map<String, List<String>> =
        categories.getAllCategories().first().parentNameOf().entries.groupBy({ it.value }, { it.key })

    private fun JsonObject.date(key: String): LocalDate? =
        string(key)?.let { try { LocalDate.parse(it) } catch (_: DateTimeParseException) { null } }

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.strings(key: String): List<String> =
        ((this[key] as? JsonArray) ?: listOfNotNull(this[key]))
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(::isName) }

    private fun tagKey(s: String) = String(CharArray(s.length) { i -> s[i].let { if (it in 'A'..'Z') it + 32 else it } })

    private fun isName(s: String) = s.any { !it.isWhitespace() && !it.isISOControl() && it != '\uFEFF' && it != '\u180E' }

    private fun error(message: String) = text(message, isError = true)

    private companion object {
        val WRITE_TOOLS = setOf(
            "categorize_merchants",
            "set_merchant_aliases",
            "create_category",
            "create_rule",
            "update_rule",
            "delete_rule",
            "update_transactions",
            "create_budget",
            "update_budget",
            "delete_budget",
            "create_goal",
            "update_goal",
            "delete_goal",
        )
        val UPDATE_KEYS = setOf("id", "category", "tags", "excluded_from_analytics")
        const val MAX_BATCH = 100
        const val MAX_NEW_TAGS = 20
        const val NO_CATEGORY = "No category named \"%s\". Use list_categories, or create_category first."
        const val MAX_TAGS = 10
        const val MAX_TAG_LENGTH = 40
        const val WRITES_OFF =
            "Direct write tools are off. Either send a reviewed change proposal, or switch AI Write Mode to Direct Auto-Apply in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} → Settings → Connect Claude / ChatGPT."
        const val DEMO_MODE_WRITE_REFUSED =
            "Demo mode is active on this phone. Turn off Demo Mode in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} before letting AI apps modify your data."
        const val DEFAULT_CATEGORY_COLOR = "#4CAF50"
    }

    private fun text(s: String, isError: Boolean) = buildJsonObject {
        putJsonArray("content") { add(buildJsonObject { put("type", "text"); put("text", s) }) }
        put("isError", isError)
    }
}
