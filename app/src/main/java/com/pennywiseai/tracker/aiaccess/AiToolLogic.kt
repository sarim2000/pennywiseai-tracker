package com.pennywiseai.tracker.aiaccess

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.isShared
import com.pennywiseai.tracker.data.database.entity.myShare
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.data.rules.RuleSharingCodec
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.utils.CurrencyFormatter
import com.pennywiseai.tracker.utils.LocationUtils
import com.pennywiseai.tracker.utils.Money
import com.pennywiseai.tracker.utils.countedAmount
import com.pennywiseai.tracker.utils.forTotals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Collections
import java.util.IdentityHashMap

data class BudgetPlanItem(
    val name: String,
    val period: String,
    val startDate: String,
    val endDate: String,
    val limit: BigDecimal,
    val spent: BigDecimal,
    val remaining: BigDecimal,
    val percentage: Float,
    val currency: String,
    val categories: List<String>
)

data class GoalPlanItem(
    val name: String,
    val target: BigDecimal,
    val saved: BigDecimal,
    val remaining: BigDecimal,
    val percentage: Float,
    val currency: String,
    val dueDate: String,
    val status: String
)

data class LoanPlanItem(
    val counterparty: String,
    val direction: String,
    val principal: BigDecimal,
    val remaining: BigDecimal,
    val currency: String,
    val status: String
)

/**
 * What an AI app may see, as pure functions over entities. Rules (ADR 0002):
 * money is always `{amount, currency}` and never summed across currencies,
 * accounts are masked to bank + last 4, and no SMS text ever leaves the phone.
 */
object AiToolLogic {

    const val HIDDEN_SMS_TEXT = "(SMS text hidden)"
    const val HIDDEN_NOTE = "(note hidden)"
    const val NO_NOTE_ACTIONS =
        "Rules that write a transaction's note can't be created or changed from here: notes are hidden from AI apps. Create it in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} → Rules."
    private val HIDDEN_FIELDS = setOf(TransactionField.SMS_TEXT, TransactionField.NARRATION)
    const val NO_HIDDEN_CONDITIONS =
        "Rules that match on SMS text or a transaction's note can't be created or changed from here: both are hidden from AI apps. Create it in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} → Rules."

    const val MAX_ROWS = 200

    /**
     * Rules as AI apps may see them: SMS text and notes are masked so private text never leaves the phone.
     */
    fun shareableRules(rules: List<TransactionRule>): List<TransactionRule> = rules.map { rule ->
        rule.copy(
            conditions = rule.conditions.map { c ->
                when (c.field) {
                    TransactionField.SMS_TEXT -> c.copy(value = HIDDEN_SMS_TEXT)
                    TransactionField.NARRATION -> c.copy(value = HIDDEN_NOTE)
                    else -> c
                }
            },
            actions = rule.actions.map { a ->
                if (a.field == TransactionField.NARRATION && a.value.isNotEmpty()) a.copy(value = HIDDEN_NOTE) else a
            }
        )
    }

    data class GroupKey(val primary: String, val sub: String? = null)

    private data class SummarySlice(
        val txn: TransactionEntity,
        val category: String,
        val amount: BigDecimal
    )

