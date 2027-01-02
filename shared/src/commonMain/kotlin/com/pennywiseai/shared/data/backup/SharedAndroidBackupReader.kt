package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantAliasEntity
import com.pennywiseai.shared.data.local.entity.SharedMerchantMappingEntity
import com.pennywiseai.shared.data.local.entity.SharedRecurringTemplateEntity
import com.pennywiseai.shared.data.local.entity.SharedSubscriptionEntity
import com.pennywiseai.shared.data.local.entity.accountSupportsLowBalanceAlert
import com.pennywiseai.shared.data.model.SharedTransactionSplit
import com.pennywiseai.shared.data.model.SharedTransactionType
import com.pennywiseai.shared.domain.cards.CardStatementSettings
import com.pennywiseai.shared.domain.cards.CardStatements
import com.pennywiseai.shared.domain.goals.SavingsGoals
import com.pennywiseai.shared.domain.merchants.MerchantAliasNames
import com.pennywiseai.shared.domain.money.BudgetCycles
import com.pennywiseai.shared.domain.money.LinkedMovementKind
import com.pennywiseai.shared.domain.money.LinkedMovements
import com.pennywiseai.shared.domain.money.MinorUnits
import com.pennywiseai.shared.domain.money.SubscriptionCadence
import com.pennywiseai.shared.domain.money.TransactionSplits
import com.pennywiseai.shared.domain.tags.Tags
import com.pennywiseai.shared.domain.trips.Trips
import com.pennywiseai.shared.domain.usecase.TaughtBankSms
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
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
    val error: String? = null,
    val receipts: List<SharedAndroidBackupReceipt> = emptyList(),
    val taughtTemplates: String? = null,
    val sourceProfile: SharedAndroidSourceProfile? = null,
    val excludedSections: Map<String, Int> = emptyMap(),
    val includesShared: Boolean = false
) {
    fun droppingReceiptPayload(): SharedAndroidBackupPreview =
        if (receipts.isEmpty()) this else copy(receipts = emptyList())
}

/** Attachment for a zero-based transaction position in the converted snapshot. */
data class SharedAndroidBackupReceipt(
    val transactionIndex: Int,
    val dataBase64: String
)

data class SharedAndroidBackupInspection(val source: SharedAndroidBackupSource? = null, val error: String? = null)

/** Keeps preflight and the user's profile selection tied to the same decoded file. */
class SharedAndroidBackupSource internal constructor(root: JsonObject, database: JsonObject) {
    private val index = AndroidBackupProfileIndex(root, database)
    val profiles: List<SharedAndroidSourceProfile> get() = index.profiles
    val requiresProfileSelection: Boolean get() = profiles.size > 1

    fun preview(profileId: Long, includeShared: Boolean, timeZoneId: String): SharedAndroidBackupPreview = try {
        val profile = profiles.singleOrNull { it.id == profileId }
        if (profile == null) {
            refusedAndroidBackup("Choose an Android profile from this file.")
        } else {
            val selection = index.select(profile, includeShared)
            val zone = try {
                TimeZone.of(timeZoneId)
            } catch (_: IllegalArgumentException) {
                TimeZone.currentSystemDefault()
            }
            val database = selection.root.getValue("database") as JsonObject
            AndroidBackupConversion(database, zone).convert(selection.root).copy(
                sourceProfile = selection.profile,
                excludedSections = selection.excluded,
                includesShared = selection.includesShared
            )
        }
    } catch (_: IllegalArgumentException) {
        refusedAndroidBackup("This Android backup is damaged or unreadable.")
    } catch (_: IllegalStateException) {
        refusedAndroidBackup("This Android backup is damaged or unreadable.")
    }
}

/** Parses Android wire data independently of Room and of the native iPhone backup format. */
object SharedAndroidBackupReader {
    fun parse(text: String, timeZoneId: String): SharedAndroidBackupPreview {
        val inspection = inspect(text)
        val source = inspection.source ?: return SharedAndroidBackupPreview(error = inspection.error)
        return if (source.requiresProfileSelection) {
            refusedAndroidBackup("Choose which Android profile to import.")
        } else {
            source.preview(source.profiles.single().id, includeShared = true, timeZoneId)
        }
    }

