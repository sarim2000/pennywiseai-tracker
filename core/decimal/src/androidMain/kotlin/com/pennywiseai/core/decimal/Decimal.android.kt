package com.pennywiseai.core.decimal

actual typealias Decimal = java.math.BigDecimal

actual typealias RoundingMode = java.math.RoundingMode

actual fun decimalOf(value: Long): Decimal = java.math.BigDecimal.valueOf(value)

actual fun decimalOf(unscaledValue: Long, scale: Int): Decimal = java.math.BigDecimal.valueOf(unscaledValue, scale)

actual fun Decimal.unscaledValueString(): String = unscaledValue().toString()

actual fun String.toDecimalOrNull(): Decimal? = toBigDecimalOrNull()

actual fun Double.toDecimal(): Decimal = toBigDecimal()
