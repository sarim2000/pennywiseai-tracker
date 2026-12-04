package com.pennywiseai.shared.domain.money

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class BillShareRulesTest {
    @Test
    fun categoryPartsAndUnallocatedCashAreGuardedBeforeCreatingAShare() {
        assertNull(BillShareRules.sourceProblem("EXPENSE", false, 1005))
        assertNotNull(BillShareRules.sourceProblem("EXPENSE", true, 1005))
        assertNotNull(BillShareRules.sourceProblem("TRANSFER", false, 1005))
        assertNull(BillShareRules.shareProblem(405, 405, false, 4))
        assertNotNull(BillShareRules.shareProblem(406, 405, false, 4))
        assertNotNull(BillShareRules.shareProblem(405, 405, true, 4))
        assertNotNull(BillShareRules.shareProblem(405, 405, false, 5))
    }

    @Test
    fun billAmountsStayExactAndDoNotTurnIntoIncome() {
        assertEquals(600L, BillShareRules.personalSpend(1005, 405))
        assertEquals(0L, BillShareRules.personalSpend(1005, 1006))
        assertEquals(1405L, BillShareRules.newPrincipal(1000, 405))
        assertNull(BillShareRules.newPrincipal(Long.MAX_VALUE, 1))
    }
}