    fun inspect(text: String): SharedAndroidBackupInspection = try {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: error("Backup JSON must be an object")
        val format = root.string("_format")
        val database = root["database"] as? JsonObject
        when {
            format == null || database == null -> refuseInspection("This file is missing the Android backup header or database.")
            !FORMAT.matches(format) -> refuseInspection("This Android backup version is unsupported.")
            else -> SharedAndroidBackupInspection(source = SharedAndroidBackupSource(root, database))
        }
    } catch (_: IllegalArgumentException) {
        refuseInspection("This Android backup is damaged or unreadable.")
    } catch (_: IllegalStateException) {
        refuseInspection("This Android backup is damaged or unreadable.")
    }

    private fun refuseInspection(message: String) = SharedAndroidBackupInspection(error = "$message Nothing was imported.")

    private val FORMAT = Regex("""PennyWise Backup v1(\.\d+)*""")
}

private fun refusedAndroidBackup(message: String) = SharedAndroidBackupPreview(error = "$message Nothing was imported.")

private class AndroidBackupConversion(private val database: JsonObject, private val zone: TimeZone) {
    private var skipped = 0
    private var omitted = 0
    private var unsupportedBudgetTypes = 0
    private var limitedBudgets = 0
    private val handledSections = mutableSetOf<String>()

