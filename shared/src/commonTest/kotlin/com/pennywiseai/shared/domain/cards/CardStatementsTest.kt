package com.pennywiseai.shared.domain.cards

import com.pennywiseai.shared.data.backup.SharedAndroidBackupReader
import com.pennywiseai.shared.data.backup.SharedAndroidBackupWriter
import com.pennywiseai.shared.data.backup.SharedBackupAccount
import com.pennywiseai.shared.data.backup.SharedBackupExport
import com.pennywiseai.shared.data.backup.SharedBackupExtras
import com.pennywiseai.shared.data.backup.SharedBackupSnapshot
import com.pennywiseai.shared.data.local.entity.SharedCardEntity
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class CardStatementsTest {
    @Test
    fun statementAndDueDaysClampAtActualMonthBoundaries() {
        assertEquals(day("2024-02-29"), CardStatements.dueAfter(day("2024-01-31"), 31))
        assertEquals(day("2025-02-28"), CardStatements.dueAfter(day("2025-01-31"), 31))
        assertEquals(day("2025-07-21"), CardStatements.dueAfter(day("2025-07-01"), 21))
        assertEquals(day("2025-01-31"), CardStatements.latestStatement(day("2025-02-12"), 31))
        assertEquals(day("2025-02-28"), CardStatements.nextStatement(day("2025-02-12"), 31))
        assertNull(CardStatements.dueAfter(day("2025-01-31"), 32))
    }

    @Test
    fun statementNeedsBothDateAndAmountAndPositiveLimit() {
        assertNull(CardStatementSettings(statementDateEpochMillis = day("2025-02-28"), statementAmountMinor = 0).problem())
        assertNotNull(CardStatementSettings(statementDateEpochMillis = day("2025-02-28")).problem())
        assertNotNull(CardStatementSettings(creditLimitMinor = 0).problem())
    }

    @Test
    fun cardMetadataRoundTripsThroughAndroidAccountSnapshots() {
        val settings = CardStatementSettings(350_000, 31, 8, day("2025-02-28"), 25_125)
        val card = SharedCardEntity(
            cardLast4 = "0001", bankName = "Test Bank", currency = "JOD",
            createdAtEpochMillis = 1_780_272_000_000, updatedAtEpochMillis = 1_780_272_000_000
        ).withStatementSettings(settings)
        val account = SharedBackupAccount("Test Bank", "0001", 20_000, "JOD", "CREDIT", true, 1_780_272_000_000)
        val snapshot = SharedBackupSnapshot(
            categories = emptyList(), accounts = listOf(account), budgets = emptyList(), transactions = emptyList(),
            extras = SharedBackupExtras(cards = listOf(card))
        )
        val export = SharedAndroidBackupWriter.encode(
            SharedBackupExport(snapshot, emptyList()), "a53d97f7-abbf-411d-a90a-ffcdd505f082", "UTC", 1_780_272_000_000
        )
        val restored = assertNotNull(SharedAndroidBackupReader.parse(assertNotNull(export.json), "UTC").snapshot)
        assertEquals(settings, restored.extras?.cards?.single()?.statementSettings)
        assertEquals(account.balanceMinor, restored.accounts.single().balanceMinor)
    }

    private fun day(value: String): Long = LocalDate.parse(value).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
}
