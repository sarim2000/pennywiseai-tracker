package com.pennywiseai.tracker.data.backup

import com.pennywiseai.tracker.data.database.entity.TransactionEntity
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.serializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Household tables, keys and the outbox stay out of the JSON backup: it is
 * plaintext people keep in Drive, and a restore must not quietly rejoin a
 * household (docs/household-protocol.md). Fails if any type or field reachable
 * from [PennyWiseBackup] mentions a household.
 */
@OptIn(ExperimentalSerializationApi::class)
class HouseholdBackupExclusionTest {

    @Test
    fun noHouseholdTypeOrFieldIsReachableFromTheBackup() {
        val seen = mutableSetOf<String>()
        val offenders = mutableListOf<String>()

        fun walk(descriptor: SerialDescriptor) {
            if (!seen.add(descriptor.serialName)) return
            if (descriptor.serialName.contains("household", ignoreCase = true)) offenders += descriptor.serialName
            (0 until descriptor.elementsCount).forEach { i ->
                val name = descriptor.getElementName(i)
                if (name.contains("household", ignoreCase = true)) offenders += "${descriptor.serialName}.$name"
            }
            descriptor.elementDescriptors.forEach(::walk)
        }
        walk(serializer<PennyWiseBackup>().descriptor)

        // The walk must reach the table rows, or it would pass vacuously.
        assertTrue(seen.contains(serializer<TransactionEntity>().descriptor.serialName))
        assertEquals("household data must not enter the backup", emptyList<String>(), offenders)
    }
}