    fun convert(root: JsonObject): SharedAndroidBackupPreview {
        val exclusions = rows("trip_exclusions") { row ->
            row.id("groupId") to SharedBackupTripExclusion(transactionHash = row.required("transactionHash"))
        }.groupBy({ it.first }, { it.second })
        val trips = rows("transaction_groups") { row ->
            row.id() to trip(row, exclusions[row.id()].orEmpty())
        }.distinctById()
        skipped += exclusions.filterKeys { it !in trips }.values.sumOf { it.size }
        val tagNames = rows("tags") { row -> row.id() to requireNotNull(Tags.normalize(row.required("name"))) }.distinctById()
        val splitsByTransaction = rows("transaction_splits") { row -> row.id("transactionId") to row }.groupBy({ it.first }, { it.second })
        val tagsByTransaction = rows("transaction_tag_cross_refs") { row ->
            row.id("transactionId") to requireNotNull(tagNames[row.id("tagId")])
        }.groupBy({ it.first }, { it.second })
        val rawTransactions = mutableListOf<Pair<Long, JsonObject>>()
        val transactionRecords = rows("transactions") { row ->
            val id = row.id()
            rawTransactions += id to row
            id to (
                transaction(row, trips, splitsByTransaction, tagsByTransaction) to row.string("receiptPath")
                )
        }.distinctById()
        val transactionsById = transactionRecords.mapValues { (_, record) -> record.first }
        skipped += splitsByTransaction.filterKeys { it !in transactionsById }.values.sumOf { it.size }
        skipped += tagsByTransaction.filterKeys { it !in transactionsById }.values.sumOf { it.size }

        val categoryLimits = rows("budget_categories") { row -> row.id("budgetId") to row }.groupBy({ it.first }, { it.second })
        val isPortableIPhone = (root["metadata"] as? JsonObject)?.string("device") == "iPhone"
        val budgets = rows("budgets") { row ->
            row.id() to budget(row, categoryLimits[row.id()].orEmpty(), isPortableIPhone)
        }.distinctById()
        skipped += categoryLimits.filterKeys { it !in budgets }.values.sumOf { it.size }

        val contributions = rows("goal_contributions") { row -> row.id("goalId") to row }.groupBy({ it.first }, { it.second })
        val sourcePositions = transactionsById.entries.withIndex().associate { entry ->
            entry.value.key to IndexedValue(entry.index, entry.value.value)
        }
        val goals = rows("goals") { row ->
            row.id() to goal(row, contributions[row.id()].orEmpty(), sourcePositions)
        }.distinctById()
        skipped += contributions.filterKeys { it !in goals }.values.sumOf { it.size }
        val loanProjection = loanProjection(rawTransactions, sourcePositions, splitsByTransaction.keys)
        skipped += loanProjection.skippedShares
        omitted += loanProjection.omittedDetails

        val accounts = rows("account_balances") { row -> account(row) to row }
        val cards = cardsWithStatements(rows("cards", ::card), accounts)
        val mappings = rows("merchant_mappings", ::merchantMapping)
        val uniqueMappings = mappings.sortedByDescending { it.updatedAtEpochMillis }.distinctBy { it.merchantName }
        skipped += mappings.size - uniqueMappings.size
        val rateRows = rows("exchange_rates") { it }
        val candidates = rateRows.mapNotNull { it.readAndroidManualExchangeRate(zone, isPortableIPhone) }
        val pairCounts = candidates.groupingBy { it.pair }.eachCount()
        val rates = candidates.filter { pairCounts[it.pair] == 1 }
        val ruleRows = rows("rules") { it }
        val ruleIds = ruleRows.mapNotNull { (it["id"] as? JsonPrimitive)?.takeIf { id -> id.isString }?.content }
            .groupingBy { it }.eachCount()
        // Android uses UTC for rule timestamps. Older portable iPhone exports used their selected local clock.
        val ruleZone = if (isPortableIPhone) zone else TimeZone.UTC
        val rules = ruleRows.mapNotNull { readAndroidBackupRule(it, ruleZone)?.takeIf { rule -> ruleIds[rule.id] == 1 } }
        val snapshot = SharedBackupSnapshot(
            categories = categories(),
            accounts = accounts.map { it.first },
            budgets = budgets.values.filterNotNull(),
            transactions = normalizeTransfers(transactionsById.values.toList()),
            goals = goals.values.toList(),
            loans = loanProjection.loans,
            trips = trips.values.toList(),
            extras = SharedBackupExtras(
                subscriptions = rows("subscriptions", ::subscription),
                rules = rules.takeIf { "rules" in database },
                cards = cards,
                recurringTemplates = rows("recurring_transactions", ::recurringTemplate),
                merchantAliases = rows("merchant_aliases", ::merchantAlias),
                billShares = loanProjection.shares.takeIf { it.isNotEmpty() },
                merchantMappings = uniqueMappings.takeIf { "merchant_mappings" in database },
                manualExchangeRates = rates.takeIf { "exchange_rates" in database }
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
        val (receipts, rejectedReceipts) = receiptCandidates(root["receipts"], transactionRecords.values.toList())
        if (rejectedReceipts > 0) unsupported["receipts"] = rejectedReceipts
        if (unsupportedBudgetTypes > 0) unsupported["transaction_type_budget_buckets"] = unsupportedBudgetTypes
        if (limitedBudgets > 0) unsupported["account_or_profile_budgets"] = limitedBudgets
        if (ruleRows.size > rules.size) unsupported["unsupported_smart_rules"] = ruleRows.size - rules.size
        if (rateRows.size > rates.size) unsupported["unsupported_or_market_exchange_rates"] = rateRows.size - rates.size
        val preferences = root["preferences"] as? JsonObject
        val appPreferences = preferences?.get("app") as? JsonObject
        val taughtTemplates = (appPreferences?.get("taught_templates") as? JsonArray)
            ?.let { TaughtBankSms.validatedCatalog(it.toString()) }?.takeUnless { it == "[]" }
        val otherPreferences = preferences?.keys?.any { it != "app" } == true ||
            appPreferences?.keys?.any { it != "taught_templates" } == true
        if (otherPreferences) unsupported["preferences"] = 1
        return SharedAndroidBackupPreview(
            snapshot = snapshot,
            madeAtEpochMillis = optional { moment(root.required("_created")) },
            skippedRows = skipped,
            omittedDetails = omitted,
            unsupportedSections = unsupported,
            receipts = receipts,
            taughtTemplates = taughtTemplates
        )
    }

    private fun receiptCandidates(
        archive: kotlinx.serialization.json.JsonElement?,
        records: List<Pair<SharedBackupTransaction, String?>>
    ): Pair<List<SharedAndroidBackupReceipt>, Int> {
        if (archive == null) return emptyList<SharedAndroidBackupReceipt>() to 0
        if (archive !is JsonArray) return emptyList<SharedAndroidBackupReceipt>() to 1
        val byPath = archive.mapNotNull { raw ->
            val entry = raw as? JsonObject ?: return@mapNotNull null
            entry.string("path")?.takeIf(::isAndroidReceiptPath)?.let { it to entry }
        }.groupBy({ it.first }, { it.second })
        val hashCounts = records.groupingBy { it.first.transactionHash }.eachCount()
        val usedPaths = mutableSetOf<String>()
        var characters = 0L
        var droppedReferences = 0
        val receipts = records.mapIndexedNotNull { index, (row, path) ->
            if (path == null) return@mapIndexedNotNull null
            val data = byPath[path]?.singleOrNull()?.string("data_base64")
            if (hashCounts[row.transactionHash] != 1 || data == null ||
                data.length > MAX_RECEIPT_BASE64 || data.length > MAX_RECEIPT_ARCHIVE_BASE64 - characters
            ) {
                droppedReferences++
                return@mapIndexedNotNull null
            }
            usedPaths.add(path)
            characters += data.length
            SharedAndroidBackupReceipt(index, data)
        }
        // The merge preview counts unattached input and unresolved links as one loss where possible.
        return receipts to maxOf(archive.size - usedPaths.size, droppedReferences)
    }

    private data class AndroidCategory(val id: Long?, val parentId: Long?, val category: SharedBackupCategory)

    private fun categories(): List<SharedBackupCategory> {
        val parsed = rows("categories") { row ->
            AndroidCategory(
                row.primitive("id")?.longOrNull,
                row.primitive("parentId")?.longOrNull,
                category(row)
            )
        }
        val names = parsed.filter { it.id != null }.groupBy { it.id }
        val withParents = parsed.map { it.category.copy(parentName = it.parentId?.let { id -> names[id]?.singleOrNull()?.category?.name }) }
        val valid = withParents.validCategoryParents()
        return withParents.mapIndexed { index, category ->
            val parent = valid[category.name]
            if (parsed[index].parentId != null && parent == null) omitted++
            category.copy(parentName = parent)
        }
    }

    private fun category(row: JsonObject): SharedBackupCategory {
        val invalidParent = row.hasAny("parentId") && row.primitive("parentId")?.longOrNull == null
        if (row.hasAny("icon", "isHidden") || invalidParent) omitted++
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

    private fun merchantMapping(row: JsonObject): SharedMerchantMappingEntity {
        val created = row.string("createdAt")?.let(::moment) ?: 0L
        return SharedMerchantMappingEntity(
            merchantName = row.required("merchantName"),
            category = row.required("category"),
            createdAtEpochMillis = created,
            updatedAtEpochMillis = row.string("updatedAt")?.let(::moment) ?: created
        )
    }

    private fun account(row: JsonObject): SharedBackupAccount {
        val currency = row.currency()
        val type = row.string("accountType")
        val credit = row.bool("isCreditCard")
        val threshold = if (row.hasValue("lowBalanceThreshold")) {
            runCatching { row.money("lowBalanceThreshold", currency) }.getOrNull()?.takeIf {
                it >= 0 && accountSupportsLowBalanceAlert(credit, type)
            }.also { if (it == null) omitted++ }
        } else null
        // Android stores opening entries and later snapshots separately. A reported
        // snapshot can be shown exactly on iOS without replaying pre-import rows.
        if (row.hasAny("transactionId", "alias") ||
            row.string("sourceType") == "OPENING"
        ) omitted++
        return SharedBackupAccount(
            bankName = row.required("bankName"),
            accountLast4 = row.string("accountLast4")?.accountSuffix().orEmpty(),
            balanceMinor = row.money("balance", currency),
            currency = currency,
            accountType = type,
            isCreditCard = credit,
            updatedAtEpochMillis = moment(row.required("timestamp")),
            lowBalanceThresholdMinor = threshold
        )
    }

    private fun cardsWithStatements(
        cards: List<SharedCardEntity>,
        accounts: List<Pair<SharedBackupAccount, JsonObject>>
    ): List<SharedCardEntity> {
        val result = cards.toMutableList()
        val positions = cards.withIndex().distinctBy { it.value.bankName to it.value.cardLast4 }
            .associate { (it.value.bankName to it.value.cardLast4) to it.index }
        val recentCards = accounts.filter { (account) ->
            account.accountLast4.isNotEmpty() && (account.isCreditCard || account.accountType.equals("CREDIT", ignoreCase = true))
        }.groupBy { (account) -> account.bankName to account.accountLast4 }
        for ((key, history) in recentCards) {
            val (account, source) = history.maxBy { it.first.updatedAtEpochMillis }
            val config = statementSettings(source, account.currency)
            if (!config.hasSettings) continue
            val position = positions[key]
            val current = position?.let(result::get)
            if (current != null && (current.cardType != "CREDIT" || current.currency != account.currency)) {
                omitted++
                continue
            }
            val withSettings = (current ?: SharedCardEntity(
                cardLast4 = account.accountLast4, bankName = account.bankName, currency = account.currency,
                lastBalanceMinor = account.balanceMinor, createdAtEpochMillis = account.updatedAtEpochMillis,
                updatedAtEpochMillis = account.updatedAtEpochMillis
            )).withStatementSettings(config)
            if (position == null) result.add(withSettings) else result[position] = withSettings
        }
        return result
    }

    private fun statementSettings(row: JsonObject, currency: String): CardStatementSettings {
        fun day(name: String): Int? {
            val value = row.primitive(name)?.intOrNull?.takeIf { it in 1..31 }
            if (value == null && row.hasAny(name)) omitted++
            return value
        }
        val limit = optional { row.string("creditLimit")?.let { exactMinor(it, currency) } }?.takeIf { it > 0 }
        if (limit == null && row.hasAny("creditLimit")) omitted++
        val statementDay = day("statementDay")
        val dueDay = day("cardDueDay")
        val amount = optional { row.string("cardBillAmount")?.let { exactMinor(it, currency) } }?.takeIf { it >= 0 }
        val entered = optional {
            row.string("cardBillAsOf")?.let {
                LocalDate.parse(it.substringBefore('T')).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
            }
        }?.takeIf { CardStatements.civilDate(it) != null }
        val date = if (entered == null) null else statementDay?.let { CardStatements.latestStatement(entered, it) } ?: entered
        if ((amount == null || date == null) && row.hasAny("cardBillAmount", "cardBillAsOf")) omitted++
        return CardStatementSettings(limit, statementDay, dueDay, date?.takeIf { amount != null }, amount?.takeIf { date != null })
    }

    private fun subscription(row: JsonObject): SharedSubscriptionEntity {
        val currency = row.currency()
        val direction = row.string("direction") ?: "EXPENSE"
        require(SharedSubscriptionEntity.validDirection(direction))
        val state = row.string("state") ?: "ACTIVE"
        require(state in setOf("ACTIVE", "PAUSED", "CANCELLED", "HIDDEN", "ENDED"))
        val parsedCadence = SubscriptionCadence.parse(row.string("billingCycle"))
        val cadence = parsedCadence ?: SubscriptionCadence.MONTHLY.takeIf { direction == "INCOME" }
        if (row.hasAny("totalPayments", "loanAccount") || row.primitive("paymentsMade")?.intOrNull?.let { it > 0 } == true ||
            (row.hasAny("billingCycle") && parsedCadence == null)
        ) omitted++
        val created = row.string("createdAt")?.let(::moment) ?: 0L
        val due = row.string("nextPaymentDate")?.let(LocalDate::parse)
        val lastPaid = row.string("lastPaidAt")?.let(LocalDate::parse)?.plus(1, DateTimeUnit.DAY)
            ?.atStartOfDayIn(zone)?.toEpochMilliseconds()?.minus(1)
        return SharedSubscriptionEntity(
            merchantName = row.required("merchantName"),
            amountMinor = row.money("amount", currency).also { require(it >= 0) },
            nextPaymentEpochMillis = due?.atStartOfDayIn(zone)?.toEpochMilliseconds(),
            state = state,
            bankName = row.string("bankName"),
            umn = row.string("umn"),
            category = row.string("category"),
            currency = currency,
            createdAtEpochMillis = created,
            updatedAtEpochMillis = row.string("updatedAt")?.let(::moment) ?: created,
            billingCadence = cadence?.name,
            billingAnchorDay = due?.day,
            lastPaidAtEpochMillis = lastPaid,
            accountLast4 = row.string("accountLast4")?.accountSuffix(),
            direction = direction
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

    private fun budget(row: JsonObject, limits: List<JsonObject>, isPortableIPhone: Boolean): SharedBackupBudget? {
        // iPhone budgets count every account: one limited to some accounts or a profile would silently widen.
        if (row.hasValue("scopeProfileId") || row.hasValue("scopeAccounts")) {
            limitedBudgets++
            return null
        }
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
        val name = row.required("name")
        val total = row.money("limitAmount", currency).also { require(it >= 0) }
        val ordinaryNames = limits.filterNot { it.hasValue("matchType") }.mapNotNull { it.string("categoryName") }.toSet()
        val supported = limits.filter { limit ->
            val matchType = limit.primitive("matchType")?.takeIf { it.isString }?.content
            val accepted = !limit.hasValue("matchType") || matchType == INVESTMENT_BUDGET_TYPE
            if (!accepted) unsupportedBudgetTypes++
            accepted
        }
        val categories = validRows(supported) { item ->
            val matchType = item.string("matchType")
            val wireName = item.required("categoryName")
            val originalLabel = isPortableIPhone && matchType == INVESTMENT_BUDGET_TYPE &&
                item.string(IOS_ORIGINAL_BUDGET_CATEGORY) == INVESTMENT_BUDGET_LABEL &&
                INVESTMENT_BUDGET_LABEL in ordinaryNames && wireName == androidTypedBudgetLabel(INVESTMENT_BUDGET_LABEL, ordinaryNames)
            val amount = if (matchType != null && item.hasValue("budgetAmount")) item.money("budgetAmount", currency)
            else item.moneyOrZero("budgetAmount", currency)
            require(amount >= 0)
            SharedBackupBudgetCategory(if (originalLabel) INVESTMENT_BUDGET_LABEL else wireName, amount, matchType)
        }
        val unique = categories.distinctBy { it.bucketKey }
        skipped += categories.size - unique.size
        // With no remaining category rows, iPhone interprets a budget as tracking all spending.
        if (limits.isNotEmpty() && unique.isEmpty()) {
            skipped++
            return null
        }
        return SharedBackupBudget(
            name = name,
            limitMinor = total,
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

    private fun trip(row: JsonObject, exclusions: List<SharedBackupTripExclusion>): SharedBackupTrip {
        val name = row.required("name")
        val start = row.string("tripStart")?.let { date(it.substringBefore('T'), TimeZone.UTC) }
        val end = row.string("tripEnd")?.let { date(it.substringBefore('T'), TimeZone.UTC) }
        require(Trips.tripProblem(name, start, end) == null)
        val created = row.string("createdAt")
        return SharedBackupTrip(
            uid = row.androidId("trip", created.orEmpty(), name),
            name = name,
            note = row.string("note"),
            startEpochMillis = start,
            endEpochMillis = end,
            createdAtEpochMillis = created?.let(::moment) ?: start ?: 0L,
            automaticAssignment = false,
            exclusions = exclusions.distinct()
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
        if (row.hasAny("reimbursedById", "isRecurring") ||
            (row.string("budgetCategory")?.let { !androidRefund || it != row.string("category") } == true) ||
            (budgetImpact != null && !androidRefund) ||
            (groupId != null && tripUid == null) ||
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
        val opening = row.moneyOrZero("alreadySaved", currency)
        val created = row.string("createdAt")
        require(SavingsGoals.goalProblem(name, target, currency, opening) == null)
        val (deleted, live) = contributions.partition { it.bool(SOURCE_DELETED) }
        val entries = validRows(live) { item ->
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
        // Money taken out after its deposit was deleted: Android shows nothing saved, so this starts there too.
        // Only when the deleted money explains all of it: a shortfall left by another profile's money is still refused.
        val deletedMoney = SavingsGoals.savedMinor(0L, deleted.mapNotNull { optional { it.money("amount", currency) } }) ?: 0L
        val shortfall = SavingsGoals.savedMinor(opening, entries.map { it.amountMinor })?.takeIf { it < 0 && -it <= deletedMoney } ?: 0L
        val saved = opening - shortfall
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

    private fun loanProjection(
        rawTransactions: List<Pair<Long, JsonObject>>,
        sourcePositions: Map<Long, IndexedValue<SharedBackupTransaction>>,
        categorySplitIds: Set<Long>
    ): AndroidLoanProjection {
        val loanIdCounts = mutableMapOf<Long, Int>()
        val loans = rows("loans") { row ->
            val id = row.id()
            loanIdCounts[id] = loanIdCounts.getOrElse(id) { 0 } + 1
            id to loan(row)
        }.distinctById()
        val rawShares = database["loan_shares"] as? JsonArray
        if (loans.isEmpty() && rawShares.isNullOrEmpty()) {
            // Preserve the normal malformed-section count and the count of missing loan links.
            rows("loan_shares") { Unit }
            omitted += rawTransactions.count { (_, row) -> row.hasValue("loanId") }
            return AndroidLoanProjection(emptyMap(), emptyList(), emptyList())
        }

        val sourceIdCounts = rawTransactions.groupingBy { it.first }.eachCount()
        val hashCounts = rawTransactions.mapNotNull { (_, row) -> row.string("transactionHash") }.groupingBy { it }.eachCount()
        fun uniqueSource(id: Long): IndexedValue<SharedBackupTransaction>? = sourcePositions[id]?.takeIf {
            sourceIdCounts[id] == 1 && it.value.transactionHash?.let { hash -> hashCounts[hash] == 1 } == true
        }
        val postings = rawTransactions.mapNotNull { (transactionId, row) ->
            if (!row.hasValue("loanId")) return@mapNotNull null
            val posting = optional {
                val loanId = row.id("loanId")
                require(loanIdCounts[loanId] == 1 && loanId in loans)
                val source = requireNotNull(uniqueSource(transactionId))
                val amount = if (row.hasValue("loanContribution")) row.money("loanContribution", source.value.currency) else source.value.amountMinor
                AndroidLoanPosting(loanId, source, amount)
            }
            if (posting == null) omitted++
            posting
        }
        val directlyLinked = rawTransactions.filter { (_, row) -> row.hasValue("loanId") }.mapTo(mutableSetOf()) { it.first }
        val shareIdCounts = rawShares.orEmpty().mapNotNull { (it as? JsonObject)?.primitive("id")?.longOrNull }
            .filter { it > 0 }.groupingBy { it }.eachCount()
        val shares = rows("loan_shares") { row ->
            val loanId = row.id("loanId")
            require(loanIdCounts[loanId] == 1 && loanId in loans)
            val transactionId = row.id("transactionId")
            require(transactionId !in categorySplitIds && transactionId !in directlyLinked)
            val source = requireNotNull(uniqueSource(transactionId))
            val id = if (row.hasValue("id")) requireNotNull(row.primitive("id")?.longOrNull?.takeIf { it >= 0 }) else 0L
            require(id == 0L || shareIdCounts[id] == 1)
            val amount = row.money("amount", source.value.currency)
            val created = row.string("createdAt")?.let(::moment) ?: source.value.occurredAtEpochMillis.also { omitted++ }
            AndroidBillShareRow(id.takeIf { it > 0 }, loanId, source, amount, created)
        }
        return AndroidLoanProjection(loans, postings, shares)
    }

    private fun loan(row: JsonObject): AndroidLoanRow {
        val currency = row.currency()
        val name = row.required("personName")
        val original = row.money("originalAmount", currency)
        val remaining = row.money("remainingAmount", currency)
        val direction = row.required("direction")
        require(direction in setOf("LENT", "BORROWED") && original > 0 && remaining in 0..original)
        val created = row.string("createdAt")
        val date = created?.let(::moment) ?: 0L
        val uid = row.androidId("loan", created.orEmpty(), name)
        val settledAt = row.string("settledAt")?.takeIf { remaining == 0L }
            ?.let { optional { moment(it) } }?.takeIf { it >= date }
        return AndroidLoanRow(
            loan = SharedBackupLoan(uid, name, direction, original, currency, row.string("note"), date, date, emptyList()),
            paidMinor = original - remaining,
            settledAtEpochMillis = settledAt
        )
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

internal const val MAX_RECEIPT_BASE64 = ((5 * 1024 * 1024 + 2) / 3) * 4
private const val MAX_RECEIPT_ARCHIVE_BASE64 = ((50L * 1024 * 1024 + 2) / 3) * 4

private fun isAndroidReceiptPath(path: String): Boolean {
    val name = path.removePrefix("receipts/")
    return name != path && name.length in 5..240 && !name.startsWith('.') &&
        name.none { it == '/' || it == '\\' || it.isISOControl() } &&
        name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "pdf")
}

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
private fun JsonObject.hasValue(key: String): Boolean = this[key]?.let { it != JsonNull } == true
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
