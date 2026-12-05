package com.pennywiseai.shared.data.local

import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.domain.categories.SharedRelayCategoryWriteResult
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class RelayCategoryCreationTest {
    @Test
    fun preparationDoesNotWriteAndARepeatedCreationDoesNotTouchTheSavedCategory() = runTest {
        withProfiles { first, _ ->
            val name = "Test reviewed category"
            val draft = first.prepareRelayCategoryCreation("  $name  ", isIncome = true)
            assertEquals(name, draft.name)
            assertFalse(draft.alreadyExists)
            assertTrue(first.getAllCategories().none { it.name == name })
            assertEquals(SharedRelayCategoryWriteResult.CREATED, first.commitRelayCategoryCreation(draft) { true })
            val saved = first.getAllCategories().single { it.name == name }
            val identical = first.prepareRelayCategoryCreation(name.uppercase(), isIncome = true)
            assertTrue(identical.alreadyExists)
            assertEquals(name, identical.name)
            assertEquals(SharedRelayCategoryWriteResult.UNCHANGED, first.commitRelayCategoryCreation(identical) { true })
            assertEquals(saved, first.getAllCategories().single { it.name == name })
            assertEquals(SharedRelayCategoryWriteResult.STALE, first.commitRelayCategoryCreation(draft) { true })
            assertFailsWith<IllegalStateException> { first.prepareRelayCategoryCreation(name, isIncome = false) }
        }
    }

    @Test
    fun revocationDuringTheInsertRollsBackAndAConcurrentLocalCreationIsPreserved() = runTest {
        withProfiles { first, _ ->
            val draft = first.prepareRelayCategoryCreation("Test revoked category", isIncome = false)
            var authorizations = 0
            val result = first.commitRelayCategoryCreation(draft) { ++authorizations <= 3 }
            assertEquals(4, authorizations, "authorization must be checked again after the insert")
            assertEquals(SharedRelayCategoryWriteResult.STALE, result)
            assertTrue(first.getAllCategories().none { it.name == draft.name })

            val competing = first.prepareRelayCategoryCreation("Test competing category", isIncome = false)
            assertTrue(first.createCategory(competing.name, "#512DA8", isIncome = false))
            assertEquals(SharedRelayCategoryWriteResult.STALE, first.commitRelayCategoryCreation(competing) { true })
            assertEquals("#512DA8", first.getAllCategories().single { it.name == competing.name }.colorHex)
        }
    }

    @Test
    fun pendingDraftCannotCrossProfilesOrBeReusedAfterSwitchingAwayAndBack() = runTest {
        withProfiles { first, second ->
            val draft = first.prepareRelayCategoryCreation("Test profile category", isIncome = false)
            PennyWiseSharedFacade.selectProfile(second.profileId)
            assertEquals(SharedRelayCategoryWriteResult.STALE, second.commitRelayCategoryCreation(draft) { true })
            assertFailsWith<IllegalStateException> { first.prepareRelayCategoryCreation(draft.name, isIncome = false) }
            PennyWiseSharedFacade.selectProfile(first.profileId)
            assertEquals(SharedRelayCategoryWriteResult.STALE, first.commitRelayCategoryCreation(draft) { true })
            assertTrue(first.getAllCategories().none { it.name == draft.name })
            assertTrue(second.getAllCategories().none { it.name == draft.name })
        }
    }

    private suspend fun withProfiles(test: suspend (PennyWiseSharedFacade, PennyWiseSharedFacade) -> Unit) {
        val previous = PennyWiseSharedFacade.shared.profileId
        val ids = List(2) { NSUUID.UUID().UUIDString.lowercase() }
        try {
            val (first, second) = ids.map { PennyWiseSharedFacade.facadeForProfile(it) }
            PennyWiseSharedFacade.selectProfile(first.profileId)
            first.prepareProfile()
            second.prepareProfile()
            test(first, second)
        } finally {
            PennyWiseSharedFacade.selectProfile(previous)
            ids.forEach { id ->
                SharedDataGraph.forProfile(id).database.close()
                val file = "${NSHomeDirectory()}/Documents/pennywise_profile_$id.db"
                for (suffix in listOf("", "-shm", "-wal")) {
                    NSFileManager.defaultManager.removeItemAtPath(file + suffix, error = null)
                }
            }
        }
    }
}
