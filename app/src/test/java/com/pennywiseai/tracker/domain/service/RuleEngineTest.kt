package com.pennywiseai.tracker.domain.service

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.LocationRuleChange
import com.pennywiseai.tracker.domain.model.rule.LogicalOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import com.pennywiseai.tracker.domain.model.rule.locationChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDateTime
import java.util.UUID

/**
 * Covers the account (BANK_NAME) rule action added for issue #373 — previously a
 * rule could select "account" but the engine silently ignored it.
 */
class RuleEngineTest {

    private val engine = RuleEngine()

    // --- HEAD: BANK_NAME action tests (SET / CLEAR) ---

    private fun txn(bankName: String? = null) = TransactionEntity(
        amount = BigDecimal("100.00"),
        merchantName = "Coffee Shop",
        category = "Food",
        transactionType = TransactionType.EXPENSE,
        dateTime = LocalDateTime.of(2026, 1, 1, 10, 0),
        transactionHash = "hash-1",
        bankName = bankName
    )

    private fun rule(action: RuleAction) = TransactionRule(
        name = "rule",
        conditions = listOf(
            RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Coffee")
        ),
        actions = listOf(action)
    )

    @Test
    fun `SET account action sets the bank name`() {
        val (result, applications) = engine.evaluateRules(
            txn(),
            smsText = null,
            rules = listOf(rule(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "HDFC Bank")))
        )

