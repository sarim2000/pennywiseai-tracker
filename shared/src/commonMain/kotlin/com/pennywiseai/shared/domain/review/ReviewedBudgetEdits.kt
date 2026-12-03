@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.review

import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.SharedLedgerScope
import com.pennywiseai.shared.data.SharedProfileSelection
import com.pennywiseai.shared.data.local.entity.SharedBudgetCategoryEntity
import com.pennywiseai.shared.data.local.entity.SharedBudgetEntity
import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.data.util.currentTimeMillis
import com.pennywiseai.shared.domain.money.BudgetBucketKey
import com.pennywiseai.shared.domain.money.BudgetCycles
import com.pennywiseai.shared.domain.money.BudgetSpending
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.time.Instant

data class SharedReviewedBudgetCategory(val name: String, val limitMinor: Long, val matchType: String? = null)

data class SharedReviewedBudgetState(
    val id: Long?,
    val name: String,
    val currency: String,
    val kind: String,
    val limitMinor: Long,
    val period: String,
    val weekStartDay: Int?,
    val monthStartDay: Int?,
    val startDate: String?,
    val endDate: String?,
    val rollover: Boolean,
    val categories: List<SharedReviewedBudgetCategory>
)

class SharedReviewedBudgetDraft internal constructor(
    val operation: String,
    val before: SharedReviewedBudgetState?,
    val after: SharedReviewedBudgetState?,
    val deletedCategoryCount: Int,
    /** iPhone derives budget history directly from retained transactions. */
    val deletedHistoryCount: Int,
    val resetsRollover: Boolean,
    internal val snapshot: ReviewedBudgetSnapshot,
    internal val scope: SharedLedgerScope,
    internal val selection: SharedProfileSelection,
    internal val zone: TimeZone
)

internal data class ReviewedBudgetSnapshot(
    val before: SharedBudgetEntity?,
    val beforeLimits: List<SharedBudgetCategoryEntity>,
    val after: SharedBudgetEntity?,
    val afterLimits: List<SharedReviewedBudgetCategory>,
    val watchedNames: Set<String>,
    val categoryOptions: Set<ReviewedBudgetCategoryOption>
)

internal data class ReviewedBudgetCategoryOption(val id: Long, val name: String, val isIncome: Boolean, val parentId: Long?)

