package com.pennywiseai.tracker.presentation.rules

import com.pennywiseai.tracker.R
import com.pennywiseai.tracker.domain.model.rule.ActionType
import com.pennywiseai.tracker.domain.model.rule.ConditionOperator
import com.pennywiseai.tracker.domain.model.rule.RuleAction
import com.pennywiseai.tracker.domain.model.rule.RuleCondition
import com.pennywiseai.tracker.domain.model.rule.TransactionField
import com.pennywiseai.tracker.ui.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class RuleSaveBlockerTest {
    private val amountOk = RuleCondition(TransactionField.AMOUNT, ConditionOperator.LESS_THAN, "100")
    private val amountEmpty = amountOk.copy(value = "")
    private val setCategory = RuleAction(TransactionField.CATEGORY, ActionType.SET, "Food")

    @Test
    fun `names the first thing that blocks Save`() {
        assertEquals(UiText.Res(R.string.rules_save_blocked_name), ruleSaveBlocker(" ", listOf(amountOk), listOf(setCategory)))
        assertEquals(
            UiText.Res(R.string.rules_save_blocked_condition, listOf(2)),
            ruleSaveBlocker("Rule", listOf(amountOk, amountEmpty), listOf(setCategory))
        )
        assertEquals(
            UiText.Res(R.string.rules_save_blocked_action, listOf(1)),
            ruleSaveBlocker("Rule", listOf(amountOk), listOf(setCategory.copy(value = "")))
        )
        assertNull(ruleSaveBlocker("Rule", listOf(amountOk), listOf(setCategory)))
    }

    @Test
    fun `time of day is saved in ASCII digits under Arabic and Persian`() {
        val before = Locale.getDefault()
        try {
            for (tag in listOf("ar-EG", "fa-IR")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                val value = ruleTimeValue(9, 5)
                assertEquals("09:05", value)
                assertTrue(RuleCondition(TransactionField.TRANSACTION_TIME, ConditionOperator.LESS_THAN, value).validate())
            }
        } finally {
            Locale.setDefault(before)
        }
    }
}
