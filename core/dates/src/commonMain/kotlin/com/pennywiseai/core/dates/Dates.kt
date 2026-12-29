package com.pennywiseai.core.dates

import kotlin.time.Duration

/**
 * A calendar date. On Android it *is* `java.time.LocalDate` (a typealias), so app code that
 * uses java.time needs no change; on iOS it wraps kotlinx-datetime's. Only what common code
 * uses is declared: add members as code moves in, exactly as the JDK declares them.
 *
 * `java.time.LocalDate` is a `Comparable<ChronoLocalDate>`, which an expect class can't say,
 * so common code compares with the [compareTo] operator below, not `isBefore`/`isAfter`.
 */
expect class LocalDate {
    fun getYear(): Int

    fun getMonthValue(): Int

    fun getDayOfMonth(): Int

    fun lengthOfMonth(): Int

    fun plusDays(daysToAdd: Long): LocalDate

    /** The day is clamped to the new month's last one: 31 January + 1 month is 28 or 29 February. */
    fun plusMonths(monthsToAdd: Long): LocalDate

    /** Throws if the month has no such day. */
    fun withDayOfMonth(dayOfMonth: Int): LocalDate
}

/** A date and time of day with no zone: `java.time.LocalDateTime` on Android, as [LocalDate]. */
expect class LocalDateTime {
    fun getHour(): Int

    fun getMinute(): Int

    fun getSecond(): Int

    fun getNano(): Int

    fun toLocalDate(): LocalDate
}

expect operator fun LocalDate.compareTo(other: LocalDate): Int

expect operator fun LocalDateTime.compareTo(other: LocalDateTime): Int

/** `LocalDate.of`; throws for a date that doesn't exist. */
expect fun localDateOf(year: Int, month: Int, day: Int): LocalDate

/** `LocalDateTime.of`; throws for a field out of range. */
expect fun localDateTimeOf(date: LocalDate, hour: Int, minute: Int, second: Int = 0, nano: Int = 0): LocalDateTime

/** `LocalDate.now()`, in the device's time zone. */
expect fun currentDate(): LocalDate

/** `LocalDateTime.now()`, in the device's time zone. */
expect fun currentDateTime(): LocalDateTime

/** The time from this to [other], negative if [other] is earlier: `java.time.Duration.between`. No zone, so no clock change counts. */
expect fun LocalDateTime.durationUntil(other: LocalDateTime): Duration