    fun searchTransactions(
        all: List<TransactionEntity>,
        query: String?,
        category: String?,
        type: String?,
        limit: Int,
        account: String? = null,
        offset: Int = 0,
        sort: String? = null,
        tag: String? = null,
        group: String? = null,
        profile: String? = null,
        latitude: Double? = null,
        longitude: Double? = null,
        radiusMeters: Double? = null,
        includeExcluded: Boolean = false,
        tagMap: Map<Long, List<String>> = emptyMap(),
        locationMap: Map<Long, Pair<Double, Double>> = emptyMap(),
        linkedSummaryMap: Map<Long, LinkedTransactionSummary> = emptyMap(),
        splitsMap: Map<Long, List<TransactionSplitEntity>> = emptyMap(),
        groupMap: Map<Long, String> = emptyMap(),
        profileMap: Map<Long, String> = emptyMap(),
        accountProfileMap: Map<String, Long> = emptyMap(),
        trackingOnlyKeys: Set<String> = emptySet(),
        ignoredKeys: Set<String> = emptySet(),
        aliases: Map<String, String> = emptyMap(),
        tagsFilter: List<String> = emptyList(),
        excludeCategories: List<String> = emptyList(),
        excludeTags: List<String> = emptyList(),
        subCategories: Map<String, List<String>> = emptyMap(),
    ): JsonObject {
        val q = query?.trim()?.lowercase().orEmpty()
        val requestedType = type?.trim()?.uppercase()
        val requestedTags = buildList {
            tag?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            addAll(tagsFilter.filter { it.isNotBlank() })
        }.distinctBy { it.lowercase() }
        val excludedCats = withSubCategories(excludeCategories, subCategories)
        val requestedGroup = group?.trim()?.takeIf { it.isNotEmpty() }
        val requestedProfile = profile?.trim()?.takeIf { it.isNotEmpty() }
        val radius = radiusMeters ?: 1000.0
        val hasLocationFilter = latitude != null && longitude != null && LocationUtils.isValid(latitude, longitude)

        val filteredBase = all.filter { t ->
            if (t.isDeleted || t.duplicateOfId != null) return@filter false
            if (!includeExcluded) {
                if (t.excludedFromAnalytics) return@filter false
                val key = accountKey(t.bankName, t.accountNumber?.takeLast(4))
                if (key != null && (key in trackingOnlyKeys || key in ignoredKeys)) return@filter false
            }
            if (requestedType != null && !t.transactionType.name.equals(requestedType, ignoreCase = true)) return@filter false
            if (q.isNotEmpty() &&
                !t.merchantName.lowercase().contains(q) &&
                t.description?.lowercase()?.contains(q) != true &&
                aliases[t.merchantName]?.lowercase()?.contains(q) != true
            ) {
                return@filter false
            }
            val effectiveCat = if (t.isRefund()) (t.budgetCategory ?: "").ifEmpty { "Others" } else t.category
            if (!kept(t, effectiveCat, tagMap, requestedTags, excludedCats, excludeTags)) return@filter false
            if (excludedCats.any { x -> x.equals(t.category, ignoreCase = true) }) return@filter false
            if (requestedGroup != null) {
                val groupName = t.groupId?.let { groupMap[it] }
                if (!groupName.equals(requestedGroup, ignoreCase = true)) return@filter false
            }
            if (requestedProfile != null) {
                val profileName = resolveProfileName(t, profileMap, accountProfileMap)
                if (!profileName.equals(requestedProfile, ignoreCase = true)) return@filter false
            }
            if (hasLocationFilter) {
                val loc = locationMap[t.id] ?: return@filter false
                val dist = LocationUtils.distanceMeters(latitude, longitude, loc.first, loc.second)
                if (dist > radius) return@filter false
            }
            true
        }

        val filtered = filteredBase.filter { t ->
            (category == null || t.category.equals(category.trim(), ignoreCase = true)) &&
            (account == null || accountOf(t) == account)
        }

        val matches = when (sort) {
            "date_asc" -> filtered.sortedBy { it.dateTime }
            // Amount order only makes sense within one currency; group by currency first.
            "amount_desc" -> filtered.sortedWith(compareBy<TransactionEntity> { it.currency }.thenByDescending { it.amount })
            "amount_asc" -> filtered.sortedWith(compareBy<TransactionEntity> { it.currency }.thenBy { it.amount })
            else -> filtered.sortedByDescending { it.dateTime }
        }

        val from = offset.coerceAtLeast(0)
        val shown = matches.drop(from).take(limit.coerceIn(1, MAX_ROWS))

        return buildJsonObject {
            put("total_matches", matches.size)
            put("offset", from)
            put("shown", shown.size)
            // Every category and account among the matches before those two filters, for pickers.
            putJsonArray("categories") { filteredBase.map { it.category }.distinct().sorted().forEach { add(it) } }
            putJsonArray("accounts") { filteredBase.mapNotNull { accountOf(it) }.distinct().sorted().forEach { add(it) } }
            putJsonArray("transactions") {
                shown.forEach { t ->
                    add(buildJsonObject {
                        put("id", t.id.toString())
                        put("date", t.dateTime.toString())
                        put("merchant", t.merchantName)
                        aliases[t.merchantName]?.let { put("alias", it) }
                        put("category", t.category)
                        put("type", t.transactionType.name)
                        put("amount", money(t.amount, t.currency))
                        val summary = linkedSummaryMap[t.id]
                        val net = when (t.transactionType) {
                            TransactionType.INCOME -> summary?.netIncome(t.amount) ?: t.amount
                            TransactionType.EXPENSE, TransactionType.CREDIT -> (summary?.netExpense(t.amount) ?: t.amount).coerceAtLeast(BigDecimal.ZERO)
                            else -> t.amount
                        }
                        put("net_amount", money(net, t.currency))
                        val offsetAmount = when (t.transactionType) {
                            TransactionType.INCOME -> summary?.totalIncomeOffset ?: BigDecimal.ZERO
                            TransactionType.EXPENSE, TransactionType.CREDIT -> summary?.totalExpenseOffset ?: BigDecimal.ZERO
                            else -> BigDecimal.ZERO
                        }
                        if (offsetAmount > BigDecimal.ZERO) {
                            put("linked_offset", money(offsetAmount, t.currency))
                        }
                        val lentShares = t.lentSharesTotal
                        if (lentShares != null && lentShares > BigDecimal.ZERO) {
                            put("lent_shares_total", money(lentShares, t.currency))
                            put("your_share", money(t.countedAmount(offsetAmount), t.currency))
                        }
                        val splits = splitsMap[t.id]
                        if (!splits.isNullOrEmpty()) {
                            putJsonArray("splits") {
                                splits.forEach { s ->
                                    add(buildJsonObject {
                                        put("category", s.category)
                                        put("amount", money(s.amount, t.currency))
                                    })
                                }
                            }
                        }
                        accountOf(t)?.let { put("account", it) }
                        t.groupId?.let { groupMap[it] }?.let { put("group", it) }
                        resolveProfileName(t, profileMap, accountProfileMap)?.let { put("profile", it) }
                        val tags = tagMap[t.id]
                        if (!tags.isNullOrEmpty()) {
                            putJsonArray("tags") { tags.forEach { add(it) } }
                        }
                        val loc = locationMap[t.id]
                        if (loc != null) {
                            put("location", buildJsonObject {
                                put("latitude", loc.first)
                                put("longitude", loc.second)
                            })
                        }
                    })
                }
            }
            putFilters(requestedTags, excludeCategories, excludeTags)
        }
    }