        assertEquals("HDFC Bank", result.bankName)
        assertTrue(applications.isNotEmpty())
    }

    @Test
    fun `CLEAR account action clears the bank name`() {
        val (result, _) = engine.evaluateRules(
            txn(bankName = "HDFC Bank"),
            smsText = null,
            rules = listOf(rule(RuleAction(TransactionField.BANK_NAME, ActionType.CLEAR, "")))
        )

        assertNull(result.bankName)
    }

    // --- Incoming: ACCOUNT condition tests (EQUALS, CONTAINS, etc.) ---

    @Test
    fun `evaluates ACCOUNT EQUALS when bankName and accountNumber match`() {
        val txn = transaction(
            bankName = "HDFC Bank",
            accountNumber = "12345678"
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.EQUALS,
            value = "HDFC Bank||5678"
        )
        val rule = rule(condition)

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertTrue("Expected rule to match", applications.isNotEmpty())
    }

    @Test
    fun `evaluates ACCOUNT NOT_EQUALS when account differs`() {
        val txn = transaction(
            bankName = "HDFC Bank",
            accountNumber = "12345678"
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.NOT_EQUALS,
            value = "HDFC Bank||9999"
        )
        val rule = rule(condition)

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertTrue("Expected rule to match because account differs", applications.isNotEmpty())
    }

    @Test
    fun `evaluates ACCOUNT EQUALS as false when bankName differs`() {
        val txn = transaction(
            bankName = "State Bank of India",
            accountNumber = "12345678"
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.EQUALS,
            value = "HDFC Bank||5678"
        )
        val rule = rule(condition)

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertFalse("Expected rule to NOT match because bankName differs", applications.isNotEmpty())
    }

    @Test
    fun `evaluates ACCOUNT EQUALS as false when accountNumber is null`() {
        val txn = transaction(
            bankName = "HDFC Bank",
            accountNumber = null
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.EQUALS,
            value = "HDFC Bank||5678"
        )
        val rule = rule(condition)

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertFalse("Expected rule to NOT match when accountNumber is null",
            applications.isNotEmpty())
    }

    @Test
    fun `evaluates ACCOUNT EQUALS as false when bankName is null`() {
        val txn = transaction(
            bankName = null,
            accountNumber = "12345678"
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.EQUALS,
            value = "HDFC Bank||5678"
        )
        val rule = rule(condition)

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertFalse("Expected rule to NOT match because bankName is null", applications.isNotEmpty())
    }

    @Test
    fun `evaluates ACCOUNT NOT_EQUALS as false when accountNumber is null`() {
        val txn = transaction(
            bankName = "HDFC Bank",
            accountNumber = null
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.NOT_EQUALS,
            value = "HDFC Bank||5678"
        )
        val rule = rule(condition)

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertFalse("Expected rule to NOT match when accountNumber is null",
            applications.isNotEmpty())
    }

    @Test
    fun `evaluates ACCOUNT NOT_EQUALS as false when bankName is null`() {
        val txn = transaction(
            bankName = null,
            accountNumber = "12345678"
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.NOT_EQUALS,
            value = "HDFC Bank||5678"
        )
        val rule = rule(condition)

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertFalse("Expected rule to NOT match when bankName is null",
            applications.isNotEmpty())
    }

    @Test
    fun `evaluates ACCOUNT NOT_EQUALS as false when both bankName and accountNumber are null`() {
        val txn = transaction(
            bankName = null,
            accountNumber = null
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.NOT_EQUALS,
            value = "HDFC Bank||5678"
        )
        val rule = rule(condition)

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertFalse("Expected rule to NOT match when both bankName and accountNumber are null",
            applications.isNotEmpty())
    }

    @Test
    fun `evaluates ACCOUNT NOT_EQUALS as false when account matches`() {
        val txn = transaction(
            bankName = "HDFC Bank",
            accountNumber = "12345678"
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.NOT_EQUALS,
            value = "HDFC Bank||5678"
        )
        val rule = rule(condition)

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertFalse("Expected NOT_EQUALS to NOT match when account matches",
            applications.isNotEmpty())
    }

    @Test
    fun `evaluates ACCOUNT EQUALS correctly with mixed case bank name`() {
        val txn = transaction(
            bankName = "hdfc bank",
            accountNumber = "12345678"
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.EQUALS,
            value = "HDFC Bank||5678"
        )
        val rule = rule(condition)

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertTrue("Expected EQUALS to be case-insensitive", applications.isNotEmpty())
    }

    // --- Combination with other fields ---

    @Test
    fun `ACCOUNT EQUALS combined with AMOUNT condition using AND`() {
        val txn = transaction(
            bankName = "HDFC Bank",
            accountNumber = "12345678",
            amount = BigDecimal("500.00")
        )
        val conditions = listOf(
            RuleCondition(
                field = TransactionField.ACCOUNT,
                operator = ConditionOperator.EQUALS,
                value = "HDFC Bank||5678"
            ),
            RuleCondition(
                field = TransactionField.AMOUNT,
                operator = ConditionOperator.GREATER_THAN,
                value = "100",
                logicalOperator = LogicalOperator.AND
            )
        )
        val rule = TransactionRule(
            name = "Combined AND Rule",
            conditions = conditions,
            actions = listOf(RuleAction(
                field = TransactionField.CATEGORY,
                actionType = ActionType.SET,
                value = "Matched"
            ))
        )

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertTrue("Expected combined AND conditions to match", applications.isNotEmpty())
    }

    @Test
    fun `ACCOUNT EQUALS with AMOUNT condition using AND when amount fails`() {
        val txn = transaction(
            bankName = "HDFC Bank",
            accountNumber = "12345678",
            amount = BigDecimal("50.00")
        )
        val conditions = listOf(
            RuleCondition(
                field = TransactionField.ACCOUNT,
                operator = ConditionOperator.EQUALS,
                value = "HDFC Bank||5678"
            ),
            RuleCondition(
                field = TransactionField.AMOUNT,
                operator = ConditionOperator.GREATER_THAN,
                value = "100",
                logicalOperator = LogicalOperator.AND
            )
        )
        val rule = TransactionRule(
            name = "Combined AND Rule - Should Fail",
            conditions = conditions,
            actions = listOf(RuleAction(
                field = TransactionField.CATEGORY,
                actionType = ActionType.SET,
                value = "Matched"
            ))
        )

        val (_, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertFalse("Expected combined AND conditions to NOT match when amount is too low",
            applications.isNotEmpty())
    }

    @Test
    fun `shouldBlockTransaction returns rule when ACCOUNT condition matches with BLOCK action`() {
        val txn = transaction(
            bankName = "Suspicious Bank",
            accountNumber = "99998888"
        )
        val condition = RuleCondition(
            field = TransactionField.ACCOUNT,
            operator = ConditionOperator.EQUALS,
            value = "Suspicious Bank||8888"
        )
        val rule = TransactionRule(
            name = "Block Suspicious Account",
            conditions = listOf(condition),
            actions = listOf(RuleAction(
                field = TransactionField.CATEGORY,
                actionType = ActionType.BLOCK,
                value = ""
            ))
        )

        val result = engine.shouldBlockTransaction(txn, null, listOf(rule))

        assertNotNull("Expected blocking rule to match", result)
    }

    // --- TYPE action / condition tests (#515) ---

    @Test
    fun `SET TYPE action can set transaction type to EXPENSE`() {
        val txn = transaction(
            merchantName = "Amazon",
            transactionType = TransactionType.CREDIT
        )
        val rule = TransactionRule(
            name = "Mark card spend as expense",
            conditions = listOf(
                RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Amazon")
            ),
            actions = listOf(
                RuleAction(TransactionField.TYPE, ActionType.SET, "EXPENSE")
            )
        )

        val (result, applications) = engine.evaluateRules(txn, null, listOf(rule))

        assertEquals(TransactionType.EXPENSE, result.transactionType)
        assertTrue(applications.isNotEmpty())
    }

    @Test
    fun `SET TYPE action with unknown value keeps the original type`() {
        val txn = transaction(
            merchantName = "Amazon",
            transactionType = TransactionType.CREDIT
        )
        val rule = TransactionRule(
            name = "Bad type value",
            conditions = listOf(
                RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Amazon")
            ),
            actions = listOf(
                RuleAction(TransactionField.TYPE, ActionType.SET, "Outgoing")
            )
        )

        val (result, _) = engine.evaluateRules(txn, null, listOf(rule))

        assertEquals(TransactionType.CREDIT, result.transactionType)
    }

    @Test
    fun `evaluateRulesForType applies a TYPE EXPENSE rule to expense transactions`() {
        val txn = transaction(transactionType = TransactionType.EXPENSE)
        val rule = TransactionRule(
            name = "Expense-only rule",
            conditions = listOf(
                RuleCondition(TransactionField.TYPE, ConditionOperator.EQUALS, "EXPENSE")
            ),
            actions = listOf(
                RuleAction(TransactionField.CATEGORY, ActionType.SET, "General")
            )
        )

        val (_, applications) = engine.evaluateRulesForType(
            txn,
            smsText = null,
            rules = listOf(rule),
            type = TransactionType.EXPENSE
        )

        assertTrue(applications.isNotEmpty())
    }

    @Test
    fun `evaluateRulesForType filters out a TYPE EXPENSE rule for income transactions`() {
        val txn = transaction(transactionType = TransactionType.INCOME)
        val rule = TransactionRule(
            name = "Expense-only rule",
            conditions = listOf(
                RuleCondition(TransactionField.TYPE, ConditionOperator.EQUALS, "EXPENSE")
            ),
            actions = listOf(
                RuleAction(TransactionField.CATEGORY, ActionType.SET, "General")
            )
        )

        val (_, applications) = engine.evaluateRulesForType(
            txn,
            smsText = null,
            rules = listOf(rule),
            type = TransactionType.INCOME
        )

        assertTrue(applications.isEmpty())
    }

    // --- factory helpers (shared) ---

    @Test
    fun `OR matches when either amount condition holds (#843)`() {
        val rule = TransactionRule(
            name = "Outside 500-600",
            conditions = listOf(
                RuleCondition(TransactionField.AMOUNT, ConditionOperator.LESS_THAN, "500"),
                RuleCondition(TransactionField.AMOUNT, ConditionOperator.GREATER_THAN, "600", LogicalOperator.OR)
            ),
            actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.SET, "Others"))
        )
        fun matches(amount: String) =
            engine.evaluateRules(transaction(amount = BigDecimal(amount)), null, listOf(rule)).second.isNotEmpty()

        assertTrue(matches("100"))
        assertTrue(matches("700"))
        assertFalse(matches("550"))
    }

    @Test
    fun `time conditions match whichever digits they were saved in`() {
        val at0915 = transaction(dateTime = LocalDateTime.of(2026, 1, 5, 9, 15))
        fun matches(field: TransactionField, op: ConditionOperator, value: String) = engine.evaluateRules(
            at0915, null,
            listOf(TransactionRule(
                name = "r",
                conditions = listOf(RuleCondition(field, op, value)),
                actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.SET, "Investments"))
            ))
        ).second.isNotEmpty()

        val default = java.util.Locale.getDefault()
        try {
            // An Arabic default locale must not leak into the field value.
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-SA"))
            assertTrue(matches(TransactionField.TRANSACTION_HOUR, ConditionOperator.EQUALS, "09"))
            assertTrue(matches(TransactionField.TRANSACTION_HOUR, ConditionOperator.EQUALS, "٠٩"))
            assertTrue(matches(TransactionField.TRANSACTION_DAY_OF_MONTH, ConditionOperator.EQUALS, "٠٥"))
            assertTrue(matches(TransactionField.TRANSACTION_TIME, ConditionOperator.GREATER_THAN_OR_EQUAL, "09:00"))
            assertTrue(matches(TransactionField.TRANSACTION_TIME, ConditionOperator.LESS_THAN, "٠٩:٣٠"))
            assertFalse(matches(TransactionField.TRANSACTION_HOUR, ConditionOperator.EQUALS, "١٠"))
        } finally {
            java.util.Locale.setDefault(default)
        }
    }

    private fun transaction(
        bankName: String? = "HDFC Bank",
        accountNumber: String? = "12345678",
        amount: BigDecimal = BigDecimal("100.00"),
        merchantName: String = "Test",
        category: String = "",
        transactionType: TransactionType = TransactionType.EXPENSE,
        dateTime: LocalDateTime = LocalDateTime.now(),
        transactionHash: String = UUID.randomUUID().toString()
    ): TransactionEntity = TransactionEntity(
        id = 1,
        amount = amount,
        merchantName = merchantName,
        category = category,
        transactionType = transactionType,
        dateTime = dateTime,
        bankName = bankName,
        accountNumber = accountNumber,
        transactionHash = transactionHash
    )

    private fun rule(condition: RuleCondition): TransactionRule = TransactionRule(
        name = "Test Rule",
        conditions = listOf(condition),
        actions = listOf(RuleAction(
            field = TransactionField.CATEGORY,
            actionType = ActionType.SET,
            value = "Auto-Categorized"
        ))
    )

    // --- AMOUNT equality is numeric, not textual ---

    @Test
    fun `amount equals matches a numerically equal value written differently`() {
        // The field value is BigDecimal.toString() — "100.00" — so a rule typed
        // as "100" used to string-compare and never fire.
        val rule = TransactionRule(
            name = "Exactly 100",
            conditions = listOf(
                RuleCondition(
                    field = TransactionField.AMOUNT,
                    operator = ConditionOperator.EQUALS,
                    value = "100"
                )
            ),
            actions = listOf(
                RuleAction(TransactionField.CATEGORY, ActionType.SET, "Matched")
            )
        )

        val (result, applications) = engine.evaluateRules(
            transaction(amount = BigDecimal("100.00")), null, listOf(rule)
        )

        assertEquals("Matched", result.category)
        assertEquals(1, applications.size)
    }

    @Test
    fun `amount equals still rejects a different number`() {
        val rule = TransactionRule(
            name = "Exactly 100",
            conditions = listOf(
                RuleCondition(
                    field = TransactionField.AMOUNT,
                    operator = ConditionOperator.EQUALS,
                    value = "100"
                )
            ),
            actions = listOf(
                RuleAction(TransactionField.CATEGORY, ActionType.SET, "Matched")
            )
        )

        val (_, applications) = engine.evaluateRules(
            transaction(amount = BigDecimal("101.00")), null, listOf(rule)
        )

        assertTrue(applications.isEmpty())
    }

    @Test
    fun `amount not equals is numeric too`() {
        val rule = TransactionRule(
            name = "Anything but 100",
            conditions = listOf(
                RuleCondition(
                    field = TransactionField.AMOUNT,
                    operator = ConditionOperator.NOT_EQUALS,
                    value = "100"
                )
            ),
            actions = listOf(
                RuleAction(TransactionField.CATEGORY, ActionType.SET, "Matched")
            )
        )

        val (_, applications) = engine.evaluateRules(
            transaction(amount = BigDecimal("100.00")), null, listOf(rule)
        )

        assertTrue("100.00 must not count as 'not equal to 100'", applications.isEmpty())
    }

    @Test
    fun `non-amount equality is still a plain text match`() {
        val rule = TransactionRule(
            name = "Merchant is Zomato",
            conditions = listOf(
                RuleCondition(
                    field = TransactionField.MERCHANT,
                    operator = ConditionOperator.EQUALS,
                    value = "zomato"
                )
            ),
            actions = listOf(
                RuleAction(TransactionField.CATEGORY, ActionType.SET, "Matched")
            )
        )

        val (result, _) = engine.evaluateRules(
            transaction(merchantName = "Zomato"), null, listOf(rule)
        )

        assertEquals("Matched", result.category)
    }

    // --- Metadata parity & location & type/category mapping ---

    @Test
    fun `location within radius matches nearby and misses distant`() {
        val rule = TransactionRule(
            name = "Near Office",
            conditions = listOf(
                RuleCondition(TransactionField.LOCATION, ConditionOperator.WITHIN_RADIUS, "12.97160,77.59460|200")
            ),
            actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.SET, "Work"))
        )

        val (nearResult, nearApps) = engine.evaluateRules(
            transaction(), null, listOf(rule), location = 12.97200 to 77.59480
        )
        assertEquals("Work", nearResult.category)
        assertEquals(1, nearApps.size)

        val (farResult, farApps) = engine.evaluateRules(
            transaction(), null, listOf(rule), location = 13.05000 to 77.65000
        )
        assertEquals("", farResult.category)
        assertTrue(farApps.isEmpty())
    }

    @Test
    fun `location set and clear actions record changes and flow to downstream rules`() {
        val setLocRule = TransactionRule(
            name = "Assign Home Coords",
            priority = 1,
            conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.EQUALS, "Test")),
            actions = listOf(RuleAction(TransactionField.LOCATION, ActionType.SET, "12.97160,77.59460"))
        )
        val nearHomeRule = TransactionRule(
            name = "Categorize Home",
            priority = 2,
            conditions = listOf(RuleCondition(TransactionField.LOCATION, ConditionOperator.WITHIN_RADIUS, "12.97160,77.59460|100")),
            actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.SET, "Home"))
        )

        val (result, apps) = engine.evaluateRules(transaction(), null, listOf(setLocRule, nearHomeRule))
        assertEquals("Home", result.category)
        val locChange = apps.locationChange()
        assertEquals(LocationRuleChange.Set(12.97160, 77.59460), locChange)

        val clearRule = TransactionRule(
            name = "Clear Location",
            conditions = listOf(RuleCondition(TransactionField.LOCATION, ConditionOperator.IS_NOT_EMPTY, "")),
            actions = listOf(RuleAction(TransactionField.LOCATION, ActionType.CLEAR, ""))
        )
        val (_, clearApps) = engine.evaluateRules(
            transaction(), null, listOf(clearRule), location = 12.97160 to 77.59460
        )
        assertEquals(LocationRuleChange.Clear, clearApps.locationChange())
    }

    @Test
    fun `account set action updates bankName and accountNumber`() {
        val rule = TransactionRule(
            name = "Move to HDFC",
            conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Test")),
            actions = listOf(RuleAction(TransactionField.ACCOUNT, ActionType.SET, "HDFC Bank||4321"))
        )

        val (result, _) = engine.evaluateRules(transaction(), null, listOf(rule))
        assertEquals("HDFC Bank", result.bankName)
        assertEquals("4321", result.accountNumber)
    }

    @Test
    fun `metadata fields recurring excluded reference currency and smsSender work in conditions and actions`() {
        val tx = transaction().copy(
            smsSender = "VM-HDFCBK",
            reference = null,
            currency = "INR",
            isRecurring = false,
            excludedFromAnalytics = false
        )
        val rule = TransactionRule(
            name = "Metadata Rule",
            conditions = listOf(
                RuleCondition(TransactionField.SMS_SENDER, ConditionOperator.CONTAINS, "HDFC"),
                RuleCondition(TransactionField.REFERENCE, ConditionOperator.IS_EMPTY, "", LogicalOperator.AND),
                RuleCondition(TransactionField.CURRENCY, ConditionOperator.EQUALS, "INR", LogicalOperator.AND)
            ),
            actions = listOf(
                RuleAction(TransactionField.IS_RECURRING, ActionType.SET, "true"),
                RuleAction(TransactionField.EXCLUDED_FROM_ANALYTICS, ActionType.SET, "true"),
                RuleAction(TransactionField.REFERENCE, ActionType.SET, "AUTO-REF"),
                RuleAction(TransactionField.CURRENCY, ActionType.SET, "USD")
            )
        )

        val (result, apps) = engine.evaluateRules(tx, null, listOf(rule))
        assertEquals(true, result.isRecurring)
        assertEquals(true, result.excludedFromAnalytics)
        assertEquals("AUTO-REF", result.reference)
        assertEquals("USD", result.currency)
        assertEquals(4, apps.single().fieldsModified.size)
    }

    @Test
    fun `type change resets incompatible category unless explicit category action is given`() {
        val ruleOnlyType = TransactionRule(
            name = "Mark Income",
            conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Test")),
            actions = listOf(RuleAction(TransactionField.TYPE, ActionType.SET, "INCOME"))
        )
        val check: (String, TransactionType) -> Boolean = { categoryName, type ->
            when (type) {
                TransactionType.INCOME -> categoryName in setOf("Salary", "Others")
                TransactionType.EXPENSE -> categoryName in setOf("Food", "Others")
                else -> true
            }
        }

        val (resetResult, resetApps) = engine.evaluateRules(
            transaction(category = "Food", transactionType = TransactionType.EXPENSE),
            null,
            listOf(ruleOnlyType),
            categoryCompatibilityCheck = check
        )
        assertEquals(TransactionType.INCOME, resetResult.transactionType)
        assertEquals("Income", resetResult.category)
        assertEquals(2, resetApps.single().fieldsModified.size)

        val ruleWithExplicitCategory = ruleOnlyType.copy(
            actions = listOf(
                RuleAction(TransactionField.TYPE, ActionType.SET, "INCOME"),
                RuleAction(TransactionField.CATEGORY, ActionType.SET, "Salary")
            )
        )
        val (explicitResult, _) = engine.evaluateRules(
            transaction(category = "Food", transactionType = TransactionType.EXPENSE),
            null,
            listOf(ruleWithExplicitCategory),
            categoryCompatibilityCheck = check
        )
        assertEquals(TransactionType.INCOME, explicitResult.transactionType)
        assertEquals("Salary", explicitResult.category)
    }
}
