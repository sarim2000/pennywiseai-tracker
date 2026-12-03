package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.domain.cards.CardStatements
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.shared.domain.money.SubscriptionCadence
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.absoluteValue
import kotlin.time.Instant

/** Android v1.3 representations of platform-compatible planning records. */
internal class SharedAndroidPlanningExport(
    private val snapshot: SharedBackupSnapshot,
    private val zone: TimeZone,
    private val madeAt: String,
    private val exportedHashes: Map<Long, String>,
    private val omit: (String, Int) -> Unit
) {
    private val trips = snapshot.trips.orEmpty().distinctBy { it.uid }
    private val groupIds = trips.mapIndexed { index, trip -> trip.uid to index.toLong() + 1 }.toMap()
    private val loanExport by lazy { SharedAndroidLoanExport(snapshot, zone, exportedHashes.keys, omit) }

    fun transactionGroup(uid: String): Long? = groupIds[uid]

    fun loanRepayment(transactionId: Long): AndroidExportLoanRepayment? = loanExport.repayments[transactionId]

    val loanRepaymentCount: Int get() = loanExport.repayments.size

    var adjustedBudgetBucketLabels: Int = 0
        private set

    fun sections(): Map<String, List<JsonObject>> {
        val (budgets, limits) = budgets()
        val (goals, contributions) = goals()
        val exclusions = tripExclusions()
        val rates = snapshot.extras?.manualExchangeRates.orEmpty()
        val pairCounts = rates.groupingBy { it.pair }.eachCount()
        val rateRows = rates.filter { pairCounts[it.pair] == 1 }.mapNotNull { it.androidBackupRow(zone) }
        omit("unrepresentable manual exchange rates", rates.size - rateRows.size)
        omit("duplicate transaction groups", snapshot.trips.orEmpty().size - trips.size)
        omit("reported available credit", snapshot.extras?.cards.orEmpty().count { it.reportedCredit != null })
        omit("card statement payment links", snapshot.extras?.cardStatementPayments.orEmpty().size)
        omit("active state for scheduled income on Android", snapshot.extras?.subscriptions.orEmpty().count {
            it.direction == "INCOME" && it.state == "ACTIVE"
        })
        return linkedMapOf(
            "account_balances" to accounts(),
            "budgets" to budgets,
            "budget_categories" to limits,
            "transaction_groups" to trips.mapIndexed { index, trip ->
                buildJsonObject {
                    put("id", index.toLong() + 1)
                    put("name", trip.name)
                    trip.note?.let { put("note", it) }
                    trip.startEpochMillis?.let { put("tripStart", "${day(it, TimeZone.UTC)}T00:00:00") }
                    trip.endEpochMillis?.let { put("tripEnd", "${day(it, TimeZone.UTC)}T23:59:59") }
                    timestamps(trip.createdAtEpochMillis)
                }
            },
            "trip_exclusions" to exclusions,
            "exchange_rates" to rateRows,
            "goals" to goals,
            "goal_contributions" to contributions,
            "loans" to loanExport.loans,
            "loan_shares" to loanExport.shares,
            "subscriptions" to subscriptions(),
            "cards" to cards(),
            "recurring_transactions" to templates(),
            "merchant_aliases" to aliases(),
            "merchant_mappings" to merchantMappings(),
            "rules" to rules()
        ).filterValues { it.isNotEmpty() }
    }

    private fun tripExclusions(): List<JsonObject> {
        val groups = snapshot.trips.orEmpty()
        val uidCounts = groups.groupingBy { it.uid }.eachCount()
        val hashPositions = snapshot.transactions.withIndex().mapNotNull { (index, row) ->
            row.transactionHash?.takeIf { it.isNotBlank() }?.let { it to index }
        }.groupBy({ it.first }, { it.second })
        val seen = mutableSetOf<Pair<Long, String>>()
        return groups.flatMap { group ->
            val groupId = groupIds[group.uid]?.takeIf {
                uidCounts[group.uid] == 1 && group.uid.isNotBlank() && group.startEpochMillis != null
            }
            group.exclusions.mapNotNull { exclusion ->
                val sourceHash = exclusion.transactionHash
                val sourceIndex = exclusion.sourceTransactionIndex
                val position = when {
                    sourceIndex != null && sourceHash == null -> sourceIndex
                    sourceIndex == null && sourceHash != null -> hashPositions[sourceHash]?.singleOrNull()
                    else -> null
                }
                val exportedHash = position?.let { exportedHashes[it.toLong() + 1] }
                val transaction = position?.let(snapshot.transactions::getOrNull)
                val known = transaction != null && transaction.tripUid != group.uid &&
                    (sourceHash == null || sourceHash == exportedHash)
                if (groupId == null || exportedHash == null || !known || !seen.add(groupId to exportedHash)) {
                    omit("unrepresentable trip exclusions", 1)
                    return@mapNotNull null
                }
                buildJsonObject {
                    put("groupId", groupId)
                    put("transactionHash", exportedHash)
                }
            }
        }
    }

    private fun accounts(): List<JsonObject> {
        val cardSettings = snapshot.extras?.cards.orEmpty()
            .filter { it.cardType == "CREDIT" && it.statementSettings.hasSettings }
            .associate { Triple(it.bankName, it.cardLast4, it.currency) to it.statementSettings }
        val recordedCards = snapshot.accounts.filter { it.isCreditCard }
            .mapTo(mutableSetOf()) { Triple(it.bankName, it.accountLast4, it.currency) }
        omit("card settings without a balance checkpoint", cardSettings.keys.count { it !in recordedCards })
        val unrepresentableDates = cardSettings.filter { (key, settings) ->
            val date = settings.statementDateEpochMillis
            val statementDay = settings.statementDay
            key in recordedCards && date != null && statementDay != null && CardStatements.latestStatement(date, statementDay) != date
        }.keys
        omit("manually dated card statements", unrepresentableDates.size)
        return snapshot.accounts.mapIndexed { index, account ->
            // Android derives accounts differently. Preserve the saved balance without replaying
            // the exported ledger from the iPhone's opening amount.
            if (account.openingBalanceMinor != null) omit("iPhone opening balance links", 1)
            buildJsonObject {
                put("id", index.toLong() + 1)
                put("bankName", account.bankName)
                put("accountLast4", account.accountLast4)
                putMoney("balance", account.balanceMinor, account.currency)
                put("timestamp", androidLocalMoment(account.updatedAtEpochMillis, zone))
                put("sourceType", "MANUAL")
                put("currency", account.currency)
                put("isCreditCard", account.isCreditCard)
                account.accountType?.let { put("accountType", it) }
                account.lowBalanceThresholdMinor?.let { putMoney("lowBalanceThreshold", it, account.currency) }
                put("createdAt", madeAt)
                if (account.isCreditCard) {
                    val key = Triple(account.bankName, account.accountLast4, account.currency)
                    cardSettings[key]?.let { settings ->
                        settings.creditLimitMinor?.let { putMoney("creditLimit", it, account.currency) }
                        settings.statementDay?.let { put("statementDay", it) }
                        settings.dueDay?.let { put("cardDueDay", it) }
                        if (key !in unrepresentableDates) {
                            settings.statementAmountMinor?.let { putMoney("cardBillAmount", it, account.currency) }
                            settings.statementDateEpochMillis?.let { put("cardBillAsOf", "${day(it, TimeZone.UTC)}T12:00:00") }
                        }
                    }
                }
            }
        }
    }

    private fun budgets(): Pair<List<JsonObject>, List<JsonObject>> {
        val categories = mutableListOf<JsonObject>()
        val budgets = snapshot.budgets.mapIndexedNotNull { index, budget ->
            val id = index.toLong() + 1
            val period = budget.periodType.uppercase()
            val group = budget.groupType.uppercase()
            if (period !in setOf("WEEKLY", "MONTHLY", "CUSTOM") || group !in setOf("LIMIT", "TARGET", "EXPECTED") ||
                budget.startEpochMillis >= budget.endEpochMillis
            ) {
                omit("unsupported budgets", 1)
                return@mapIndexedNotNull null
            }
            val supported = budget.categoryLimits.filter {
                it.matchType == null || it.matchType == INVESTMENT_BUDGET_TYPE
            }
            omit("unsupported transaction-type budget buckets", budget.categoryLimits.size - supported.size)
            val valid = supported.filter { it.matchType == null || (it.categoryName.isNotBlank() && it.limitMinor >= 0) }
            omit("invalid transaction-type budget buckets", supported.size - valid.size)
            val unique = valid.distinctBy { it.bucketKey }
            omit("duplicate budget buckets", valid.size - unique.size)
            if (budget.categoryLimits.isNotEmpty() && unique.isEmpty()) {
                omit("budgets without supported buckets", 1)
                return@mapIndexedNotNull null
            }
            val ordinaryNames = unique.filter { it.matchType == null }.mapTo(mutableSetOf()) { it.categoryName }
            unique.forEach { limit ->
                val label = if (limit.matchType == null) limit.categoryName else androidTypedBudgetLabel(limit.categoryName, ordinaryNames)
                if (label != limit.categoryName) adjustedBudgetBucketLabels++
                categories += buildJsonObject {
                    put("id", categories.size.toLong() + 1)
                    put("budgetId", id)
                    put("categoryName", label)
                    putMoney("budgetAmount", limit.limitMinor, budget.currency)
                    limit.matchType?.let { put("matchType", it) }
                    if (limit.categoryName == INVESTMENT_BUDGET_LABEL && label != limit.categoryName) {
                        put(IOS_ORIGINAL_BUDGET_CATEGORY, limit.categoryName)
                    }
                }
            }
            buildJsonObject {
                put("id", id)
                put("name", budget.name)
                putMoney("limitAmount", budget.limitMinor, budget.currency)
                put("currency", budget.currency)
                // Older iPhone budgets can have a fixed weekly/monthly range.
                put("periodType", if (budget.repeatAnchor == null) "CUSTOM" else period)
                put("groupType", group)
                put("isActive", budget.isActive)
                put("includeAllCategories", unique.isEmpty())
                put("startDate", day(budget.startEpochMillis).toString())
                put("endDate", day(budget.endEpochMillis - 1).toString())
                if (period == "WEEKLY") budget.repeatAnchor?.let { put("weekStartDay", it) }
                if (period == "MONTHLY") budget.repeatAnchor?.let { put("monthStartDay", it) }
                budget.rolloverSinceEpochMillis?.takeIf { budget.repeatAnchor != null && group == "LIMIT" }?.let {
                    put("rolloverEnabled", true)
                    put("rolloverSince", day(it).toString())
                }
                put("createdAt", madeAt)
                put("updatedAt", madeAt)
            }
        }
        return budgets to categories
    }

    private fun goals(): Pair<List<JsonObject>, List<JsonObject>> {
        val contributions = mutableListOf<JsonObject>()
        val goals = snapshot.goals.orEmpty().mapIndexedNotNull { index, goal ->
            val id = index.toLong() + 1
            // Android requires a due date. A fabricated date would change the user's goal.
            val due = goal.dueEpochMillis
            if (due == null) {
                omit("goals without an Android-compatible due date", 1)
                omit("contributions to goals without a due date", goal.contributions.size)
                return@mapIndexedNotNull null
            }
            goal.contributions.forEach { contribution ->
                contributions += buildJsonObject {
                    put("id", contributions.size.toLong() + 1)
                    put("uid", contribution.uid)
                    put("goalId", id)
                    putMoney("amount", contribution.amountMinor, goal.currency)
                    put("date", day(contribution.occurredAtEpochMillis).toString())
                    contribution.note?.let { put("note", it) }
                    contribution.sourceTransactionIndex?.let { position ->
                        val transactionId = position.toLong() + 1
                        if (transactionId in exportedHashes) {
                            put("transactionId", transactionId)
                            putMoney("originalAmount", contribution.amountMinor, goal.currency)
                            put("originalCurrency", goal.currency)
                        } else {
                            omit("goal links to transactions outside the export", 1)
                        }
                    }
                    timestamps(contribution.occurredAtEpochMillis)
                }
            }
            buildJsonObject {
                put("id", id)
                put("uid", goal.uid)
                put("name", goal.name)
                putMoney("targetAmount", goal.targetMinor, goal.currency)
                putMoney("alreadySaved", goal.alreadySavedMinor, goal.currency)
                put("currency", goal.currency)
                put("dueDate", day(due).toString())
                put("isArchived", goal.isArchived)
                timestamps(goal.createdAtEpochMillis)
            }
        }
        return goals to contributions
    }

    private fun subscriptions(): List<JsonObject> = snapshot.extras?.subscriptions.orEmpty().mapIndexed { index, sub ->
        buildJsonObject {
            put("id", index.toLong() + 1)
            put("merchantName", sub.merchantName)
            putMoney("amount", sub.amountMinor, sub.currency)
            put("currency", sub.currency)
            put("nextPaymentDate", sub.nextPaymentEpochMillis?.let { day(it).toString() })
            if (sub.direction == "INCOME") {
                // Android generates deposits for ACTIVE income schedules, including missed periods.
                put("direction", "INCOME")
                put("state", if (sub.state == "ENDED" || sub.state == "CANCELLED") "ENDED" else "HIDDEN")
                when (SubscriptionCadence.parse(sub.billingCadence)) {
                    SubscriptionCadence.WEEKLY -> put("billingCycle", "Weekly")
                    SubscriptionCadence.MONTHLY -> put("billingCycle", "Monthly")
                    SubscriptionCadence.QUARTERLY -> put("billingCycle", "Quarterly")
                    SubscriptionCadence.SEMI_ANNUAL -> put("billingCycle", "Semi-Annual")
                    SubscriptionCadence.ANNUAL -> put("billingCycle", "Annual")
                    null -> Unit
                }
                sub.accountLast4?.let { put("accountLast4", it) }
            } else {
                put("state", sub.state)
                sub.umn?.let { put("umn", it) }
            }
            sub.bankName?.let { put("bankName", it) }
            sub.category?.let { put("category", it) }
            timestamps(sub.createdAtEpochMillis, sub.updatedAtEpochMillis)
        }
    }

    private fun cards(): List<JsonObject> = snapshot.extras?.cards.orEmpty().mapIndexed { index, card ->
        buildJsonObject {
            put("id", index.toLong() + 1)
            put("cardLast4", card.cardLast4)
            put("cardType", card.cardType)
            put("bankName", card.bankName)
            put("isActive", card.isActive)
            put("currency", card.currency)
            card.accountLast4?.let { put("accountLast4", it) }
            card.lastBalanceMinor?.let { putMoney("lastBalance", it, card.currency) }
            timestamps(card.createdAtEpochMillis, card.updatedAtEpochMillis)
        }
    }

    private fun templates(): List<JsonObject> = snapshot.extras?.recurringTemplates.orEmpty().mapIndexedNotNull { index, template ->
        if (template.cadence !in setOf("DAILY", "WEEKLY", "MONTHLY")) {
            omit("unsupported recurring schedules", 1)
            return@mapIndexedNotNull null
        }
        buildJsonObject {
            put("id", index.toLong() + 1)
            put("uid", template.uid)
            put("merchantName", template.merchantName)
            putMoney("amount", template.amountMinor, template.currency)
            put("currency", template.currency)
            put("category", template.category)
            put("transactionType", template.transactionType)
            put("frequency", template.cadence)
            put("dayOfMonth", template.dayOfMonth)
            put("nextDueDate", template.nextDueDate)
            // The user explicitly enables the template after moving to the other device.
            put("isActive", false)
            template.bankName?.let { put("bankName", it) }
            template.accountLast4?.let { put("accountLast4", it) }
            template.note?.let { put("note", it) }
            timestamps(template.updatedAtEpochMillis)
        }
    }

    private fun aliases(): List<JsonObject> = snapshot.extras?.merchantAliases.orEmpty().map { alias ->
        buildJsonObject {
            put("merchantName", alias.merchantName)
            put("alias", alias.alias)
            timestamps(alias.updatedAtEpochMillis)
        }
    }

    private fun merchantMappings(): List<JsonObject> = snapshot.extras?.merchantMappings.orEmpty().map { mapping ->
        buildJsonObject {
            put("merchantName", mapping.merchantName)
            put("category", mapping.category)
            timestamps(mapping.createdAtEpochMillis, mapping.updatedAtEpochMillis)
        }
    }

    private fun rules(): List<JsonObject> = snapshot.extras?.rules.orEmpty().mapNotNull { stored ->
        val rule = stored.forPortableAndroidExport()
        if (rule == null) {
            omit("rules without Android-compatible conditions and actions", 1)
            return@mapNotNull null
        }
        buildJsonObject {
            put("id", rule.id)
            put("name", rule.name)
            put("description", rule.description)
            put("priority", rule.priority)
            put("conditions", rule.conditionsJson)
            put("actions", rule.actionsJson)
            put("isActive", rule.isActive)
            put("isSystemTemplate", rule.isSystemTemplate)
            timestamps(rule.createdAtEpochMillis, rule.updatedAtEpochMillis)
        }
    }

    private fun JsonObjectBuilder.timestamps(created: Long, updated: Long = created) {
        put("createdAt", androidLocalMoment(created, zone))
        put("updatedAt", androidLocalMoment(updated, zone))
    }

    private fun day(epochMillis: Long, timeZone: TimeZone = zone): LocalDate =
        Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(timeZone).date

    private fun JsonObjectBuilder.putMoney(key: String, amount: Long, currency: String) {
        put(key, androidPlainMinor(amount, currency))
    }
}

internal fun androidLocalMoment(epochMillis: Long, zone: TimeZone): String {
    val date = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(zone).toString()
    return if (date.substringAfter('T').length == 5) "$date:00" else date
}

/** Separating whole and fractional magnitudes handles Long.MIN_VALUE without overflow. */
internal fun androidPlainMinor(amount: Long, currency: String): String {
    val factor = MinorUnits.factor(currency)
    val sign = if (amount < 0) "-" else ""
    val whole = (amount / factor).absoluteValue
    val fraction = (amount % factor).absoluteValue.toString().padStart(MinorUnits.digits(currency), '0')
    return "$sign$whole.$fraction"
}
