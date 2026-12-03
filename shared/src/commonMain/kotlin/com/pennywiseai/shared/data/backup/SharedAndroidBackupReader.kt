package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.domain.goals.SavingsGoals
import com.pennywiseai.shared.domain.merchants.MerchantAliasNames
import com.pennywiseai.shared.domain.money.BudgetCycles
import com.pennywiseai.shared.domain.money.LinkedMovementKind
import com.pennywiseai.shared.domain.money.LinkedMovements
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.shared.domain.money.TransactionSplits
import com.pennywiseai.shared.domain.tags.Tags
import com.pennywiseai.shared.domain.trips.Trips
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** Read-only preflight for the Android v1.x wire format. Counts belong to the input, before local deduplication. */
data class SharedAndroidBackupPreview(
    val snapshot: SharedBackupSnapshot? = null,
    val madeAtEpochMillis: Long? = null,
    val skippedRows: Int = 0,
    val omittedDetails: Int = 0,
    val unsupportedSections: Map<String, Int> = emptyMap(),
    val error: String? = null
)

/** Parses Android wire data independently of Room and of the native iPhone backup format. */
object SharedAndroidBackupReader {
    fun parse(text: String, timeZoneId: String): SharedAndroidBackupPreview = try {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: error("Backup JSON must be an object")
        val format = root.string("_format")
        val database = root["database"] as? JsonObject
        when {
            format == null || database == null -> refused("This file is missing the Android backup header or database.")
            !FORMAT.matches(format) -> refused("This Android backup version is unsupported.")
            else -> {
                val zone = try {
                    TimeZone.of(timeZoneId)
                } catch (_: IllegalArgumentException) {
                    TimeZone.currentSystemDefault()
                }
                AndroidBackupConversion(database, zone).convert(root)
            }
        }
    } catch (_: IllegalArgumentException) {
        refused("This Android backup is damaged or unreadable.")
    } catch (_: IllegalStateException) {
        refused("This Android backup is damaged or unreadable.")
    }

    private fun refused(message: String) = SharedAndroidBackupPreview(error = "$message Nothing was imported.")

    private val FORMAT = Regex("""PennyWise Backup v1(\.\d+)*""")
}

private class AndroidBackupConversion(private val database: JsonObject, private val zone: TimeZone) {
    private var skipped = 0
    private var omitted = 0
    private val handledSections = mutableSetOf<String>()

    fun convert(root: JsonObject): SharedAndroidBackupPreview {
        val trips = rows("transaction_groups") { row -> row.id() to trip(row) }.distinctById()
        val tagNames = rows("tags") { row -> row.id() to requireNotNull(Tags.normalize(row.required("name"))) }.distinctById()
        val splitsByTransaction = rows("transaction_splits") { row -> row.id("transactionId") to row }.groupBy({ it.first }, { it.second })
        val tagsByTransaction = rows("transaction_tag_cross_refs") { row ->
            row.id("transactionId") to requireNotNull(tagNames[row.id("tagId")])
        }.groupBy({ it.first }, { it.second })
        val transactionsById = rows("transactions") { row ->
            row.id() to transaction(row, trips, splitsByTransaction, tagsByTransaction)
        }.distinctById()
        skipped += splitsByTransaction.filterKeys { it !in transactionsById }.values.sumOf { it.size }
        skipped += tagsByTransaction.filterKeys { it !in transactionsById }.values.sumOf { it.size }

        val categoryLimits = rows("budget_categories") { row -> row.id("budgetId") to row }.groupBy({ it.first }, { it.second })
        val budgets = rows("budgets") { row -> row.id() to budget(row, categoryLimits[row.id()].orEmpty()) }.distinctById()
        skipped += categoryLimits.filterKeys { it !in budgets }.values.sumOf { it.size }

        val contributions = rows("goal_contributions") { row -> row.id("goalId") to row }.groupBy({ it.first }, { it.second })
        val sourcePositions = transactionsById.entries.withIndex().associate { entry ->
            entry.value.key to IndexedValue(entry.index, entry.value.value)
        }
        val goals = rows("goals") { row ->
            row.id() to goal(row, contributions[row.id()].orEmpty(), sourcePositions)
        }.distinctById()
        skipped += contributions.filterKeys { it !in goals }.values.sumOf { it.size }

        val snapshot = SharedBackupSnapshot(
            categories = rows("categories", ::category),
            accounts = rows("account_balances", ::account),
            budgets = budgets.values.toList(),
            transactions = normalizeTransfers(transactionsById.values.toList()),
            goals = goals.values.toList(),
            loans = rows("loans", ::loan),
            trips = trips.values.toList(),
            extras = SharedBackupExtras(
                subscriptions = rows("subscriptions", ::subscription),
                cards = rows("cards", ::card),
                recurringTemplates = rows("recurring_transactions", ::recurringTemplate),
                merchantAliases = rows("merchant_aliases", ::merchantAlias)
            )
        )
        val unsupported = database.mapNotNull { (key, value) ->
            val size = when (value) {
                is JsonArray -> value.size
                is JsonObject -> if (value.isEmpty()) 0 else 1
                is JsonPrimitive -> if (value.contentOrNull == null) 0 else 1
            }
            (key to size).takeIf { key !in handledSections && size > 0 }
        }.toMap().toMutableMap()
        val receipts = (root["receipts"] as? JsonArray)?.size ?: 0
        if (receipts > 0) unsupported["receipts"] = receipts
        if ((root["preferences"] as? JsonObject)?.isNotEmpty() == true) unsupported["preferences"] = 1
        return SharedAndroidBackupPreview(
            snapshot = snapshot,
            madeAtEpochMillis = optional { moment(root.required("_created")) },
            skippedRows = skipped,
            omittedDetails = omitted,
            unsupportedSections = unsupported
        )
    }