/** Staging reads the live budget and category options together. The complete write waits for local approval. */
class ReviewedBudgetEdits internal constructor(private val scope: SharedLedgerScope) {
    @Throws(Exception::class)
    suspend fun prepare(
        operation: String,
        argumentsJson: String,
        defaultCurrency: String,
        allowsInvestmentBuckets: Boolean = false
    ): SharedReviewedBudgetDraft = withContext(Dispatchers.Default) {
        val request = ReviewedBudgetRequest.parse(operation, argumentsJson, allowsInvestmentBuckets)
        val selection = SharedDataGraph.currentSelection()
        check(isCurrent(selection)) { "This ledger session has ended." }
        val zone = TimeZone.currentSystemDefault()
        val database = scope.graph().database
        val snapshot = database.withReadTransaction {
            val dao = database.budgetDao()
            val before = request.id?.let {
                requireNotNull(dao.byId(it)?.takeIf { budget -> budget.isActive }) { "This budget is no longer available." }
            }
            val beforeLimits = before?.let { dao.categoriesForBudget(it.id).sortedBy { limit -> limit.id } }.orEmpty()
            val typedLimits = beforeLimits.filter { it.matchType.isNotEmpty() }
            require(allowsInvestmentBuckets || typedLimits.isEmpty()) { "This budget needs a review that can show investment buckets." }
            require(typedLimits.size <= 1 && typedLimits.all { it.matchType == BudgetSpending.INVESTMENT }) {
                "This budget has an unsupported transaction-type bucket."
            }
            if (request.operation == "delete_budget") {
                return@withReadTransaction ReviewedBudgetSnapshot(before, beforeLimits, null, emptyList(), emptySet(), emptySet())
            }
            val categories = database.categoryDao().listCategories()
            val currency = before?.currency ?: request.createCurrency(defaultCurrency)
            val beforeCategories = beforeLimits.asReviewCategories()
            val afterLimits = request.limits(categories, currency) ?: beforeCategories
            val after = request.updatedBudget(before, currency, currentTimeMillis(), zone)
            require(dao.activeBudgetNamesExcept(after.id).none { it.equals(after.name, ignoreCase = true) }) {
                "A budget with this name already exists."
            }
            val previousLimits = beforeCategories.limitMap()
            val nextLimits = afterLimits.limitMap()
            val watchedNames = (previousLimits.keys + nextLimits.keys).filterIsInstance<BudgetBucketKey.Category>()
                .mapTo(mutableSetOf()) { it.name.lowercase() }
            val afterWithRollover = after.copy(rolloverSinceEpochMillis = BudgetCycles.rolloverSince(
                before, after, previousLimits, nextLimits, request.rolloverEnabled(before, after)
            ))
            ReviewedBudgetSnapshot(before, beforeLimits, afterWithRollover, afterLimits, watchedNames, categoryOptions(categories, watchedNames))
        }
        currentCoroutineContext().ensureActive()
        check(isCurrent(selection) && TimeZone.currentSystemDefault() == zone) { "This ledger session has changed." }
        SharedReviewedBudgetDraft(
            operation = request.operation,
            before = snapshot.before?.asReviewState(snapshot.beforeLimits.asReviewCategories(), zone),
            after = snapshot.after?.asReviewState(snapshot.afterLimits, zone),
            deletedCategoryCount = if (snapshot.after == null) snapshot.beforeLimits.size else 0,
            deletedHistoryCount = 0,
            resetsRollover = snapshot.before?.rolloverSinceEpochMillis != null && snapshot.after?.rolloverSinceEpochMillis != null &&
                snapshot.before.rolloverSinceEpochMillis != snapshot.after.rolloverSinceEpochMillis,
            snapshot = snapshot,
            scope = scope,
            selection = selection,
            zone = zone
        )
    }

