package com.pennywiseai.shared.data.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedAndroidBackupProfilesTest {
    @Test
    fun demandsExactlyOneSourceBeforePreparingAnyRowsFromAMixedBackup() {
        val source = assertNotNull(SharedAndroidBackupReader.inspect(ANDROID_MULTI_PROFILE_BACKUP).source)
        assertTrue(source.requiresProfileSelection)
        assertEquals(listOf(1L, 42L), source.profiles.map { it.id })
        assertEquals(listOf("Test Personal", "Test Business"), source.profiles.map { it.name })
        assertEquals(listOf(2, 4), source.profiles.map { it.transactions })
        val unselected = SharedAndroidBackupReader.parse(ANDROID_MULTI_PROFILE_BACKUP, "UTC")
        assertNull(unselected.snapshot)
        assertTrue(assertNotNull(unselected.error).contains("Choose"))
        assertNull(source.preview(2, includeShared = true, timeZoneId = "UTC").snapshot)
    }

    @Test
    fun businessPreviewRemapsOwnedRelationshipsAndReceiptPositionsWithoutPersonalRows() {
        val source = assertNotNull(SharedAndroidBackupReader.inspect(ANDROID_MULTI_PROFILE_BACKUP).source)
        val preview = source.preview(42, includeShared = false, timeZoneId = "UTC")
        val snapshot = assertNotNull(preview.snapshot)
        assertFalse(preview.includesShared)
        assertEquals("Test Business", preview.sourceProfile?.name)
        assertEquals(
            listOf("work-purchase", "work-transfer-from", "work-transfer-to", "work-cross-transfer"),
            snapshot.transactions.map { it.transactionHash }
        )
        val (purchase, outgoing, incoming, cross) = snapshot.transactions
        assertEquals("JOD", purchase.currency)
        assertEquals(10_005L, purchase.amountMinor)
        assertEquals(listOf("Test Office Tag"), purchase.tags)
        assertEquals(listOf(3_001L, 7_004L), purchase.splits.map { it.amountMinor })
        assertEquals(assertNotNull(snapshot.trips).single().uid, purchase.tripUid)
        assertEquals(listOf("work-purchase"), snapshot.trips.single().exclusions.map { it.transactionHash })
        assertEquals(outgoing.transferPairId, incoming.transferPairId)
        assertNotNull(outgoing.transferPairId)
        assertFalse(outgoing.isTransferIn)
        assertTrue(incoming.isTransferIn)
        assertNull(cross.transferPairId)
        assertEquals(1, preview.excludedSections["goal_contributions"])
        val goal = assertNotNull(snapshot.goals).single()
        assertEquals(0L, goal.alreadySavedMinor)
        assertEquals(1, preview.excludedSections["shared goal opening savings"])
        assertEquals(listOf(0), goal.contributions.map { it.sourceTransactionIndex })
        assertEquals(2, snapshot.accounts.size)
        assertTrue(snapshot.accounts.all { it.bankName.startsWith("Test Business") })
        assertEquals("Test Business Service", snapshot.extras?.subscriptions?.single()?.merchantName)
        assertEquals("Test Business Template", snapshot.extras?.recurringTemplates?.single()?.merchantName)
        assertEquals(listOf(SharedAndroidBackupReceipt(0, "JVBERi1Xb3Jr")), preview.receipts)
        assertEquals(2, preview.excludedSections["transactions"])
        assertEquals(1, preview.excludedSections["receipts outside this profile"])
        assertEquals(emptyList(), snapshot.budgets)
        assertEquals(listOf("Test Parent", "Test Office", "Test Travel"), snapshot.categories.map { it.name })
    }

    @Test
    fun scopedPreviewIncludesMappingsForTheSelectedMerchantsAndTheirCategoryDefinitions() {
        val raw = ANDROID_MULTI_PROFILE_BACKUP.replace(
            """"account_balances": [""",
            """
            "merchant_mappings": [
              {"merchantName":"TEST WORK SHOP","category":"Test Private"},
              {"merchantName":"Test Private Shop","category":"Test Office"}
            ],
            "account_balances": [
            """.trimIndent()
        )
        val source = assertNotNull(SharedAndroidBackupReader.inspect(raw).source)
        val scoped = source.preview(42, includeShared = false, timeZoneId = "UTC")
        val snapshot = assertNotNull(scoped.snapshot)
        assertEquals("TEST WORK SHOP", snapshot.extras?.merchantMappings?.single()?.merchantName)
        assertTrue(snapshot.categories.any { it.name == "Test Private" })
        assertEquals(1, scoped.excludedSections["merchant_mappings"])
        val shared = source.preview(42, includeShared = true, timeZoneId = "UTC")
        assertEquals(2, shared.snapshot?.extras?.merchantMappings?.size)
    }

    @Test
    fun explicitSharedOptInDoesNotBringOtherOwnedRowsOrTheirLinksAcross() {
        val source = assertNotNull(SharedAndroidBackupReader.inspect(ANDROID_MULTI_PROFILE_BACKUP).source)
        val business = source.preview(42, includeShared = true, timeZoneId = "UTC")
        val personal = source.preview(1, includeShared = false, timeZoneId = "UTC")
        val snapshot = assertNotNull(business.snapshot)
        assertTrue(business.includesShared)
        assertEquals("Test Shared Budget", snapshot.budgets.single().name)
        assertTrue(snapshot.transactions.none { it.transactionHash?.startsWith("personal-") == true })
        assertEquals(7_500L, snapshot.goals?.single()?.alreadySavedMinor)
        assertNull(business.excludedSections["shared goal opening savings"])
        assertEquals(listOf("work-deposit"), snapshot.goals?.single()?.contributions?.map { it.uid })
        val personalSnapshot = assertNotNull(personal.snapshot)
        assertEquals(listOf("personal-purchase", "personal-cross-transfer"), personalSnapshot.transactions.map { it.transactionHash })
        assertNull(personalSnapshot.transactions.first().balanceAfterMinor)
        assertEquals(1, personal.excludedSections["balances outside the selected profile"])
        assertEquals(0L, personalSnapshot.goals?.single()?.alreadySavedMinor)
        assertEquals(listOf("personal-deposit"), personalSnapshot.goals?.single()?.contributions?.map { it.uid })
        assertEquals(listOf("JVBERi1QZXJzb25hbA=="), personal.receipts.map { it.dataBase64 })
    }

    @Test
    fun aGoalMadeForAnotherProfileIsNotBroughtInAsShared() {
        val goals = """[{"id":71,"uid":"both","name":"Test Both"},{"id":72,"uid":"mine","name":"Test Mine","profileId":42},{"id":73,"uid":"other","name":"Test Other","profileId":1}]"""
            .replace("}", ""","targetAmount":"100.00","currency":"USD","dueDate":"2027-06-01","alreadySaved":"10.00","createdAt":"2026-06-01T00:00:00"}""")
        val raw = ANDROID_MULTI_PROFILE_BACKUP.replaceFirst(""""goals":[""", """"goals":${goals.dropLast(1)},""")
        val source = assertNotNull(SharedAndroidBackupReader.inspect(raw).source)
        val snapshot = assertNotNull(source.preview(42, includeShared = true, timeZoneId = "UTC").snapshot)
        assertEquals(listOf("both", "mine"), snapshot.goals?.map { it.uid }?.filter { it in setOf("both", "mine", "other") })
    }

    @Test
    fun aGoalMadeForTheProfileComesWholeAndOneMadeForAnotherStaysOut() {
        fun goals(profileId: Long, includeShared: Boolean) = assertNotNull(
            assertNotNull(
                SharedAndroidBackupReader.inspect(
                    ANDROID_MULTI_PROFILE_BACKUP.replaceFirst(""""uid":"shared-goal",""", """"uid":"shared-goal","profileId":42,""")
                ).source
            ).preview(profileId, includeShared, timeZoneId = "UTC").snapshot
        ).goals.orEmpty()
        val own = goals(42, includeShared = false).single()
        assertEquals(7_500L, own.alreadySavedMinor)
        // Personal money put into it stays on it, only without its transaction.
        assertEquals(setOf("personal-deposit", "work-deposit"), own.contributions.map { it.uid }.toSet())
        assertNull(own.contributions.single { it.uid == "personal-deposit" }.sourceTransactionIndex)
        assertTrue(goals(1, includeShared = false).isEmpty())
        assertTrue(goals(1, includeShared = true).isEmpty())
    }

    @Test
    fun aProfileWithOnlyAGoalCanBeChosenAndMoneyFromADeletedTransactionIsNotSaved() {
        fun source(goalProfile: Long) = assertNotNull(SharedAndroidBackupReader.inspect(
            """
            {"_format":"PennyWise Backup v1.3","database":{
              "profiles":[{"id":1,"name":"Personal"},{"id":2,"name":"Business"}],
              "transactions":[
                {"id":1,"amount":"50.00","currency":"INR","transactionType":"EXPENSE",
                 "dateTime":"2026-07-02T11:00:00","transactionHash":"kept","profileId":1},
                {"id":2,"amount":"100.00","currency":"INR","transactionType":"EXPENSE","isDeleted":true,
                 "dateTime":"2026-07-02T12:00:00","transactionHash":"deleted","profileId":1}
              ],
              "goals":[{"id":8,"uid":"test-goal","name":"Test Goal","currency":"INR","targetAmount":"900.00","profileId":$goalProfile}],
              "goal_contributions":[
                {"goalId":8,"uid":"kept","date":"2026-07-02","amount":"50.00","transactionId":1},
                {"goalId":8,"uid":"deleted","date":"2026-07-02","amount":"100.00","transactionId":2}
              ]
            }}
            """.trimIndent()
        ).source)
        fun SharedAndroidBackupSource.saved(profile: Long, includeShared: Boolean) =
            assertNotNull(preview(profile, includeShared, timeZoneId = "UTC").snapshot).goals.orEmpty().map { goal -> goal.contributions.map { it.uid } }

        val business = source(goalProfile = 2)
        assertEquals(listOf(1L, 2L), business.profiles.map { it.id })
        assertEquals(emptyList(), business.saved(1, includeShared = true))
        assertEquals(listOf(listOf("kept")), business.saved(2, includeShared = false))

        // A profile the file doesn't know lists the goal everywhere, and a single profile imports without a choice.
        val unknown = source(goalProfile = 99)
        assertEquals(listOf(1L), unknown.profiles.map { it.id })
        assertEquals(listOf(listOf("kept")), unknown.saved(1, includeShared = true))
    }

    @Test
    fun deletedMoneyNeverTakesItsGoalWithItOrComesBackAsSaved() {
        fun goal(transactions: String, goalProfile: String, profile: Long, includeShared: Boolean, vararg contributions: String) =
            assertNotNull(assertNotNull(SharedAndroidBackupReader.inspect(
                """
                {"_format":"PennyWise Backup v1.3","database":{
                  "profiles":[{"id":1,"name":"Personal"},{"id":2,"name":"Business"}],
                  "transactions":[$transactions],
                  "goals":[{"id":8,"uid":"g","name":"Test Goal","currency":"INR","targetAmount":"900.00","alreadySaved":"10.00"$goalProfile},
                           {"id":9,"uid":"work","name":"Test Work","currency":"INR","targetAmount":"900.00","profileId":2}],
                  "goal_contributions":[${contributions.joinToString()}]
                }}
                """.trimIndent()
            ).source).preview(profile, includeShared, timeZoneId = "UTC").snapshot).goals.orEmpty().singleOrNull { it.uid == "g" }
        val live = """{"id":1,"amount":"50.00","currency":"INR","transactionType":"EXPENSE","dateTime":"2026-07-02T11:00:00","transactionHash":"live","profileId":1}"""
        val deleted = """{"id":2,"amount":"100.00","currency":"INR","transactionType":"EXPENSE","isDeleted":true,"dateTime":"2026-07-02T12:00:00","transactionHash":"deleted","profileId":1}"""
        val deposit = """{"goalId":8,"uid":"deposit","date":"2026-07-02","amount":"100.00","transactionId":2}"""
        val withdrawal = """{"goalId":8,"uid":"withdrawal","date":"2026-07-03","amount":"-40.00"}"""

        // The withdrawal stays and nothing is saved, as Android shows it.
        val short = assertNotNull(goal("$live,$deleted", "", 1, true, deposit, withdrawal))
        assertEquals(listOf(-4_000L), short.contributions.map { it.amountMinor })
        assertEquals(4_000L, short.alreadySavedMinor)

        // A goal whose only transaction was deleted is still shared, with its opening savings.
        val shared = assertNotNull(goal("$live,$deleted", "", 1, true, deposit))
        assertEquals(1_000L, shared.alreadySavedMinor)
        assertTrue(shared.contributions.isEmpty())

        // A deleted manual transaction isn't in the file at all.
        val own = assertNotNull(goal(live, ""","profileId":1""", 1, false, deposit))
        assertEquals(1_000L, own.alreadySavedMinor)
        assertTrue(own.contributions.isEmpty())

        // Money left out because it is another profile's doesn't become opening savings here.
        val business = """{"id":3,"amount":"90.00","currency":"INR","transactionType":"EXPENSE","dateTime":"2026-07-02T13:00:00","transactionHash":"work","profileId":2}"""
        assertNull(
            goal(
                "$live,$deleted,$business", "", 1, true,
                """{"goalId":8,"uid":"personal","date":"2026-07-02","amount":"20.00","transactionId":1}""",
                """{"goalId":8,"uid":"work-deposit","date":"2026-07-02","amount":"90.00","transactionId":3}""",
                """{"goalId":8,"uid":"small","date":"2026-07-02","amount":"1.00","transactionId":2}""",
                """{"goalId":8,"uid":"out","date":"2026-07-03","amount":"-50.00"}"""
            )
        )
    }

    @Test
    fun aGoalWithProfileWithdrawalsThatDependOnSharedSavingsIsOmittedAndCounted() {
        val source = assertNotNull(SharedAndroidBackupReader.inspect(
            """
            {"_format":"PennyWise Backup v1.3","database":{
              "transactions":[
                {"id":1,"amount":"1.000","currency":"JOD","transactionType":"EXPENSE",
                 "dateTime":"2026-07-02T11:00:00","transactionHash":"personal-row","profileId":1},
                {"id":2,"amount":"2.000","currency":"JOD","transactionType":"EXPENSE",
                 "dateTime":"2026-07-02T11:00:00","transactionHash":"work-deposit-row","profileId":42},
                {"id":3,"amount":"6.000","currency":"JOD","transactionType":"INCOME",
                 "dateTime":"2026-07-03T11:00:00","transactionHash":"work-withdrawal-row","profileId":42}
              ],
              "goals":[{"id":8,"uid":"test-goal","name":"Test Goal","currency":"JOD",
                        "targetAmount":"20.000","alreadySaved":"8.000"}],
              "goal_contributions":[
                {"goalId":8,"uid":"deposit","date":"2026-07-02","amount":"2.000","transactionId":2},
                {"goalId":8,"uid":"withdrawal","date":"2026-07-03","amount":"-6.000","transactionId":3}
              ]
            }}
            """.trimIndent()
        ).source)
        val isolated = source.preview(42, includeShared = false, timeZoneId = "UTC")
        val snapshot = assertNotNull(isolated.snapshot)
        assertEquals(2, snapshot.transactions.size)
        assertTrue(snapshot.goals.orEmpty().isEmpty())
        assertEquals(1, isolated.excludedSections["shared goal opening savings"])
        assertEquals(3, isolated.skippedRows)

        val shared = assertNotNull(source.preview(42, includeShared = true, timeZoneId = "UTC").snapshot)
        val goal = assertNotNull(shared.goals).single()
        assertEquals(8_000L, goal.alreadySavedMinor)
        assertEquals(listOf(2_000L, -6_000L), goal.contributions.map { it.amountMinor })
    }

    @Test
    fun historicalCheckpointsAndShortCodesNeverGuessAtAmbiguousProfileOwnership() {
        val source = assertNotNull(SharedAndroidBackupReader.inspect(
            """
            {"_format":"PennyWise Backup v1.3", "database":{
              "account_balances":[
               {"id":10,"bankName":"Test Cash","accountLast4":"","balance":"1","timestamp":"2026-07-01T00:00:00","profileId":1},
               {"id":11,"bankName":"Test Cash","accountLast4":"","balance":"2","timestamp":"2026-07-02T00:00:00","profileId":42},
               {"id":12,"bankName":"Test Bank","accountLast4":"0002","balance":"3","timestamp":"2026-07-02T00:00:00","profileId":1},
               {"id":13,"bankName":"Test Bank","accountLast4":"0002","balance":"4","timestamp":"2026-07-02T00:00:00","profileId":42}
              ],
              "transactions":[
               {"id":1,"amount":"1","merchantName":"Test Cash Merchant","category":"Food","transactionType":"EXPENSE",
                "dateTime":"2026-07-01T00:00:00","transactionHash":"cash","bankName":"Test Cash","accountNumber":""},
               {"id":2,"amount":"2","merchantName":"Test Ambiguous Merchant","category":"Food","transactionType":"EXPENSE",
                "dateTime":"2026-07-01T00:00:00","transactionHash":"ambiguous","bankName":"Test Bank","accountNumber":"0002"},
               {"id":3,"amount":"3","merchantName":"Test Redacted Merchant","category":"Food","transactionType":"EXPENSE",
                "dateTime":"2026-07-01T00:00:00","transactionHash":"redacted","bankName":"Test Bank","accountNumber":"****"},
               {"id":4,"amount":"4","merchantName":"Test Invalid Profile","category":"Food","transactionType":"EXPENSE",
                "dateTime":"2026-07-01T00:00:00","transactionHash":"invalid","profileId":0}
              ]
            }}
            """.trimIndent()
        ).source)
        val business = source.preview(42, includeShared = false, timeZoneId = "UTC")
        assertEquals(listOf("cash"), assertNotNull(business.snapshot).transactions.map { it.transactionHash })
        assertEquals(3, business.excludedSections["rows with unresolved profile"])
        assertTrue(assertNotNull(source.preview(1, includeShared = false, timeZoneId = "UTC").snapshot).transactions.isEmpty())
    }
}