    /**
     * `type` EXPENSE means spending: debits and card purchases; INCOME means money received;
     * INVESTMENT means money invested.
     * `month_category` groups by month, then category: each group carries `group` (YYYY-MM) and `sub`.
     * `tag` groups by tag name (with untagged items under 'Untagged').
     * `group` groups by transaction group name (with ungrouped items under 'Ungrouped').
     * Split transactions are proportionally attributed to each split category when grouping or filtering by category.
     * Amounts follow net totals: reimbursements/offsets reduce expense and income rows,
     * and refunds (INCOME + DEDUCT_SPENT) come off spending instead of counting as income.
     */
    fun spendingSummary(
        all: List<TransactionEntity>,
        groupBy: String,
        type: String,
        account: String? = null,
        category: String? = null,
        tag: String? = null,
        group: String? = null,
        profile: String? = null,
        linkedSummaryMap: Map<Long, LinkedTransactionSummary> = emptyMap(),
        tagMap: Map<Long, List<String>> = emptyMap(),
        splitsMap: Map<Long, List<TransactionSplitEntity>> = emptyMap(),
        groupMap: Map<Long, String> = emptyMap(),
        profileMap: Map<Long, String> = emptyMap(),
        accountProfileMap: Map<String, Long> = emptyMap(),
        trackingOnlyKeys: Set<String> = emptySet(),
        ignoredKeys: Set<String> = emptySet(),
        limit: Int? = null,
        aliases: Map<String, String> = emptyMap(),
        tagsFilter: List<String> = emptyList(),
        excludeCategories: List<String> = emptyList(),
        excludeTags: List<String> = emptyList(),
        subCategories: Map<String, List<String>> = emptyMap(),
    ): JsonObject {
        val normType = type.trim().uppercase()
        val isIncome = normType == "INCOME"
        val isInvestment = normType == "INVESTMENT"
        val requestedCategory = category?.trim()?.takeIf { it.isNotEmpty() }
        val requestedTags = buildList {
            tag?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
            addAll(tagsFilter.filter { it.isNotBlank() })
        }.distinctBy { it.lowercase() }
        val excludedCats = withSubCategories(excludeCategories, subCategories)
        val requestedGroup = group?.trim()?.takeIf { it.isNotEmpty() }
        val requestedProfile = profile?.trim()?.takeIf { it.isNotEmpty() }

        // Exclude deleted/linked-duplicate rows, tracking-only/ignored accounts, and excludedFromAnalytics
        val inAccount = all.filter { t ->
            if (t.isDeleted || t.duplicateOfId != null) return@filter false
            if (t.excludedFromAnalytics) return@filter false
            val key = accountKey(t.bankName, t.accountNumber?.takeLast(4))
            if (key != null && (key in trackingOnlyKeys || key in ignoredKeys)) return@filter false
            if (account != null && accountOf(t) != account) return@filter false
            val tTags = tagMap[t.id].orEmpty()
            if (requestedTags.isNotEmpty() && tTags.none { x -> requestedTags.any { it.equals(x, ignoreCase = true) } }) return@filter false
            if (excludeTags.any { x -> tTags.any { it.equals(x, ignoreCase = true) } }) return@filter false
            if (requestedGroup != null && !t.groupId?.let { groupMap[it] }.equals(requestedGroup, ignoreCase = true)) return@filter false
            if (requestedProfile != null && !resolveProfileName(t, profileMap, accountProfileMap).equals(requestedProfile, ignoreCase = true)) {
                return@filter false
            }
            true
        }.forTotals()

        val counted = when {
            isIncome -> inAccount.filter { it.transactionType == TransactionType.INCOME && !it.isRefund() }
            isInvestment -> inAccount.filter { it.transactionType == TransactionType.INVESTMENT }
            else -> inAccount.filter { it.transactionType == TransactionType.EXPENSE || it.transactionType == TransactionType.CREDIT }
        }

        val refunds = if (isIncome || isInvestment) emptyList() else inAccount.filter { it.transactionType == TransactionType.INCOME && it.isRefund() }

        val month: (TransactionEntity) -> String = { t -> t.dateTime.toLocalDate().toString().take(7) }
        val effectiveCategory: (TransactionEntity) -> String = { t ->
            if (t.isRefund()) (t.budgetCategory ?: "").ifEmpty { "Others" } else t.category
        }

        fun slicesFor(t: TransactionEntity, isRefund: Boolean): List<SummarySlice> {
            val effectiveNet = when {
                isRefund || t.transactionType == TransactionType.INCOME ->
                    (linkedSummaryMap[t.id]?.netIncome(t.amount) ?: t.amount).coerceAtLeast(BigDecimal.ZERO)
                t.transactionType == TransactionType.EXPENSE || t.transactionType == TransactionType.CREDIT ->
                    (linkedSummaryMap[t.id]?.netExpense(t.amount) ?: t.amount).coerceAtLeast(BigDecimal.ZERO)
                else -> t.amount
            }
            val txSplits = if (isRefund) emptyList() else splitsMap[t.id].orEmpty()
            val slices = if (txSplits.isNotEmpty()) {
                val rawTotal = txSplits.fold(BigDecimal.ZERO) { acc, s -> acc + s.amount }
                if (rawTotal > BigDecimal.ZERO) {
                    var running = BigDecimal.ZERO
                    var assigned = BigDecimal.ZERO
                    txSplits.mapIndexed { i, s ->
                        running += s.amount
                        val upTo = if (i == txSplits.lastIndex) {
                            effectiveNet
                        } else {
                            running.multiply(effectiveNet).divide(rawTotal, 2, RoundingMode.HALF_EVEN)
                        }
                        val share = (upTo - assigned).coerceAtLeast(BigDecimal.ZERO)
                        assigned = upTo
                        SummarySlice(t, s.category, share)
                    }
                } else {
                    listOf(SummarySlice(t, effectiveCategory(t), effectiveNet))
                }
            } else {
                listOf(SummarySlice(t, effectiveCategory(t), effectiveNet))
            }
            return slices.filter { s ->
                (requestedCategory == null || s.category.equals(requestedCategory, ignoreCase = true)) &&
                    excludedCats.none { x -> x.equals(s.category, ignoreCase = true) } &&
                    (!isRefund || excludedCats.none { x -> x.equals(t.category, ignoreCase = true) })
            }
        }

        val countedSlices = counted.flatMap { slicesFor(it, isRefund = false) }
        val refundSlices = refunds.flatMap { slicesFor(it, isRefund = true) }

        val normGroupBy = groupBy.trim().lowercase()
        fun keysFor(slice: SummarySlice): List<GroupKey> = when (normGroupBy) {
            "merchant" -> listOf(GroupKey(aliases[slice.txn.merchantName] ?: slice.txn.merchantName))
            "month" -> listOf(GroupKey(month(slice.txn)))
            "day" -> listOf(GroupKey(slice.txn.dateTime.toLocalDate().toString()))
            "account" -> listOf(GroupKey(accountOf(slice.txn) ?: "Unknown account"))
            "month_category" -> listOf(GroupKey(month(slice.txn), slice.category))
            "tag" -> (tagMap[slice.txn.id]?.takeIf { it.isNotEmpty() } ?: listOf("Untagged")).map { GroupKey(it) }
            "group" -> listOf(GroupKey(slice.txn.groupId?.let { groupMap[it] } ?: "Ungrouped"))
            else -> listOf(GroupKey(slice.category))
        }

        val refundsByGroup = mutableMapOf<GroupKey, MutableList<SummarySlice>>()
        for (r in refundSlices) {
            for (k in keysFor(r)) {
                refundsByGroup.getOrPut(k) { mutableListOf() }.add(r)
            }
        }

        val countedByGroup = mutableMapOf<GroupKey, MutableList<SummarySlice>>()
        for (s in countedSlices) {
            for (k in keysFor(s)) {
                countedByGroup.getOrPut(k) { mutableListOf() }.add(s)
            }
        }

        fun netTotals(slices: List<SummarySlice>, refList: List<SummarySlice>): JsonArray {
            val grossByCurrency = mutableMapOf<String, BigDecimal>()
            for (s in slices) {
                grossByCurrency[s.txn.currency] = (grossByCurrency[s.txn.currency] ?: BigDecimal.ZERO) + s.amount
            }
            val refundByCurrency = mutableMapOf<String, BigDecimal>()
            for (r in refList) {
                refundByCurrency[r.txn.currency] = (refundByCurrency[r.txn.currency] ?: BigDecimal.ZERO) + r.amount
            }
            return buildJsonArray {
                grossByCurrency.forEach { (currency, gross) ->
                    val ref = refundByCurrency[currency] ?: BigDecimal.ZERO
                    val net = (gross - ref).coerceAtLeast(BigDecimal.ZERO)
                    add(money(net, currency))
                }
            }
        }

        fun distinctTxnCount(slices: List<SummarySlice>): Int {
            val seen = Collections.newSetFromMap(IdentityHashMap<TransactionEntity, Boolean>())
            for (s in slices) seen.add(s.txn)
            return seen.size
        }

        val sortedGroups = countedByGroup.entries.sortedByDescending { distinctTxnCount(it.value) }

        return buildJsonObject {
            put("type", if (isIncome) "INCOME" else if (isInvestment) "INVESTMENT" else "EXPENSE")
            put("grand_total", netTotals(countedSlices, refundSlices))
            put("total_groups", sortedGroups.size)
            putJsonArray("groups") {
                sortedGroups.take(limit?.coerceAtLeast(1) ?: sortedGroups.size).forEach { (k, slices) ->
                    add(buildJsonObject {
                        put("group", k.primary)
                        k.sub?.let { put("sub", it) }
                        put("count", distinctTxnCount(slices))
                        put("totals", netTotals(slices, refundsByGroup[k].orEmpty()))
                    })
                }
            }
            putFilters(requestedTags, excludeCategories, excludeTags)
        }
    }

