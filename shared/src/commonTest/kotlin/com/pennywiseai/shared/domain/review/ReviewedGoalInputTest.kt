package com.pennywiseai.shared.domain.review

import com.pennywiseai.shared.data.local.entity.SharedGoalContributionEntity
import com.pennywiseai.shared.data.local.entity.SharedGoalEntity
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ReviewedGoalInputTest {
    private val now = 1_782_864_000_000L // 2026-07-01 UTC
    private val zone = TimeZone.UTC

    @Test
    fun createUsesExactCurrencyPrecisionAndCivilDeadline() {
        val input = parseGoalEdit("create_goal",
            """{"name":"Test Goal","target_amount":"10.00500","currency":"JOD","already_saved":"2.0100"}""")
        val goal = assertNotNull(input.propose(null, emptyList(), "USD", now, zone))
        assertEquals(10_005L, goal.targetMinor)
        assertEquals(2_010L, goal.alreadySavedMinor)
        assertEquals("JOD", goal.currency)
        assertEquals(1_814_400_000_000L, goal.dueEpochMillis)

        val yen = parseGoalEdit("create_goal", """{"name":"Test Goal","target_amount":"350.00","currency":"JPY"}""")
        assertEquals(35_000L, yen.propose(null, emptyList(), "USD", now, zone)?.targetMinor)
        val maximum = parseGoalEdit("create_goal", """{"name":"Test Goal","target_amount":"92233720368547758.07"}""")
        assertEquals(Long.MAX_VALUE, maximum.propose(null, emptyList(), "USD", now, zone)?.targetMinor)
        val overflow = parseGoalEdit("create_goal", """{"name":"Test Goal","target_amount":"92233720368547758.08"}""")
        assertFailsWith<IllegalArgumentException> { overflow.propose(null, emptyList(), "USD", now, zone) }
    }

    @Test
    fun fieldsAndMoneyDoNotCoerceOrInventMissingInputs() {
        val unsupported = listOf(
            "create_goal" to """{"name":"Test Goal","target_amount":12.5}""",
            "create_goal" to """{"name":"Test Goal"}""",
            "create_goal" to """{"name":"Test Goal","target_amount":"12.50","deadline":"2026-02-30"}""",
            "update_goal" to """{"id":1,"name":"Test Goal"}""",
            "update_goal" to """{"id":"1","already_saved":"1.00"}""",
            "delete_goal" to """{"id":"1","name":"Test Goal"}"""
        )
        unsupported.forEach { (operation, args) ->
            assertFailsWith<IllegalArgumentException> { parseGoalEdit(operation, args) }
        }
        for (target in listOf("0", "-1", "1e3", "1.001", "1,000")) {
            val input = parseGoalEdit("create_goal", """{"name":"Test Goal","target_amount":"$target","currency":"USD"}""")
            assertFailsWith<IllegalArgumentException> { input.propose(null, emptyList(), "USD", now, zone) }
        }
        val seed = parseGoalEdit("create_goal", """{"name":"Test Goal","target_amount":"1","already_saved":"-0.01"}""")
        assertFailsWith<IllegalArgumentException> { seed.propose(null, emptyList(), "USD", now, zone) }
    }

    @Test
    fun anUnchangedImportedCurrencyAndDeadlineAreKeptAndAnyFundingLocksCurrency() {
        val original = SharedGoalEntity(
            id = 41, uid = "test-imported", name = "Test Goal", targetMinor = 2_000, currency = "XPF",
            createdAtEpochMillis = now, updatedAtEpochMillis = now
        )
        val update = parseGoalEdit("update_goal", """{"id":"41","target_amount":"25.00"}""")
        val edited = assertNotNull(update.propose(original, emptyList(), "USD", now, zone))
        assertEquals("XPF", edited.currency)
        assertEquals(2_500L, edited.targetMinor)
        assertNull(edited.dueEpochMillis)
        val historical = original.copy(dueEpochMillis = now - 86_400_000L)
        val sameDay = parseGoalEdit("update_goal", """{"id":"41","deadline":"2026-06-30"}""")
        assertEquals(historical, sameDay.propose(historical, emptyList(), "USD", now, zone))
        val pastDay = parseGoalEdit("update_goal", """{"id":"41","deadline":"2026-06-29"}""")
        assertFailsWith<IllegalArgumentException> { pastDay.propose(historical, emptyList(), "USD", now, zone) }
        val createDefault = parseGoalEdit("create_goal", """{"name":"Another Goal","target_amount":"1"}""")
        assertEquals("XPF", createDefault.propose(null, emptyList(), "XPF", now, zone)?.currency)

        val currencyChange = parseGoalEdit("update_goal", """{"id":"41","currency":"JOD"}""")
        assertFailsWith<IllegalArgumentException> { currencyChange.propose(original.copy(alreadySavedMinor = 1), emptyList(), "USD", now, zone) }
        val contribution = SharedGoalContributionEntity(
            uid = "fixture-funding", goalId = 41, amountMinor = 1, occurredAtEpochMillis = now, createdAtEpochMillis = now
        )
        assertFailsWith<IllegalArgumentException> {
            currencyChange.propose(original, listOf(contribution, contribution.copy(uid = "fixture-withdrawal", amountMinor = -1)), "USD", now, zone)
        }
        val invalidCode = parseGoalEdit("update_goal", """{"id":"41","currency":"QQQ"}""")
        assertFailsWith<IllegalArgumentException> { invalidCode.propose(original, emptyList(), "USD", now, zone) }
    }
}
