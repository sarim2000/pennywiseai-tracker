package com.pennywiseai.shared.data.backup

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidLoanProjectionTest {
    @Test
    fun keepsPerPersonSharesAndEvidenceForPooledRepaymentsWithAnUnlinkedResidual() {
        val result = SharedAndroidBackupReader.parse(ANDROID_LOAN_FIXTURE, "Asia/Amman")
        val snapshot = assertNotNull(result.snapshot)
        val (lent, borrowed) = assertNotNull(snapshot.loans)
        assertEquals("android:loan:8:created:2026-07-01T09:00:00", lent.uid)
        assertEquals(12_345L, lent.amountMinor)
        assertEquals(7_000L, lent.amountMinor - lent.payments.sumOf { it.amountMinor })
        assertEquals(listOf(2_500L, 1_005L, 1_840L), lent.payments.map { it.amountMinor })
        assertEquals(listOf(3, 4, null), lent.payments.map { it.sourceTransactionIndex })
        assertEquals("Fixture repayment note", lent.payments.first().note)
        assertEquals(millis("2026-07-01T09:00:00"), lent.payments.last().occurredAtEpochMillis)
        assertEquals("${lent.uid}:paid", lent.payments.last().uid)
        assertEquals("Balance brought forward from Android", lent.payments.last().note)
        assertEquals(1_200L, borrowed.payments.single().amountMinor)
        assertEquals(5, borrowed.payments.single().sourceTransactionIndex)
        val shares = assertNotNull(snapshot.extras?.billShares)
        assertEquals(listOf(lent.uid, lent.uid), shares.map { it.loanUid })
        assertEquals(listOf(1, 2), shares.map { it.sourceTransactionIndex })
        assertEquals(listOf(4_005L, 3_000L), shares.map { it.amountMinor })
        assertEquals(listOf("JOD", "JOD"), shares.map { it.currency })
        assertEquals(millis("2026-07-02T11:00:00"), shares.first().occurredAtEpochMillis)
        assertEquals("${lent.uid}:share:bill:fixture-dinner", shares.last().uid)
        assertEquals(1, result.omittedDetails)
        assertEquals(0, result.skippedRows)
        assertFalse("loan_shares" in result.unsupportedSections)
        assertEquals(snapshot, SharedAndroidBackupReader.parse(ANDROID_LOAN_FIXTURE, "Asia/Amman").snapshot)
    }

    @Test
    fun skipsInvalidBillLinksAndKeepsOnlyRepaymentsTheSourceCanProve() {
        val result = SharedAndroidBackupReader.parse(
            archive(
                """
                "transactions":[
                  ${transaction(1, "income", "2.000", "INCOME", extra = ",\"loanId\":8")},
                  ${transaction(2, "other currency", "1.00", "INCOME", "USD", ",\"loanId\":8")},
                  ${transaction(3, "refund", "1.000", "INCOME", extra = ",\"loanId\":8,\"budgetImpactType\":\"DEDUCT_SPENT\"")},
                  ${transaction(4, "credit", "1.000", "CREDIT", extra = ",\"loanId\":8")},
                  ${transaction(5, "direct loan expense", "3.000", extra = ",\"loanId\":8")},
                  ${transaction(6, "duplicates", "5.000")},
                  ${transaction(7, "other currency bill", "5.00", currency = "USD")},
                  ${transaction(8, "split", "4.000")},
                  ${transaction(9, "valid bill", "5.000")}
                ],
                "transaction_splits":[{"transactionId":8,"category":"Fixture Category","amount":"3.000"},
                                      {"transactionId":8,"category":"Other Category","amount":"1.000"}],
                "loans":[${loan(8, "Fixture Person", "9.000", "6.000")}],
                "loan_shares":[
                  ${share(20, 8, 6, "1.000")}, ${share(20, 8, 6, "2.000")},
                  ${share(21, 8, 7, "1.00")}, ${share(22, 8, 8, "1.000")},
                  ${share(23, 8, 5, "1.000")}, ${share(24, 8, 999, "1.000")},
                  ${share(25, 8, 9, "1.000")}
                ]
                """.trimIndent()
            ), "Asia/Amman"
        )
        val snapshot = assertNotNull(result.snapshot)
        val imported = assertNotNull(snapshot.loans).single()
        assertEquals(listOf(2_000L, 1_000L), imported.payments.map { it.amountMinor })
        assertEquals(listOf(0, null), imported.payments.map { it.sourceTransactionIndex })
        assertEquals(8, snapshot.extras?.billShares?.single()?.sourceTransactionIndex)
        assertEquals(6, result.skippedRows)
        assertEquals(5, result.omittedDetails)
    }

    @Test
    fun doesNotAttachAmbiguousTransactionsOrChooseBetweenConflictingRepayments() {
        val result = SharedAndroidBackupReader.parse(
            archive(
                """
                "transactions":[
                  ${transaction(10, "payment A", "4.000", "INCOME", extra = ",\"loanId\":8")},
                  ${transaction(11, "payment B", "4.000", "INCOME", extra = ",\"loanId\":8")},
                  ${transaction(12, "ambiguous", "1.000", "INCOME", extra = ",\"loanId\":8")},
                  ${transaction(13, "ambiguous", "3.000")}
                ],
                "loans":[${loan(8, "Fixture Person", "8.000", "3.000")}],
                "loan_shares":[${share(20, 8, 13, "1.000")}]
                """.trimIndent()
            ), "UTC"
        )
        val snapshot = assertNotNull(result.snapshot)
        val payment = assertNotNull(snapshot.loans).single().payments.single()
        assertEquals(5_000L, payment.amountMinor)
        assertNull(payment.sourceTransactionIndex)
        assertTrue(snapshot.extras?.billShares.isNullOrEmpty())
        assertEquals(1, result.skippedRows)
        assertEquals(4, result.omittedDetails)
    }

    @Test
    fun profileSelectionRequiresBothBillAndLoanToBelongToThatProfile() {
        val source = assertNotNull(SharedAndroidBackupReader.inspect(
            archive(
                """
                "transactions":[
                  ${transaction(10, "office bill", "7.500", extra = ",\"profileId\":42")},
                  ${transaction(11, "office payment", "1.200", "INCOME", extra = ",\"profileId\":42,\"loanId\":8")},
                  ${transaction(12, "personal payment", "2.000", "INCOME", extra = ",\"profileId\":1,\"loanId\":9")}
                ],
                "loans":[${loan(8, "Fixture Office", "4.500", "3.300")}, ${loan(9, "Fixture Mixed Loan", "5.000", "3.000")}],
                "loan_shares":[${share(10, 8, 10, "3.000")}, ${share(11, 9, 10, "2.000")}]
                """.trimIndent()
            )
        ).source)
        val office = source.preview(42, includeShared = true, timeZoneId = "UTC")
        val snapshot = assertNotNull(office.snapshot)
        assertEquals("Fixture Office", snapshot.loans?.single()?.personName)
        assertEquals(1, snapshot.loans?.single()?.payments?.single()?.sourceTransactionIndex)
        assertEquals(0, snapshot.extras?.billShares?.single()?.sourceTransactionIndex)
        assertEquals(1, office.excludedSections["loan_shares"])
        assertEquals(1, office.excludedSections["loans"])
        val personal = assertNotNull(source.preview(1, includeShared = true, timeZoneId = "UTC").snapshot)
        assertTrue(personal.loans.orEmpty().isEmpty())
        assertTrue(personal.extras?.billShares.isNullOrEmpty())
    }

    @Test
    fun anOlderArchiveWithNoShareRowsKeepsItsAggregateLoanBalance() {
        val preview = SharedAndroidBackupReader.parse(
            archive("\"loans\":[${loan(8, "Fixture Person", "5.000", "3.500")}]").replace("v1.3", "v1.1"), "UTC"
        )
        val snapshot = assertNotNull(preview.snapshot)
        val payment = assertNotNull(snapshot.loans).single().payments.single()
        assertEquals(1_500L, payment.amountMinor)
        assertNull(payment.sourceTransactionIndex)
        assertTrue(snapshot.extras?.billShares.isNullOrEmpty())
        assertEquals(1, preview.omittedDetails)
    }

    @Test
    fun settlementWithoutTransactionsKeepsTheAdjustmentUnlinkedAndItsRecordedDate() {
        val settled = loan(8, "Fixture Person", "5.000", "0", extra = ",\"status\":\"SETTLED\",\"settledAt\":\"2026-07-09T17:30:00\"")
        val preview = SharedAndroidBackupReader.parse(archive("\"loans\":[$settled]"), "Asia/Amman")
        val payment = assertNotNull(assertNotNull(preview.snapshot).loans).single().payments.single()
        assertEquals(5_000L, payment.amountMinor)
        assertEquals(millis("2026-07-09T17:30:00"), payment.occurredAtEpochMillis)
        assertNull(payment.sourceTransactionIndex)
        assertEquals(1, preview.omittedDetails)
    }

    private fun millis(value: String) = LocalDateTime.parse(value).toInstant(TimeZone.of("Asia/Amman")).toEpochMilliseconds()
}