    private fun category(row: JsonObject): SharedBackupCategory {
        if (row.hasAny("icon", "parentId", "isHidden")) omitted++
        return SharedBackupCategory(
            name = row.required("name"),
            colorHex = row.required("color"),
            isIncome = row.bool("isIncome"),
            isSystem = row.bool("isSystem"),
            displayOrder = row.primitive("displayOrder")?.intOrNull ?: 999
        )
    }

    private fun merchantAlias(row: JsonObject): SharedMerchantAliasEntity {
        val merchantName = row.required("merchantName").trim()
        val alias = requireNotNull(MerchantAliasNames.validatedAlias(row.required("alias")))
        return SharedMerchantAliasEntity(
            merchantKey = MerchantAliasNames.key(merchantName),
            merchantName = merchantName,
            alias = alias,
            updatedAtEpochMillis = row.string("updatedAt")?.let(::moment) ?: 0
        )
    }

    private fun account(row: JsonObject): SharedBackupAccount {
        require(row.primitive("profileId")?.longOrNull.let { it == null || it == PERSONAL_PROFILE_ID })
        val currency = row.currency()
        // Android stores opening entries and later snapshots separately. A reported
        // snapshot can be shown exactly on iOS without replaying pre-import rows.
        if (row.hasAny("transactionId", "creditLimit", "alias", "lowBalanceThreshold", "statementDay", "cardDueDay", "cardBillAmount") ||
            row.string("sourceType") == "OPENING"
        ) omitted++
        return SharedBackupAccount(
            bankName = row.required("bankName"),
            accountLast4 = row.string("accountLast4")?.accountSuffix().orEmpty(),
            balanceMinor = row.money("balance", currency),
            currency = currency,
            accountType = row.string("accountType"),
            isCreditCard = row.bool("isCreditCard"),
            updatedAtEpochMillis = moment(row.required("timestamp"))
        )
    }

    private fun subscription(row: JsonObject): SharedSubscriptionEntity {
        val currency = row.currency()
        require((row.string("direction") ?: "EXPENSE") == "EXPENSE")
        val state = row.string("state") ?: "ACTIVE"
        require(state in setOf("ACTIVE", "PAUSED", "CANCELLED"))
        if (row.hasAny("accountLast4", "lastPaidAt", "totalPayments") ||
            row.primitive("paymentsMade")?.intOrNull?.let { it > 0 } == true ||
            row.string("billingCycle")?.let { !it.equals("Monthly", ignoreCase = true) } == true
        ) omitted++
        val created = row.string("createdAt")?.let(::moment) ?: 0L
        return SharedSubscriptionEntity(
            merchantName = row.required("merchantName"),
            amountMinor = row.money("amount", currency).also { require(it >= 0) },
            nextPaymentEpochMillis = row.string("nextPaymentDate")?.let { date(it, zone) },
            state = state,
            bankName = row.string("bankName"),
            umn = row.string("umn"),
            category = row.string("category"),
            currency = currency,
            createdAtEpochMillis = created,
            updatedAtEpochMillis = row.string("updatedAt")?.let(::moment) ?: created
        )
    }

