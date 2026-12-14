package com.pennywiseai.tracker.aiaccess

import com.pennywiseai.tracker.data.database.entity.AccountBalanceEntity
import com.pennywiseai.tracker.data.database.entity.BudgetImpactType
import com.pennywiseai.tracker.data.database.entity.CategoryEntity
import com.pennywiseai.tracker.data.database.entity.RecurringFrequency
import com.pennywiseai.tracker.data.database.entity.RecurringTransactionEntity
import com.pennywiseai.tracker.data.database.entity.SubscriptionDirection
import com.pennywiseai.tracker.data.database.entity.SubscriptionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionSplitEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.data.repository.LinkedTransactionSummary
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime

class AiToolLogicTest {

    private fun txn(
        merchant: String,
        amount: String,
        currency: String = "INR",
        category: String = "Food & Dining",
        type: TransactionType = TransactionType.EXPENSE,
        excluded: Boolean = false,
        day: Int = 5,
        id: Long = 0,
    ) = TransactionEntity(
        id = id,
        amount = BigDecimal(amount),
        merchantName = merchant,
        category = category,
        transactionType = type,
        dateTime = LocalDateTime.of(2026, 10, day, 12, 0),
        transactionHash = "$merchant$amount$day$id",
        currency = currency,
        smsBody = "SMS TEXT THAT MUST NOT LEAVE THE PHONE",
        bankName = "HDFC",
        accountNumber = "XXXX1234",
        excludedFromAnalytics = excluded,
    )

    private fun JsonObject.totals(key: String = "grand_total") =
        this[key]!!.jsonArray.associate { it.jsonObject["currency"]!!.jsonPrimitive.content to it.jsonObject["amount"]!!.jsonPrimitive.content }

    @Test
    fun `summary keeps currencies apart, counts card spends and skips excluded`() {
        val result = AiToolLogic.spendingSummary(
            listOf(
                txn("Swiggy", "412"),
                txn("Zomato", "289.5"),
                txn("Amazon US", "18.99", currency = "USD", category = "Shopping"),
                txn("Card dinner", "100", type = TransactionType.CREDIT),
                txn("Excluded", "999", excluded = true),
                txn("Salary", "85000", type = TransactionType.INCOME, category = "Salary"),
            ),
            groupBy = "category",
            type = "EXPENSE",
        )
        assertEquals(mapOf("INR" to "801.50", "USD" to "18.99"), result.totals())
        val food = result["groups"]!!.jsonArray.first { it.jsonObject["group"]!!.jsonPrimitive.content == "Food & Dining" }.jsonObject
        assertEquals(mapOf("INR" to "801.50"), food.totals("totals"))
    }