internal val ANDROID_LOAN_FIXTURE = archive(
    """
    "transactions":[
      ${transaction(1, "fixture-unrelated", "2.000")},
      ${transaction(50, "fixture-lunch", "14.565", extra = ",\"lentSharesTotal\":\"999.000\"")},
      ${transaction(60, "fixture-dinner", "7.001")},
      ${transaction(90, "fixture-repayment-partial", "5.500", "INCOME", extra = ",\"loanId\":8,\"loanContribution\":\"2.500\",\"description\":\"Fixture repayment note\"")},
      ${transaction(91, "fixture-repayment-whole", "1.005", "INCOME", extra = ",\"loanId\":8,\"loanContribution\":null")},
      ${transaction(92, "fixture-borrowed-repayment", "1.200", extra = ",\"loanId\":9")}
    ],
    "loans":[
      ${loan(8, "Fixture Person", "12.345", "7.000")},
      ${loan(9, "Fixture Lender", "6.000", "4.800", "BORROWED")}
    ],
    "loan_shares":[${share(7, 8, 50, "4.005")}, ${share(null, 8, 60, "3.000")}]
    """.trimIndent()
)

private fun archive(database: String) = """{"_format":"PennyWise Backup v1.3","database":{$database}}"""

private fun loan(id: Long, name: String, principal: String, remaining: String, direction: String = "LENT", extra: String = "") =
    """{"id":$id,"personName":"$name","originalAmount":"$principal","remainingAmount":"$remaining",
        "direction":"$direction","currency":"JOD","createdAt":"2026-07-01T09:00:00"$extra}"""

private fun transaction(id: Long, hash: String, amount: String, type: String = "EXPENSE", currency: String = "JOD", extra: String = "") =
    """{"id":$id,"transactionHash":"$hash","amount":"$amount","currency":"$currency","transactionType":"$type",
        "dateTime":"2026-07-02T10:00:00"$extra}"""

private fun share(id: Long?, loanId: Long, transactionId: Long, amount: String): String {
    val identity = id?.let { "\"id\":$it," }.orEmpty()
    return """{$identity"loanId":$loanId,"transactionId":$transactionId,"amount":"$amount","createdAt":"2026-07-02T11:00:00"}"""
}
