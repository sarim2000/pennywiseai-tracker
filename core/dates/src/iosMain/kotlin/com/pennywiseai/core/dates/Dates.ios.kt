package com.pennywiseai.core.dates

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlinx.datetime.LocalDate as KotlinDate
import kotlinx.datetime.LocalDateTime as KotlinDateTime

actual class LocalDate internal constructor(internal val value: KotlinDate) {
    actual fun getYear(): Int = value.year

    actual fun getMonthValue(): Int = value.month.number

    actual fun getDayOfMonth(): Int = value.day

    actual fun lengthOfMonth(): Int = when (getMonthValue()) {
        2 -> if (getYear().let { it % 4 == 0 && (it % 100 != 0 || it % 400 == 0) }) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    actual fun plusDays(daysToAdd: Long): LocalDate = LocalDate(value.plus(daysToAdd, DateTimeUnit.DAY))

    actual fun plusMonths(monthsToAdd: Long): LocalDate = LocalDate(value.plus(monthsToAdd, DateTimeUnit.MONTH))

    actual fun withDayOfMonth(dayOfMonth: Int): LocalDate = localDateOf(getYear(), getMonthValue(), dayOfMonth)

    override fun equals(other: Any?): Boolean = other is LocalDate && value == other.value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = value.toString()
}

actual class LocalDateTime internal constructor(internal val value: KotlinDateTime) {
    actual fun getHour(): Int = value.hour

    actual fun getMinute(): Int = value.minute

    actual fun getSecond(): Int = value.second

    actual fun getNano(): Int = value.nanosecond

    actual fun toLocalDate(): LocalDate = LocalDate(value.date)

    override fun equals(other: Any?): Boolean = other is LocalDateTime && value == other.value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = value.toString()
}

actual operator fun LocalDate.compareTo(other: LocalDate): Int = value.compareTo(other.value)

actual operator fun LocalDateTime.compareTo(other: LocalDateTime): Int = value.compareTo(other.value)

actual fun localDateOf(year: Int, month: Int, day: Int): LocalDate = LocalDate(KotlinDate(year, month, day))

actual fun localDateTimeOf(date: LocalDate, hour: Int, minute: Int, second: Int, nano: Int): LocalDateTime =
    LocalDateTime(KotlinDateTime(date.value, LocalTime(hour, minute, second, nano)))

actual fun currentDate(): LocalDate = currentDateTime().toLocalDate()

actual fun currentDateTime(): LocalDateTime =
    LocalDateTime(Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()))

actual fun LocalDateTime.durationUntil(other: LocalDateTime): Duration =
    other.value.toInstant(TimeZone.UTC) - value.toInstant(TimeZone.UTC)
