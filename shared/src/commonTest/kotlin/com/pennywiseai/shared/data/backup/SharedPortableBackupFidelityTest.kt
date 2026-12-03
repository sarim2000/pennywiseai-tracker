package com.pennywiseai.shared.data.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SharedPortableBackupFidelityTest {
    @Test
    fun exportsExclusionsOnlyForVerifiedTripAndExportedTransactionIdentities() {
        val trip = SharedBackupTrip(
            uid = "fixture-trip", name = "Fixture Trip", note = null,
            startEpochMillis = time, endEpochMillis = time + 86_400_000, createdAtEpochMillis = time,
            exclusions = listOf(
                SharedBackupTripExclusion(transactionHash = "fixture-retained"),
                SharedBackupTripExclusion(sourceTransactionIndex = 1),
                SharedBackupTripExclusion(transactionHash = "fixture-retained"),
                SharedBackupTripExclusion(transactionHash = "fixture-absent"),
                SharedBackupTripExclusion(sourceTransactionIndex = 2),
                SharedBackupTripExclusion(transactionHash = "fixture-already-in-trip")
            )
        )
        val group = trip.copy(
            uid = "fixture-group", name = "Fixture Group", startEpochMillis = null, endEpochMillis = null,
            exclusions = listOf(SharedBackupTripExclusion(transactionHash = "fixture-retained"))
        )
        val payload = emptySnapshot().copy(
            trips = listOf(trip, group),
            transactions = listOf(
                transaction("fixture-retained"),
                transaction(null),
                transaction("fixture-invalid").copy(category = ""),
                transaction("fixture-already-in-trip").copy(tripUid = trip.uid)
            )
        )
        val sourceIDs = listOf(7L, 8L, 9L, 10L)
        val result = SharedAndroidBackupWriter.encode(SharedBackupExport(payload, sourceIDs), source, "UTC", time)
        assertEquals(2, result.planningSections["trip_exclusions"])
        assertEquals(5, result.omittedSections["unrepresentable trip exclusions"])
        val hashes = listOf("fixture-retained", "ios:$source:8")
        val archive = assertNotNull(result.json)
        val data = Json.parseToJsonElement(archive).jsonObject.getValue("database").jsonObject
        val exclusions = data.getValue("trip_exclusions").jsonArray.map { it.jsonObject }
        assertEquals(listOf("1", "1"), exclusions.map { it.getValue("groupId").jsonPrimitive.content })
        assertEquals(hashes, exclusions.map { it.getValue("transactionHash").jsonPrimitive.content })
        val imported = SharedAndroidBackupReader.parse(archive, "UTC")
        assertEquals(hashes, imported.snapshot?.trips?.first()?.exclusions?.map { it.transactionHash })
        assertEquals(archive, SharedAndroidBackupWriter.encode(SharedBackupExport(payload, sourceIDs), source, "UTC", time).json)
    }

    @Test
    fun sharedTripsKeepOnlyExclusionsForTheSelectedProfile() {
        val root = Json.parseToJsonElement(ANDROID_MULTI_PROFILE_BACKUP).jsonObject
        val old = root.getValue("database").jsonObject
        val trip = Json.parseToJsonElement(
            """{"id":934,"name":"Fixture Shared Trip","tripStart":"2026-07-01T00:00:00","tripEnd":"2026-07-08T23:59:59"}"""
        )
        val rows = listOf("work-purchase", "personal-purchase").map { hash ->
            buildJsonObject { put("groupId", 934); put("transactionHash", hash) }
        }
        val database = JsonObject(
            old + ("transaction_groups" to JsonArray(old.getValue("transaction_groups").jsonArray + trip)) +
                ("trip_exclusions" to JsonArray(old.getValue("trip_exclusions").jsonArray + rows))
        )
        val archive = JsonObject(root + ("database" to database)).toString()
        val source = assertNotNull(SharedAndroidBackupReader.inspect(archive).source)

        val included = source.preview(42, includeShared = true, timeZoneId = "UTC")
        val importedTrip = assertNotNull(included.snapshot?.trips?.single { it.name == "Fixture Shared Trip" })
        assertEquals(listOf(SharedBackupTripExclusion(transactionHash = "work-purchase")), importedTrip.exclusions)
        val excluded = source.preview(42, includeShared = false, timeZoneId = "UTC")
        assertNull(excluded.snapshot?.trips?.firstOrNull { it.name == "Fixture Shared Trip" })
    }

    @Test
    fun writesRealAndroidManualRateFieldsAndRecoversExactPrecisionAndExpiry() {
        val rates = listOf(
            SharedBackupManualExchangeRate("USD", "JOD", 709_125, time + 125),
            SharedBackupManualExchangeRate("EUR", "JOD", 766_321, time + 625, time + 86_400_999)
        )
        val payload = emptySnapshot().copy(extras = SharedBackupExtras(manualExchangeRates = rates))
        val result = SharedAndroidBackupWriter.encode(SharedBackupExport(payload, emptyList()), source, "Asia/Amman", time)
        val archive = assertNotNull(result.json)
        val data = Json.parseToJsonElement(archive).jsonObject.getValue("database").jsonObject
        val rows = data.getValue("exchange_rates").jsonArray.map { it.jsonObject }
        assertEquals(listOf("0.709125", "0.766321"), rows.map { it.getValue("rate").jsonPrimitive.content })
        assertEquals(listOf("Custom", "Custom"), rows.map { it.getValue("provider").jsonPrimitive.content })
        assertEquals(listOf("true", "true"), rows.map { it.getValue("isCustomRate").jsonPrimitive.content })
        assertEquals(2, result.planningSections["exchange_rates"])
        val preview = SharedAndroidBackupReader.parse(archive, "Asia/Amman")
        assertEquals(rates, preview.snapshot?.extras?.manualExchangeRates)
        assertEquals(0, preview.skippedRows)
    }

    @Test
    fun onlyManualExactAndroidRatesAreAcceptedAndTheSharedToggleApplies() {
        val rows = listOf(
            rateRow("USD", "JOD", "0.70912500", custom = true),
            rateRow("EUR", "JOD", "0.7663219", custom = true),
            rateRow("GBP", "JOD", "0.890234", custom = false),
            rateRow("SGD", "JOD", "0.499999", custom = true),
            rateRow("SGD", "JOD", "0.499998", custom = true)
        )
        val archive = buildJsonObject {
            put("_format", "PennyWise Backup v1.3")
            put("database", buildJsonObject { put("exchange_rates", JsonArray(rows)) })
        }.toString()
        val preview = SharedAndroidBackupReader.parse(archive, "UTC")
        assertEquals(4, preview.unsupportedSections["unsupported_or_market_exchange_rates"])
        val rate = assertNotNull(preview.snapshot?.extras?.manualExchangeRates).single()
        assertEquals("USD", rate.fromCurrency)
        assertEquals("JOD", rate.toCurrency)
        assertEquals(709_125L, rate.rateMicros)
        assertEquals(time + 125, rate.updatedAtEpochMillis)
        val excluded = assertNotNull(SharedAndroidBackupReader.inspect(archive).source)
            .preview(1, includeShared = false, timeZoneId = "UTC")
        assertEquals(5, excluded.excludedSections["exchange_rates"])
        assertNull(excluded.snapshot?.extras?.manualExchangeRates)
    }

    private fun rateRow(from: String, to: String, amount: String, custom: Boolean): JsonObject = buildJsonObject {
        put("fromCurrency", from)
        put("toCurrency", to)
        put("rate", amount)
        put("provider", if (custom) "Custom" else "Market")
        put("isCustomRate", custom)
        put("updatedAt", "2026-06-15T00:00:00.125")
        put("expiresAt", "2027-06-15T00:00:00")
        put("updatedAtUnix", time / 1000)
    }

    private fun emptySnapshot() = SharedBackupSnapshot(
        categories = emptyList(), accounts = emptyList(), budgets = emptyList(), transactions = emptyList()
    )

    private fun transaction(hash: String?) = SharedBackupTransaction(
        merchantName = "Fixture Market", category = "Fixture Food", amountMinor = 1_005, currency = "JOD",
        transactionType = "EXPENSE", occurredAtEpochMillis = time, note = null, bankName = null,
        accountLast4 = null, transactionHash = hash, reference = null, balanceAfterMinor = null
    )

    private companion object {
        const val source = "ad27a740-267f-4d80-b440-8481e354037d"
        const val time = 1_781_481_600_000L
    }
}
