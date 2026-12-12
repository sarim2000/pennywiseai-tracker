package com.pennywiseai.tracker.presentation.rules

import com.pennywiseai.tracker.domain.model.rule.TransactionRule
import org.junit.Assert.assertEquals
import org.junit.Test

class UserRuleCountTest {

    private fun rule(builtIn: Boolean) =
        TransactionRule(name = "r", conditions = emptyList(), actions = emptyList(), isSystemTemplate = builtIn)

    @Test
    fun `the built-in rule does not use up the free limit`() {
        assertEquals(2, listOf(rule(builtIn = true), rule(builtIn = false), rule(builtIn = false)).userRuleCount())
    }
}