    @Test
    fun `search masks the account and never sends SMS text`() {
        val out = AiToolLogic.searchTransactions(listOf(txn("Swiggy", "412")), query = "swig", category = null, type = null, limit = 10)
        val row = out["transactions"]!!.jsonArray.single().jsonObject
        assertEquals("HDFC ••1234", row["account"]!!.jsonPrimitive.content)
        assertEquals("412.00", row["amount"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
        assertFalse(out.toString().contains("SMS TEXT"))
        assertFalse(out.toString().contains("XXXX1234"))
    }

    @Test
    fun `search caps rows and reports how many matched`() {
        val many = (1..250).map { txn("Shop$it", "1", day = 1 + it % 28) }
        val out = AiToolLogic.searchTransactions(many, null, null, null, limit = 1000)
        assertEquals(250, out["total_matches"]!!.jsonPrimitive.content.toInt())
        assertEquals(AiToolLogic.MAX_ROWS, out["transactions"]!!.jsonArray.size)
    }

    @Test
    fun `accounts show credit card outstanding and hide the wallet marker`() {
        val out = AiToolLogic.accounts(
            listOf(
                AccountBalanceEntity(bankName = "ICICI", accountLast4 = "1093", balance = BigDecimal("3914"), timestamp = LocalDateTime.of(2026, 10, 12, 9, 0), isCreditCard = true),
                AccountBalanceEntity(bankName = "eMola", accountLast4 = AccountBalanceEntity.WALLET_ACCOUNT_MARKER, balance = BigDecimal("50"), timestamp = LocalDateTime.of(2026, 10, 12, 9, 0), currency = "MZN"),
            )
        )["accounts"]!!.jsonArray.map { it.jsonObject }
        assertEquals("ICICI ••1093", out[0]["account"]!!.jsonPrimitive.content)
        assertEquals("3914.00", out[0]["outstanding"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
        assertEquals("eMola", out[1]["account"]!!.jsonPrimitive.content)
    }

    @Test
    fun `search pages with offset, filters by account and sorts amounts within a currency`() {
        val list = listOf(
            txn("A", "10", day = 1), txn("B", "300", day = 2), txn("C", "50", day = 3),
            txn("D", "5", currency = "USD", day = 4),
            txn("E", "999", day = 5).copy(bankName = "ICICI", accountNumber = "9999"),
        )
        val page2 = AiToolLogic.searchTransactions(list, null, null, null, limit = 2, offset = 2)
        assertEquals(listOf("C", "B"), page2["transactions"]!!.jsonArray.map { it.jsonObject["merchant"]!!.jsonPrimitive.content })
        val hdfcOnly = AiToolLogic.searchTransactions(list, null, null, null, limit = 50, account = "HDFC ••1234")
        assertEquals(4, hdfcOnly["total_matches"]!!.jsonPrimitive.content.toInt())
        // Pickers list every account, not just the chosen one.
        assertEquals(listOf("HDFC ••1234", "ICICI ••9999"), hdfcOnly["accounts"]!!.jsonArray.map { it.jsonPrimitive.content })
        val byAmount = AiToolLogic.searchTransactions(list, null, null, null, limit = 50, sort = "amount_desc")
        assertEquals(listOf("E", "B", "C", "A", "D"), byAmount["transactions"]!!.jsonArray.map { it.jsonObject["merchant"]!!.jsonPrimitive.content })
    }

    @Test
    fun `month_category groups carry month and category, totals still per currency`() {
        val out = AiToolLogic.spendingSummary(
            listOf(txn("A", "10", day = 1), txn("B", "20", day = 2), txn("C", "7", currency = "USD", day = 3, category = "Shopping")),
            groupBy = "month_category", type = "EXPENSE",
        )
        val food = out["groups"]!!.jsonArray.map { it.jsonObject }.single { it["sub"]!!.jsonPrimitive.content == "Food & Dining" }
        assertEquals("2026-10", food["group"]!!.jsonPrimitive.content)
        assertEquals(mapOf("INR" to "30.00"), food.totals("totals"))
    }

    @Test
    fun `summary counts only your part of split bills and nets refunds per currency`() {
        val all = listOf(
            txn("Dinner", "1000").copy(lentSharesTotal = BigDecimal("400")),
            txn("Lent", "500", category = "Transfers").copy(loanId = 1),
            txn("Shop", "100", category = "Shopping"),
            txn("Shop refund", "40", type = TransactionType.INCOME, category = "Refund")
                .copy(budgetImpactType = BudgetImpactType.DEDUCT_SPENT, budgetCategory = "Shopping"),
            txn("Salary", "85000", type = TransactionType.INCOME, category = "Salary"),
        )
        val spend = AiToolLogic.spendingSummary(all, groupBy = "category", type = "EXPENSE")
        assertEquals(mapOf("INR" to "660.00"), spend.totals())
        val shopping = spend["groups"]!!.jsonArray.map { it.jsonObject }.single { it["group"]!!.jsonPrimitive.content == "Shopping" }
        assertEquals(mapOf("INR" to "60.00"), shopping.totals("totals"))
        assertEquals(mapOf("INR" to "85000.00"), AiToolLogic.spendingSummary(all, groupBy = "category", type = "INCOME").totals())
    }

    @Test
    fun `search returns tags and filters by tag`() {
        val t1 = txn("Flight", "5000", id = 1)
        val t2 = txn("Hotel", "3000", id = 2)
        val tagMap = mapOf(1L to listOf("VACATION", "NEEDS"), 2L to listOf("VACATION"))
        val out = AiToolLogic.searchTransactions(
            listOf(t1, t2),
            query = null, category = null, type = null, limit = 10,
            tag = "NEEDS",
            tagMap = tagMap
        )
        assertEquals(1, out["total_matches"]!!.jsonPrimitive.content.toInt())
        val item = out["transactions"]!!.jsonArray.single().jsonObject
        assertEquals("Flight", item["merchant"]!!.jsonPrimitive.content)
        assertEquals(listOf("VACATION", "NEEDS"), item["tags"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `search returns coordinates and filters by location proximity`() {
        val tMumbai = txn("Marine Drive Cafe", "200", id = 1)
        val tDelhi = txn("Connaught Place Cafe", "300", id = 2)
        // Mumbai: ~18.943, 72.823; Delhi: ~28.632, 77.219
        val locMap = mapOf(
            1L to (18.9438 to 72.8231),
            2L to (28.6328 to 77.2197)
        )
        val out = AiToolLogic.searchTransactions(
            listOf(tMumbai, tDelhi),
            query = null, category = null, type = null, limit = 10,
            latitude = 18.944,
            longitude = 72.823,
            radiusMeters = 2000.0,
            locationMap = locMap
        )
        assertEquals(1, out["total_matches"]!!.jsonPrimitive.content.toInt())
        val item = out["transactions"]!!.jsonArray.single().jsonObject
        assertEquals("Marine Drive Cafe", item["merchant"]!!.jsonPrimitive.content)
        assertEquals("18.9438", item["location"]!!.jsonObject["latitude"]!!.jsonPrimitive.content)
    }

    @Test
    fun `search calculates net amount and offset for linked reimbursement`() {
        val tExpense = txn("Office Lunch", "1200", id = 10)
        val linkMap = mapOf(
            10L to LinkedTransactionSummary(
                transactionId = 10L,
                totalExpenseOffset = BigDecimal("1000"),
                linkCount = 1
            )
        )
        val out = AiToolLogic.searchTransactions(
            listOf(tExpense),
            query = null, category = null, type = null, limit = 10,
            linkedSummaryMap = linkMap
        )
        val item = out["transactions"]!!.jsonArray.single().jsonObject
        assertEquals("1200.00", item["amount"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
        assertEquals("200.00", item["net_amount"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
        assertEquals("1000.00", item["linked_offset"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
    }

    @Test
    fun `strict exclusion hides tracking-only and ignored accounts`() {
        val tNormal = txn("Grocery", "500", id = 1).copy(bankName = "HDFC", accountNumber = "1111")
        val tTracking = txn("Gift Voucher", "2000", id = 2).copy(bankName = "AmazonPay", accountNumber = "2222")
        val tIgnored = txn("Parent Spend", "800", id = 3).copy(bankName = "SBI", accountNumber = "3333")

        val trackingKeys = setOf("AmazonPay_2222")
        val ignoredKeys = setOf("SBI_3333")

        val searchOut = AiToolLogic.searchTransactions(
            listOf(tNormal, tTracking, tIgnored),
            query = null, category = null, type = null, limit = 10,
            trackingOnlyKeys = trackingKeys,
            ignoredKeys = ignoredKeys
        )
        assertEquals(1, searchOut["total_matches"]!!.jsonPrimitive.content.toInt())
        assertEquals("Grocery", searchOut["transactions"]!!.jsonArray.single().jsonObject["merchant"]!!.jsonPrimitive.content)

        val accountsOut = AiToolLogic.accounts(
            listOf(
                AccountBalanceEntity(bankName = "HDFC", accountLast4 = "1111", balance = BigDecimal("5000"), timestamp = LocalDateTime.now()),
                AccountBalanceEntity(bankName = "AmazonPay", accountLast4 = "2222", balance = BigDecimal("2000"), timestamp = LocalDateTime.now()),
                AccountBalanceEntity(bankName = "SBI", accountLast4 = "3333", balance = BigDecimal("8000"), timestamp = LocalDateTime.now()),
            ),
            trackingOnlyKeys = trackingKeys,
            ignoredKeys = ignoredKeys
        )
        val accountsList = accountsOut["accounts"]!!.jsonArray
        assertEquals(1, accountsList.size)
        assertEquals("HDFC ••1111", accountsList.single().jsonObject["account"]!!.jsonPrimitive.content)
    }

    @Test
    fun `summary supports grouping by tag and investment type`() {
        val t1 = txn("Mutual Fund SIP", "10000", type = TransactionType.INVESTMENT, category = "Mutual Funds", id = 1)
        val t2 = txn("Stocks", "5000", type = TransactionType.INVESTMENT, category = "Stocks", id = 2)
        val t3 = txn("Groceries", "1500", type = TransactionType.EXPENSE, category = "Food & Dining", id = 3)
        val tagMap = mapOf(1L to listOf("LONG_TERM"), 2L to listOf("LONG_TERM"), 3L to listOf("NEEDS"))

        val investSummary = AiToolLogic.spendingSummary(
            listOf(t1, t2, t3),
            groupBy = "category",
            type = "INVESTMENT"
        )
        assertEquals("INVESTMENT", investSummary["type"]!!.jsonPrimitive.content)
        assertEquals(mapOf("INR" to "15000.00"), investSummary.totals())

        val tagSummary = AiToolLogic.spendingSummary(
            listOf(t1, t2, t3),
            groupBy = "tag",
            type = "INVESTMENT",
            tagMap = tagMap
        )
        val tagGroup = tagSummary["groups"]!!.jsonArray.single().jsonObject
        assertEquals("LONG_TERM", tagGroup["group"]!!.jsonPrimitive.content)
        assertEquals(2, tagGroup["count"]!!.jsonPrimitive.content.toInt())
        assertEquals(mapOf("INR" to "15000.00"), tagGroup.totals("totals"))
    }

    @Test
    fun `financialPlan combines budgets, goals, and loans without mixing currencies`() {
        val budgets = listOf(
            BudgetPlanItem(
                name = "Monthly",
                period = "MONTHLY",
                startDate = "2026-10-01",
                endDate = "2026-10-31",
                limit = BigDecimal("50000"),
                spent = BigDecimal("20000"),
                remaining = BigDecimal("30000"),
                percentage = 40.0f,
                currency = "INR",
                categories = listOf("Food & Dining", "Shopping")
            )
        )
        val goals = listOf(
            GoalPlanItem(
                name = "Emergency Fund",
                target = BigDecimal("100000"),
                saved = BigDecimal("60000"),
                remaining = BigDecimal("40000"),
                percentage = 60.0f,
                currency = "INR",
                dueDate = "2027-01-01",
                status = "IN_PROGRESS"
            )
        )
        val loans = listOf(
            LoanPlanItem(
                counterparty = "Bob",
                direction = "LENT",
                principal = BigDecimal("150"),
                remaining = BigDecimal("50"),
                currency = "USD",
                status = "ACTIVE"
            )
        )
        val plan = AiToolLogic.financialPlan(budgets, goals, loans)
        val b = plan["budgets"]!!.jsonArray.single().jsonObject
        assertEquals("Monthly", b["name"]!!.jsonPrimitive.content)
        assertEquals("50000.00", b["limit"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
        assertEquals("INR", b["limit"]!!.jsonObject["currency"]!!.jsonPrimitive.content)

        val g = plan["goals"]!!.jsonArray.single().jsonObject
        assertEquals("Emergency Fund", g["name"]!!.jsonPrimitive.content)
        assertEquals("60000.00", g["saved"]!!.jsonObject["amount"]!!.jsonPrimitive.content)

        val l = plan["loans"]!!.jsonArray.single().jsonObject
        assertEquals("Bob", l["counterparty"]!!.jsonPrimitive.content)
        assertEquals("USD", l["remaining"]!!.jsonObject["currency"]!!.jsonPrimitive.content)
        assertEquals("50.00", l["remaining"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
    }

    @Test
    fun `search matches description in query without exposing description text`() {
        val t1 = txn("UPI Merchant", "250", id = 1).copy(description = "Coffee with team at Blue Tokai")
        val t2 = txn("Amazon", "999", id = 2).copy(description = "USB-C cable")
        val out = AiToolLogic.searchTransactions(listOf(t1, t2), query = "blue tokai", category = null, type = null, limit = 10)
        assertEquals(1, out["total_matches"]!!.jsonPrimitive.content.toInt())
        val item = out["transactions"]!!.jsonArray.single().jsonObject
        assertEquals("UPI Merchant", item["merchant"]!!.jsonPrimitive.content)
        assertFalse(item.containsKey("description"))
        assertFalse(out.toString().contains("Coffee with team"))
    }

    @Test
    fun `search exposes splits, lent shares, group, and profile and filters by group and profile`() {
        val t1 = txn("Supermarket", "5000", id = 1).copy(
            groupId = 10L,
            profileId = 2L,
            lentSharesTotal = BigDecimal("1000")
        )
        val t2 = txn("Cafe", "400", id = 2).copy(bankName = "ICICI", accountNumber = "5678")
        val splitsMap = mapOf(
            1L to listOf(
                TransactionSplitEntity(id = 1, transactionId = 1, category = "Electronics", amount = BigDecimal("3000")),
                TransactionSplitEntity(id = 2, transactionId = 1, category = "Groceries", amount = BigDecimal("2000")),
            )
        )
        val groupMap = mapOf(10L to "Goa Trip")
        val profileMap = mapOf(1L to "Personal", 2L to "Business")
        val accountProfileMap = mapOf("ICICI_5678" to 1L)

        val out = AiToolLogic.searchTransactions(
            all = listOf(t1, t2),
            query = null,
            category = null,
            type = null,
            limit = 10,
            group = "goa trip",
            profile = "Business",
            splitsMap = splitsMap,
            groupMap = groupMap,
            profileMap = profileMap,
            accountProfileMap = accountProfileMap
        )
        assertEquals(1, out["total_matches"]!!.jsonPrimitive.content.toInt())
        val item = out["transactions"]!!.jsonArray.single().jsonObject
        assertEquals("Goa Trip", item["group"]!!.jsonPrimitive.content)
        assertEquals("Business", item["profile"]!!.jsonPrimitive.content)
        assertEquals("1000.00", item["lent_shares_total"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
        assertEquals("4000.00", item["your_share"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
        val splits = item["splits"]!!.jsonArray
        assertEquals(2, splits.size)
        assertEquals("Electronics", splits[0].jsonObject["category"]!!.jsonPrimitive.content)
        assertEquals("3000.00", splits[0].jsonObject["amount"]!!.jsonObject["amount"]!!.jsonPrimitive.content)
    }

    @Test
    fun `summary attributes split transactions to split categories and scales proportionally`() {
        // 5000 total split into 3000 Electronics + 2000 Groceries; 1000 lent share + 1000 linked offset -> 3000 net (1800 / 1200)
        val splitTxn = txn("MegaMart", "5000", category = "Shopping", id = 1).copy(lentSharesTotal = BigDecimal("1000"))
        val plainGrocery = txn("Local Veg", "300", category = "Groceries", id = 2)
        val splitsMap = mapOf(
            1L to listOf(
                TransactionSplitEntity(id = 1, transactionId = 1, category = "Electronics", amount = BigDecimal("3000")),
                TransactionSplitEntity(id = 2, transactionId = 1, category = "Groceries", amount = BigDecimal("2000")),
            )
        )
        val linkMap = mapOf(1L to LinkedTransactionSummary(transactionId = 1L, totalExpenseOffset = BigDecimal("1000"), linkCount = 1))

        val byCategory = AiToolLogic.spendingSummary(
            all = listOf(splitTxn, plainGrocery),
            groupBy = "category",
            type = "EXPENSE",
            linkedSummaryMap = linkMap,
            splitsMap = splitsMap
        )
        assertEquals(mapOf("INR" to "3300.00"), byCategory.totals())
        val groups = byCategory["groups"]!!.jsonArray.associateBy { it.jsonObject["group"]!!.jsonPrimitive.content }
        assertEquals(mapOf("INR" to "1800.00"), groups["Electronics"]!!.jsonObject.totals("totals"))
        assertEquals(mapOf("INR" to "1500.00"), groups["Groceries"]!!.jsonObject.totals("totals"))
        assertEquals(2, groups["Groceries"]!!.jsonObject["count"]!!.jsonPrimitive.content.toInt())

        val monthCat = AiToolLogic.spendingSummary(
            all = listOf(splitTxn),
            groupBy = "month_category",
            type = "EXPENSE",
            linkedSummaryMap = linkMap,
            splitsMap = splitsMap
        )
        val mcGroups = monthCat["groups"]!!.jsonArray.associateBy { it.jsonObject["sub"]!!.jsonPrimitive.content }
        assertEquals("2026-10", mcGroups["Electronics"]!!.jsonObject["group"]!!.jsonPrimitive.content)
        assertEquals(mapOf("INR" to "1800.00"), mcGroups["Electronics"]!!.jsonObject.totals("totals"))
    }

    @Test
    fun `summary supports group_by group and filters by category, tag, group, and profile`() {
        val t1 = txn("Hotel", "4000", category = "Travel", id = 1).copy(groupId = 10L, profileId = 2L)
        val t2 = txn("MegaMart", "5000", category = "Shopping", id = 2).copy(groupId = 10L, bankName = "HDFC", accountNumber = "1234")
        val t3 = txn("Ungrouped Lunch", "500", category = "Food & Dining", id = 3)
        val splitsMap = mapOf(
            2L to listOf(
                TransactionSplitEntity(id = 1, transactionId = 2, category = "Travel", amount = BigDecimal("2000")),
                TransactionSplitEntity(id = 2, transactionId = 2, category = "Groceries", amount = BigDecimal("3000")),
            )
        )
        val groupMap = mapOf(10L to "Goa Trip")
        val tagMap = mapOf(1L to listOf("WANTS"), 2L to listOf("NEEDS"), 3L to listOf("WANTS"))
        val profileMap = mapOf(1L to "Personal", 2L to "Business")
        val accountProfileMap = mapOf("HDFC_1234" to 1L)

        val byGroup = AiToolLogic.spendingSummary(
            all = listOf(t1, t2, t3),
            groupBy = "group",
            type = "EXPENSE",
            splitsMap = splitsMap,
            groupMap = groupMap
        )
        val groupTotals = byGroup["groups"]!!.jsonArray.associateBy { it.jsonObject["group"]!!.jsonPrimitive.content }
        assertEquals(mapOf("INR" to "9000.00"), groupTotals["Goa Trip"]!!.jsonObject.totals("totals"))
        assertEquals(2, groupTotals["Goa Trip"]!!.jsonObject["count"]!!.jsonPrimitive.content.toInt())
        assertEquals(mapOf("INR" to "500.00"), groupTotals["Ungrouped"]!!.jsonObject.totals("totals"))

        // Filter by category="Travel" + group="Goa Trip": includes t1 (4000) + Travel split of t2 (2000)
        val travelInGoa = AiToolLogic.spendingSummary(
            all = listOf(t1, t2, t3),
            groupBy = "month",
            type = "EXPENSE",
            category = "Travel",
            group = "Goa Trip",
            splitsMap = splitsMap,
            groupMap = groupMap
        )
        assertEquals(mapOf("INR" to "6000.00"), travelInGoa.totals())

        // Filter by tag="NEEDS" + profile="Personal" (inherited from HDFC_1234)
        val personalNeeds = AiToolLogic.spendingSummary(
            all = listOf(t1, t2, t3),
            groupBy = "category",
            type = "EXPENSE",
            tag = "NEEDS",
            profile = "Personal",
            tagMap = tagMap,
            splitsMap = splitsMap,
            profileMap = profileMap,
            accountProfileMap = accountProfileMap
        )
        assertEquals(mapOf("INR" to "5000.00"), personalNeeds.totals())
    }

    @Test
    fun `accounts expose alias, profile, statement day and optional tracking_only flag`() {
        val now = LocalDateTime.of(2026, 10, 12, 9, 0)
        val card = AccountBalanceEntity(
            bankName = "ICICI",
            accountLast4 = "1093",
            balance = BigDecimal("3914"),
            timestamp = now,
            isCreditCard = true,
            statementDay = 15,
            alias = "Amazon Pay Card",
            profileId = 2L
        )
        val tracking = AccountBalanceEntity(
            bankName = "AmazonPay",
            accountLast4 = "2222",
            balance = BigDecimal("1200"),
            timestamp = now,
            alias = "Gift Balance",
            profileId = 1L
        )
        val ignored = AccountBalanceEntity(
            bankName = "SBI",
            accountLast4 = "3333",
            balance = BigDecimal("8000"),
            timestamp = now
        )
        val profileMap = mapOf(1L to "Personal", 2L to "Business")
        val trackingKeys = setOf("AmazonPay_2222")
        val ignoredKeys = setOf("SBI_3333")

        val defaultOut = AiToolLogic.accounts(
            balances = listOf(card, tracking, ignored),
            trackingOnlyKeys = trackingKeys,
            ignoredKeys = ignoredKeys,
            profileMap = profileMap
        )["accounts"]!!.jsonArray
        assertEquals(1, defaultOut.size)
        val cardObj = defaultOut.single().jsonObject
        assertEquals("Amazon Pay Card", cardObj["alias"]!!.jsonPrimitive.content)
        assertEquals("Business", cardObj["profile"]!!.jsonPrimitive.content)
        assertEquals("15", cardObj["statement_day"]!!.jsonPrimitive.content)
        assertFalse(cardObj.containsKey("tracking_only"))

        val withTracking = AiToolLogic.accounts(
            balances = listOf(card, tracking, ignored),
            trackingOnlyKeys = trackingKeys,
            ignoredKeys = ignoredKeys,
            includeTrackingOnly = true,
            profileMap = profileMap
        )["accounts"]!!.jsonArray
        assertEquals(2, withTracking.size)
        val trackingObj = withTracking[1].jsonObject
        assertEquals("Gift Balance", trackingObj["alias"]!!.jsonPrimitive.content)
        assertEquals("Personal", trackingObj["profile"]!!.jsonPrimitive.content)
        assertTrue(trackingObj["tracking_only"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `subscriptions merge active recurring templates with source discriminator`() {
        val sub = SubscriptionEntity(
            id = 1L,
            merchantName = "Netflix",
            amount = BigDecimal("649"),
            nextPaymentDate = LocalDate.of(2026, 11, 1),
            billingCycle = "Monthly",
            category = "Entertainment"
        )
        val activeRecurring = RecurringTransactionEntity(
            id = 2L,
            merchantName = "House Rent",
            amount = BigDecimal("25000"),
            currency = "INR",
            category = "Rent & Housing",
            transactionType = TransactionType.EXPENSE,
            frequency = RecurringFrequency.MONTHLY,
            nextDueDate = LocalDate.of(2026, 11, 5),
            isActive = true
        )
        val inactiveRecurring = activeRecurring.copy(id = 3L, merchantName = "Paused", isActive = false)

        val out = AiToolLogic.subscriptions(listOf(sub), listOf(activeRecurring, inactiveRecurring))
        val items = out["subscriptions"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, items.size)
        assertEquals("Netflix", items[0]["merchant"]!!.jsonPrimitive.content)
        assertEquals("subscription", items[0]["source"]!!.jsonPrimitive.content)
        assertEquals("House Rent", items[1]["merchant"]!!.jsonPrimitive.content)
        assertEquals("recurring_template", items[1]["source"]!!.jsonPrimitive.content)
        assertEquals("Monthly", items[1]["billing_cycle"]!!.jsonPrimitive.content)
        assertEquals("2026-11-05", items[1]["next_payment"]!!.jsonPrimitive.content)
        assertEquals("Rent & Housing", items[1]["category"]!!.jsonPrimitive.content)
    }

    @Test
    fun `search and summary support aliases, exclude filters, subCategories and echo filters`() {
        val out = AiToolLogic.searchTransactions(
            all = listOf(txn("AMZN PAY", "500", category = "Shopping", id = 1L), txn("Swiggy", "250", category = "Dining", id = 2L)),
            query = "Amazon",
            category = null,
            type = null,
            limit = 10,
            aliases = mapOf("AMZN PAY" to "Amazon"),
            excludeCategories = listOf("Food"),
            subCategories = mapOf("Food" to listOf("Dining")),
        )
        val rows = out["transactions"]!!.jsonArray
        assertEquals(1, rows.size)
        assertEquals("1", rows[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("Amazon", rows[0].jsonObject["alias"]!!.jsonPrimitive.content)
        assertTrue("filters" in out)

        val summary = AiToolLogic.spendingSummary(
            all = listOf(txn("AMZN PAY", "500", category = "Shopping", id = 1L), txn("Swiggy", "250", category = "Dining", id = 2L)),
            groupBy = "merchant",
            type = "EXPENSE",
            aliases = mapOf("AMZN PAY" to "Amazon"),
            excludeCategories = listOf("Food"),
            subCategories = mapOf("Food" to listOf("Dining")),
        )
        assertTrue("filters" in summary)
        val groups = summary["groups"]!!.jsonArray
        assertEquals(1, groups.size)
        assertEquals("Amazon", groups[0].jsonObject["group"]!!.jsonPrimitive.content)
    }

    @Test
    fun `shareableRules masks SMS text and narration values and categories include default_tag`() {
        val rule = TransactionRule(
            id = "r1",
            name = "Mask test",
            conditions = listOf(
                RuleCondition(TransactionField.SMS_TEXT, ConditionOperator.CONTAINS, "OTP 9988"),
                RuleCondition(TransactionField.NARRATION, ConditionOperator.CONTAINS, "private note"),
                RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Swiggy"),
            ),
            actions = listOf(RuleAction(TransactionField.NARRATION, ActionType.SET, "secret memo"))
        )
        val encoded = AiToolLogic.listRules(listOf(rule))
        assertFalse(encoded.contains("OTP 9988"))
        assertFalse(encoded.contains("private note"))
        assertFalse(encoded.contains("secret memo"))
        assertTrue(encoded.contains(AiToolLogic.HIDDEN_SMS_TEXT))
        assertTrue(encoded.contains(AiToolLogic.HIDDEN_NOTE))

        val cats = AiToolLogic.categories(
            listOf(CategoryEntity(name = "Groceries", color = "#4CAF50", defaultTag = "NEEDS"))
        )["categories"]!!.jsonArray
        assertEquals("NEEDS", cats[0].jsonObject["default_tag"]!!.jsonPrimitive.content)
    }
}