    private fun card(row: JsonObject): SharedCardEntity {
        val currency = row.currency()
        val created = row.string("createdAt")?.let(::moment) ?: 0L
        val type = row.string("cardType") ?: "CREDIT"
        require(type == "CREDIT" || type == "DEBIT")
        if (row.hasAny("nickname", "lastBalanceDate")) omitted++
        return SharedCardEntity(
            cardLast4 = row.required("cardLast4").accountSuffix(),
            cardType = type,
            bankName = row.required("bankName"),
            accountLast4 = row.string("accountLast4")?.accountSuffix(),
            isActive = row.bool("isActive", default = true),
            lastBalanceMinor = row.string("lastBalance")?.let { exactMinor(it, currency) },
            currency = currency,
            createdAtEpochMillis = created,
            updatedAtEpochMillis = row.string("updatedAt")?.let(::moment) ?: created
        )
    }

    private fun budget(row: JsonObject, limits: List<JsonObject>): SharedBackupBudget {
        val currency = row.currency()
        val period = row.required("periodType").lowercase()
        val group = row.string("groupType") ?: "LIMIT"
        require(period in setOf("weekly", "monthly", "custom") && group in setOf("LIMIT", "TARGET", "EXPECTED"))
        val start = LocalDate.parse(row.required("startDate"))
        val end = LocalDate.parse(row.required("endDate"))
        require(end >= start)
        if (row.hasAny("includeAllCategories")) omitted++
        val anchor = when (period) {
            "weekly" -> row.primitive("weekStartDay")?.intOrNull ?: 1
            "monthly" -> row.primitive("monthStartDay")?.intOrNull ?: 1
            else -> null
        }.takeIf { BudgetCycles.supportsAnchor(period, it) }
        val rollover = row.string("rolloverSince")?.takeIf { row.bool("rolloverEnabled") && anchor != null && group == "LIMIT" }
            ?.let { date(it, zone) }
        val categories = validRows(limits) { item ->
            if (item.hasAny("matchType")) omitted++
            SharedBackupBudgetCategory(item.required("categoryName"), item.moneyOrZero("budgetAmount", currency).also { require(it >= 0) })
        }
        val unique = categories.distinctBy { it.categoryName }
        skipped += categories.size - unique.size
        return SharedBackupBudget(
            name = row.required("name"),
            limitMinor = row.money("limitAmount", currency).also { require(it >= 0) },
            periodType = period,
            groupType = group,
            currency = currency,
            isActive = row.bool("isActive", default = true),
            startEpochMillis = start.atStartOfDayIn(zone).toEpochMilliseconds(),
            endEpochMillis = end.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds(),
            categoryLimits = unique,
            repeatAnchor = anchor,
            rolloverSinceEpochMillis = rollover,
            weekendRegion = when (zone.id) {
                "Asia/Amman" -> "JO"
                "Asia/Riyadh" -> "SA"
                "Asia/Baghdad" -> "IQ"
                "Asia/Gaza", "Asia/Hebron" -> "PS"
                "Asia/Tehran" -> "IR"
                "Asia/Kabul" -> "AF"
                "Africa/Cairo" -> "EG"
                "Asia/Dhaka" -> "BD"
                else -> ""
            }
        )
    }