internal val ANDROID_MULTI_PROFILE_BACKUP = """
{
  "_format": "PennyWise Backup v1.3",
  "database": {
    "profiles": [
      {"id":1,"name":"Test Personal","colorHex":"#336699","sortOrder":0},
      {"id":42,"name":"Test Business","colorHex":"#944455","sortOrder":1}
    ],
    "categories": [
      {"id":1,"name":"Test Parent","color":"#336699"},
      {"id":2,"name":"Test Office","color":"#336699","parentId":1},
      {"id":3,"name":"Test Travel","color":"#336699"},
      {"id":4,"name":"Test Private","color":"#336699"}
    ],
    "account_balances": [
      {"id":1,"bankName":"Test Personal Wallet","accountLast4":"0001","balance":"8.000","currency":"JOD",
       "timestamp":"2026-07-03T00:00:00","profileId":1},
      {"id":2,"bankName":"Test Business Wallet","accountLast4":"0002","balance":"40.000","currency":"JOD",
       "timestamp":"2026-07-03T00:00:00","profileId":42},
      {"id":3,"bankName":"Test Business Savings","accountLast4":"0003","balance":"12.000","currency":"JOD",
       "timestamp":"2026-07-03T00:00:00","profileId":42}
    ],
    "subscriptions":[
      {"id":1,"merchantName":"Test Personal Service","amount":"1.000","currency":"JOD",
       "bankName":"Test Personal Wallet","accountLast4":"0001","nextPaymentDate":"2026-07-31"},
      {"id":2,"merchantName":"Test Business Service","amount":"2.000","currency":"JOD",
       "bankName":"Test Business Wallet","accountLast4":"0002","nextPaymentDate":"2026-07-31"}
    ],
    "recurring_transactions":[
      {"uid":"work-template","merchantName":"Test Business Template","amount":"2.345","currency":"JOD",
       "frequency":"MONTHLY","nextDueDate":"2026-07-31","profileId":42}
    ],
    "transactions": [
      {"id":1,"merchantName":"Test Private Shop","amount":"3.500","currency":"JOD","category":"Test Private",
       "bankName":"Test Business Wallet","accountNumber":"0002","profileId":1,"transactionType":"EXPENSE","balanceAfter":"40.000",
       "dateTime":"2026-07-04T00:00:00","transactionHash":"personal-purchase","receiptPath":"receipts/receipt_personal.pdf"},
      {"id":7,"merchantName":"Test Work Shop","amount":"10.005","currency":"JOD","category":"Test Office",
       "bankName":"Test Business Wallet","accountNumber":"0002","transactionType":"EXPENSE","groupId":18,
       "dateTime":"2026-07-04T00:00:00","transactionHash":"work-purchase","receiptPath":"receipts/receipt_work.pdf"},
      {"id":9,"merchantName":"Test Work Transfer","amount":"2.000","currency":"JOD","category":"Test Travel",
       "bankName":"Test Business Wallet","accountNumber":"0002","transactionType":"TRANSFER","transferPairId":"work-pair",
       "fromAccount":"0002","toAccount":"0003","dateTime":"2026-07-04T00:00:00","transactionHash":"work-transfer-from"},
      {"id":11,"merchantName":"Test Work Transfer","amount":"2.000","currency":"JOD","category":"Test Travel",
       "bankName":"Test Business Savings","accountNumber":"0003","transactionType":"TRANSFER","transferPairId":"work-pair",
       "fromAccount":"0002","toAccount":"0003","dateTime":"2026-07-04T00:00:00","transactionHash":"work-transfer-to"},
      {"id":13,"merchantName":"Test Cross Transfer","amount":"4.000","currency":"JOD","category":"Test Travel",
       "bankName":"Test Business Wallet","accountNumber":"0002","transactionType":"TRANSFER","transferPairId":"cross-pair",
       "fromAccount":"0002","toAccount":"0001","dateTime":"2026-07-04T00:00:00","transactionHash":"work-cross-transfer"},
      {"id":15,"merchantName":"Test Cross Transfer","amount":"4.000","currency":"JOD","category":"Test Travel",
       "bankName":"Test Personal Wallet","accountNumber":"0001","transactionType":"TRANSFER","transferPairId":"cross-pair",
       "fromAccount":"0002","toAccount":"0001","dateTime":"2026-07-04T00:00:00","transactionHash":"personal-cross-transfer"}
    ],
    "transaction_groups":[{"id":18,"name":"Test Work Trip","tripStart":"2026-07-01T00:00:00","tripEnd":"2026-07-31T23:59:59"}],
    "trip_exclusions":[{"groupId":18,"transactionHash":"work-purchase"},{"groupId":18,"transactionHash":"personal-purchase"}],
    "transaction_splits":[
      {"transactionId":7,"category":"Test Office","amount":"3.001"},
      {"transactionId":7,"category":"Test Travel","amount":"7.004"}
    ],
    "tags":[{"id":1,"name":"Test Personal Tag"},{"id":2,"name":"Test Office Tag"}],
    "transaction_tag_cross_refs":[{"transactionId":1,"tagId":1},{"transactionId":7,"tagId":2}],
    "goals":[{"id":8,"uid":"shared-goal","name":"Test Goal","currency":"JOD",
              "targetAmount":"20.000","alreadySaved":"7.500"}],
    "goal_contributions":[
      {"goalId":8,"uid":"personal-deposit","date":"2026-07-04","amount":"1.000","transactionId":1},
      {"goalId":8,"uid":"work-deposit","date":"2026-07-04","amount":"2.000","transactionId":7}
    ],
    "budgets":[{"id":3,"name":"Test Shared Budget","limitAmount":"10.000","currency":"JOD",
      "periodType":"MONTHLY","startDate":"2026-07-01","endDate":"2026-07-31"}]
  },
  "receipts":[
    {"path":"receipts/receipt_personal.pdf","data_base64":"JVBERi1QZXJzb25hbA=="},
    {"path":"receipts/receipt_work.pdf","data_base64":"JVBERi1Xb3Jr"}
  ]
}
""".trimIndent()
