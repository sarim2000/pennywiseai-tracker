package com.pennywiseai.shared.domain.tags

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TagsTest {
    @Test
    fun aNameIsTrimmedWithItsInnerSpacesCollapsed() {
        assertEquals("Summer Trip", Tags.normalize("  Summer \t  Trip "))
        assertNull(Tags.normalize(" \n "))
    }

    @Test
    fun namesThatDifferOnlyInCaseOrSpacingAreOneTag() {
        assertEquals(Tags.key("Work"), Tags.key(" WORK "))
        assertEquals(Tags.key("Summer Trip"), Tags.key("summer   trip"))
        assertNull(Tags.key(""))
    }

    @Test
    fun aListKeepsTheFirstSpellingOfEachTagAndDropsBlanks() {
        assertEquals(listOf("Work", "Summer Trip"), Tags.distinct(listOf("Work", " ", "work", "Summer  Trip", "SUMMER TRIP")))
        assertEquals(emptyList(), Tags.distinct(emptyList()))
    }
}
