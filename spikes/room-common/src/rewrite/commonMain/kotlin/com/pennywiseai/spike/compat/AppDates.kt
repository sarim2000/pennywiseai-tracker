package com.pennywiseai.spike.compat

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.YearMonth
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

// A first cut of the AppDates layer (plan D5): the java.time calls the database code makes,
// on kotlinx-datetime. Only what the copied sources need to compile.

fun LocalDateTime.Companion.now(): LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())

fun LocalDate.Companion.now(): LocalDate = LocalDateTime.now().date

fun LocalDateTime.Companion.of(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0, nano: Int = 0) =
    LocalDateTime(year, month, day, hour, minute, second, nano)

fun LocalDateTime.isBefore(other: LocalDateTime) = this < other

fun LocalDateTime.isAfter(other: LocalDateTime) = this > other

fun LocalDate.isBefore(other: LocalDate) = this < other

fun LocalDate.isAfter(other: LocalDate) = this > other

fun LocalDateTime.toLocalDate(): LocalDate = date

fun LocalDate.atStartOfDay(): LocalDateTime = LocalDateTime(this, LocalTime(0, 0))

fun LocalDate.atTime(hour: Int, minute: Int, second: Int = 0): LocalDateTime = LocalDateTime(this, LocalTime(hour, minute, second))

fun LocalDate.atTime(time: LocalTime): LocalDateTime = LocalDateTime(this, time)

/** `java.time.LocalTime.MAX`. */
val LocalTimeMax = LocalTime(23, 59, 59, 999_999_999)

fun LocalDate.plusDays(days: Long): LocalDate = plus(days, DateTimeUnit.DAY)

fun LocalDate.minusDays(days: Long): LocalDate = minus(days, DateTimeUnit.DAY)

fun LocalDate.plusWeeks(weeks: Long): LocalDate = plus(weeks, DateTimeUnit.WEEK)

fun LocalDate.plusMonths(months: Long): LocalDate = plus(months, DateTimeUnit.MONTH)

fun LocalDate.lengthOfMonth(): Int = YearMonth(year, month).let { it.lastDay.day }

fun LocalDateTime.plusDays(days: Long): LocalDateTime = LocalDateTime(date.plusDays(days), time)

fun LocalDateTime.minusDays(days: Long): LocalDateTime = LocalDateTime(date.minusDays(days), time)

fun LocalDateTime.plusNanos(nanos: Long): LocalDateTime =
    (toInstant(TimeZone.UTC) + nanos.nanoseconds).toLocalDateTime(TimeZone.UTC)

val DayOfWeek.value: Int get() = isoDayNumber

fun YearMonth.Companion.from(date: LocalDate): YearMonth = YearMonth(date.year, date.month)

fun YearMonth.plusMonths(months: Long): YearMonth = plus(months, DateTimeUnit.MONTH)

fun YearMonth.atDay(day: Int): LocalDate = LocalDate(year, month, day)

fun YearMonth.lengthOfMonth(): Int = lastDay.day

fun Duration.Companion.between(start: LocalDateTime, end: LocalDateTime): Duration =
    end.toInstant(TimeZone.UTC) - start.toInstant(TimeZone.UTC)

fun Duration.Companion.ofSeconds(seconds: Long): Duration = seconds.seconds

fun Duration.Companion.ofMinutes(minutes: Long): Duration = minutes.minutes

fun Duration.Companion.ofDays(days: Long): Duration = days.days

fun Duration.abs(): Duration = absoluteValue

object UUID {
    fun randomUUID(): Uuid = Uuid.random()
}

fun currentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()
