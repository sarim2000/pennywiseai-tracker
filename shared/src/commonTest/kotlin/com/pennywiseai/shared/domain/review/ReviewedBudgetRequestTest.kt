@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.pennywiseai.shared.domain.review

import com.pennywiseai.shared.data.local.entity.SharedCategoryEntity
import com.pennywiseai.shared.domain.money.BudgetCycles
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReviewedBudgetRequestTest {
    private val zone = TimeZone.of("Asia/Amman")
    private val now = epoch("2026-06-17")

    @Test
    fun createsMonthlyByDefaultAndUsesExactCurrencyMinorUnits() {
        val request = request("create_budget", """{"name":"Fixture","limit":"17.250000","currency":"jod"}""")
        assertEquals("JOD", request.createCurrency("USD"))
        val budget = request.updatedBudget(null, "JOD", now, zone)
        assertEquals("monthly", budget.periodType)
        assertEquals(1, budget.repeatAnchor)
        assertEquals(17_250, budget.limitMinor)
        assertEquals(epoch("2026-06-01"), budget.startEpochMillis)
        assertEquals(epoch("2026-07-01"), budget.endEpochMillis)
        assertNull(request.limits(emptyList(), "JOD"))
        assertEquals("IQD", request("create_budget", """{"name":"Fixture","limit":"1"}""").createCurrency("IQD"))

        assertEquals(Long.MAX_VALUE, ReviewedPlanningMoney.minor("9223372036854775.807", "JOD", false))
        assertEquals(17_200, ReviewedPlanningMoney.minor("172.000", "JPY", false))
        assertFailsWith<IllegalArgumentException> { ReviewedPlanningMoney.minor("172.01", "JPY", false) }
        assertFailsWith<IllegalArgumentException> { ReviewedPlanningMoney.minor("9223372036854775.808", "JOD", false) }
        assertFailsWith<IllegalArgumentException> { ReviewedPlanningMoney.minor("17.251", "USD", false) }
        assertFailsWith<IllegalArgumentException> { request("create_budget", """{"currency":"ZZZ"}""").createCurrency("JOD") }
    }

    @Test
    fun preservesOmittedScheduleAndCurrencyAndTreatsOneTimeEndAsInclusive() {
        val anchored = request("create_budget", """{"name":"Fixture","limit":"250","period":"weekly","week_start_day":4,"rollover":true}""")
        val before = anchored.updatedBudget(null, "USD", now, zone).copy(id = 1, rolloverSinceEpochMillis = 1)
        assertEquals(4, before.repeatAnchor)
        assertEquals(epoch("2026-06-11"), before.startEpochMillis)
        assertEquals(epoch("2026-06-18"), before.endEpochMillis)
        val limitOnly = request("update_budget", """{"id":"1","limit":"400.15"}""")
        assertEquals(before.copy(limitMinor = 40_015), limitOnly.updatedBudget(before, before.currency, now, zone))
        val oneTime = request("update_budget", """{"id":"1","period":"one_time","start_date":"2026-06-10","end_date":"2026-06-18"}""")
        val fixed = oneTime.updatedBudget(before, before.currency, now, zone)
        assertEquals("custom", fixed.periodType)
        assertNull(fixed.repeatAnchor)
        assertEquals(epoch("2026-06-10"), fixed.startEpochMillis)
        assertEquals(epoch("2026-06-19"), fixed.endEpochMillis)
        assertFalse(oneTime.rolloverEnabled(before, fixed))
        val endOnly = request("update_budget", """{"id":"1","end_date":"2026-06-22"}""")
        val extended = endOnly.updatedBudget(fixed, "USD", now, zone)
        assertEquals(fixed.startEpochMillis, extended.startEpochMillis)
        assertEquals(epoch("2026-06-23"), extended.endEpochMillis)

        val monthly = before.copy(periodType = "monthly", repeatAnchor = BudgetCycles.LAST_WORKING_DAY, weekendRegion = "JO")
        val renamed = request("update_budget", """{"id":"1","name":"Renamed"}""")
        assertEquals(monthly.copy(name = "Renamed"), renamed.updatedBudget(monthly, "USD", now, zone))
    }

    @Test
    fun validatesCategoryNamesAndKeepsZeroDistinctFromAnOmittedReplacement() {
        val options = listOf(category("Groceries"), category("Dining"), category("Salary", income = true), category("Investments"))
        val replacement = request("update_budget", """{"id":"1","categories":[{"name":"groceries","limit":"1.234"},{"name":"Dining"}]}""")
        assertEquals(listOf(SharedReviewedBudgetCategory("Dining", 0), SharedReviewedBudgetCategory("Groceries", 1234)), replacement.limits(options, "JOD"))
        assertEquals(emptyList(), request("update_budget", """{"id":"1","categories":[]}""").limits(options, "JOD"))
        assertNull(request("update_budget", """{"id":"1","name":"Fixture"}""").limits(options, "JOD"))
        for (categories in listOf(
            """[{"name":"Groceries"},{"name":"groceries"}]""",
            """[{"name":"Salary"}]""",
            """[{"name":"Investments"}]""",
            """[{"name":"Missing"}]""",
            """[{"name":"Groceries","limit":"1.234"}]"""
        )) {
            val bad = request("update_budget", """{"id":"1","categories":$categories}""")
            assertFailsWith<IllegalArgumentException> { bad.limits(options, "USD") }
        }
    }

    @Test
    fun versionSevenDistinguishesTheLiteralCategoryFromTheSameNameInvestmentBucket() {
        val options = listOf(category("Investments"))
        val fields = """
            {"categories":[{"name":"Investments","match_type":"INVESTMENT","limit":"12.345"},
                           {"name":"investments","limit":"1.125"}]}
        """.trimIndent()
        val expected = listOf(
            SharedReviewedBudgetCategory("Investments", 1125),
            SharedReviewedBudgetCategory("Investments", 12_345, "INVESTMENT")
        )
        assertEquals(expected, request("create_budget", fields, typed = true).limits(options, "JOD"))
        assertFailsWith<IllegalArgumentException> { request("create_budget", fields).limits(options, "JOD") }
        assertFailsWith<IllegalArgumentException> { request("create_budget", fields, typed = true).limits(options, "USD") }
        val typedOnly = """{"categories":[{"name":"وسيط استثماري","match_type":"INVESTMENT"}]}"""
        assertEquals(
            listOf(SharedReviewedBudgetCategory("وسيط استثماري", 0, "INVESTMENT")),
            request("create_budget", typedOnly, typed = true).limits(emptyList(), "JOD")
        )
    }

    @Test
    fun refusesAdditionalTypesAmbiguousDuplicatesAndInvisibleTypedLabels() {
        for (items in listOf(
            """[{"name":"Broker","match_type":"INVESTMENT"},{"name":"Second broker","match_type":"INVESTMENT"}]""",
            """[{"name":"Broker","match_type":"INCOME"}]""",
            """[{"name":"Broker","match_type":"investment"}]""",
            """[{"name":"Broker","match_type":" INVESTMENT "}]""",
            """[{"name":"Broker","match_type":null}]""",
            """[{"name":"Broker","match_type":1}]""",
            """[{"name":"\u200D","match_type":"INVESTMENT"}]""",
            """[{"name":"Broker\u202Etext","match_type":"INVESTMENT"}]"""
        )) {
            assertFailsWith<IllegalArgumentException> {
                request("create_budget", """{"categories":$items}""", typed = true).limits(emptyList(), "JOD")
            }
        }
        assertFailsWith<IllegalArgumentException> {
            request("create_budget", """{"match_type":"INVESTMENT","categories":[]}""", typed = true)
        }
    }

    @Test
    fun refusesUnsupportedFieldsAndInvalidSchedules() {
        val before = request("create_budget", """{"name":"Fixture","limit":"100"}""")
            .updatedBudget(null, "USD", now, zone).copy(id = 1)
        for (fields in listOf(
            """"currency":"JOD"""", """"unknown":true""", """"month_start_day":32""", """"week_start_day":"4"""",
            """"week_start_day":4""", """"end_date":"2026-06-12"""", """"period":"one_time","start_date":"2026-06-12"""",
            """"period":"one_time","start_date":"2026-06-13","end_date":"2026-06-12"""",
            """"period":"one_time","start_date":"2026-06-12","end_date":"2026-06-13","rollover":true"""
        )) {
            assertFailsWith<IllegalArgumentException> {
                request("update_budget", """{"id":"1",$fields}""").updatedBudget(before, "USD", now, zone)
            }
        }
        assertFailsWith<IllegalArgumentException> { request("update_budget", """{"id":"1"}""") }
        assertFailsWith<IllegalArgumentException> { request("delete_budget", """{"id":1}""") }
        assertFailsWith<IllegalArgumentException> {
            request("update_budget", """{"id":"1","name":"Fixture"}""").updatedBudget(before.copy(groupType = "TARGET"), "USD", now, zone)
        }
        assertTrue(request("update_budget", """{"id":"1","rollover":true}""").rolloverEnabled(null, before))
    }

    private fun request(operation: String, json: String, typed: Boolean = false) =
        ReviewedBudgetRequest.parse(operation, json, allowsInvestmentBuckets = typed)

    private fun category(name: String, income: Boolean = false) =
        SharedCategoryEntity(name = name, colorHex = "#000000", isIncome = income, createdAtEpochMillis = 1, updatedAtEpochMillis = 1)

    private fun epoch(date: String): Long = LocalDate.parse(date).atStartOfDayIn(zone).toEpochMilliseconds()
}
