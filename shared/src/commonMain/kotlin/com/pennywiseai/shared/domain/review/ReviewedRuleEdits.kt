package com.pennywiseai.shared.domain.review

import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.pennywiseai.shared.SharedRuleItem
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.SharedProfileSelection
import com.pennywiseai.shared.data.local.SharedDatabase
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleApplicationEntity
import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import com.pennywiseai.shared.data.local.entity.SharedTransactionWithSplits
import com.pennywiseai.shared.data.repository.mapper.toDomain
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.rules.SharedRuleEvaluator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@Serializable
data class SharedReviewedRuleCondition(
    val field: String,
    @SerialName("operator") val operatorName: String,
    val value: String,
    val logicalOperator: String = "AND"
)

@Serializable
data class SharedReviewedRuleAction(val field: String, val actionType: String, val value: String)

data class SharedReviewedRuleState(
    val id: String?,
    val name: String,
    val description: String?,
    val priority: Int,
    val isEnabled: Boolean,
    val conditions: List<SharedReviewedRuleCondition>,
    val actions: List<SharedReviewedRuleAction>
)

data class SharedReviewedRuleHistoricalChange(
    val transactionId: Long,
    val merchantName: String,
    val amountMinor: Long,
    val currency: String,
    val occurredAtEpochMillis: Long,
    val beforeCategory: String,
    val afterCategory: String
)

class SharedReviewedRuleDraft internal constructor(
    val operation: String,
    val before: SharedReviewedRuleState?,
    val after: SharedReviewedRuleState?,
    val applyToPast: String,
    internal val original: SharedRuleEntity?,
    internal val proposed: SharedRuleEntity?,
    internal val expectedRules: List<SharedRuleEntity>,
    internal val category: SharedCategoryEntity?,
    internal val entries: List<HistoricalRuleEntry>,
    internal val deletedHistory: List<SharedRuleApplicationEntity>,
    internal val scope: SharedLedgerScope,
    internal val selection: SharedProfileSelection
) {
    val historicalChanges: List<SharedReviewedRuleHistoricalChange> = entries.map { it.change }
    val deletedHistoryCount: Int = deletedHistory.size
    private val attempted = MutableStateFlow(false)
    internal fun beginApproval(): Boolean = attempted.compareAndSet(false, true)
}

internal data class HistoricalRuleEntry(val row: SharedTransactionWithSplits, val change: SharedReviewedRuleHistoricalChange)

