package com.pennywiseai.shared.data.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedAndroidBackupReaderTest {
    @Test
    fun readsAndroidAmountsAndLinksAndReportsUnsupportedRows() {
        val preview = SharedAndroidBackupReader.parse(
            """
            {
              "_format": "PennyWise Backup v1.3",
              "_created": "2026-07-06T00:00:00",
              "database": {
                "transactions": [
                  {"id": 1, "amount": "10.0050", "currency": "JOD", "merchantName": "Test Shop",
                   "category": "Food", "transactionType": "EXPENSE", "transactionHash": "synthetic-1",
                   "dateTime": "2026-07-04T12:30:00.000000001", "groupId": 2, "reimbursementStatus": "PENDING",
                   "reimbursedById": 3},
                  {"id": 3, "amount": "0.001", "currency": "USD", "transactionType": "INCOME",
                   "transactionHash": "synthetic-3", "dateTime": "2026-07-04T12:30:00"}
                ],
                "transaction_groups": [
                  {"id": 2, "name": "Test Trip", "tripStart": "2026-07-01T00:00", "tripEnd": "2026-07-08T23:59:59"}
                ],
                "transaction_splits": [
                  {"transactionId": 1, "category": "Food", "amount": "3.001"},
                  {"transactionId": 1, "category": "Travel", "amount": "7.004"},
                  {"transactionId": 99, "category": "Travel", "amount": "7.004"}
                ],
                "tags": [{"id": 4, "name": "Test Tag"}],
                "transaction_tag_cross_refs": [{"transactionId": 1, "tagId": 4}],
                "goals": [{"id": 7, "uid": "goal-test", "name": "Test Goal", "targetAmount": "30",
                           "currency": "JOD", "alreadySaved": "3.001", "dueDate": "2026-08-10"}],
                "goal_contributions": [{"id": 9, "uid": "contribution-test", "goalId": 7,
                                        "amount": "-1.235", "date": "2026-07-04"}],
                "recurring_transactions": [{}, {}]
              },
              "preferences": {"settings": {"strings": {"theme_style": "SYSTEM"}}},
              "receipts": [{}]
            }
            """.trimIndent(),
            timeZoneId = "Asia/Amman"
        )

        assertNull(preview.error)
        assertEquals(2, preview.skippedRows)
        assertEquals(1, preview.omittedDetails)
        assertEquals(mapOf("recurring_transactions" to 2, "preferences" to 1, "receipts" to 1), preview.unsupportedSections)
        val snapshot = assertNotNull(preview.snapshot)
        val row = snapshot.transactions.single()
        assertEquals(10005L, row.amountMinor)
        assertEquals("JOD", row.currency)
        assertEquals(listOf(3001L, 7004L), row.splits.map { it.amountMinor })
        assertEquals(listOf("Test Tag"), row.tags)
        assertEquals(snapshot.trips?.single()?.uid, row.tripUid)
        assertEquals("PENDING", row.reimbursementStatus)
        assertEquals(-1235L, snapshot.goals?.single()?.contributions?.single()?.amountMinor)
    }

    @Test
    fun infersTransferDirectionAndRetainsAmountsWhenThePairCannotBeRepresented() {
        val preview = SharedAndroidBackupReader.parse(
            """
            {
              "_format": "PennyWise Backup v1",
              "database": {"transactions": [
                {"id": 1, "amount": "1.24", "transactionType": "TRANSFER", "transactionHash": "synthetic-from",
                 "dateTime": "2026-07-04T12:30:00", "transferPairId": "pair", "fromAccount": "0001",
                 "toAccount": "0002", "accountNumber": "0001"},
                {"id": 2, "amount": "1.24", "transactionType": "TRANSFER", "transactionHash": "synthetic-to",
                 "dateTime": "2026-07-04T12:35:00", "transferPairId": "pair", "fromAccount": "0001",
                 "toAccount": "0002", "accountNumber": "0002"},
                {"id": 3, "amount": "2.46", "transactionType": "TRANSFER", "transactionHash": "synthetic-lone",
                 "dateTime": "2026-07-05T12:35:00", "transferPairId": "lone", "fromAccount": "0001",
                 "toAccount": "0002", "accountNumber": "0002"}
              ]}
            }
            """.trimIndent(),
            timeZoneId = "UTC"
        )

        val rows = assertNotNull(preview.snapshot).transactions
        assertEquals(listOf("pair", "pair", null), rows.map { it.transferPairId })
        assertEquals(listOf(false, true, false), rows.map { it.isTransferIn })
        assertEquals(listOf(124L, 124L, 246L), rows.map { it.amountMinor })
        assertEquals(1, preview.omittedDetails)
    }

    @Test
    fun refusesUnrecognizedOrDamagedBackupsBeforeReturningAnyRows() {
        for (input in listOf(
            """{"_format":"PennyWise Backup v2","database":{}}""",
            """{"_format":"PennyWise Backup v10","database":{}}""",
            """{"_format":"PennyWise Backup v1.3"}""",
            """{"_format":"PennyWise Backup v1","database":["""
        )) {
            val result = SharedAndroidBackupReader.parse(input, timeZoneId = "UTC")
            assertNull(result.snapshot)
            assertTrue(assertNotNull(result.error).contains("Nothing was imported"))
        }
    }
}