    private fun resolveProfileName(
        t: TransactionEntity,
        profileMap: Map<Long, String>,
        accountProfileMap: Map<String, Long>
    ): String? {
        if (profileMap.isEmpty()) return null
        val key = accountKey(t.bankName, t.accountNumber?.takeLast(4))
        val effectiveId = t.profileId ?: key?.let { accountProfileMap[it] } ?: ProfileEntity.PERSONAL_ID
        return profileMap[effectiveId]
    }

    private fun TransactionEntity.isRefund() = budgetImpactType == BudgetImpactType.DEDUCT_SPENT

    private fun accountOf(t: TransactionEntity) = maskedAccount(t.bankName, t.accountNumber)

    fun accountKey(bank: String?, last4: String?): String? =
        if (bank.isNullOrBlank() || last4.isNullOrBlank()) null else "${bank}_$last4"

    fun accounts(
        balances: List<AccountBalanceEntity>,
        trackingOnlyKeys: Set<String> = emptySet(),
        ignoredKeys: Set<String> = emptySet(),
        includeTrackingOnly: Boolean = false,
        profileMap: Map<Long, String> = emptyMap()
    ): JsonObject = buildJsonObject {
        val clean = balances.filter { b ->
            val last4 = b.accountLast4.takeUnless { it == AccountBalanceEntity.WALLET_ACCOUNT_MARKER }
            val key = accountKey(b.bankName, last4)
            key == null || (key !in ignoredKeys && (includeTrackingOnly || key !in trackingOnlyKeys))
        }
        putJsonArray("accounts") {
            clean.forEach { b ->
                add(buildJsonObject {
                    val last4 = b.accountLast4.takeUnless { it == AccountBalanceEntity.WALLET_ACCOUNT_MARKER }
                    val key = accountKey(b.bankName, last4)
                    put("account", maskedAccount(b.bankName, last4) ?: b.bankName)
                    b.alias?.takeIf { it.isNotBlank() }?.let { put("alias", it) }
                    put("kind", if (b.isCreditCard) "credit card" else (b.accountType ?: "account").lowercase())
                    profileMap[b.profileId]?.let { put("profile", it) }
                    put(if (b.isCreditCard) "outstanding" else "balance", money(b.balance, b.currency))
                    b.creditLimit?.let { put("credit_limit", money(it, b.currency)) }
                    if (b.isCreditCard) b.statementDay?.let { put("statement_day", it) }
                    if (includeTrackingOnly && key != null && key in trackingOnlyKeys) put("tracking_only", true)
                    put("as_of", b.timestamp.toString())
                })
            }
        }
    }

