package com.pennywiseai.shared.data.backup

import com.pennywiseai.shared.data.local.entity.SharedExchangeRateEntity
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** User-entered conversion rate, in millionths of a destination unit per source unit. */
data class SharedBackupManualExchangeRate(
    val fromCurrency: String = "",
    val toCurrency: String = "",
    val rateMicros: Long = 0,
    val updatedAtEpochMillis: Long = 0,
    val expiresAtEpochMillis: Long = Long.MAX_VALUE
) {
    fun isValid(): Boolean =
        fromCurrency != toCurrency && fromCurrency.matches(currencyCode) && toCurrency.matches(currencyCode) &&
            rateMicros in 1L..MAX_BACKUP_RATE_MICROS && updatedAtEpochMillis in 1L..expiresAtEpochMillis

    internal fun toEntity() = SharedExchangeRateEntity(
        fromCurrency = fromCurrency,
        toCurrency = toCurrency,
        rateMicros = rateMicros,
        provider = "manual",
        updatedAtEpochMillis = updatedAtEpochMillis,
        expiresAtEpochMillis = expiresAtEpochMillis,
        isCustomRate = true
    )

    internal val pair: Pair<String, String> get() = fromCurrency to toCurrency
}

internal fun SharedExchangeRateEntity.toManualBackup() =
    SharedBackupManualExchangeRate(fromCurrency, toCurrency, rateMicros, updatedAtEpochMillis, expiresAtEpochMillis)

internal fun List<SharedBackupManualExchangeRate>.validManualRates(): Boolean =
    all { it.isValid() } && map { it.pair }.toSet().size == size

internal fun SharedBackupManualExchangeRate.androidBackupRow(zone: TimeZone): JsonObject? {
    if (!isValid()) return null
    // Android requires a civil expiry as well as a Unix value for a custom rate.
    val expiry = expiresAtEpochMillis.takeUnless { it == Long.MAX_VALUE } ?: androidNoExpiry(zone)
    if (updatedAtEpochMillis > expiry || expiry > androidNoExpiry(zone)) return null
    return buildJsonObject {
        put("fromCurrency", fromCurrency)
        put("toCurrency", toCurrency)
        put("rate", "${rateMicros / MICROS}.${(rateMicros % MICROS).toString().padStart(6, '0')}")
        put("provider", "Custom")
        put("updatedAt", androidLocalMoment(updatedAtEpochMillis, zone))
        put("updatedAtUnix", updatedAtEpochMillis / 1_000L)
        put("expiresAt", androidLocalMoment(expiry, zone))
        put("expiresAtUnix", expiry / 1_000L)
        put("isCustomRate", true)
        if (expiresAtEpochMillis == Long.MAX_VALUE) put("iosManualRateNoExpiry", true)
    }
}

internal fun JsonObject.readAndroidManualExchangeRate(zone: TimeZone, isPortableIPhone: Boolean): SharedBackupManualExchangeRate? {
    if (this["isCustomRate"] != JsonPrimitive(true)) return null
    val price = (this["rate"] as? JsonPrimitive)?.content?.let(::exactRateMicros) ?: return null
    val updated = timestamp("updatedAt", "updatedAtUnix", zone) ?: return null
    val expiry = timestamp("expiresAt", "expiresAtUnix", zone) ?: return null
    val noExpiry = isPortableIPhone && this["iosManualRateNoExpiry"] == JsonPrimitive(true) &&
        text("expiresAt") == "9999-12-31T00:00:00" && expiry == androidNoExpiry(zone)
    return SharedBackupManualExchangeRate(
        text("fromCurrency") ?: return null, text("toCurrency") ?: return null, price, updated,
        if (noExpiry) Long.MAX_VALUE else expiry
    ).takeIf { it.isValid() }
}

private const val MICROS = 1_000_000L
private const val MAX_BACKUP_RATE_MICROS = 900_000_000_000L
private val currencyCode = Regex("[A-Z]{3}")
private val plainRate = Regex("[0-9]+(?:\\.[0-9]+)?")

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun exactRateMicros(value: String): Long? {
    if (!plainRate.matches(value)) return null
    val fraction = value.substringAfter('.', "")
    if (fraction.drop(6).any { it != '0' }) return null
    val digits = value.substringBefore('.') + fraction.take(6).padEnd(6, '0')
    return digits.trimStart('0').toLongOrNull()?.takeIf { it in 1L..MAX_BACKUP_RATE_MICROS }
}

private fun JsonObject.timestamp(localKey: String, unixKey: String, zone: TimeZone): Long? {
    val local = text(localKey)?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() } ?: return null
    // Unix seconds disambiguate local times on a DST overlap; the civil subsecond
    // fraction is independent of the chosen time zone.
    val raw = this[unixKey]
    if (raw == null || raw == JsonNull || raw == JsonPrimitive(0)) {
        return runCatching { local.toInstant(zone).toEpochMilliseconds() }.getOrNull()
    }
    val seconds = (raw as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        ?.takeIf { it in 1L..Long.MAX_VALUE / 1_000L - 1L } ?: return null
    return seconds * 1_000L + local.nanosecond / 1_000_000L
}

private fun androidNoExpiry(zone: TimeZone): Long = LocalDate(9999, 12, 31).atStartOfDayIn(zone).toEpochMilliseconds()
