package com.pennywiseai.core.decimal.storedformats

import com.pennywiseai.core.decimal.assertGolden
import kotlin.test.Test

/**
 * The common Converters and backup serializers write the app's exact bytes and read every
 * form the app reads, to the same value or the same failure (stored-formats.tsv, written from
 * the app's JVM code by StoredFormatsGoldenGenerator).
 */
class StoredFormatsGoldenTest {
    @Test
    fun matchesTheAppOnTheJvm() = assertGolden("stored-formats.tsv", minRows = 5_000, evaluate = StoredFormatsOps::evaluate)
}