    fun subscriptions(
        subs: List<SubscriptionEntity>,
        recurring: List<RecurringTransactionEntity> = emptyList()
    ): JsonObject = buildJsonObject {
        putJsonArray("subscriptions") {
            subs.forEach { s ->
                add(buildJsonObject {
                    put("merchant", s.merchantName)
                    put("amount", money(s.amount, s.currency))
                    // A bill split with others: the part that counts in the user's monthly cost.
                    if (s.isShared) put("your_share", money(s.myShare(), s.currency))
                    put("billing_cycle", s.billingCycle)
                    put("direction", s.direction.name)
                    put("source", "subscription")
                    s.nextPaymentDate?.let { put("next_payment", it.toString()) }
                    s.category?.let { put("category", it) }
                })
            }
            recurring.filter { it.isActive }.forEach { r ->
                add(buildJsonObject {
                    put("merchant", r.merchantName)
                    put("amount", money(r.amount, r.currency))
                    put("billing_cycle", r.frequency.name.lowercase().replaceFirstChar { it.uppercase() })
                    put("direction", r.transactionType.name)
                    put("source", "recurring_template")
                    put("next_payment", r.nextDueDate.toString())
                    put("category", r.category)
                })
            }
        }
    }

    fun financialPlan(
        budgets: List<BudgetPlanItem>,
        goals: List<GoalPlanItem>,
        loans: List<LoanPlanItem>
    ): JsonObject = buildJsonObject {
        putJsonArray("budgets") {
            budgets.forEach { b ->
                add(buildJsonObject {
                    put("name", b.name)
                    put("period", b.period)
                    put("start_date", b.startDate)
                    put("end_date", b.endDate)
                    put("limit", money(b.limit, b.currency))
                    put("spent", money(b.spent, b.currency))
                    put("remaining", money(b.remaining, b.currency))
                    put("percentage_used", BigDecimal(b.percentage.toDouble()).setScale(1, RoundingMode.HALF_UP).toDouble())
                    putJsonArray("categories") { b.categories.forEach { add(it) } }
                })
            }
        }
        putJsonArray("goals") {
            goals.forEach { g ->
                add(buildJsonObject {
                    put("name", g.name)
                    put("target", money(g.target, g.currency))
                    put("saved", money(g.saved, g.currency))
                    put("remaining", money(g.remaining, g.currency))
                    put("percentage", BigDecimal(g.percentage.toDouble()).setScale(1, RoundingMode.HALF_UP).toDouble())
                    put("due_date", g.dueDate)
                    put("status", g.status)
                })
            }
        }
        putJsonArray("loans") {
            loans.forEach { l ->
                add(buildJsonObject {
                    put("counterparty", l.counterparty)
                    put("direction", l.direction)
                    put("principal", money(l.principal, l.currency))
                    put("remaining", money(l.remaining, l.currency))
                    put("status", l.status)
                })
            }
        }
    }

