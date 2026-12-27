package com.pennywiseai.core.decimal.storedformats

import com.pennywiseai.core.dates.LocalDate
import com.pennywiseai.core.dates.LocalDateTime
import com.pennywiseai.core.dates.StoredDates
import com.pennywiseai.core.decimal.Decimal

/**
 * Spike S2: the amount and date converters of app/.../data/database/converter/Converters.kt,
 * with `java.math.BigDecimal` → [Decimal] and the `java.time` formatters → [StoredDates]. The Room annotations, the enum converters (`name` / `valueOf`, already
 * common Kotlin) and the log line are left out. StoredFormatsGoldenTest checks these produce
 * the app's bytes on every target.
 */
class Converters {
    fun fromBigDecimal(value: Decimal?): String? {
        return value?.toString()
    }

    fun toBigDecimal(value: String?): Decimal? {
        return value?.let { Decimal(it) }
    }

    fun fromLocalDateTime(value: LocalDateTime?): String? {
        return value?.let(StoredDates::write)
    }

    fun toLocalDateTime(value: String?): LocalDateTime? {
        return value?.let(StoredDates::readDateTime)
    }

    fun fromLocalDate(value: LocalDate?): String? {
        return value?.let(StoredDates::write)
    }

    fun toLocalDate(value: String?): LocalDate? {
        return value?.let(StoredDates::readDateOrNull)
    }
}
