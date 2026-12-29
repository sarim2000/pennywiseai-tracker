package com.pennywiseai.core.dates

import java.time.chrono.ChronoLocalDate
import java.time.chrono.ChronoLocalDateTime
import kotlin.time.Duration
import kotlin.time.toKotlinDuration

actual typealias LocalDate = java.time.LocalDate

actual typealias LocalDateTime = java.time.LocalDateTime

// The casts pick the JDK's own compareTo instead of calling these again.
actual operator fun LocalDate.compareTo(other: LocalDate): Int = compareTo(other as ChronoLocalDate)

actual operator fun LocalDateTime.compareTo(other: LocalDateTime): Int = compareTo(other as ChronoLocalDateTime<*>)

actual fun localDateOf(year: Int, month: Int, day: Int): LocalDate = java.time.LocalDate.of(year, month, day)

actual fun localDateTimeOf(date: LocalDate, hour: Int, minute: Int, second: Int, nano: Int): LocalDateTime =
    date.atTime(hour, minute, second, nano)

actual fun currentDate(): LocalDate = java.time.LocalDate.now()

actual fun currentDateTime(): LocalDateTime = java.time.LocalDateTime.now()

actual fun LocalDateTime.durationUntil(other: LocalDateTime): Duration =
    java.time.Duration.between(this, other).toKotlinDuration()