    fun categories(all: List<CategoryEntity>): JsonObject = buildJsonObject {
        putJsonArray("categories") {
            all.forEach { c ->
                add(buildJsonObject {
                    put("name", c.name)
                    put("kind", if (c.isIncome) "income" else if (c.isInvestment) "investment" else "expense")
                    c.defaultTag?.let { put("default_tag", it) }
                })
            }
        }
    }

    fun ruleFrom(args: JsonObject, actionsFromCaller: Boolean = true): TransactionRule {
        val rule = decodeRule(args)
        require(rule.conditions.none { it.field in HIDDEN_FIELDS }) { NO_HIDDEN_CONDITIONS }
        require(!actionsFromCaller || rule.actions.none { it.field == TransactionField.NARRATION }) { NO_NOTE_ACTIONS }
        return rule
    }

    private fun decodeRule(args: JsonObject): TransactionRule {
        val shared = buildJsonObject {
            putJsonArray("rules") {
                add(buildJsonObject { RULE_FIELDS.forEach { k -> args[k]?.let { put(k, it) } } })
            }
        }
        val rule = try {
            RuleSharingCodec.decode(shared.toString()).rules.single()
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException(
                "That rule isn't valid. It needs a name, at least one condition and one action, and each condition's operator and value must suit its field.",
                e
            )
        }
        require(rule.actions.none { it.actionType == ActionType.BLOCK }) { "AI apps can't create rules that block transactions." }
        return rule
    }

