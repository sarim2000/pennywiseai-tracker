package com.pennywiseai.shared.data.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedAndroidBackupReaderTest {
    @Test
    fun typedBudgetRowsKeepExactAmountsAndUnsupportedOnlyParentsDoNotTrackEverything() {
        val preview = SharedAndroidBackupReader.parse(
            """
            {"_format":"PennyWise Backup v1.3","database":{
              "budgets":[
                {"id":1,"name":"Test Mixed Plan","limitAmount":"55.010","currency":"JOD","periodType":"MONTHLY",
                 "startDate":"2026-06-01","endDate":"2026-06-30","monthStartDay":1,"groupType":"TARGET","isActive":false},
                {"id":2,"name":"Test Only Unsupported","limitAmount":"18.019","currency":"JOD","periodType":"CUSTOM",
                 "startDate":"2026-06-01","endDate":"2026-07-02","groupType":"LIMIT","includeAllCategories":false}
              ],
              "budget_categories":[
                {"id":11,"budgetId":1,"categoryName":"Investments","budgetAmount":"2.001","matchType":null},
                {"id":12,"budgetId":1,"categoryName":"Investments","budgetAmount":"3.002","matchType":"INVESTMENT"},
                {"id":13,"budgetId":1,"categoryName":"Future Match","budgetAmount":"4.003","matchType":"CREDIT"},
                {"id":14,"budgetId":1,"categoryName":"Malformed Match","budgetAmount":"5.540","matchType":4},
                {"id":15,"budgetId":2,"categoryName":"Unsupported Match","budgetAmount":"18.019","matchType":"INCOME"}
              ]
            }}
            """.trimIndent(), "UTC"
        )
        assertNull(preview.error)
        assertEquals(3, preview.unsupportedSections["transaction_type_budget_buckets"])
        assertEquals(1, preview.skippedRows)
        val budget = assertNotNull(preview.snapshot).budgets.single()
        assertEquals("TARGET", budget.groupType)
        assertEquals("JOD", budget.currency)
        assertEquals(55_010L, budget.limitMinor)
        assertEquals(false, budget.isActive)
        assertEquals(1_780_272_000_000L, budget.startEpochMillis)
        assertEquals(1_782_864_000_000L, budget.endEpochMillis)
        assertEquals(1, budget.repeatAnchor)
        assertEquals(
            listOf(SharedBackupBudgetCategory("Investments", 2_001), SharedBackupBudgetCategory("Investments", 3_002, "INVESTMENT")),
            budget.categoryLimits
        )
    }

    @Test
    fun aBudgetLimitedToAccountsOrAProfileIsLeftOutRatherThanCountingEverything() {
        val shape = """"limitAmount":"50.00","currency":"USD","periodType":"MONTHLY","startDate":"2026-06-01","endDate":"2026-06-30""""
        val preview = SharedAndroidBackupReader.parse(
            """
            {"_format":"PennyWise Backup v1.3","database":{"budgets":[
              {"id":1,"name":"Test All","scopeProfileId":null,"scopeAccounts":null,$shape},
              {"id":2,"name":"Test Accounts","scopeAccounts":["Test Bank_0001"],$shape},
              {"id":3,"name":"Test Profile","scopeProfileId":2,$shape}
            ]}}
            """.trimIndent(), "UTC"
        )
        assertNull(preview.error)
        assertEquals(listOf("Test All"), assertNotNull(preview.snapshot).budgets.map { it.name })
        assertEquals(2, preview.unsupportedSections["account_or_profile_budgets"])
        assertEquals(0, preview.skippedRows, "the restore summary adds the two counts")
    }

    @Test
    fun takesIncomeDirectionAndDefaultsOlderSubscriptionsToExpenses() {
        val preview = SharedAndroidBackupReader.parse(
            """
            {"_format":"PennyWise Backup v1.3","database":{"subscriptions":[
              {"merchantName":"Test Pay","amount":"120.005","currency":"JOD","direction":"INCOME","billingCycle":"Weekly","nextPaymentDate":"2028-02-29"},
              {"merchantName":"Test Service","amount":"9.00","currency":"USD"},
              {"merchantName":"Bad Direction","amount":"9.00","currency":"USD","direction":"TRANSFER"}
            ]}}
            """.trimIndent(), "UTC"
        )
        val rows = assertNotNull(preview.snapshot?.extras?.subscriptions)
        assertEquals(1, preview.skippedRows)
        assertEquals(listOf("INCOME", "EXPENSE"), rows.map { it.direction })
        assertEquals("WEEKLY", rows.first().billingCadence)
        assertEquals(120_005L, rows.first().amountMinor)
        assertTrue(rows.none { it.automaticallyMatch })
        assertTrue(assertNotNull(preview.snapshot).transactions.isEmpty())
    }

    @Test
    fun readsDisplayAliasesSeparatelyAndCountsBlankNames() {
        val preview = SharedAndroidBackupReader.parse(
            """
            {
              "_format": "PennyWise Backup v1.3",
              "database": {
                "merchant_aliases": [
                  {"merchantName":" TEST SHOP ","alias":" Test Display ","updatedAt":"2026-07-04T12:30:00"},
                  {"merchantName":"Another Test Shop","alias":"   "}
                ]
              }
            }
            """.trimIndent(),
            timeZoneId = "UTC"
        )
        val aliases = assertNotNull(preview.snapshot?.extras?.merchantAliases)
        assertEquals(1, preview.skippedRows)
        assertEquals("test shop", aliases.single().merchantKey)
        assertEquals("Test Display", aliases.single().alias)
        assertTrue(assertNotNull(preview.snapshot).transactions.isEmpty())
    }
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
                "recurring_transactions": [
                  {"uid":"repeat-fixture","merchantName":"Recurring fixture","amount":"12.009","currency":"JOD",
                   "frequency":"MONTHLY","dayOfMonth":31,"nextDueDate":"2026-07-31","isActive":true}
                ]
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
        assertEquals(mapOf("preferences" to 1, "receipts" to 1), preview.unsupportedSections)
        val snapshot = assertNotNull(preview.snapshot)
        val row = snapshot.transactions.single()
        assertEquals(10005L, row.amountMinor)
        assertEquals("JOD", row.currency)
        assertEquals(listOf(3001L, 7004L), row.splits.map { it.amountMinor })
        assertEquals(listOf("Test Tag"), row.tags)
        assertEquals(snapshot.trips?.single()?.uid, row.tripUid)
        assertEquals("PENDING", row.reimbursementStatus)
        assertEquals(-1235L, snapshot.goals?.single()?.contributions?.single()?.amountMinor)
        val template = assertNotNull(snapshot.extras?.recurringTemplates?.single())
        assertEquals(12009L, template.amountMinor)
        assertEquals(31, template.dayOfMonth)
        assertEquals(false, template.isActive)
    }

    @Test
    fun genericGroupsAndOpenTripsKeepTheirExplicitMembers() {
        val preview = SharedAndroidBackupReader.parse(
            """
            {"_format":"PennyWise Backup v1.3","database":{
              "transaction_groups":[
                {"id":1,"name":"Test Group"},
                {"id":2,"name":"Test Open Trip","tripStart":"2026-07-01T00:00:00"}
              ],
              "trip_exclusions":[{"groupId":2,"transactionHash":"old-exclusion"}],
              "transactions":[
                {"id":9,"amount":"1.25","currency":"JOD","merchantName":"Test First","category":"Food",
                 "transactionType":"EXPENSE","transactionHash":"group-fixture","dateTime":"2026-07-03T00:00:00","groupId":1},
                {"id":10,"amount":"1.50","currency":"JOD","merchantName":"Test Second","category":"Food",
                 "transactionType":"EXPENSE","transactionHash":"trip-fixture","dateTime":"2026-07-03T00:00:00","groupId":2}
              ]
            }}
            """.trimIndent(),
            timeZoneId = "UTC"
        )
        val snapshot = assertNotNull(preview.snapshot)
        val groups = assertNotNull(snapshot.trips)
        assertEquals(0, preview.skippedRows)
        assertEquals(0, preview.omittedDetails)
        assertEquals(groups.map { it.uid }, snapshot.transactions.map { it.tripUid })
        assertNull(groups.first().startEpochMillis)
        assertEquals(1782864000000L, groups.last().startEpochMillis)
        assertTrue(groups.all { it.endEpochMillis == null && !it.automaticAssignment })
        assertEquals(listOf(SharedBackupTripExclusion(transactionHash = "old-exclusion")), groups.last().exclusions)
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