    private fun recurringTemplate(row: JsonObject): SharedRecurringTemplateEntity {
        val currency = row.currency()
        val merchant = row.required("merchantName")
        val due = SharedRecurringTemplateEntity.canonicalDate(row.required("nextDueDate"))
        require(due != null)
        val created = row.string("createdAt")
        if (row.primitive("profileId")?.longOrNull?.let { it != PERSONAL_PROFILE_ID } == true) omitted++
        return SharedRecurringTemplateEntity(
            uid = row.string("uid") ?: row.androidId("recurring", created.orEmpty(), merchant),
            merchantName = merchant,
            amountMinor = row.money("amount", currency),
            currency = currency,
            category = row.string("category") ?: "Others",
            transactionType = row.string("transactionType") ?: "EXPENSE",
            cadence = row.string("frequency") ?: "MONTHLY",
            dayOfMonth = row.primitive("dayOfMonth")?.intOrNull ?: due.day,
            nextDueDate = due.toString(),
            bankName = row.string("bankName"),
            accountLast4 = row.string("accountLast4"),
            note = row.string("note"),
            isActive = false,
            updatedAtEpochMillis = row.string("updatedAt")?.let(::moment) ?: 0L
        ).also { require(it.valid()) }
    }

    private fun trip(row: JsonObject): SharedBackupTrip {
        val name = row.required("name")
        val start = row.string("tripStart")?.let { date(it.substringBefore('T'), TimeZone.UTC) }
        val end = row.string("tripEnd")?.let { date(it.substringBefore('T'), TimeZone.UTC) }
        // Android's open-ended trips still import their explicit membership.
        // iOS groups can have no dates or two dates, so do not invent a last day.
        val openEnded = start != null && end == null
        if (openEnded) omitted++
        val first = start.takeUnless { openEnded }
        require(Trips.tripProblem(name, first, end) == null)
        val created = row.string("createdAt")
        return SharedBackupTrip(
            uid = row.androidId("trip", created.orEmpty(), name),
            name = name,
            note = row.string("note"),
            startEpochMillis = first,
            endEpochMillis = end,
            createdAtEpochMillis = created?.let(::moment) ?: start ?: 0L
        )
    }

    private fun transaction(
        row: JsonObject,
        trips: Map<Long, SharedBackupTrip>,
        splits: Map<Long, List<JsonObject>>,
        tags: Map<Long, List<String>>
    ): SharedBackupTransaction {
        require(!row.bool("isDeleted"))
        val id = row.id()
        val currency = row.currency()
        val type = row.required("transactionType")
        require(SharedTransactionType.entries.any { it.name == type })
        val amount = row.money("amount", currency)
        require(amount >= 0)
        val dateTime = moment(row.required("dateTime"))
        val hash = row.required("transactionHash")
        val splitRows = splits[id].orEmpty()
        val parts = validRows(splitRows) { SharedTransactionSplit(it.required("category"), it.money("amount", currency)) }
        val usableParts = parts.takeIf { it.size == splitRows.size && TransactionSplits.problem(amount, it) == null }
        if (usableParts == null) skipped += parts.size
        val groupId = row.primitive("groupId")?.longOrNull
        val tripUid = trips[groupId]?.uid.takeIf { Trips.canJoin(type) }
        val pair = row.string("transferPairId")?.takeIf { type == "TRANSFER" }
        val from = row.matchesAccount("fromAccount", "fromBankName")
        val to = row.matchesAccount("toAccount", "toBankName")
        val budgetImpact = row.string("budgetImpactType")
        val androidRefund = type == "INCOME" && budgetImpact == "DEDUCT_SPENT"
        if (row.hasAny("loanId", "reimbursedById", "receiptPath", "isRecurring") ||
            (row.string("budgetCategory")?.let { !androidRefund || it != row.string("category") } == true) ||
            (budgetImpact != null && !androidRefund) ||
            (groupId != null && tripUid == null) ||
            row.primitive("profileId")?.longOrNull?.let { it != PERSONAL_PROFILE_ID } == true ||
            (type == "TRANSFER" && pair == null && row.hasAny("fromAccount", "toAccount"))
        ) omitted++
        return SharedBackupTransaction(
            merchantName = row.string("merchantName") ?: "Unknown Merchant",
            category = row.string("category") ?: "Others",
            amountMinor = amount,
            currency = currency,
            transactionType = type,
            occurredAtEpochMillis = dateTime,
            note = row.string("description"),
            bankName = row.string("bankName"),
            accountLast4 = row.string("accountNumber")?.accountSuffix(),
            transactionHash = hash,
            reference = row.string("reference"),
            balanceAfterMinor = row.string("balanceAfter")?.let { exactMinor(it, currency) },
            isRefund = row.bool("isRefund") || androidRefund,
            excludedFromAnalytics = row.bool("excludedFromAnalytics"),
            splits = usableParts.orEmpty(),
            transferPairId = pair,
            isTransferIn = to && !from,
            tags = tags[id].orEmpty(),
            tripUid = tripUid,
            reimbursementStatus = row.string("reimbursementStatus")
        )
    }

