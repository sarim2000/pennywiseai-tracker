package com.pennywiseai.tracker.aiaccess

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.ProfileEntity
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.utils.LocationUtils
import com.pennywiseai.tracker.utils.Money
import com.pennywiseai.tracker.utils.countedAmount
import com.pennywiseai.tracker.utils.forTotals
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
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

    const val MAX_ROWS = 200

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
        ignoredKeys: Set<String> = emptySet()
    ): JsonObject {
        val q = query?.trim()?.lowercase().orEmpty()
        val requestedType = type?.trim()?.uppercase()
        val requestedTag = tag?.trim()?.takeIf { it.isNotEmpty() }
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
            if (q.isNotEmpty() && !t.merchantName.lowercase().contains(q) && t.description?.lowercase()?.contains(q) != true) {
                return@filter false
            }
            if (requestedTag != null) {
                val tags = tagMap[t.id].orEmpty()
                if (tags.none { it.equals(requestedTag, ignoreCase = true) }) return@filter false
            }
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
                        put("date", t.dateTime.toString())
                        put("merchant", t.merchantName)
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
        ignoredKeys: Set<String> = emptySet()
    ): JsonObject {
        val normType = type.trim().uppercase()
        val isIncome = normType == "INCOME"
        val isInvestment = normType == "INVESTMENT"
        val requestedCategory = category?.trim()?.takeIf { it.isNotEmpty() }
        val requestedTag = tag?.trim()?.takeIf { it.isNotEmpty() }
        val requestedGroup = group?.trim()?.takeIf { it.isNotEmpty() }
        val requestedProfile = profile?.trim()?.takeIf { it.isNotEmpty() }

        // Exclude deleted/linked-duplicate rows, tracking-only/ignored accounts, and excludedFromAnalytics
        val inAccount = all.filter { t ->
            if (t.isDeleted || t.duplicateOfId != null) return@filter false
            if (t.excludedFromAnalytics) return@filter false
            val key = accountKey(t.bankName, t.accountNumber?.takeLast(4))
            if (key != null && (key in trackingOnlyKeys || key in ignoredKeys)) return@filter false
            if (account != null && accountOf(t) != account) return@filter false
            if (requestedTag != null && tagMap[t.id].orEmpty().none { it.equals(requestedTag, ignoreCase = true) }) return@filter false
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
            return if (requestedCategory != null) {
                slices.filter { it.category.equals(requestedCategory, ignoreCase = true) }
            } else {
                slices
            }
        }

        val countedSlices = counted.flatMap { slicesFor(it, isRefund = false) }
        val refundSlices = refunds.flatMap { slicesFor(it, isRefund = true) }

        val normGroupBy = groupBy.trim().lowercase()
        fun keysFor(slice: SummarySlice): List<GroupKey> = when (normGroupBy) {
            "merchant" -> listOf(GroupKey(slice.txn.merchantName))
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
            putJsonArray("groups") {
                sortedGroups.forEach { (k, slices) ->
                    add(buildJsonObject {
                        put("group", k.primary)
                        k.sub?.let { put("sub", it) }
                        put("count", distinctTxnCount(slices))
                        put("totals", netTotals(slices, refundsByGroup[k].orEmpty()))
                    })
                }
            }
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

    private fun money(m: Money) = money(m.amount, m.currency)

    private fun money(amount: BigDecimal, currency: String) = buildJsonObject {
        put("amount", amount.setScale(2, RoundingMode.HALF_UP).toPlainString())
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
