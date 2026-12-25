package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.domain.merchants.MerchantClassifier
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

data class SharedAndroidSourceProfile(
    val id: Long,
    val name: String,
    val transactions: Int,
    val accountCheckpoints: Int,
    val subscriptions: Int,
    val recurringTemplates: Int
)

internal data class AndroidProfileSelection(
    val profile: SharedAndroidSourceProfile,
    val root: JsonObject,
    val excluded: Map<String, Int>,
    val includesShared: Boolean
)

internal const val ANDROID_PERSONAL_PROFILE = 1L

/** Set on a goal contribution whose transaction was deleted on Android. Never in the file itself. */
internal const val SOURCE_DELETED = "sourceDeleted"

/** Uses the wire format's global IDs before any conversion, normalization or reference remapping. */
internal class AndroidBackupProfileIndex(private val root: JsonObject, private val database: JsonObject) {
    private val accountRows = rows("account_balances")
    private val accountOwnership = currentAccountOwnership(accountRows)
    private val transactions = owned("transactions") { row ->
        owner(row) { inherited(row.text("bankName"), row.rawText("accountNumber")) }
    }
    private val recurring = owned("recurring_transactions") { owner(it) { ANDROID_PERSONAL_PROFILE } }
    private val subscriptions = owned("subscriptions") { inherited(it.text("bankName"), it.rawText("accountLast4")) }
    private val cards = owned("cards", ::cardOwner)
    private val declared = rows("profiles").mapNotNull { row ->
        val id = row.number("id")?.takeIf { it > 0 } ?: return@mapNotNull null
        val name = row.text("name")?.trim()?.take(80)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val order = (row["sortOrder"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE
        id to DeclaredProfile(name, order)
    }.groupBy({ it.first }, { it.second })
    private val accountCounts = accountRows.groupingBy { owner(it) { ANDROID_PERSONAL_PROFILE } }.eachCount()
    private val transactionCounts = transactions.groupingBy { it.profile }.eachCount()
    private val recurringCounts = recurring.groupingBy { it.profile }.eachCount()
    private val subscriptionCounts = subscriptions.groupingBy { it.profile }.eachCount()
    private val cardOwners = cards.mapNotNull { it.profile }.toSet()
    private val recordOwners = (accountCounts.keys + transactionCounts.keys + recurringCounts.keys + subscriptionCounts.keys + cardOwners)
        .filterNotNull().toSet()

    /** The profile each goal was made for. A profile the file doesn't know means every profile, as on Android. */
    private val goalOwners = rows("goals").mapNotNull { row ->
        val goal = row.number("id") ?: return@mapNotNull null
        val profile = row.number("profileId")?.takeIf { it in declared || it in recordOwners } ?: return@mapNotNull null
        goal to profile
    }.toMap()
    private val populated = (recordOwners + goalOwners.values).sorted()

    val profiles: List<SharedAndroidSourceProfile> = populated.ifEmpty { listOf(ANDROID_PERSONAL_PROFILE) }
        .sortedWith(compareBy<Long> { declared[it]?.singleOrNull()?.order ?: Int.MAX_VALUE }.thenBy { it })
        .map { id ->
            SharedAndroidSourceProfile(
                id = id,
                name = declared[id]?.map { it.name }?.distinct()?.singleOrNull() ?: when (id) {
                    ANDROID_PERSONAL_PROFILE -> "Personal"
                    2L -> "Business"
                    else -> "Android profile $id"
                },
                transactions = transactionCounts[id] ?: 0,
                accountCheckpoints = accountCounts[id] ?: 0,
                subscriptions = subscriptionCounts[id] ?: 0,
                recurringTemplates = recurringCounts[id] ?: 0
            )
        }

    fun select(profile: SharedAndroidSourceProfile, includeShared: Boolean): AndroidProfileSelection {
        val scoped = database.toMutableMap()
        val excluded = linkedMapOf<String, Int>()
        val id = profile.id
        val isolationNeeded = profiles.size > 1 || transactions.any { it.profile == null }

        fun omit(section: String, count: Int) {
            if (count > 0) excluded[section] = (excluded[section] ?: 0) + count
        }
        fun selectRows(section: String, predicate: (JsonObject) -> Boolean) {
            val original = database[section] as? JsonArray ?: return
            val kept = original.filter { value -> (value as? JsonObject)?.let(predicate) ?: true }
            omit(section, original.size - kept.size)
            scoped[section] = JsonArray(kept)
        }
        fun selectOwned(section: String, candidates: List<Owned>) {
            val accepted = candidates.filter { it.profile == id }.mapTo(mutableSetOf()) { it.row }
            val unresolved = candidates.count { it.profile == null }
            omit("rows with unresolved profile", unresolved)
            // Invalid non-object rows stay available to the existing malformed-record counter.
            selectRows(section) { it in accepted }
            if (unresolved > 0) {
                val removed = (excluded[section] ?: 0) - unresolved
                if (removed > 0) excluded[section] = removed else excluded.remove(section)
            }
        }
        scoped.remove("profiles")

        // Android transaction IDs and hashes are globally unique. Refuse conflicting identities
        // before splitting the file, so an excluded row cannot lend its attachments to this one.
        val ids = transactions.mapNotNull { it.row.number("id") }.groupingBy { it }.eachCount()
        val hashes = transactions.mapNotNull { it.row.text("transactionHash") }.groupingBy { it }.eachCount()
        val unambiguous = if (isolationNeeded) transactions.map { row ->
            val valid = row.row.number("id")?.let { ids[it] == 1 } == true &&
                row.row.text("transactionHash")?.let { hashes[it] == 1 } == true
            if (valid) row else row.copy(profile = null)
        } else transactions
        selectOwned("transactions", unambiguous)
        selectOwned("account_balances", accountRows.map { Owned(it, owner(it) { ANDROID_PERSONAL_PROFILE }) })
        selectOwned("recurring_transactions", recurring)
        selectOwned("subscriptions", subscriptions)
        selectOwned("cards", cards)

        val accepted = unambiguous.filter { it.profile == id && !it.row.flag("isDeleted") }.map { it.row }
        if (isolationNeeded) {
            val selectedTransactions = scoped["transactions"] as? JsonArray
            if (selectedTransactions != null) {
                scoped["transactions"] = JsonArray(selectedTransactions.map { element ->
                    val row = element as? JsonObject ?: return@map element
                    val account = matchedAccountKey(row.text("bankName"), row.rawText("accountNumber"))
                    if (account == null || accountOwnership[account] == id || row["balanceAfter"] == null || row["balanceAfter"] == JsonNull) {
                        row
                    } else {
                        omit("balances outside the selected profile", 1)
                        JsonObject(row - "balanceAfter")
                    }
                })
            }
        }
        val acceptedIDs = accepted.mapNotNullTo(mutableSetOf()) { it.number("id") }
        val acceptedHashes = accepted.mapNotNullTo(mutableSetOf()) { it.text("transactionHash") }
        val relatedGroups = accepted.mapNotNullTo(mutableSetOf()) { it.number("groupId") }
        val ownedGroups = transactions.mapNotNullTo(mutableSetOf()) { it.row.number("groupId") }
        selectRows("transaction_groups") { it.number("id") in relatedGroups || (includeShared && it.number("id") !in ownedGroups) }
        if (isolationNeeded) {
            val selectedGroups = (scoped["transaction_groups"] as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonObject)?.number("id") }.toSet()
            selectRows("trip_exclusions") { it.number("groupId") in selectedGroups && it.text("transactionHash") in acceptedHashes }
            selectRows("transaction_splits") { it.number("transactionId") in acceptedIDs }
            selectRows("transaction_tag_cross_refs") { it.number("transactionId") in acceptedIDs }
        }

        val entries = rows("goal_contributions")
        val relatedGoals = entries.filter { it.number("transactionId") in acceptedIDs }.mapNotNullTo(mutableSetOf()) { it.number("goalId") }
        val scopeGoals = isolationNeeded || !includeShared
        // Android doesn't count money from a deleted transaction as saved. A deleted SMS transaction
        // is marked in the file; a deleted manual one is simply missing from it.
        val deletedIDs = transactions.filter { it.row.flag("isDeleted") }.mapNotNullTo(mutableSetOf()) { it.row.number("id") }
        val knownIDs = transactions.mapNotNullTo(mutableSetOf()) { it.row.number("id") }
        fun sourceDeleted(row: JsonObject): Boolean {
            val tx = row.number("transactionId") ?: return false
            return tx in deletedIDs || (scopeGoals && tx !in knownIDs)
        }
        fun linked(row: JsonObject) = row.hasTransactionReference() && !sourceDeleted(row)
        val linkedGoals = entries.filter(::linked).mapNotNullTo(mutableSetOf()) { it.number("goalId") }
        // A goal made for one profile is that profile's whole, wherever its money came from.
        val ownGoals = goalOwners.filterValues { it == id }.keys
        val otherGoals = goalOwners.keys - ownGoals
        if (scopeGoals) {
            selectRows("goals") {
                val goal = it.number("id")
                goal in ownGoals || (goal !in otherGoals && (goal in relatedGoals || (includeShared && goal !in linkedGoals)))
            }
            if (!includeShared) {
                val selectedGoals = scoped["goals"] as? JsonArray
                if (selectedGoals != null) {
                    scoped["goals"] = JsonArray(selectedGoals.map { element ->
                        val goal = element as? JsonObject ?: return@map element
                        if (goal.number("id") in ownGoals) return@map goal
                        // Opening savings have no transaction or profile. The normal goal converter
                        // validates the remaining signed movements and counts an invalid goal and its links.
                        if (goal.rawText("alreadySaved")?.any { it in '1'..'9' } == true) omit("shared goal opening savings", 1)
                        JsonObject(goal - "alreadySaved")
                    })
                }
            }
        }
        selectRows("goal_contributions") {
            val tx = it.number("transactionId")
            val goal = it.number("goalId")
            val isShared = includeShared && !linked(it) && (goal in relatedGoals || goal !in linkedGoals)
            !scopeGoals || goal in ownGoals || (goal !in otherGoals && (tx in acceptedIDs || isShared))
        }
        // Marked, not dropped: the goal converter needs to know why a withdrawal has no deposit behind it.
        (scoped["goal_contributions"] as? JsonArray)?.let { kept ->
            scoped["goal_contributions"] = JsonArray(kept.map { element ->
                val row = element as? JsonObject
                if (row == null || !sourceDeleted(row)) return@map element
                omit("goal money from deleted transactions", 1)
                JsonObject(row + (SOURCE_DELETED to JsonPrimitive(true)))
            })
        }

        if (isolationNeeded || !includeShared) {
            val shares = rows("loan_shares")
            val profilesByTransaction = unambiguous.associate { it.row.number("id") to it.profile }
            val profilesByLoan = mutableMapOf<Long, MutableSet<Long?>>()
            for (row in unambiguous) {
                row.row.number("loanId")?.let { profilesByLoan.getOrPut(it) { mutableSetOf() }.add(row.profile) }
            }
            for (share in shares) {
                share.number("loanId")?.let {
                    profilesByLoan.getOrPut(it) { mutableSetOf() }.add(profilesByTransaction[share.number("transactionId")])
                }
            }
            selectRows("loans") {
                val owners = profilesByLoan[it.number("id")]
                if (owners == null) includeShared else owners == setOf(id)
            }
            val selectedLoans = (scoped["loans"] as? JsonArray).orEmpty()
                .mapNotNullTo(mutableSetOf()) { (it as? JsonObject)?.number("id") }
            selectRows("loan_shares") { it.number("transactionId") in acceptedIDs && it.number("loanId") in selectedLoans }
        }

        if (!includeShared) {
            selectRows("budgets") { false }
            selectRows("budget_categories") { false }
            for (section in listOf("exchange_rates", "rules")) {
                val rows = scoped.remove(section)
                if (rows != null && rows != JsonNull) omit(section, (rows as? JsonArray)?.size ?: 1)
            }
            val merchants = accepted.mapNotNullTo(mutableSetOf()) { it.text("merchantName")?.trim()?.lowercase() }
            selectRows("merchant_aliases") { it.text("merchantName")?.trim()?.lowercase() in merchants }
            val classifierKeys = accepted.mapNotNullTo(mutableSetOf()) { it.text("merchantName")?.let(MerchantClassifier::key) }
            selectRows("merchant_mappings") { it.text("merchantName")?.let(MerchantClassifier::key) in classifierKeys }
            val categories = mutableSetOf<String>()
            accepted.flatMapTo(categories) { listOfNotNull(it.text("category"), it.text("budgetCategory")) }
            (scoped["merchant_mappings"] as? JsonArray).orEmpty().mapNotNullTo(categories) { row ->
                (row as? JsonObject)?.text("category")
            }
            rows("transaction_splits").filter { it.number("transactionId") in acceptedIDs }
                .mapNotNullTo(categories) { it.text("category") }
            val scopedRecurring = recurring.filter { it.profile == id }.map { it.row }
            val scopedSubscriptions = subscriptions.filter { it.profile == id }.map { it.row }
            (scopedRecurring + scopedSubscriptions).mapNotNullTo(categories) { it.text("category") }
            val categoryRows = rows("categories")
            val parents = categoryRows.filter { it.text("name") in categories }.mapNotNullTo(mutableSetOf()) { it.number("parentId") }
            selectRows("categories") { it.text("name") in categories || it.number("id") in parents }
        }

        val selection = root.toMutableMap()
        selection["database"] = JsonObject(scoped)
        if (!includeShared && selection.remove("preferences") != null) omit("shared preferences", 1)
        val archive = root["receipts"] as? JsonArray
        if (archive != null && isolationNeeded) {
            val acceptedPaths = accepted.mapNotNullTo(mutableSetOf()) { it.text("receiptPath") }
            val outsidePaths = unambiguous.filter { it.profile != id || it.row.flag("isDeleted") }
                .mapNotNullTo(mutableSetOf()) { it.row.text("receiptPath") }
            val kept = archive.filter { entry ->
                val path = (entry as? JsonObject)?.text("path")
                path in acceptedPaths && path !in outsidePaths
            }
            omit("receipts outside this profile", archive.size - kept.size)
            selection["receipts"] = JsonArray(kept)
            val selectedTransactions = scoped["transactions"] as? JsonArray
            if (selectedTransactions != null && acceptedPaths.any { it in outsidePaths }) {
                scoped["transactions"] = JsonArray(selectedTransactions.map { element ->
                    val row = element as? JsonObject ?: return@map element
                    if (row.text("receiptPath") !in outsidePaths) row else JsonObject(row - "receiptPath")
                })
                selection["database"] = JsonObject(scoped)
            }
        }
        return AndroidProfileSelection(profile, JsonObject(selection), excluded, includeShared)
    }

    private fun inherited(bank: String?, last4: String?): Long? {
        val key = matchedAccountKey(bank, last4)
        if (key != null) return accountOwnership[key]
        // An anonymized account without a checkpoint cannot identify its owner.
        return if (bank != null && last4?.startsWith("****") == true) null else ANDROID_PERSONAL_PROFILE
    }

    private fun matchedAccountKey(bank: String?, last4: String?): AccountKey? {
        if (bank == null || last4 == null) return null
        val key = AccountKey(bank, last4)
        if (key in accountOwnership) return key
        // A masked Android export keeps account ownership, but prefixes the transaction suffix.
        if (last4.startsWith("****")) {
            val suffix = last4.removePrefix("****")
            if (suffix.length == 4 && suffix.all { it in '0'..'9' }) {
                val unmasked = AccountKey(bank, suffix)
                if (unmasked in accountOwnership) return unmasked
            }
        }
        return null
    }

    private fun cardOwner(row: JsonObject): Long? {
        val bank = row.text("bankName") ?: return null
        val cardNumber = row.text("cardLast4") ?: return null
        val linked = if (row.text("cardType") == "DEBIT") row.text("accountLast4") else null
        val matches = (listOfNotNull(linked, cardNumber).map { AccountKey(bank, it) }).filter { it in accountOwnership }
        return if (matches.isEmpty()) ANDROID_PERSONAL_PROFILE else matches.map { accountOwnership[it] }.distinct().singleOrNull()
    }

    private fun currentAccountOwnership(accounts: List<JsonObject>): Map<AccountKey, Long?> {
        val grouped = accounts.mapNotNull { row ->
            val bank = row.text("bankName") ?: return@mapNotNull null
            val last4 = row.rawText("accountLast4") ?: return@mapNotNull null
            val date = row.text("timestamp")?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
            AccountKey(bank, last4) to Pair(date, owner(row) { ANDROID_PERSONAL_PROFILE })
        }.groupBy({ it.first }, { it.second })
        return grouped.mapValues { (_, history) ->
            val dated = history.mapNotNull { it.first }
            val latest = dated.maxOrNull()
            history.filter { latest == null || it.first == latest }.map { it.second }.distinct().singleOrNull()
        }
    }

    private fun owner(row: JsonObject, fallback: () -> Long?): Long? =
        when (val value = row["profileId"]) {
            null, JsonNull -> fallback()
            is JsonPrimitive -> value.longOrNull?.takeIf { it > 0 }
            else -> null
        }

    private fun owned(section: String, profile: (JsonObject) -> Long?): List<Owned> =
        rows(section).map { Owned(it, profile(it)) }

    private fun rows(section: String): List<JsonObject> =
        (database[section] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    private data class AccountKey(val bank: String, val last4: String)
    private data class DeclaredProfile(val name: String, val order: Int)
    private data class Owned(val row: JsonObject, val profile: Long?)
}

private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.rawText(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.text(key: String) = rawText(key)?.takeIf { it.isNotBlank() }
private fun JsonObject.flag(key: String) = rawText(key) == "true"
private fun JsonObject.hasTransactionReference() = this["transactionId"] != null && this["transactionId"] != JsonNull