    private val RULE_FIELDS = listOf("name", "description", "priority", "conditions", "actions")

    fun pastApplyRefusal(rule: TransactionRule): String? {
        val supplied = rule.conditions.map { it.field }
        if (TransactionField.SMS_TEXT in supplied) return "A rule that matches on SMS text can't be previewed or applied to past transactions from here: SMS text is hidden from AI apps."
        if (TransactionField.NARRATION in supplied) return "A rule that matches on a transaction's note can't be previewed or applied to past transactions from here: notes are hidden from AI apps."
        if (!rule.isActive) return "\"${rule.name}\" is switched off, so it changes nothing. Turn it on in ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} → Rules first."
        val unsafe = rule.actions.filterNot { a ->
            when (a.actionType) {
                ActionType.SET -> a.field == TransactionField.CATEGORY
                ActionType.ADD_TAG, ActionType.REMOVE_TAG -> true
                else -> false
            }
        }
        if (unsafe.isEmpty()) return null
        val why = if (unsafe.any { it.actionType == ActionType.APPEND || it.actionType == ActionType.PREPEND }) "appends text" else "changes more than categories or tags"
        return "This rule can be saved, but can't be applied to past transactions from here because it $why. Apply it from ${com.pennywiseai.tracker.core.Constants.Brand.APP_NAME} → Rules."
    }

