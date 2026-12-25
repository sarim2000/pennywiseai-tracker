package com.pennywiseai.tracker.aiaccess

import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.tracker.billing.EntitlementGate
import com.pennywiseai.tracker.core.TransactionWidgets
import com.pennywiseai.tracker.data.database.PennyWiseDatabase
import com.pennywiseai.tracker.data.database.entity.BudgetEntity
import com.pennywiseai.tracker.data.database.entity.BudgetGroupType
import com.pennywiseai.tracker.data.database.entity.BudgetPeriodType
import com.pennywiseai.tracker.data.database.entity.GoalEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.database.withTransaction
import com.pennywiseai.tracker.data.email.EmailDerivedData
import com.pennywiseai.tracker.data.preferences.CurrencyPreferences
import com.pennywiseai.tracker.data.repository.BudgetBucketInput
import com.pennywiseai.tracker.data.repository.BudgetGroupRepository
import com.pennywiseai.tracker.data.repository.BudgetGroupSpending
import com.pennywiseai.tracker.data.repository.BudgetSummaryProvider
import com.pennywiseai.tracker.data.repository.CategoryRepository
import com.pennywiseai.tracker.data.repository.GoalProgress
import com.pennywiseai.tracker.data.repository.GoalRepository
import com.pennywiseai.tracker.data.repository.GoalStatus
import com.pennywiseai.tracker.domain.goals.DEFAULT_GOAL_COLOR
import com.pennywiseai.tracker.domain.goals.GoalFieldError
import com.pennywiseai.tracker.domain.goals.GoalForm
import com.pennywiseai.tracker.domain.spending.BudgetRollover
import com.pennywiseai.tracker.utils.CurrencyFormatter
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The budget and goal tools. Reads come from the code the Budgets screen runs
 * ([BudgetSummaryProvider], [GoalRepository]) and writes go through the repository calls the
 * create/edit screens make, so their rules and side effects apply. [AiTools] holds the write
 * lock and the "Let AI apps make changes" check around every write.
 *
 * Neither feature belongs to a profile, so nothing here depends on the selected one.
 */
