package com.pennywiseai.shared.data.local

import com.pennywiseai.shared.PennyWiseSharedFacade
import com.pennywiseai.shared.data.SharedDataGraph
import com.pennywiseai.shared.data.local.entity.SharedTransactionEntity
import com.pennywiseai.shared.domain.merchants.SharedRelayMerchantAliasChange
import com.pennywiseai.shared.domain.merchants.SharedRelayMerchantAliasReviewItem
import com.pennywiseai.shared.domain.merchants.SharedRelayMerchantAliasWriteResult
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class RelayMerchantAliasesTest {
    @Test
    fun previewsTheKnownMerchantAndCanApplyAClearAndAnAliasTogether() = runTest {
        withProfiles { first, _ ->
            addMerchant(first, "Fixture Night Market")
            // A saved alias can be cleared after all of its original transactions are gone.
            first.setMerchantDisplayAlias("Fixture Inactive Store", "Old Display")
            val changes = listOf(
                SharedRelayMerchantAliasChange(" FIXTURE NIGHT MARKET ", " Night Market "),
                SharedRelayMerchantAliasChange("fixture inactive store", "")
            )
            val draft = first.prepareRelayMerchantAliases(changes)
            assertEquals(
                listOf(
                    SharedRelayMerchantAliasReviewItem("Fixture Night Market", null, "Night Market"),
                    SharedRelayMerchantAliasReviewItem("Fixture Inactive Store", "Old Display", null)
                ),
                draft.changes
            )
            assertEquals("Old Display", first.listMerchantAliases().single().alias)
            assertEquals(SharedRelayMerchantAliasWriteResult.APPLIED, first.applyRelayMerchantAliases(draft) { true })
            assertEquals("Night Market", first.listMerchantAliases().single().alias)
            assertEquals(SharedRelayMerchantAliasWriteResult.STALE, first.applyRelayMerchantAliases(draft) { true })

            val saved = first.listMerchantAliases().single()
            val same = first.prepareRelayMerchantAliases(listOf(changes.first()))
            assertEquals(SharedRelayMerchantAliasWriteResult.UNCHANGED, first.applyRelayMerchantAliases(same) { true })
            assertEquals(saved, first.listMerchantAliases().single())
        }
    }

    @Test
    fun rejectsUnknownOrDeletedMerchantsAndAnyConcurrentAliasEditMakesTheBatchStale() = runTest {
        withProfiles { first, _ ->
            val merchant = "Fixture First Merchant"
            val disappeared = "Fixture Disappearing Merchant"
            addMerchant(first, merchant)
            val tx = addMerchant(first, disappeared)
            assertFailsWith<IllegalArgumentException> {
                first.prepareRelayMerchantAliases(listOf(SharedRelayMerchantAliasChange("Fixture Unknown Merchant", "Label")))
            }
            val changes = listOf(
                SharedRelayMerchantAliasChange(merchant, "Label One"),
                SharedRelayMerchantAliasChange(disappeared, "Label Two")
            )
            val draft = first.prepareRelayMerchantAliases(changes)
            first.setMerchantDisplayAlias(disappeared, "Concurrent local alias")
            assertEquals(SharedRelayMerchantAliasWriteResult.STALE, first.applyRelayMerchantAliases(draft) { true })
            assertEquals("Concurrent local alias", first.listMerchantAliases().single().alias)

            first.setMerchantDisplayAlias(disappeared, "")
            val missing = first.prepareRelayMerchantAliases(changes)
            SharedDataGraph.forProfile(first.profileId).database.ledgerDao().softDelete(tx, 10)
            assertEquals(SharedRelayMerchantAliasWriteResult.STALE, first.applyRelayMerchantAliases(missing) { true })
            assertTrue(first.listMerchantAliases().isEmpty())
        }
    }

    @Test
    fun lastCheckRevocationRollsBackTheWholeBatchAndProfileChangesInvalidateItsDraft() = runTest {
        withProfiles { first, second ->
            val merchants = listOf("Fixture First Merchant", "Fixture Second Merchant")
            merchants.forEach { addMerchant(first, it) }
            val draft = first.prepareRelayMerchantAliases(merchants.map { SharedRelayMerchantAliasChange(it, "Display $it") })
            var checks = 0
            assertEquals(SharedRelayMerchantAliasWriteResult.STALE, first.applyRelayMerchantAliases(draft) { ++checks <= 4 })
            assertEquals(5, checks)
            assertTrue(first.listMerchantAliases().isEmpty())

            PennyWiseSharedFacade.selectProfile(second.profileId)
            assertEquals(SharedRelayMerchantAliasWriteResult.STALE, second.applyRelayMerchantAliases(draft) { true })
            assertFailsWith<IllegalStateException> {
                first.prepareRelayMerchantAliases(listOf(SharedRelayMerchantAliasChange(merchants.first(), "Label")))
            }
            PennyWiseSharedFacade.selectProfile(first.profileId)
            assertEquals(SharedRelayMerchantAliasWriteResult.STALE, first.applyRelayMerchantAliases(draft) { true })
            assertTrue(first.listMerchantAliases().isEmpty())
            assertTrue(second.listMerchantAliases().isEmpty())
        }
    }

    private suspend fun addMerchant(facade: PennyWiseSharedFacade, merchant: String): Long =
        SharedDataGraph.forProfile(facade.profileId).database.ledgerDao().insert(
            row = SharedTransactionEntity(
                amountMinor = 100, merchantName = merchant, category = "Others", transactionType = "EXPENSE",
                occurredAtEpochMillis = 1
            ),
            opensAccount = false, now = 1, resolvesUnrecognizedSmsId = null, sourceSmsBody = null
        )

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