    fun ruleUpdated(existing: TransactionRule, args: JsonObject): TransactionRule {
        val json = Json { encodeDefaults = true }
        val keepsHidden = existing.conditions.any { it.field in HIDDEN_FIELDS }
        if (keepsHidden) require("actions" !in args && "conditions" !in args) {
            "\"${existing.name}\" matches on SMS text or a note, which are hidden from AI apps, so only its name, description and priority can be changed from here."
        }
        val build: (JsonObject) -> TransactionRule = if (keepsHidden) ::decodeRule else { a -> ruleFrom(a, actionsFromCaller = "actions" in args || "conditions" in args) }
        val edited = build(buildJsonObject {
            put("name", existing.name)
            existing.description?.let { put("description", it) }
            put("priority", existing.priority)
            put("conditions", json.encodeToJsonElement(existing.conditions))
            put("actions", json.encodeToJsonElement(existing.actions))
            RULE_FIELDS.forEach { k -> args[k]?.let { put(k, it) } }
        })
        return existing.copy(
            name = edited.name, description = edited.description, priority = edited.priority,
            conditions = edited.conditions, actions = edited.actions, updatedAt = System.currentTimeMillis(),
        )
    }

    fun listRules(rules: List<TransactionRule>): String {
        val own = RuleSharingCodec.exportable(shareableRules(rules))
        val set = Json.parseToJsonElement(RuleSharingCodec.encode(own)).jsonObject
        val withIds = set["rules"]!!.jsonArray.mapIndexed { i, r -> JsonObject(r.jsonObject + ("id" to JsonPrimitive(own[i].id))) }
        return JsonObject(set + ("rules" to JsonArray(withIds))).toString()
    }

    fun applyToPast(args: JsonObject, default: String): String {
        val raw = args["apply_to_past"] ?: return default
        val v = raw as? JsonPrimitive ?: throw IllegalArgumentException("apply_to_past must be none, uncategorized or all.")
        return when {
            v.booleanOrNull == true -> "uncategorized"
            v.booleanOrNull == false -> "none"
            v.isString && v.content in listOf("none", "uncategorized", "all") -> v.content
            else -> throw IllegalArgumentException("apply_to_past must be none, uncategorized or all.")
        }
    }

    private fun withSubCategories(names: List<String>, subCategories: Map<String, List<String>>): List<String> =
        names + names.flatMap { n -> subCategories.entries.filter { it.key.equals(n, ignoreCase = true) }.flatMap { it.value } }

    private fun JsonObjectBuilder.putFilters(tag: List<String>, excludeCategories: List<String>, excludeTags: List<String>) {
        if (tag.isEmpty() && excludeCategories.isEmpty() && excludeTags.isEmpty()) return
        putJsonObject("filters") {
            putJsonArray("tag") { tag.forEach { add(it) } }
            putJsonArray("exclude_categories") { excludeCategories.forEach { add(it) } }
            putJsonArray("exclude_tags") { excludeTags.forEach { add(it) } }
        }
    }

    private fun kept(
        t: TransactionEntity,
        category: String,
        tagsById: Map<Long, List<String>>,
        tag: List<String>,
        excludeCategories: List<String>,
        excludeTags: List<String>,
    ): Boolean {
        val tags = tagsById[t.id].orEmpty()
        return (tag.isEmpty() || tags.any { x -> tag.any { it.equals(x, ignoreCase = true) } }) &&
            excludeCategories.none { it.equals(category, ignoreCase = true) } &&
            excludeTags.none { x -> tags.any { it.equals(x, ignoreCase = true) } }
    }

    private fun money(m: Money) = money(m.amount, m.currency)

    internal fun money(amount: BigDecimal, currency: String) = buildJsonObject {
        put("amount", amount.setScale(CurrencyFormatter.fractionDigits(currency), RoundingMode.HALF_UP).toPlainString())
        put("currency", currency)
    }

    /** "HDFC ••4821"; only the last four digits ever leave the phone. */
    fun maskedAccount(bank: String?, number: String?): String? {
        val last4 = number?.filter { it.isLetterOrDigit() }?.takeLast(4)?.takeIf { it.isNotEmpty() }
        return when {
            bank.isNullOrBlank() && last4 == null -> null
            last4 == null -> bank
            else -> "${bank.orEmpty()} ••$last4".trim()
        }
    }
}