/** Stages rule and category changes locally. Approval rechecks both under Room's writer lock. */
class SharedReviewedRuleEdits internal constructor(
    private val scope: SharedLedgerScope,
    private val now: () -> Long = ::currentTimeMillis
) {
    @Throws(Exception::class)
    suspend fun prepare(operation: String, argumentsJson: String): SharedReviewedRuleDraft =
        withContext(Dispatchers.Default) {
            val input = parseReviewedRuleEdit(operation, argumentsJson)
            val selection = SharedDataGraph.currentSelection()
            check(isCurrent(selection)) { "The rule's ledger is no longer active." }
            val database = scope.graph().database
            val draft = database.withReadTransaction {
                val dao = database.ruleDao()
                val rules = dao.listForReview()
                val original = input.id?.let { id ->
                    requireNotNull(rules.firstOrNull { it.id == id }) { "That rule was not found." }
                }
                val before = original?.asReviewedRuleState()
                val deletedHistory = if (operation == DELETE_RULE) dao.applicationsForReview(checkNotNull(original).id) else emptyList()
                val proposed = input.propose(original, before, now())
                val category = proposed?.resolveCategory(input, database)
                val adjusted = if (category != null && input.actions != null) {
                    checkNotNull(proposed).withCategory(category.name, checkNotNull(input.actions), original, before)
                } else {
                    proposed
                }
                if (adjusted != null) {
                    require(!hasNameConflict(rules, adjusted)) { "A rule with that name already exists." }
                }
                val entries = historicalEntries(database, adjusted, input.applyToPast)
                require(entries.size <= MAX_HISTORICAL_CHANGES) { "This rule affects too many transactions. Open Rules to apply it manually." }
                SharedReviewedRuleDraft(
                    operation, before, adjusted?.asReviewedRuleState()?.let { if (original == null) it.copy(id = null) else it },
                    input.applyToPast, original, adjusted, rules, category, entries, deletedHistory, scope, selection
                )
            }
            currentCoroutineContext().ensureActive()
            check(isCurrent(selection)) { "The rule's ledger is no longer active." }
            draft
        }

    @Throws(Exception::class)
    suspend fun apply(draft: SharedReviewedRuleDraft, isAuthorized: () -> Boolean): SharedReviewedPlanningResult =
        withContext(Dispatchers.Default) {
            fun canCommit() = draft.scope === scope && isCurrent(draft.selection) && isAuthorized()
            if (!canCommit() || !draft.beginApproval()) return@withContext SharedReviewedPlanningResult.STALE
            try {
                val database = scope.graph().database
                database.withWriteTransaction {
                    if (!canCommit()) return@withWriteTransaction SharedReviewedPlanningResult.STALE
                    val dao = database.ruleDao()
                    val original = draft.original
                    val proposed = draft.proposed
                    val rules = dao.listForReview()
                    if (rules != draft.expectedRules ||
                        (original == null && rules.any { it.id == proposed?.id }) ||
                        (proposed == null && original != null && dao.applicationsForReview(original.id) != draft.deletedHistory) ||
                        (draft.category != null && database.categoryDao().listCategories().matchingCategory(draft.category.name) != draft.category) ||
                        (historicalEntries(database, proposed, draft.applyToPast) != draft.entries)
                    ) return@withWriteTransaction SharedReviewedPlanningResult.STALE
                    currentCoroutineContext().ensureActive()
                    if (!canCommit()) throw AuthorizationExpired()
                    if (original == proposed && draft.entries.isEmpty()) {
                        return@withWriteTransaction SharedReviewedPlanningResult.UNCHANGED
                    }
                    val time = now()
                    when {
                        proposed == null -> dao.deleteById(checkNotNull(original).id)
                        proposed != original -> dao.upsert(
                            proposed.copy(createdAtEpochMillis = original?.createdAtEpochMillis ?: time, updatedAtEpochMillis = time)
                        )
                    }
                    if (draft.entries.isNotEmpty()) {
                        val ids = draft.entries.map { it.change.transactionId }
                        val edited = database.ledgerDao().applyHistoricalCategoryRule(checkNotNull(proposed).asRuleItem(), ids, time)
                        check(edited == ids.size) { "The set of historical matches changed." }
                    }
                    currentCoroutineContext().ensureActive()
                    if (!canCommit()) throw AuthorizationExpired()
                    SharedReviewedPlanningResult.APPLIED
                }
            } catch (_: AuthorizationExpired) {
                SharedReviewedPlanningResult.STALE
            } catch (error: IllegalStateException) {
                if (!isCurrent(draft.selection)) SharedReviewedPlanningResult.STALE else throw error
            }
        }

    private fun isCurrent(selection: SharedProfileSelection): Boolean =
        selection.profileId == scope.profileId && scope.available &&
            SharedDataGraph.isCurrent(scope) && SharedDataGraph.currentSelection() === selection

    private class AuthorizationExpired : IllegalStateException()
}

private const val CREATE_RULE = "create_rule"
private const val UPDATE_RULE = "update_rule"
private const val DELETE_RULE = "delete_rule"
private const val MAX_HISTORICAL_CHANGES = 500
private const val NONE = "none"
private const val CATEGORY = "CATEGORY"
private const val TYPE = "TYPE"
private val historicalModes = setOf(NONE, "uncategorized", "all")
private val types = setOf("EXPENSE", "INCOME", "INVESTMENT", "CREDIT", "TRANSFER")

internal data class ReviewedRuleInput(
    val operation: String,
    val id: String?,
    val name: String?,
    val priority: Int?,
    val conditions: List<SharedReviewedRuleCondition>?,
    val actions: List<SharedReviewedRuleAction>?,
    val applyToPast: String
) {
    @OptIn(ExperimentalUuidApi::class)
    fun propose(
        original: SharedRuleEntity?,
        before: SharedReviewedRuleState?,
        time: Long
    ): SharedRuleEntity? {
        if (operation == DELETE_RULE) return null
        val proposed = SharedRuleEntity(
            id = original?.id ?: "reviewed-rule-${Uuid.random()}",
            name = name ?: checkNotNull(before).name,
            // Descriptions are stored by older clients but excluded from this reviewed protocol.
            description = original?.description,
            priority = priority ?: original?.priority ?: 100,
            conditionsJson = if (conditions != null && conditions != before?.conditions) Json.encodeToString(conditions)
            else checkNotNull(original).conditionsJson,
            actionsJson = if (actions != null && actions != before?.actions) Json.encodeToString(actions)
            else checkNotNull(original).actionsJson,
            isActive = original?.isActive ?: true,
            isSystemTemplate = false,
            createdAtEpochMillis = original?.createdAtEpochMillis ?: time,
            updatedAtEpochMillis = original?.updatedAtEpochMillis ?: time
        )
        if (applyToPast != NONE) {
            val action = (actions ?: checkNotNull(before).actions).singleOrNull()
            require(proposed.isActive && action?.field == CATEGORY) {
                "Only an enabled rule with one category action can change past transactions."
            }
        }
        return proposed
    }
}