    private fun normalizeTransfers(rows: List<SharedBackupTransaction>): List<SharedBackupTransaction> {
        val invalid = rows.filter { it.transferPairId != null }
            .groupBy { it.transferPairId }
            .filterValues { legs ->
                legs.size != 2 || legs.count { it.isTransferIn } != 1 ||
                    legs[0].amountMinor != legs[1].amountMinor || legs[0].currency != legs[1].currency
            }.keys
        omitted += invalid.size
        return rows.map { row ->
            if (row.transferPairId in invalid) row.copy(transferPairId = null, isTransferIn = false) else row
        }
    }

    private fun goal(
        row: JsonObject,
        contributions: List<JsonObject>,
        sources: Map<Long, IndexedValue<SharedBackupTransaction>>
    ): SharedBackupGoal {
        val currency = row.currency()
        val name = row.required("name")
        val target = row.money("targetAmount", currency)
        val saved = row.moneyOrZero("alreadySaved", currency)
        val created = row.string("createdAt")
        require(SavingsGoals.goalProblem(name, target, currency, saved) == null)
        val entries = validRows(contributions) { item ->
            val amount = item.money("amount", currency)
            require(amount != 0L)
            val source = item.primitive("transactionId")?.longOrNull?.let { sources[it] }
            val originalCurrency = item.string("originalCurrency")
            val originalAmount = item.string("originalAmount")
            val linked = source?.takeIf {
                amount > 0 && amount <= it.value.amountMinor &&
                    LinkedMovements.eligible(LinkedMovementKind.GOAL, it.value.transactionType, it.value.isRefund, it.value.currency, currency) &&
                    (originalCurrency == null || originalCurrency.equals(currency, ignoreCase = true)) &&
                    (originalAmount == null || optional { exactMinor(originalAmount, currency) } == amount)
            }
            if (linked == null && item.hasAny("transactionId", "originalCurrency")) omitted++
            val whenMade = item.required("date")
            SharedBackupGoalContribution(
                uid = item.string("uid") ?: item.androidId("goal-contribution", whenMade, amount.toString()),
                amountMinor = amount,
                occurredAtEpochMillis = date(whenMade, zone),
                note = item.string("note"),
                sourceTransactionIndex = linked?.index
            )
        }
        require(SavingsGoals.savedProblem(SavingsGoals.savedMinor(saved, entries.map { it.amountMinor })) == null)
        return SharedBackupGoal(
            uid = row.string("uid") ?: row.androidId("goal", created.orEmpty(), name),
            name = name,
            targetMinor = target,
            currency = currency,
            alreadySavedMinor = saved,
            dueEpochMillis = row.string("dueDate")?.let { date(it, zone) },
            isArchived = row.bool("isArchived"),
            createdAtEpochMillis = created?.let(::moment) ?: 0L,
            contributions = entries
        )
    }

    private fun loan(row: JsonObject): SharedBackupLoan {
        val currency = row.currency()
        val name = row.required("personName")
        val original = row.money("originalAmount", currency)
        val remaining = row.money("remainingAmount", currency)
        val direction = row.required("direction")
        require(direction in setOf("LENT", "BORROWED") && original > 0 && remaining in 0..original)
        val created = row.string("createdAt")
        val date = created?.let(::moment) ?: 0L
        val uid = row.androidId("loan", created.orEmpty(), name)
        // Android records the remaining principal and loan links, not iOS-style payments.
        // One brought-forward amount retains the outstanding total without inventing payment dates.
        val payments = if (original == remaining) emptyList() else {
            omitted++
            listOf(SharedBackupLoanPayment("$uid:paid", original - remaining, date, "Balance brought forward from Android"))
        }
        return SharedBackupLoan(uid, name, direction, original, currency, row.string("note"), date, date, payments)
    }

