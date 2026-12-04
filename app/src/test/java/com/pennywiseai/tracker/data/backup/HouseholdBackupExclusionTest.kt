package com.pennywiseai.tracker.data.backup

import com.pennywiseai.tracker.data.database.entity.HouseholdAccountShareEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdBillEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdBudgetEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdCategoryMapEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdChoiceEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEntryEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdEventEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdGoalEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdInboxEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMemberEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdMembershipLogEntity
import com.pennywiseai.tracker.data.database.entity.HouseholdOutboxEntity
import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.serializer
import kotlinx.serialization.serializerOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.reflect.typeOf

/**
 * Household tables, keys and the outbox stay out of the JSON backup: it is
 * plaintext people keep in Drive, and a restore must not quietly rejoin a
 * household (docs/household-protocol.md). Fails if a household entity becomes
 * serializable, or if any type or field reachable from [PennyWiseBackup]
 * mentions a household.
 */
@OptIn(ExperimentalSerializationApi::class)
class HouseholdBackupExclusionTest {

    /** Walks every descriptor reachable from [root]; returns (visited, offenders). */
    private fun scan(root: SerialDescriptor): Pair<Set<SerialDescriptor>, List<String>> {
        // Keyed by descriptor, not serialName: every List shares one serialName,
        // and a name-keyed walk would skip the element type of all lists but the first.
        val seen = mutableSetOf<SerialDescriptor>()
        val offenders = mutableListOf<String>()
        fun walk(descriptor: SerialDescriptor) {
            if (!seen.add(descriptor)) return
            if (descriptor.serialName.contains("household", ignoreCase = true)) offenders += descriptor.serialName
            (0 until descriptor.elementsCount).forEach { i ->
                val name = descriptor.getElementName(i)
                if (name.contains("household", ignoreCase = true)) offenders += "${descriptor.serialName}.$name"
            }
            descriptor.elementDescriptors.forEach(::walk)
        }
        walk(root)
        return seen to offenders
    }

    @Test
    fun noHouseholdTypeOrFieldIsReachableFromTheBackup() {
        val (seen, offenders) = scan(serializer<PennyWiseBackup>().descriptor)

        // The walk must reach the table rows, or it would pass vacuously.
        assertTrue(serializer<TransactionEntity>().descriptor in seen)
        assertEquals("household data must not enter the backup", emptyList<String>(), offenders)
    }

    @Test
    fun householdEntitiesAreNotSerializable() {
        listOf(
            typeOf<HouseholdEntity>(),
            typeOf<HouseholdMemberEntity>(),
            typeOf<HouseholdMembershipLogEntity>(),
            typeOf<HouseholdEntryEntity>(),
            typeOf<HouseholdCategoryEntity>(),
            typeOf<HouseholdOutboxEntity>(),
            typeOf<HouseholdInboxEntity>(),
            typeOf<HouseholdAccountShareEntity>(),
            typeOf<HouseholdBudgetEntity>(),
            typeOf<HouseholdChoiceEntity>(),
            typeOf<HouseholdCategoryMapEntity>(),
            typeOf<HouseholdBillEntity>(),
            typeOf<HouseholdEventEntity>(),
            typeOf<HouseholdGoalEntity>(),
        ).forEach { assertNull("$it must not be @Serializable", serializerOrNull(it)) }
    }

    @Serializable @SerialName("test.Plain")
    private data class Plain(val a: Int = 0)

    @Serializable @SerialName("test.HouseholdRow")
    private data class HouseholdRow(val b: Int = 0)

    @Serializable @SerialName("test.Snapshot")
    private data class Snapshot(val first: List<Plain> = emptyList(), val shared: List<HouseholdRow> = emptyList())

    @Test
    fun aHouseholdRowInALaterListIsStillFound() {
        assertEquals(listOf("test.HouseholdRow"), scan(serializer<Snapshot>().descriptor).second)
    }
}
