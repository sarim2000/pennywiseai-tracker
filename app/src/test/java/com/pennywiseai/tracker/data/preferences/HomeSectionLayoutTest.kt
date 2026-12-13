package com.pennywiseai.tracker.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeSectionLayoutTest {

    @Test
    fun `round trips a reordered layout with a hidden flag`() {
        val layout = listOf(
            HomeSection.ACTIVITY to true,
            HomeSection.SPENT_THIS_MONTH to false,
            HomeSection.SAFE_TO_SPEND to false,
            HomeSection.GROUPS to false,
            HomeSection.BUDGETS to true,
            HomeSection.GOALS to false,
            HomeSection.LOANS to true,
            HomeSection.RECENT_TRANSACTIONS to false,
            HomeSection.ACCOUNTS to true,
            HomeSection.SUBSCRIPTIONS to true,
            HomeSection.MONEY_IN_MOTION to false,
            HomeSection.FINANCIAL_BRAIN to true,
        )
        val encoded = HomeSectionLayout.encode(layout)
        assertEquals("ACTIVITY,!SPENT_THIS_MONTH,!SAFE_TO_SPEND,!GROUPS,BUDGETS,!GOALS,LOANS,!RECENT_TRANSACTIONS,ACCOUNTS,SUBSCRIPTIONS,!MONEY_IN_MOTION,FINANCIAL_BRAIN", encoded)
        assertEquals(layout, HomeSectionLayout.decode(encoded))
    }

    @Test
    fun `unknown names are dropped`() {
        val decoded = HomeSectionLayout.decode("SPENT_THIS_MONTH,SAFE_TO_SPEND,BUDGETS,WEATHER,!ACTIVITY")
        assertEquals(HomeSection.RECENT_TRANSACTIONS to true, decoded[2])
        assertEquals(HomeSection.FINANCIAL_BRAIN to true, decoded[3])
        assertEquals(HomeSection.BUDGETS to true, decoded[4])
        assertEquals(HomeSection.ACTIVITY to false, decoded.single { it.first == HomeSection.ACTIVITY })
        assertEquals(HomeSection.entries.size, decoded.size)
    }

    @Test
    fun `missing sections are added visible at their default position`() {
        val decoded = HomeSectionLayout.decode("!ACTIVITY,ACCOUNTS")
        assertEquals(
            listOf(
                HomeSection.SPENT_THIS_MONTH, HomeSection.BUDGETS, HomeSection.RECENT_TRANSACTIONS,
                HomeSection.FINANCIAL_BRAIN, HomeSection.SAFE_TO_SPEND, HomeSection.ACTIVITY,
                HomeSection.SUBSCRIPTIONS, HomeSection.LOANS, HomeSection.GOALS,
                HomeSection.GROUPS, HomeSection.MONEY_IN_MOTION, HomeSection.ACCOUNTS,
            ).map { it to (it != HomeSection.ACTIVITY) },
            decoded,
        )
    }

    @Test
    fun `money in motion joins a saved layout late, not above the user's sections`() {
        // A layout saved before Money in motion was a section (it used to be a fixed card on top).
        val saved = "SPENT_THIS_MONTH,SAFE_TO_SPEND,BUDGETS,GOALS,LOANS,GROUPS,RECENT_TRANSACTIONS,ACCOUNTS,SUBSCRIPTIONS,ACTIVITY"
        val decoded = HomeSectionLayout.decode(saved).map { it.first.name }
        assertEquals(saved.split(','), decoded - "MONEY_IN_MOTION" - "FINANCIAL_BRAIN")
        assertEquals(10, decoded.indexOf("MONEY_IN_MOTION"))
    }

    @Test
    fun `a section added in an update lands where a new user sees it`() {
        // A layout saved before Safe to spend existed: user moved Activity up, hid Groups.
        val decoded = HomeSectionLayout.decode(
            "SPENT_THIS_MONTH,ACTIVITY,BUDGETS,GOALS,LOANS,!GROUPS,RECENT_TRANSACTIONS,ACCOUNTS,SUBSCRIPTIONS"
        )
        assertEquals(HomeSection.FINANCIAL_BRAIN to true, decoded[3])
        assertEquals(HomeSection.SAFE_TO_SPEND to true, decoded[4])
        assertEquals(
            listOf("SPENT_THIS_MONTH", "ACTIVITY", "BUDGETS", "GOALS", "LOANS", "!GROUPS", "RECENT_TRANSACTIONS", "ACCOUNTS", "SUBSCRIPTIONS"),
            decoded.filter {
                it.first != HomeSection.SAFE_TO_SPEND &&
                    it.first != HomeSection.MONEY_IN_MOTION &&
                    it.first != HomeSection.FINANCIAL_BRAIN
            }.map { (s, v) -> (if (v) "" else "!") + s.name },
        )
    }

    @Test
    fun `blank or absent pref yields the default layout`() {
        assertEquals(HomeSectionLayout.DEFAULT, HomeSectionLayout.decode(null))
        assertEquals(HomeSectionLayout.DEFAULT, HomeSectionLayout.decode("  "))
        assertEquals(HomeSection.entries.map { it to true }, HomeSectionLayout.DEFAULT)
        assertEquals(HomeSection.RECENT_TRANSACTIONS, HomeSectionLayout.DEFAULT[2].first)
        assertEquals(HomeSection.FINANCIAL_BRAIN, HomeSectionLayout.DEFAULT[3].first)
        assertEquals(HomeSection.SAFE_TO_SPEND, HomeSectionLayout.DEFAULT[4].first)
    }

    @Test
    fun `move and setVisible update layout without mutating out of bounds`() {
        val base = HomeSectionLayout.DEFAULT
        val movedUp = HomeSectionLayout.move(base, HomeSection.FINANCIAL_BRAIN, -1)
        assertEquals(HomeSection.FINANCIAL_BRAIN, movedUp[2].first)
        assertEquals(HomeSection.RECENT_TRANSACTIONS, movedUp[3].first)
        assertEquals(base, HomeSectionLayout.move(base, HomeSection.SPENT_THIS_MONTH, -1))
        assertEquals(base, HomeSectionLayout.move(base, HomeSection.ACTIVITY, +1))

        val hidden = HomeSectionLayout.setVisible(base, HomeSection.LOANS, false)
        assertEquals(false, hidden.single { it.first == HomeSection.LOANS }.second)
    }
}
