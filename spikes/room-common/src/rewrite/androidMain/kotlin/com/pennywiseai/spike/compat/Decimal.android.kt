package com.pennywiseai.spike.compat

actual typealias Decimal = java.math.BigDecimal

actual val DecimalZero: Decimal = java.math.BigDecimal.ZERO