    private fun moment(value: String): Long = LocalDateTime.parse(value).toInstant(zone).toEpochMilliseconds()

    private fun <T> rows(section: String, convert: (JsonObject) -> T): List<T> {
        handledSections += section
        val value = database[section] ?: return emptyList()
        val array = value as? JsonArray ?: run {
            skipped++
            return emptyList()
        }
        return array.mapNotNull { entry ->
            val row = entry as? JsonObject
            if (row == null) {
                skipped++
                null
            } else {
                checked { convert(row) }
            }
        }
    }

    private fun <T> validRows(rows: List<JsonObject>, convert: (JsonObject) -> T): List<T> =
        rows.mapNotNull { checked { convert(it) } }

    private inline fun <T> checked(block: () -> T): T? {
        val skippedBefore = skipped
        val omittedBefore = omitted
        val value = optional(block)
        if (value == null) {
            skipped = skippedBefore + 1
            omitted = omittedBefore
        }
        return value
    }

    private fun <T> List<Pair<Long, T>>.distinctById(): Map<Long, T> = buildMap {
        for ((id, value) in this@distinctById) {
            if (containsKey(id)) skipped++ else put(id, value)
        }
    }
}

private const val PERSONAL_PROFILE_ID = 1L

private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
private fun JsonObject.string(key: String): String? = primitive(key)?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonObject.required(key: String): String = requireNotNull(string(key))
private fun JsonObject.id(key: String = "id"): Long = requireNotNull(primitive(key)?.longOrNull?.takeIf { it > 0 })
private fun JsonObject.bool(key: String, default: Boolean = false): Boolean = primitive(key)?.booleanOrNull ?: default
private fun JsonObject.currency(): String = (string("currency") ?: "INR").trim().uppercase().also {
    require(it.length == 3 && it.all { letter -> letter in 'A'..'Z' })
}
private fun JsonObject.money(key: String, currency: String): Long = exactMinor(required(key), currency)
private fun JsonObject.moneyOrZero(key: String, currency: String): Long = string(key)?.let { exactMinor(it, currency) } ?: 0
private fun JsonObject.hasAny(vararg keys: String): Boolean = keys.any { string(it)?.let { value -> value != "false" } == true }
private fun JsonObject.matchesAccount(account: String, bank: String): Boolean {
    val route = primitive(account)?.takeIf { it.isString }?.contentOrNull ?: return false
    val own = primitive("accountNumber")?.takeIf { it.isString }?.contentOrNull ?: return false
    if (route != own) return false
    val routeBank = string(bank)
    return if (route.isBlank()) {
        route.isEmpty() && routeBank != null && routeBank == string("bankName")
    } else {
        routeBank == null || routeBank == string("bankName")
    }
}

private fun JsonObject.androidId(kind: String, date: String, name: String): String =
    if (date.isBlank()) "android:$kind:${id()}:name:$name" else "android:$kind:${id()}:created:$date"

private fun String.accountSuffix(): String = if (all { it in '0'..'9' }) takeLast(4) else this

private fun date(value: String, zone: TimeZone): Long = LocalDate.parse(value).atStartOfDayIn(zone).toEpochMilliseconds()

private val amountPattern = Regex("""-?[0-9]+(?:\.[0-9]+)?""")

private fun exactMinor(amount: String, currency: String): Long {
    require(amountPattern.matches(amount))
    val digits = MinorUnits.digits(currency)
    val fraction = amount.substringAfter('.', "")
    require(fraction.drop(digits).all { it == '0' })
    // Scale the decimal as text to retain the full signed Long range without rounding.
    val whole = amount.removePrefix("-").substringBefore('.')
    val scaled = (whole + fraction.take(digits).padEnd(digits, '0')).trimStart('0').ifEmpty { "0" }
    val sign = if (amount.startsWith('-')) "-" else ""
    return requireNotNull((sign + scaled).toLongOrNull())
}

private inline fun <T> optional(block: () -> T): T? = try {
    block()
} catch (_: IllegalArgumentException) {
    null
}
