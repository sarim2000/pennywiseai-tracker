@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.rules

import com.pennywiseai.shared.data.local.entity.SharedRuleEntity
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class RuleCalendarTimeTest {
    @Test
    fun matchesExactInclusiveBoundsAndIsoWeekdays() {
        val monday = "2026-06-15T09:30"
        assertMatches("TRANSACTION_TIME", "LESS_THAN_OR_EQUAL", "09:30", monday)
        assertMatches("TRANSACTION_TIME", "GREATER_THAN_OR_EQUAL", "09:30", monday)
        assertMatches("TRANSACTION_TIME", "EQUALS", "٠٩:٣٠", monday)
        assertNoMatch("TRANSACTION_TIME", "LESS_THAN", "09:30", monday)
        assertNoMatch("TRANSACTION_TIME", "GREATER_THAN_OR_EQUAL", "09:31", monday)
        assertMatches("TRANSACTION_HOUR", "EQUALS", "9", monday)
        assertMatches("TRANSACTION_DAY_OF_WEEK", "IN", "1, 7", monday)
        assertNoMatch("TRANSACTION_DAY_OF_WEEK", "NOT_EQUALS", "1", monday)
        assertMatches("TRANSACTION_DAY_OF_WEEK", "EQUALS", "7", "2026-06-21")
        assertMatches("TRANSACTION_DAY_OF_MONTH", "IN", "1, 15", monday)
        assertMatches("TRANSACTION_DAY_OF_MONTH", "EQUALS", "01", "2026-06-01")
        assertMatches("TRANSACTION_DATE", "LESS_THAN", "2026-06-16", monday)
        assertNoMatch("TRANSACTION_DATE", "GREATER_THAN", "2026-06-15", monday)
    }

    @Test
    fun unknownClockIsFalseEvenAtInclusiveBoundsAndKeepsOtherOrBranchesUsable() {
        assertMatches("TRANSACTION_DATE", "EQUALS", "2026-06-15", "2026-06-15")
        assertNoMatch("TRANSACTION_TIME", "LESS_THAN_OR_EQUAL", "23:59", "2026-06-15")
        assertNoMatch("TRANSACTION_HOUR", "GREATER_THAN", "0", "2026-06-15")
        assertNoMatch("TRANSACTION_DAY_OF_WEEK", "NOT_EQUALS", "1", null)
        val settings = """
            [{"field":"TRANSACTION_TIME","operator":"EQUALS","value":"09:30"},
             {"field":"MERCHANT","operator":"CONTAINS","value":"fixture","logicalOperator":"OR"}]
        """.trimIndent()
        val subject = SharedRuleEvaluator.Subject(merchant = "Fixture shop", ruleLocalTimestamp = "2026-06-15")
        assertEquals("Groceries", SharedRuleEvaluator.firstMatch(listOf(rule(settings)), subject)?.category)
        assertNull(SharedRuleEvaluator.firstMatch(listOf(rule(settings.replace("09:30", "24:00"))), subject))
    }

    @Test
    fun pinsCivilDatesAcrossUtcOvernightAndDstTransitions() {
        val utc = TimeZone.UTC
        val ist = TimeZone.of("+05:30")
        val ny = TimeZone.of("America/New_York")
        val overnight = instant("2026-06-14T19:00:00Z")
        assertEquals("2026-06-14T19:00", RuleCalendarTime.fromEpoch(overnight, utc, true)?.encode())
        assertEquals("2026-06-15T00:30", RuleCalendarTime.fromEpoch(overnight, ist, true)?.encode())
        assertEquals("2026-06-15T00:30", RuleCalendarTime.storedOrDate("2026-06-15T00:30", overnight, utc))
        assertEquals("2026-06-14", RuleCalendarTime.storedOrDate(null, overnight, utc))
        assertMatches("TRANSACTION_TIME", "LESS_THAN", "05:00", "2026-06-15T00:30")
        assertMatches("TRANSACTION_TIME", "GREATER_THAN", "23:00", "2026-06-14T23:30")
        assertNoMatch("TRANSACTION_TIME", "GREATER_THAN", "23:00", "2026-06-15T00:30")

        assertEquals("2026-03-08T01:59", RuleCalendarTime.fromEpoch(instant("2026-03-08T06:59:00Z"), ny, true)?.encode())
        assertEquals("2026-03-08T03:00", RuleCalendarTime.fromEpoch(instant("2026-03-08T07:00:00Z"), ny, true)?.encode())
        for (time in listOf("2026-11-01T05:30:00Z", "2026-11-01T06:30:00Z")) {
            val local = RuleCalendarTime.fromEpoch(instant(time), ny, true)?.encode()
            assertEquals("2026-11-01T01:30", local)
            assertMatches("TRANSACTION_TIME", "EQUALS", "01:30", local)
        }
    }

    @Test
    fun rejectsInvalidCalendarOperands() {
        val validator = SharedRuleEvaluator
        assertFalse(validator.isValidCalendarCondition("TRANSACTION_DATE", "EQUALS", "2026-02-29"))
        assertTrue(validator.isValidCalendarCondition("TRANSACTION_DATE", "EQUALS", "2028-02-29"))
        assertFalse(validator.isValidCalendarCondition("TRANSACTION_TIME", "EQUALS", "12:60"))
        assertFalse(validator.isValidCalendarCondition("TRANSACTION_HOUR", "EQUALS", "-1"))
        assertFalse(validator.isValidCalendarCondition("TRANSACTION_DAY_OF_MONTH", "IN", "2,32"))
        assertFalse(validator.isValidCalendarCondition("TRANSACTION_DAY_OF_WEEK", "IN", "1,"))
        assertFalse(validator.isValidCalendarCondition("TRANSACTION_DATE", "LESS_THAN_OR_EQUAL", "2026-06-15"))
        assertNull(RuleCalendarTime.parse("2026-06-15T24:00"))
    }

    private fun assertMatches(field: String, operator: String, value: String, time: String?) =
        assertEquals("Groceries", match(field, operator, value, time)?.category)

    private fun assertNoMatch(field: String, operator: String, value: String, time: String?) =
        assertNull(match(field, operator, value, time))

    private fun match(field: String, operator: String, value: String, time: String?) = SharedRuleEvaluator.firstMatch(
        listOf(rule("""[{"field":"$field","operator":"$operator","value":"$value"}]""")),
        SharedRuleEvaluator.Subject("Fixture shop", ruleLocalTimestamp = time)
    )

    private fun rule(conditions: String) = SharedRuleEntity(
        id = "fixture-time", name = "Fixture time", priority = 0, conditionsJson = conditions,
        actionsJson = """[{"field":"CATEGORY","actionType":"SET","value":"Groceries"}]""",
        isActive = true, isSystemTemplate = false, createdAtEpochMillis = 0, updatedAtEpochMillis = 0
    )

    private fun instant(value: String): Long = Instant.parse(value).toEpochMilliseconds()
}