@Singleton
class AiBudgetsGoals @Inject constructor(
    private val summaries: BudgetSummaryProvider,
    private val budgets: BudgetGroupRepository,
    private val goals: GoalRepository,
    private val categories: CategoryRepository,
    private val currencies: CurrencyPreferences,
    private val entitlementGate: EntitlementGate,
    private val database: PennyWiseDatabase,
    private val widgets: TransactionWidgets,
    private val emailDerived: EmailDerivedData,
) {
    // ---- budgets ----

    /**
     * The Budgets screen's current month. Limits (and category limits) are as stored, in the base currency,
     * which is the one create_budget and update_budget take. Spending and the effective limit are in the
     * currency the screen shows, which is the display currency in unified mode.
     */
    suspend fun listBudgets(): JsonObject {
        val summary = summaries.summary(YearMonth.now(), flagUncounted = true).first()
        val base = currencies.baseCurrency.first()
        // What was spent, and what rolled over from it, can include email's transactions.
        val withSpend = !emailDerived.guard().active
        return buildJsonObject {
            put("limit_currency", base)
            putJsonArray("budgets") { summary.groups.forEach { add(budgetJson(it, summary.currency, base, withSpend)) } }
            if (!withSpend) put("not_included", "Spent, remaining and carried-over amounts. " + AiToolLogic.EMAIL_WITHHELD_FIGURES)
        }
    }

    private fun budgetJson(g: BudgetGroupSpending, currency: String, base: String, withSpend: Boolean) = buildJsonObject {
        val b = g.group.budget
        put("id", b.id.toString())
        put("name", b.name)
        put("kind", b.groupType.name.lowercase())
        put("period", periodName(b.periodType))
        b.weekStartDay?.takeIf { b.periodType == BudgetPeriodType.WEEKLY }?.let { put("week_start_day", it) }
        b.monthStartDay?.takeIf { b.periodType == BudgetPeriodType.MONTHLY }?.let { put("month_start_day", it) }
        put("period_start", g.windowStart.toString())
        put("period_end", g.windowEnd.toString())
        // As stored, in the base currency: what update_budget takes back.
        put("limit", AiToolLogic.money(g.group.totalBudgetAmount, base))
        put("rollover", b.rolloverEnabled)
        if (withSpend) {
            // As the screen counts it (rollover included), in the screen's currency; read-only.
            put("effective_limit", AiToolLogic.money(g.totalBudget, currency))
            if (g.carry.signum() != 0) put("carried_in", AiToolLogic.money(g.carry, currency))
            put("spent", AiToolLogic.money(g.totalActual, currency))
            put("remaining", AiToolLogic.money(g.remaining, currency))
        }
        put("includes_all_spending", g.coversAllSpending)
        // Set in the app only: update_budget keeps it.
        g.scopeName?.let { scope ->
            putJsonObject("only_counts_spending_from") {
                val accounts = scope.accounts
                when {
                    accounts == null -> put("profile", scope.profile?.name)
                    withSpend -> putJsonArray("accounts") { accounts.forEach { add(it.label) } }
                    // An account can be known from email alone, like the ones list_accounts withholds.
                    else -> put("not_included", "Which accounts. " + AiToolLogic.EMAIL_WITHHELD_FIGURES)
                }
            }
        }
        if (withSpend && g.hasUnconvertedSpend) put("some_spending_not_counted", true)
        putJsonArray("categories") {
            g.group.categories.forEach { c ->
                val line = g.categorySpending.firstOrNull { it.categoryName == c.categoryName }
                add(buildJsonObject {
                    put("name", c.categoryName)
                    put("limit", AiToolLogic.money(c.budgetAmount, base))
                    if (withSpend) line?.let { put("spent", AiToolLogic.money(it.actualAmount, currency)) }
                })
            }
        }
    }

    suspend fun createBudget(args: JsonObject): JsonObject {
        args.onlyKeys("create_budget", BUDGET_KEYS - "id")
        val currency = currencies.baseCurrency.first()
        val name = args.name() ?: throw Refused("Give the budget a name.")
        val limit = args.amount("limit", currency) ?: throw Refused("Give limit: the most to spend in one period, a positive number in $currency.")
        val schedule = schedule(args, null)
        val rollover = args.bool("rollover") ?: false
        if (rollover && !BudgetRollover.isAvailable(BudgetGroupType.LIMIT, schedule.period)) throw Refused(NO_ROLLOVER)
        val buckets = buckets(args, currency) ?: emptyList()
        checkNewName(name, null)
        val id = database.withTransaction {
            budgets.createGroup(
                name = name, groupType = BudgetGroupType.LIMIT, color = DEFAULT_BUDGET_COLOR, currency = currency,
                buckets = buckets, limitAmount = limit, periodType = schedule.period, weekStartDay = schedule.weekDay,
                monthStartDay = schedule.monthDay, startDate = schedule.start, endDate = schedule.end, rollover = rollover,
            )
        }
        refreshWidgets()
        return buildJsonObject { put("created", name); put("id", id.toString()); put("limit", AiToolLogic.money(limit, currency)) }
    }

    /** Only the fields sent change; the budget keeps its colour, order and everything not listed. */
    suspend fun updateBudget(args: JsonObject): JsonObject {
        args.onlyKeys("update_budget", BUDGET_KEYS)
        val id = args.id("budget", "list_budgets")
        if (args.keys.none { it != "id" }) throw Refused("Nothing to change. Send at least one field besides id.")
        val currency = currencies.baseCurrency.first()
        val sentLimit = args.amount("limit", currency)
        val sentBuckets = buckets(args, currency)
        val sentName = args.name()
        val rollover = args.bool("rollover")
        budgets.getActiveGroup(id) ?: throw Refused(noBudget(id))
        if (sentName != null) checkNewName(sentName, id)
        // Everything not sent is read again inside the write's own transaction, so a change made in the app
        // since the checks above is kept, not written back over.
        val (name, limit) = database.withTransaction {
            val group = budgets.getActiveGroup(id) ?: throw Refused(noBudget(id))
            val existing = group.budget
            if (existing.groupType != BudgetGroupType.LIMIT) throw Refused("\"${existing.name}\" is a savings target or expected-spend budget, which can only be changed in PennyWise → Budgets.")
            val schedule = schedule(args, existing)
            if (rollover == true && !BudgetRollover.isAvailable(BudgetGroupType.LIMIT, schedule.period)) throw Refused(NO_ROLLOVER)
            val limit = sentLimit ?: existing.limitAmount.takeIf { it.signum() > 0 }
            budgets.updateGroup(
                budgetId = id, name = sentName ?: existing.name, groupType = existing.groupType, color = existing.color,
                buckets = sentBuckets ?: group.categories.map { BudgetBucketInput(it.categoryName, it.budgetAmount, it.matchType) },
                currency = currency, limitAmount = limit, periodType = schedule.period, weekStartDay = schedule.weekDay,
                monthStartDay = schedule.monthDay, startDate = schedule.start, endDate = schedule.end, rollover = rollover,
            )
            // No limit of its own: the total is the category lines just saved, so read it back.
            (sentName ?: existing.name) to (limit ?: (budgets.getActiveGroup(id) ?: group).totalBudgetAmount)
        }
        refreshWidgets()
        return buildJsonObject { put("updated", name); put("id", id.toString()); put("limit", AiToolLogic.money(limit, currency)) }
    }

    /** What the Budgets screen's delete does: the budget, its category limits and its saved history go; transactions stay. */
    suspend fun deleteBudget(args: JsonObject): JsonObject {
        args.onlyKeys("delete_budget", setOf("id"))
        val id = args.id("budget", "list_budgets")
        val existing = budgets.getActiveGroups().first().firstOrNull { it.budget.id == id }?.budget ?: throw Refused(noBudget(id))
        budgets.deleteGroup(id)
        refreshWidgets()
        return buildJsonObject { put("deleted", existing.name) }
    }

    private fun noBudget(id: Long) = "No budget with id \"$id\". It may already be deleted; use list_budgets for the current ids."

    private suspend fun checkNewName(name: String, ownId: Long?) {
        if (budgets.getActiveGroups().first().any { it.budget.id != ownId && it.budget.name.equals(name, ignoreCase = true) }) {
            throw Refused("A budget named \"$name\" already exists. Change that one with update_budget, or pick another name.")
        }
    }

    private class Schedule(val period: BudgetPeriodType, val weekDay: Int?, val monthDay: Int?, val start: LocalDate?, val end: LocalDate?)

    /** The cadence the edit screen would save: weekly and monthly follow an anchor day, one-time has its own dates. */
    private fun schedule(args: JsonObject, existing: BudgetEntity?): Schedule {
        val given = args.string("period")?.let {
            when (it) {
                "weekly" -> BudgetPeriodType.WEEKLY
                "monthly" -> BudgetPeriodType.MONTHLY
                "one_time" -> BudgetPeriodType.CUSTOM
                else -> throw Refused("period must be weekly, monthly or one_time.")
            }
        } ?: if ("period" in args) throw Refused("period must be weekly, monthly or one_time.") else null
        val period = given ?: existing?.periodType ?: BudgetPeriodType.MONTHLY
        val week = args.int("week_start_day", 1..7)
        val month = args.int("month_start_day", 1..31)
        val start = args.date("start_date")
        val end = args.date("end_date")
        if (week != null && period != BudgetPeriodType.WEEKLY) throw Refused("week_start_day is only for weekly budgets.")
        if (month != null && period != BudgetPeriodType.MONTHLY) throw Refused("month_start_day is only for monthly budgets.")
        if ((start != null || end != null) && period != BudgetPeriodType.CUSTOM) throw Refused("start_date and end_date are only for one_time budgets.")
        if (period != BudgetPeriodType.CUSTOM) return Schedule(period, week, month, null, null)
        val wasOneTime = existing?.periodType == BudgetPeriodType.CUSTOM
        val s = start ?: existing?.startDate.takeIf { wasOneTime } ?: throw Refused("A one_time budget needs start_date and end_date (YYYY-MM-DD).")
        val e = end ?: existing?.endDate.takeIf { wasOneTime } ?: throw Refused("A one_time budget needs start_date and end_date (YYYY-MM-DD).")
        if (!e.isAfter(s)) throw Refused("end_date must be after start_date.")
        return Schedule(period, null, null, s, e)
    }

    /** The category lines of [args], or null when it sends none. "Investments" is the type line the screen offers for investment transactions. */
    private suspend fun buckets(args: JsonObject, currency: String): List<BudgetBucketInput>? {
        val raw = args["categories"] ?: return null
        val items = raw as? JsonArray ?: throw Refused("categories must be a list of {name, limit}.")
        if (items.size > MAX_CATEGORIES) throw Refused("A budget can cover at most $MAX_CATEGORIES categories.")
        val known = categories.getExpenseCategories().first().map { it.name }
        val seen = mutableSetOf<String>()
        return items.map { item ->
            val o = item as? JsonObject ?: throw Refused("Each category must be {name, limit}.")
            o.onlyKeys("a category", setOf("name", "limit"))
            val wanted = o.string("name") ?: throw Refused("Each category needs a name, from list_categories.")
            // Zero is "no share of its own", which is how list_budgets shows such a category.
            val amount = o.amountText("limit", currency, allowZero = true)?.toBigDecimal() ?: BigDecimal.ZERO
            val bucket = if (wanted.equals(TYPE_BUCKET_NAME, ignoreCase = true)) {
                BudgetBucketInput(TYPE_BUCKET_NAME, amount, TransactionType.INVESTMENT.name)
            } else {
                val name = known.firstOrNull { it.equals(wanted, ignoreCase = true) }
                    ?: throw Refused("No expense category named \"$wanted\". Use list_categories, or create_category first.")
                BudgetBucketInput(name, amount)
            }
            if (!seen.add(bucket.name.lowercase())) throw Refused("\"${bucket.name}\" is listed twice.")
            bucket
        }
    }

    // ---- goals ----

    suspend fun listGoals(): JsonObject {
        val details = goals.observeGoalDetails().first()
        // Once email was read, a deposit made from a transaction may be from one of its own; what was typed isn't.
        val withheld = if (!emailDerived.guard().active) emptySet() else details
            .filter { d -> d.contributions.any { it.transactionId != null } }.mapTo(HashSet()) { it.progress.goal.id }
        // Reached goals go last, but not where that would give a withheld status away.
        val all = details.map { it.progress }
            .sortedWith(compareBy<GoalProgress>({ it.status == GoalStatus.ARCHIVED }, { withheld.isEmpty() && it.status == GoalStatus.REACHED }, { it.goal.dueDate }, { it.goal.id }))
        return buildJsonObject {
            putJsonArray("goals") {
                all.forEach { p ->
                    val withSaved = p.goal.id !in withheld
                    add(buildJsonObject {
                        put("id", p.goal.id.toString())
                        put("name", p.goal.name)
                        put("target", AiToolLogic.money(p.goal.targetAmount, p.goal.currency))
                        if (withSaved) put("saved", AiToolLogic.money(p.saved, p.goal.currency))
                        put("deadline", p.goal.dueDate.toString())
                        if (withSaved) {
                            put("status", statusName(p.status))
                            if (p.status == GoalStatus.MISSED) put("past_deadline", true)
                        } else {
                            put("not_included", "Saved amount and status. " + AiToolLogic.EMAIL_WITHHELD_FIGURES)
                        }
                    })
                }
            }
        }
    }

    suspend fun createGoal(args: JsonObject): JsonObject {
        args.onlyKeys("create_goal", setOf("name", "target_amount", "currency", "deadline", "already_saved"))
        val today = LocalDate.now()
        val currency = args.currency() ?: currencies.baseCurrency.first()
        val name = args.name() ?: throw Refused("Give the goal a name.")
        val target = args.amountText("target_amount", currency, allowZero = false) ?: throw Refused("Give target_amount: how much to save, a positive number in $currency.")
        val saved = args.amountText("already_saved", currency, allowZero = true)
        val form = GoalForm(
            name = name, target = target, currency = currency, color = DEFAULT_GOAL_COLOR,
            dueDate = args.date("deadline") ?: today.plusYears(1), alreadySaved = saved.orEmpty(),
        )
        form.refusal(today, null)?.let { throw Refused(it) }
        if (!goals.canCreateGoal(entitlementGate.isProEntitled.value)) throw Refused("PennyWise's free plan allows one active goal. Activate Pro in PennyWise to add more.")
        checkNewGoalName(name, null)
        val id = goals.createGoal(
            name = form.name, targetAmount = form.targetAmount!!, currency = form.currency, dueDate = form.dueDate!!,
            color = form.color, alreadySaved = form.alreadySavedAmount!!,
        )
        refreshWidgets()
        return buildJsonObject { put("created", name.trim()); put("id", id.toString()); put("target", AiToolLogic.money(form.targetAmount!!, currency)) }
    }

    /** Only the fields sent change. What is already saved toward the goal and its deposits are not touched. */
    suspend fun updateGoal(args: JsonObject): JsonObject {
        args.onlyKeys("update_goal", setOf("id", "name", "target_amount", "currency", "deadline"))
        val id = args.id("goal", "list_goals")
        if (args.keys.none { it != "id" }) throw Refused("Nothing to change. Send at least one field besides id.")
        val sentName = args.name()
        val sentCurrency = args.currency()
        val sentDeadline = args.date("deadline")
        goals.getGoal(id) ?: throw Refused(noGoal(id))
        if (sentName != null) checkNewGoalName(sentName, id)
        // The stored goal is read again inside the write's own transaction and only the sent fields are applied
        // to it, so an archive or edit made in the app meanwhile is kept.
        val updated = try {
            database.withTransaction {
                val existing = goals.getGoal(id) ?: throw Refused(noGoal(id))
                val currency = sentCurrency ?: existing.currency
                val current = GoalForm.from(existing)
                val form = current.copy(
                    name = sentName ?: existing.name,
                    target = args.amountText("target_amount", currency, allowZero = false) ?: current.target,
                    currency = currency,
                    dueDate = sentDeadline ?: existing.dueDate,
                )
                form.refusal(LocalDate.now(), existing)?.let { throw Refused(it) }
                goals.updateGoal(existing.copy(name = form.name, targetAmount = form.targetAmount!!, currency = form.currency, dueDate = form.dueDate!!))
                form.name.trim()
            }
        } catch (e: IllegalStateException) {
            // The repository's rule that a goal holding money keeps its currency.
            throw Refused(e.message ?: "That goal can't be changed that way.")
        }
        refreshWidgets()
        return buildJsonObject { put("updated", updated); put("id", id.toString()) }
    }

    /** What the goal screen's delete does: the goal and its contributions go; the transactions they came from stay. */
    suspend fun deleteGoal(args: JsonObject): JsonObject {
        args.onlyKeys("delete_goal", setOf("id"))
        val id = args.id("goal", "list_goals")
        val existing = goals.observeGoals().first().firstOrNull { it.goal.id == id }?.goal ?: throw Refused(noGoal(id))
        goals.deleteGoal(id)
        refreshWidgets()
        return buildJsonObject { put("deleted", existing.name) }
    }

    private fun noGoal(id: Long) = "No goal with id \"$id\". It may already be deleted; use list_goals for the current ids."

    private suspend fun checkNewGoalName(name: String, ownId: Long?) {
        val clash = goals.observeGoals().first().any { it.goal.id != ownId && it.status != GoalStatus.ARCHIVED && it.goal.name.equals(name.trim(), ignoreCase = true) }
        if (clash) throw Refused("A goal named \"${name.trim()}\" already exists. Change that one with update_goal, or pick another name.")
    }

    /** The edit screen's own validation, as a sentence; null when it would save. */
    private fun GoalForm.refusal(today: LocalDate, original: GoalEntity?): String? =
        errors(today, original).firstOrNull()?.let {
            when (it) {
                GoalFieldError.NAME_BLANK -> "Give the goal a name."
                GoalFieldError.TARGET_INVALID -> "target_amount must be a positive number with at most ${MinorUnits.digits(currency)} decimal places in $currency."
                GoalFieldError.DUE_NOT_AFTER_TODAY -> "deadline must be a date after today, as YYYY-MM-DD."
                GoalFieldError.ALREADY_SAVED_INVALID -> "already_saved must be zero or more, with at most ${MinorUnits.digits(currency)} decimal places in $currency."
            }
        }

    // ---- argument reading ----

    private fun refreshWidgets() {
        // The rows are committed: a widget that fails to redraw must not turn the answer into "couldn't save".
        try { widgets.refresh() } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e }
    }

    private fun JsonObject.onlyKeys(what: String, allowed: Set<String>) {
        keys.firstOrNull { it !in allowed }?.let { throw Refused("\"$it\" isn't a field of $what. Allowed: ${allowed.sorted().joinToString(", ")}. Nothing was changed.") }
    }

    private fun JsonObject.string(key: String): String? {
        val v = this[key] ?: return null
        val p = (v as? JsonPrimitive)?.takeIf { it.isString } ?: throw Refused("$key must be text.")
        return p.content.trim().takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.name(): String? = string("name")?.also {
        if (it.length > MAX_NAME || it.any { c -> c.isISOControl() }) throw Refused("name must be at most $MAX_NAME characters, on one line.")
    }

    private fun JsonObject.id(what: String, listTool: String): Long {
        val p = this["id"] as? JsonPrimitive
        return p?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toLongOrNull()
            ?: throw Refused("Give the id of the $what, as a string, from $listTool.")
    }

    private fun JsonObject.bool(key: String): Boolean? {
        val v = this[key] ?: return null
        return (v as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: throw Refused("$key must be true or false.")
    }

    private fun JsonObject.int(key: String, range: IntRange): Int? {
        val v = this[key] ?: return null
        return (v as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull?.takeIf { it in range } ?: throw Refused("$key must be a whole number from ${range.first} to ${range.last}.")
    }

    private fun JsonObject.date(key: String): LocalDate? = string(key)?.let {
        try { LocalDate.parse(it) } catch (_: DateTimeParseException) { throw Refused("$key must be a date as YYYY-MM-DD.") }
    }

    private fun JsonObject.currency(): String? = string("currency")?.uppercase()?.also {
        if (it !in CurrencyFormatter.getSupportedCurrencies()) throw Refused("PennyWise doesn't support the currency \"$it\". Use a three-letter code such as INR, USD or EUR.")
    }

    /** A positive amount, as typed: digits with an optional fraction, no more places than [currency] has. */
    private fun JsonObject.amount(key: String, currency: String): BigDecimal? = amountText(key, currency, allowZero = false)?.toBigDecimal()

    private fun JsonObject.amountText(key: String, currency: String, allowZero: Boolean): String? {
        val v = this[key] ?: return null
        val text = (v as? JsonPrimitive)?.content?.trim()?.takeIf { AMOUNT.matches(it) }
        val digits = MinorUnits.digits(currency)
        val value = text?.toBigDecimal()
        if (value == null || (value.signum() <= 0 && !(allowZero && value.signum() == 0))) {
            throw Refused("$key must be ${if (allowZero) "zero or more" else "a positive number"} like 1500.50, with no currency symbol or commas.")
        }
        if (value.stripTrailingZeros().scale() > digits) throw Refused("$key can have at most $digits decimal places in $currency.")
        return text
    }

    private fun periodName(p: BudgetPeriodType) = when (p) {
        BudgetPeriodType.WEEKLY -> "weekly"
        BudgetPeriodType.MONTHLY -> "monthly"
        BudgetPeriodType.CUSTOM -> "one_time"
    }

    /** In progress and missed are both "active" (as the app counts them): a missed goal is still saved toward and can have its deadline moved. */
    private fun statusName(s: GoalStatus) = when (s) {
        GoalStatus.IN_PROGRESS, GoalStatus.MISSED -> "active"
        GoalStatus.REACHED -> "reached"
        GoalStatus.ARCHIVED -> "archived"
    }

    private companion object {
        val BUDGET_KEYS = setOf("id", "name", "limit", "period", "week_start_day", "month_start_day", "start_date", "end_date", "rollover", "categories")
        val AMOUNT = Regex("""\d{1,15}(\.\d{1,12})?""")
        const val MAX_NAME = 100
        const val MAX_CATEGORIES = 50
        const val TYPE_BUCKET_NAME = "Investments" // the edit screen's type line for investment transactions
        const val DEFAULT_BUDGET_COLOR = "#1565C0" // the budget editor's default
        const val NO_ROLLOVER = "rollover is only for weekly or monthly spending limits."
    }
}