    @Throws(Exception::class)
    suspend fun apply(
        draft: SharedReviewedBudgetDraft,
        isAuthorized: () -> Boolean
    ): SharedReviewedPlanningResult = withContext(Dispatchers.Default) {
        fun isLive() = draft.scope === scope && isCurrent(draft.selection) && TimeZone.currentSystemDefault() == draft.zone
        fun canCommit() = isLive() && isAuthorized()
        if (!canCommit()) return@withContext SharedReviewedPlanningResult.STALE

        try {
            val database = scope.graph().database
            database.withWriteTransaction {
                val dao = database.budgetDao()
                val snapshot = draft.snapshot
                val before = snapshot.before
                val after = snapshot.after
                if (!canCommit()) return@withWriteTransaction SharedReviewedPlanningResult.STALE
                if (before != null && (dao.byId(before.id) != before ||
                        dao.categoriesForBudget(before.id).sortedBy { it.id } != snapshot.beforeLimits)
                ) return@withWriteTransaction SharedReviewedPlanningResult.STALE
                if (after != null && dao.activeBudgetNamesExcept(after.id).any { it.equals(after.name, ignoreCase = true) }) {
                    return@withWriteTransaction SharedReviewedPlanningResult.STALE
                }
                if (snapshot.watchedNames.isNotEmpty() &&
                    categoryOptions(database.categoryDao().listCategories(), snapshot.watchedNames) != snapshot.categoryOptions
                ) return@withWriteTransaction SharedReviewedPlanningResult.STALE
                currentCoroutineContext().ensureActive()
                if (!canCommit()) throw AuthorizationExpired()

                val previousCategories = snapshot.beforeLimits.asReviewCategories()
                val previousLimits = previousCategories.limitMap()
                val nextLimits = snapshot.afterLimits.limitMap()
                // A type bucket's label is saved, even when its spending scope and rollover stay the same.
                val categoriesChanged = previousCategories != snapshot.afterLimits
                if (after == null) {
                    // Category rows cascade. No transaction row belongs to a budget.
                    dao.deleteBudget(checkNotNull(before).id)
                } else {
                    if (before != null && !categoriesChanged && before == after.copy(updatedAtEpochMillis = before.updatedAtEpochMillis)) {
                        return@withWriteTransaction SharedReviewedPlanningResult.UNCHANGED
                    }
                    val now = currentTimeMillis()
                    val row = after.copy(
                        createdAtEpochMillis = before?.createdAtEpochMillis ?: now,
                        updatedAtEpochMillis = now,
                        rolloverSinceEpochMillis = BudgetCycles.rolloverSince(
                            before, after.copy(updatedAtEpochMillis = now),
                            previousLimits, nextLimits, after.rolloverSinceEpochMillis != null
                        )
                    )
                    val id = if (before == null) dao.upsertBudget(row) else before.id.also { dao.updateBudget(row) }
                    if (categoriesChanged) {
                        dao.deleteBudgetCategories(id)
                        if (snapshot.afterLimits.isNotEmpty()) {
                            dao.insertBudgetCategories(snapshot.afterLimits.map {
                                SharedBudgetCategoryEntity(
                                    budgetId = id, categoryName = it.name, budgetAmountMinor = it.limitMinor,
                                    matchType = it.matchType.orEmpty()
                                )
                            })
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!canCommit()) throw AuthorizationExpired()
                SharedReviewedPlanningResult.APPLIED
            }
        } catch (_: AuthorizationExpired) {
            SharedReviewedPlanningResult.STALE
        } catch (failure: IllegalStateException) {
            if (isLive()) throw failure
            SharedReviewedPlanningResult.STALE
        }
    }

    private fun isCurrent(selection: SharedProfileSelection): Boolean =
        scope.available && SharedDataGraph.isCurrent(scope) && SharedDataGraph.currentSelection() === selection

    private class AuthorizationExpired : IllegalStateException()
}

private fun categoryOptions(categories: List<SharedCategoryEntity>, watchedNames: Set<String>): Set<ReviewedBudgetCategoryOption> {
    val matches = categories.filter { it.name.lowercase() in watchedNames }
    val ids = matches.mapTo(mutableSetOf()) { it.id }
    return categories.filter { it.id in ids || it.parentId in ids }.mapTo(mutableSetOf()) {
        ReviewedBudgetCategoryOption(it.id, it.name, it.isIncome, it.parentId)
    }
}

private val reviewedBudgetCategoryOrder = compareBy<SharedReviewedBudgetCategory>({ it.name }, { it.matchType.orEmpty() })

private fun List<SharedBudgetCategoryEntity>.asReviewCategories() = map {
    SharedReviewedBudgetCategory(it.categoryName, it.budgetAmountMinor, it.matchType.ifEmpty { null })
}.sortedWith(reviewedBudgetCategoryOrder)

private fun List<SharedReviewedBudgetCategory>.limitMap() =
    associate { BudgetBucketKey.of(it.name, it.matchType) to it.limitMinor }

private fun SharedBudgetEntity.asReviewState(categories: List<SharedReviewedBudgetCategory>, zone: TimeZone): SharedReviewedBudgetState {
    val period = periodType.lowercase()
    fun date(millis: Long) = Instant.fromEpochMilliseconds(millis).toLocalDateTime(zone).date.toString()
    val fixedDates = repeatAnchor == null && startEpochMillis < endEpochMillis && endEpochMillis < Long.MAX_VALUE
    return SharedReviewedBudgetState(
        id = id.takeIf { it != 0L }, name = name, currency = currency, kind = groupType.lowercase(), limitMinor = limitMinor,
        period = if (period == "custom") "one_time" else period,
        weekStartDay = repeatAnchor.takeIf { period == "weekly" }, monthStartDay = repeatAnchor.takeIf { period == "monthly" },
        startDate = if (fixedDates) date(startEpochMillis) else null, endDate = if (fixedDates) date(endEpochMillis - 1) else null,
        rollover = rolloverSinceEpochMillis != null, categories = categories
    )
}

internal class ReviewedBudgetRequest private constructor(
    val operation: String,
    val id: Long?,
    private val fields: JsonObject,
    private val allowsInvestmentBuckets: Boolean
) {
    private val period = fields.text("period")?.let {
        when (it) {
            "weekly", "monthly" -> it
            "one_time" -> "custom"
            else -> throw IllegalArgumentException("Choose weekly, monthly, or one_time.")
        }
    }
    private val week = fields.integer("week_start_day", 1..7)
    private val month = fields.integer("month_start_day", 1..31)
    private val start = fields.date("start_date")
    private val end = fields.date("end_date")
    private val rollover = fields["rollover"]?.let {
        requireNotNull((it as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull) { "rollover must be true or false." }
    }

    fun createCurrency(defaultCurrency: String): String {
        val fallback = ReviewedPlanningMoney.storedCurrency(defaultCurrency)
        val explicit = fields.text("currency") ?: return fallback
        return ReviewedPlanningMoney.storedCurrency(explicit).takeIf { it == fallback } ?: ReviewedPlanningMoney.currency(explicit)
    }

    fun updatedBudget(before: SharedBudgetEntity?, currency: String, now: Long, zone: TimeZone): SharedBudgetEntity {
        require(before == null || before.groupType == "LIMIT") { "Only spending limits can be edited in a reviewed proposal." }
        val name = fields.text("name") ?: requireNotNull(before?.name) { "Give the budget a name." }
        val limit = fields.text("limit")?.let { ReviewedPlanningMoney.minor(it, currency, allowZero = false) }
            ?: requireNotNull(before?.limitMinor) { "Give the budget a spending limit." }
        val type = period ?: before?.periodType?.lowercase() ?: "monthly"
        require(type in setOf("weekly", "monthly", "custom"))
        require(week == null || type == "weekly") { "week_start_day applies to a weekly budget." }
        require(month == null || type == "monthly") { "month_start_day applies to a monthly budget." }
        require((start == null && end == null) || type == "custom") { "Date fields apply to a one-time budget." }
        val samePeriod = before?.takeIf { it.periodType == type }
        val anchor = when (type) {
            "weekly" -> week ?: if (samePeriod != null) samePeriod.repeatAnchor else 1
            "monthly" -> month ?: if (samePeriod != null) samePeriod.repeatAnchor else 1
            else -> null
        }
        require(anchor == null || BudgetCycles.supportsAnchor(type, anchor)) { "Choose a valid repeat day." }
        require(rollover != true || anchor != null) { "Rollover needs a repeating weekly or monthly budget." }
        val base = (before ?: SharedBudgetEntity(
            name = name, limitMinor = limit, periodType = type, currency = currency,
            startEpochMillis = 0, endEpochMillis = 0, groupType = "LIMIT",
            createdAtEpochMillis = now, updatedAtEpochMillis = now
        )).copy(name = name, limitMinor = limit, periodType = type, repeatAnchor = anchor, updatedAtEpochMillis = now)
        if (samePeriod != null && start == null && end == null && anchor == samePeriod.repeatAnchor) return base

        if (type != "custom") {
            val window = BudgetCycles.resolve(base, now, zone)
            return base.copy(startEpochMillis = window.startEpochMillis, endEpochMillis = window.endEpochMillis)
        }
        val startDate = start ?: samePeriod?.let { day(it.startEpochMillis, zone) }
        val endDate = end ?: samePeriod?.let { day(it.endEpochMillis - 1, zone) }
        require(startDate != null && endDate != null && endDate > startDate) { "Give a start date and a later end date." }
        val startMillis = startDate.atStartOfDayIn(zone).toEpochMilliseconds()
        val endMillis = endDate.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds()
        require(day(startMillis, zone) == startDate && day(endMillis - 1, zone) == endDate) {
            "These dates do not exist in the ledger's time zone."
        }
        return base.copy(startEpochMillis = startMillis, endEpochMillis = endMillis)
    }

    fun rolloverEnabled(before: SharedBudgetEntity?, after: SharedBudgetEntity): Boolean =
        after.repeatAnchor != null && (rollover ?: (before?.rolloverSinceEpochMillis != null))

    fun limits(categories: List<SharedCategoryEntity>, currency: String): List<SharedReviewedBudgetCategory>? {
        val wire = fields["categories"] ?: return null
        val items = requireNotNull(wire as? JsonArray) { "categories must be a list." }
        require(items.size <= 50) { "A budget can cover up to 50 categories." }
        val known = categories.filterNot { it.isIncome }
        val seen = mutableSetOf<BudgetBucketKey>()
        return items.map { item ->
            val fields = requireNotNull(item as? JsonObject) { "Each category needs a name and an optional limit." }
            require(fields.keys.all { it == "name" || it == "limit" || it == "match_type" }) { "A budget line contains an unsupported field." }
            val matchType = fields["match_type"]?.let {
                require(allowsInvestmentBuckets) { "This review does not support investment buckets." }
                require(it is JsonPrimitive && it.isString && it.content == BudgetSpending.INVESTMENT) {
                    "The supported transaction-type bucket is INVESTMENT."
                }
                BudgetSpending.INVESTMENT
            }
            val name = requireNotNull(fields.text("name")) { "Give a name for this budget line." }
            val label = if (matchType == null) {
                require(allowsInvestmentBuckets || !name.equals("Investments", ignoreCase = true)) {
                    "The Investments transaction-type bucket is unavailable here."
                }
                requireNotNull(known.firstOrNull { it.name == name }
                    ?: known.singleOrNull { it.name.equals(name, ignoreCase = true) }) { "Choose an existing expense category." }.name
            } else {
                require(validInvestmentLabel(name)) { "Give the investment bucket a visible name on one line." }
                name
            }
            require(seen.add(BudgetBucketKey.of(label.lowercase(), matchType))) { "A budget line is listed more than once." }
            val amount = fields.text("limit")?.let { ReviewedPlanningMoney.minor(it, currency, allowZero = true) } ?: 0
            SharedReviewedBudgetCategory(label, amount, matchType)
        }.sortedWith(reviewedBudgetCategoryOrder)
    }

    companion object {
        private val fields = setOf("name", "limit", "period", "week_start_day", "month_start_day", "start_date", "end_date", "rollover", "categories")

        fun parse(operation: String, argumentsJson: String, allowsInvestmentBuckets: Boolean = false): ReviewedBudgetRequest {
            require(argumentsJson.length <= 32_768) { "The budget proposal is too large." }
            val verb = operation.removePrefix("propose_")
            val allowed = when (verb) {
                "create_budget" -> fields + "currency"
                "update_budget" -> fields + "id"
                "delete_budget" -> setOf("id")
                else -> throw IllegalArgumentException("Unknown budget operation.")
            }
            val args = requireNotNull(Json.parseToJsonElement(argumentsJson) as? JsonObject) { "The budget proposal needs an object." }
            require(args.keys.all { it in allowed }) { "The budget proposal contains an unsupported field." }
            val id = if (verb != "create_budget") {
                val value = args.text("id")
                requireNotNull(value?.takeIf { it.all { c -> c in '0'..'9' } }?.toLongOrNull()?.takeIf { it > 0 }) {
                    "Give a budget ID from list_budgets."
                }
            } else null
            require(verb != "update_budget" || args.size > 1) { "Choose a budget field to change." }
            return ReviewedBudgetRequest(verb, id, args, allowsInvestmentBuckets)
        }
    }
}

private fun validInvestmentLabel(name: String): Boolean =
    name.any { !it.isWhitespace() && it.category != CharCategory.FORMAT } && name.none {
        it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR ||
            (it.category == CharCategory.FORMAT && it != '\u200C' && it != '\u200D')
    }

private fun day(millis: Long, zone: TimeZone): LocalDate = Instant.fromEpochMilliseconds(millis).toLocalDateTime(zone).date

private fun JsonObject.text(key: String): String? {
    val value = this[key] ?: return null
    val raw = requireNotNull((value as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content) { "$key must be text." }
    val text = raw.trim()
    require(raw.length <= 100 && raw.none(Char::isISOControl) && text.isNotEmpty()) { "$key must fit on one line." }
    return text
}

private fun JsonObject.integer(key: String, range: IntRange): Int? {
    val value = this[key] ?: return null
    return requireNotNull((value as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull?.takeIf { it in range }) {
        "$key is outside its valid range."
    }
}

private val budgetDatePattern = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

private fun JsonObject.date(key: String): LocalDate? = text(key)?.let {
    require(budgetDatePattern.matches(it) && !it.startsWith("0000")) { "$key must be YYYY-MM-DD." }
    LocalDate.parse(it)
}