internal fun parseReviewedRuleEdit(operation: String, json: String): ReviewedRuleInput {
    require(json.length <= 24_576) { "This rule proposal is too large." }
    val args = Json.parseToJsonElement(json).fields()
    val fields = setOf("name", "priority", "conditions", "actions", "apply_to_past")
    args.only(
        when (operation) {
            CREATE_RULE -> fields
            UPDATE_RULE -> fields + "id"
            DELETE_RULE -> setOf("id")
            else -> throw IllegalArgumentException("This rule operation is unsupported.")
        }
    )
    val id = args.text("id")
    val name = args.text("name")
    val priority = args["priority"]?.let {
        requireNotNull((it as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull) {
            "Use a whole number for rule priority."
        }
    }
    val conditions = args["conditions"]?.let(::parseCompoundConditions)
    val actions = args["actions"]?.let(::parseCompoundActions)
    val mode = args.text("apply_to_past") ?: NONE
    require(mode in historicalModes) { "Choose none, uncategorized or all for past transactions." }
    if (operation == CREATE_RULE) {
        require(name != null && conditions != null && actions != null) { "Give the rule a name, conditions and actions." }
    } else {
        require(id != null) { "Use a rule ID from the list." }
    }
    return ReviewedRuleInput(operation, id, name, priority, conditions, actions, mode)
}

internal fun SharedRuleEntity.asReviewedRuleState(): SharedReviewedRuleState {
    require(!isSystemTemplate) { "Open Rules to manage system templates." }
    val conditionJson = Json.parseToJsonElement(conditionsJson)
    val conditions = if (conditionJson is JsonObject) {
        conditionJson.only(setOf("type", "value"))
        require(conditionJson.text("type", trim = false) == "merchant_contains") { "Open Rules to manage this condition." }
        val value = checkNotNull(conditionJson.text("value"))
        listOf(SharedReviewedRuleCondition("MERCHANT", "CONTAINS", value))
    } else {
        parseCompoundConditions(conditionJson, trim = false)
    }
    val actionJson = Json.parseToJsonElement(actionsJson)
    val actions = if (actionJson is JsonObject) {
        actionJson.only(setOf("category", "transactionType"))
        buildList {
            actionJson.text("category", trim = false)?.let { add(SharedReviewedRuleAction(CATEGORY, "SET", it)) }
            actionJson.text("transactionType", trim = false)?.let {
                require(it in types) { "Open Rules to manage this action." }
                add(SharedReviewedRuleAction(TYPE, "SET", it))
            }
        }.also { require(it.isNotEmpty()) { "Open Rules to manage these actions." } }
    } else {
        parseCompoundActions(actionJson, trim = false)
    }
    return SharedReviewedRuleState(id, name, description = null, priority, isActive, conditions, actions)
}

private fun parseCompoundConditions(raw: JsonElement, trim: Boolean = true): List<SharedReviewedRuleCondition> =
    raw.items(20).map {
        val fields = it.fields()
        fields.only(setOf("field", "operator", "value", "logicalOperator"))
        val field = fields.text("field", trim = false)
        val operator = fields.text("operator", trim = false)
        val value = requireNotNull(fields.text("value", trim = trim && field != TYPE)) { "Give each condition a value." }
        val logical = fields.text("logicalOperator", trim = false) ?: "AND"
        require(logical in setOf("AND", "OR")) { "Use AND or OR to join conditions." }
        val valid = when (field) {
            TYPE -> operator in setOf("EQUALS", "NOT_EQUALS") && value in types
            "MERCHANT", "BANK_NAME", CATEGORY -> operator in setOf("CONTAINS", "EQUALS", "STARTS_WITH")
            else -> false
        }
        require(valid) { "This rule condition is unsupported." }
        SharedReviewedRuleCondition(checkNotNull(field), checkNotNull(operator), value, logical)
    }

private fun parseCompoundActions(raw: JsonElement, trim: Boolean = true): List<SharedReviewedRuleAction> =
    raw.items(2).map {
        val fields = it.fields()
        fields.only(setOf("field", "actionType", "value"))
        val field = fields.text("field", trim = false)
        val type = fields.text("actionType", trim = false)
        val value = requireNotNull(fields.text("value", trim = trim && field != TYPE)) { "Give each action a value." }
        require(type == "SET" && (field == CATEGORY || (field == TYPE && value in types))) {
            "Only category and transaction type assignments can be reviewed."
        }
        SharedReviewedRuleAction(checkNotNull(field), "SET", value)
    }.also { actions ->
        require(actions.map { it.field }.distinct().size == actions.size) { "Choose one action for each field." }
    }

private fun JsonElement.fields(): JsonObject = requireNotNull(this as? JsonObject) { "Use named rule fields." }

private fun JsonObject.only(allowed: Set<String>) {
    require(keys.all { it in allowed }) { "This proposal includes an unsupported rule field." }
}

private fun JsonElement.items(max: Int): List<JsonElement> =
    requireNotNull((this as? JsonArray)?.takeIf { it.size in 1..max }) { "Use between 1 and $max rule items." }

private fun JsonObject.text(key: String, trim: Boolean = true): String? =
    get(key)?.let {
        val raw = requireNotNull((it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content) { "Use text for rule values." }
        val value = if (trim) raw.trim() else raw
        require(raw.length <= 100 && value.any { !it.isWhitespace() && it.category != CharCategory.FORMAT } &&
            raw.none { it.isISOControl() || (it.category == CharCategory.FORMAT && it != '\u200C' && it != '\u200D') }
        ) { "Use at most 100 characters on one line for rule values." }
        value
    }

private fun hasNameConflict(rules: List<SharedRuleEntity>, proposed: SharedRuleEntity): Boolean =
    rules.any { it.id != proposed.id && it.name.trim().equals(proposed.name.trim(), ignoreCase = true) }

private suspend fun SharedRuleEntity.resolveCategory(input: ReviewedRuleInput, database: SharedDatabase): SharedCategoryEntity? {
    if (input.actions == null && input.applyToPast == NONE) return null
    val requested = asReviewedRuleState().actions.firstOrNull { it.field == CATEGORY } ?: return null
    return requireNotNull(database.categoryDao().listCategories().matchingCategory(requested.value)) {
        "Choose an existing unambiguous category."
    }.also {
        require(input.actions != null || it.name == requested.value) { "Choose the category again before editing past transactions." }
    }
}

private fun List<SharedCategoryEntity>.matchingCategory(name: String): SharedCategoryEntity? =
    firstOrNull { it.name == name } ?: singleOrNull { it.name.equals(name, ignoreCase = true) }

private fun SharedRuleEntity.withCategory(
    category: String,
    actions: List<SharedReviewedRuleAction>,
    original: SharedRuleEntity?,
    before: SharedReviewedRuleState?
): SharedRuleEntity {
    val canonical = actions.map { if (it.field == CATEGORY) it.copy(value = category) else it }
    return copy(actionsJson = if (original != null && before?.actions == canonical) original.actionsJson else Json.encodeToString(canonical))
}

private fun SharedRuleEntity.asRuleItem(): SharedRuleItem = SharedRuleItem(id, name, conditionsJson, actionsJson, isActive, priority)

private suspend fun historicalEntries(
    database: SharedDatabase,
    rule: SharedRuleEntity?,
    mode: String
): List<HistoricalRuleEntry> {
    if (rule == null || mode == NONE) return emptyList()
    val item = rule.asRuleItem()
    return database.transactionDao().liveTransactionsInRange(Long.MIN_VALUE, Long.MAX_VALUE).asSequence()
        .mapNotNull { stored ->
            val row = stored.toDomain()
            if (row.transactionType.name == "TRANSFER" || row.splits.isNotEmpty()) return@mapNotNull null
            if (mode == "uncategorized") {
                val allocated = if (row.transactionType.name == "INCOME") row.billRepaymentMinor else row.billShareMinor
                if ((row.category.isNotBlank() && !row.category.trim().equals("Others", ignoreCase = true)) ||
                    row.excludedFromAnalytics || row.amountMinor <= allocated.coerceAtLeast(0)
                ) return@mapNotNull null
            }
            val subject = SharedRuleEvaluator.Subject(row.merchantName, row.bankName, row.category, row.transactionType.name)
            val category = SharedRuleEvaluator.historicalCategory(item, subject) ?: return@mapNotNull null
            HistoricalRuleEntry(
                stored.copy(billShareAmounts = stored.billShareAmounts.sorted()),
                SharedReviewedRuleHistoricalChange(
                    row.id, row.merchantName, row.amountMinor, row.currency, row.occurredAtEpochMillis, row.category, category
                )
            )
        }
        .take(MAX_HISTORICAL_CHANGES + 1)
        .sortedBy { it.change.transactionId }
        .toList()
}
