package com.pennywiseai.tracker.domain.service

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import com.pennywiseai.tracker.data.database.entity.TransactionType
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.LogicalOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.domain.model.rule.TransactionRule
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

    // --- Picked account on the SET account action (#1394) ---

    @Test
    fun `SET account action with a picked account sets bank and last4 together`() {
        val (result, applications) = engine.evaluateRules(
            transaction(bankName = "Bank A", accountNumber = "1111", merchantName = "Coffee Shop"),
            smsText = null,
            rules = listOf(rule(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "Bank B||2222")))
        )

        assertEquals("Bank B", result.bankName)
        assertEquals("2222", result.accountNumber)
        val mod = applications.single().fieldsModified.single()
        assertEquals("Bank A||1111", mod.oldValue)
        assertEquals("Bank B||2222", mod.newValue)
    }

    @Test
    fun `SET account action keeps a cash account's blank number`() {
        val (result, _) = engine.evaluateRules(
            transaction(bankName = "Bank A", accountNumber = "1111", merchantName = "Coffee Shop"),
            smsText = null,
            rules = listOf(rule(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "Cash||")))
        )

        assertEquals("Cash", result.bankName)
        assertEquals("", result.accountNumber)
    }

    @Test
    fun `SET account action already on that account changes nothing`() {
        val original = transaction(bankName = "Bank B", accountNumber = "99992222", merchantName = "Coffee Shop")
        val (result, applications) = engine.evaluateRules(
            original,
            smsText = null,
            rules = listOf(rule(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "Bank B||2222")))
        )

        // The stored full number isn't trimmed to its last four.
        assertEquals(original, result)
        assertTrue(applications.isEmpty())
    }

    @Test
    fun `SET account action gives a cash row with no number the cash account's blank one`() {
        // Rows saved before #913 can hold a null number; the ACCOUNT condition
        // only matches "Cash||" once it is "".
        val (result, applications) = engine.evaluateRules(
            transaction(bankName = "Cash", accountNumber = null, merchantName = "Coffee Shop"),
            smsText = null,
            rules = listOf(rule(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "Cash||")))
        )

        assertEquals("", result.accountNumber)
        assertEquals("Cash||", applications.single().fieldsModified.single().newValue)
    }

    @Test
    fun `SET account action moves between cash accounts whose names end alike`() {
        val (result, applications) = engine.evaluateRules(
            transaction(bankName = "Cash", accountNumber = "Home 2026", merchantName = "Coffee Shop"),
            smsText = null,
            rules = listOf(rule(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "Cash||Trip 2026")))
        )

        assertEquals("Trip 2026", result.accountNumber)
        assertEquals("Cash||Trip 2026", applications.single().fieldsModified.single().newValue)
    }

    @Test
    fun `SET account action moves a cash row onto a cash account named like its last four`() {
        val (result, applications) = engine.evaluateRules(
            transaction(bankName = "Cash", accountNumber = "Home 2026", merchantName = "Coffee Shop"),
            smsText = null,
            rules = listOf(rule(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "Cash||2026")))
        )

        assertEquals("2026", result.accountNumber)
        val mod = applications.single().fieldsModified.single()
        // The recorded old value names the whole Cash account, not "Cash||2026".
        assertEquals("Cash||Home 2026", mod.oldValue)
        assertEquals("Cash||2026", mod.newValue)
    }

    @Test
    fun `SET account action leaves one leg of a linked transfer on its account`() {
        // Each leg carries the pair's shared from/to; moved alone it would match
        // neither end and drop out of both balances.
        val leg = transaction(bankName = "Bank A", accountNumber = "1111", merchantName = "Coffee Shop").copy(
            transactionType = TransactionType.TRANSFER,
            transferPairId = "pair-1",
            fromBankName = "Bank A",
            fromAccount = "1111",
            toBankName = "Bank B",
            toAccount = "2222"
        )
        val (result, applications) = engine.evaluateRules(
            leg,
            smsText = null,
            rules = listOf(rule(RuleAction(TransactionField.BANK_NAME, ActionType.SET, "Bank C||3333")))
        )

        assertEquals(leg, result)
        assertTrue(applications.isEmpty())
    }

    @Test
    fun `ACCOUNT condition matches a cash account by its whole name`() {
        val condition = { op: ConditionOperator ->
            TransactionRule(
                name = "rule",
                conditions = listOf(RuleCondition(TransactionField.ACCOUNT, op, "Cash||Trip 2026")),
                actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.SET, "Travel"))
            )
        }
        val txn = transaction(bankName = "Cash", accountNumber = "Trip 2026")

        assertTrue(engine.evaluateRules(txn, null, listOf(condition(ConditionOperator.EQUALS))).second.isNotEmpty())
        assertTrue(engine.evaluateRules(txn, null, listOf(condition(ConditionOperator.NOT_EQUALS))).second.isEmpty())
    }

    @Test
    fun `legacy free-text account action still sets the bank name only`() {
        // A rule saved before the picker, as it decodes from the database or a backup.
        val legacy = engine.deserializeActions(
            """[{"field":"BANK_NAME","actionType":"SET","value":"Bank B"}]"""
        ).single()

        val (result, applications) = engine.evaluateRules(
            transaction(bankName = "Bank A", accountNumber = "1111", merchantName = "Coffee Shop"),
            smsText = null,
            rules = listOf(rule(legacy))
        )

        assertTrue(legacy.validate())
        assertEquals("Bank B", result.bankName)
        assertEquals("1111", result.accountNumber)
        assertEquals("Bank B", applications.single().fieldsModified.single().newValue)
    }

    // --- Transfer leg actions (#1068) ---

    @Test
    fun `transfer account actions set both legs, after a TYPE action listed later`() {
        val transferRule = TransactionRule(
            name = "rule",
            conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Coffee")),
            actions = listOf(
                RuleAction(TransactionField.TRANSFER_FROM_ACCOUNT, ActionType.SET, "Bank A||1111"),
                RuleAction(TransactionField.TRANSFER_TO_ACCOUNT, ActionType.SET, "Cash||"),
                RuleAction(TransactionField.TYPE, ActionType.SET, "TRANSFER")
            )
        )

        val (result, applications) = engine.evaluateRules(txn(bankName = "Bank A"), null, listOf(transferRule))

        assertEquals(TransactionType.TRANSFER, result.transactionType)
        assertEquals("1111", result.fromAccount)
        assertEquals("Bank A", result.fromBankName)
        assertEquals("", result.toAccount)
        assertEquals("Cash", result.toBankName)
        // The row's own account is untouched.
        assertEquals("Bank A", result.bankName)
        assertEquals(3, applications.single().fieldsModified.size)
    }

    @Test
    fun `transfer account action is skipped on a non-transfer`() {
        val (result, applications) = engine.evaluateRules(
            txn(),
            smsText = null,
            rules = listOf(rule(RuleAction(TransactionField.TRANSFER_TO_ACCOUNT, ActionType.SET, "Bank B||2222")))
        )

        assertNull(result.toAccount)
        assertNull(result.toBankName)
        assertTrue(applications.isEmpty())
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

    // --- No SMS text (file imports, manual entries) ---

    @Test
    fun `SMS text conditions never match a transaction without SMS text`() {
        val blockUnlessOtp = rule(RuleCondition(TransactionField.SMS_TEXT, ConditionOperator.NOT_CONTAINS, "OTP"))
            .copy(actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.BLOCK, "")))
        val tagEmpty = rule(RuleCondition(TransactionField.SMS_TEXT, ConditionOperator.IS_EMPTY, ""))

        assertNull(engine.shouldBlockTransaction(transaction(), null, listOf(blockUnlessOtp)))
        assertTrue(engine.evaluateRules(transaction(), null, listOf(tagEmpty)).second.isEmpty())
        // With SMS text the same conditions still apply.
        assertNotNull(engine.shouldBlockTransaction(transaction(), "Debited Rs.100", listOf(blockUnlessOtp)))
        assertFalse(engine.evaluateRules(transaction(), "", listOf(tagEmpty)).second.isEmpty())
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

    @Test
    fun `negative and list operators the editor offers on text fields (#1481)`() {
        val txn = transaction(bankName = "HDFC Bank", merchantName = "Coffee Shop", category = "Food")
            .copy(description = "team lunch")
        fun matches(field: TransactionField, op: ConditionOperator, value: String) =
            engine.evaluateRules(txn, null, listOf(rule(RuleCondition(field, op, value)))).second.isNotEmpty()

        for ((field, own) in listOf(
            TransactionField.MERCHANT to "Coffee Shop",
            TransactionField.CATEGORY to "Food",
            TransactionField.NARRATION to "team lunch",
            TransactionField.BANK_NAME to "HDFC Bank"
        )) {
            assertFalse("$field NOT_EQUALS own", matches(field, ConditionOperator.NOT_EQUALS, own.uppercase()))
            assertTrue("$field NOT_EQUALS other", matches(field, ConditionOperator.NOT_EQUALS, "zzz"))
            assertFalse("$field NOT_CONTAINS own", matches(field, ConditionOperator.NOT_CONTAINS, own.take(3)))
            assertTrue("$field NOT_CONTAINS other", matches(field, ConditionOperator.NOT_CONTAINS, "zzz"))
            assertTrue("$field IN", matches(field, ConditionOperator.IN, "zzz, $own"))
            assertFalse("$field IN other", matches(field, ConditionOperator.IN, "zzz,yyy"))
            assertFalse("$field NOT_IN", matches(field, ConditionOperator.NOT_IN, "zzz, $own"))
            assertTrue("$field NOT_IN other", matches(field, ConditionOperator.NOT_IN, "zzz,yyy"))
        }
    }

    @Test
    fun `day of week NOT_IN and inclusive date bounds (#1481)`() {
        // 2026-01-05 is a Monday (1).
        val txn = transaction(dateTime = LocalDateTime.of(2026, 1, 5, 9, 15))
        fun matches(field: TransactionField, op: ConditionOperator, value: String) =
            engine.evaluateRules(txn, null, listOf(rule(RuleCondition(field, op, value)))).second.isNotEmpty()

        assertFalse(matches(TransactionField.TRANSACTION_DAY_OF_WEEK, ConditionOperator.NOT_IN, "1,6,7"))
        assertTrue(matches(TransactionField.TRANSACTION_DAY_OF_WEEK, ConditionOperator.NOT_IN, "6,7"))
        // Padded or unpadded, a day or hour number is the same number (#1818).
        assertFalse(matches(TransactionField.TRANSACTION_DAY_OF_WEEK, ConditionOperator.NOT_IN, "01,6,7"))
        assertTrue(matches(TransactionField.TRANSACTION_DAY_OF_MONTH, ConditionOperator.EQUALS, "5"))
        assertTrue(matches(TransactionField.TRANSACTION_DAY_OF_MONTH, ConditionOperator.IN, "1, 5"))
        assertTrue(matches(TransactionField.TRANSACTION_DAY_OF_MONTH, ConditionOperator.EQUALS, "05"))
        assertFalse(matches(TransactionField.TRANSACTION_DAY_OF_MONTH, ConditionOperator.NOT_IN, "1, 5"))
        assertTrue(matches(TransactionField.TRANSACTION_DAY_OF_MONTH, ConditionOperator.NOT_IN, "1, 15"))
        assertFalse(matches(TransactionField.TRANSACTION_DAY_OF_MONTH, ConditionOperator.NOT_EQUALS, "5"))
        assertTrue(matches(TransactionField.TRANSACTION_HOUR, ConditionOperator.EQUALS, "9"))
        assertFalse(matches(TransactionField.TRANSACTION_HOUR, ConditionOperator.EQUALS, "10"))

        assertTrue(matches(TransactionField.TRANSACTION_DATE, ConditionOperator.GREATER_THAN_OR_EQUAL, "2026-01-05"))
        assertTrue(matches(TransactionField.TRANSACTION_DATE, ConditionOperator.GREATER_THAN_OR_EQUAL, "2026-01-04"))
        assertFalse(matches(TransactionField.TRANSACTION_DATE, ConditionOperator.GREATER_THAN_OR_EQUAL, "2026-01-06"))
        assertTrue(matches(TransactionField.TRANSACTION_DATE, ConditionOperator.LESS_THAN_OR_EQUAL, "2026-01-05"))
        assertTrue(matches(TransactionField.TRANSACTION_DATE, ConditionOperator.LESS_THAN_OR_EQUAL, "2026-01-06"))
        assertFalse(matches(TransactionField.TRANSACTION_DATE, ConditionOperator.LESS_THAN_OR_EQUAL, "2026-01-04"))
        // Across a month boundary the ISO string order is the date order.
        assertFalse(matches(TransactionField.TRANSACTION_DATE, ConditionOperator.LESS_THAN_OR_EQUAL, "2025-12-31"))
        // A padded value, which the import check accepts, compares as the date it holds.
        assertFalse(matches(TransactionField.TRANSACTION_DATE, ConditionOperator.GREATER_THAN_OR_EQUAL, " 2026-01-06"))
        assertTrue(matches(TransactionField.TRANSACTION_DATE, ConditionOperator.LESS_THAN_OR_EQUAL, " 2026-01-05"))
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

    @Test
    fun `a pattern that does not compile matches nothing`() {
        val broken = TransactionRule(
            name = "rule",
            conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.REGEX_MATCHES, "Coffee(")),
            actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.SET, "Travel"))
        )

        val (result, applications) = engine.evaluateRules(txn(), null, listOf(broken))

        assertEquals("Food", result.category)
        assertTrue(applications.isEmpty())
    }

    // --- Display alias and rule order (#1643) ---

    private val aliases = mapOf("Coffee Shop" to "My Cafe")

    private fun merchantRule(op: ConditionOperator, value: String) = rule(
        RuleCondition(TransactionField.MERCHANT, op, value)
    )

    private fun fires(rule: TransactionRule, aliasMap: Map<String, String> = aliases) =
        engine.evaluateRules(txn(), null, listOf(rule.copy(actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.SET, "Hit")))), aliasMap)
            .first.category == "Hit"

    @Test
    fun `a blocking rule written on the alias blocks`() {
        val block = merchantRule(ConditionOperator.CONTAINS, "cafe")
            .copy(actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.BLOCK, "")))

        assertNotNull(engine.shouldBlockTransaction(txn(), null, listOf(block), aliases))
        assertNull(engine.shouldBlockTransaction(txn(), null, listOf(block)))
    }

    @Test
    fun `positive merchant operators match the alias or the raw name`() {
        assertTrue(fires(merchantRule(ConditionOperator.CONTAINS, "cafe")))
        assertTrue(fires(merchantRule(ConditionOperator.EQUALS, "My Cafe")))
        assertTrue(fires(merchantRule(ConditionOperator.STARTS_WITH, "My ")))
        assertTrue(fires(merchantRule(ConditionOperator.ENDS_WITH, "Cafe")))
        assertTrue(fires(merchantRule(ConditionOperator.REGEX_MATCHES, "My C.*")))
        assertTrue(fires(merchantRule(ConditionOperator.IN, "Other, My Cafe")))
        // The raw name still matches, with or without an alias.
        assertTrue(fires(merchantRule(ConditionOperator.CONTAINS, "Coffee")))
        assertTrue(fires(merchantRule(ConditionOperator.CONTAINS, "Coffee"), emptyMap()))
    }

    @Test
    fun `no alias leaves a merchant condition on the raw name only`() {
        assertFalse(fires(merchantRule(ConditionOperator.CONTAINS, "cafe"), emptyMap()))
        assertFalse(fires(merchantRule(ConditionOperator.CONTAINS, "cafe"), mapOf("Other" to "My Cafe")))
    }

    @Test
    fun `negative merchant operators must hold for both names`() {
        // Raw lacks "cafe" but the alias has it: not a match.
        assertFalse(fires(merchantRule(ConditionOperator.NOT_CONTAINS, "cafe")))
        assertFalse(fires(merchantRule(ConditionOperator.NOT_CONTAINS, "Coffee")))
        assertTrue(fires(merchantRule(ConditionOperator.NOT_CONTAINS, "zzz")))
        assertFalse(fires(merchantRule(ConditionOperator.NOT_EQUALS, "My Cafe")))
        assertTrue(fires(merchantRule(ConditionOperator.NOT_EQUALS, "Other")))
        assertFalse(fires(merchantRule(ConditionOperator.NOT_IN, "My Cafe")))
        assertTrue(fires(merchantRule(ConditionOperator.NOT_CONTAINS, "cafe"), emptyMap()))
    }

    @Test
    fun `a merchant action is not confused by the alias`() {
        val setMerchant = rule(RuleAction(TransactionField.MERCHANT, ActionType.APPEND, "!"))
            .copy(conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "cafe")))
        val (result, _) = engine.evaluateRules(txn(), null, listOf(setMerchant), aliases)
        assertEquals("Coffee Shop!", result.merchantName)
    }

    @Test
    fun `of two equal priority rules the newer one wins whatever the list order`() {
        fun setting(category: String, createdAt: Long) = TransactionRule(
            id = category,
            name = category,
            conditions = listOf(RuleCondition(TransactionField.MERCHANT, ConditionOperator.CONTAINS, "Coffee")),
            actions = listOf(RuleAction(TransactionField.CATEGORY, ActionType.SET, category)),
            createdAt = createdAt
        )
        val older = setting("Older", 1_000)
        val newer = setting("Newer", 2_000)
        for (order in listOf(listOf(older, newer), listOf(newer, older))) {
            assertEquals("Newer", engine.evaluateRules(txn(), null, order).first.category)
        }
        // A different priority still decides first: the larger number is applied last.
        val lateButOld = older.copy(priority = 200)
        assertEquals("Older", engine.evaluateRules(txn(), null, listOf(newer, lateButOld)).first.category)
    }
}
