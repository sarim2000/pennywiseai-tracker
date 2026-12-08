import Shared
import XCTest
@testable import iosApp

/// Typed amounts into stored minor units. Every number is made up.
final class MoneyEntryTests: XCTestCase {
    func testCalculatorPreservesPrecedenceExactFractionsAndCurrencyPrecision() throws {
        XCTAssertEqual(try AmountCalculation.evaluate("12.5+30×2", currency: "USD", locale: Locale(identifier: "en_US")).get(), 7_250)
        XCTAssertEqual(try AmountCalculation.evaluate("(1÷3)×0.015", currency: "USD", locale: Locale(identifier: "en_US")).get(), 1)
        XCTAssertEqual(try AmountCalculation.evaluate("1,235 + 2,015", currency: "JOD", locale: Locale(identifier: "de_DE")).get(), 3_250)
        XCTAssertEqual(try AmountCalculation.evaluate("٢٫٥×٢", currency: "JOD", locale: Locale(identifier: "ar_JO")).get(), 5_000)
        XCTAssertEqual(try AmountCalculation.evaluate("3/2", currency: "JPY").get(), 200)
    }

    func testCalculatorRefusesUnfinishedZeroAndUnrepresentableAmounts() {
        XCTAssertEqual(AmountCalculation.evaluate("1÷0", currency: "USD"), .failure(.divisionByZero))
        XCTAssertEqual(AmountCalculation.evaluate("(12+", currency: "USD"), .failure(.unfinished))
        XCTAssertEqual(AmountCalculation.evaluate("1−2", currency: "USD"), .failure(.nonPositive))
        XCTAssertEqual(AmountCalculation.evaluate("10000000000000000", currency: "USD"), .failure(.outOfRange))
    }
    func testManualRatesRejectTruncatedOrAmbiguousInput() {
        XCTAssertEqual(ExchangeRateFeed.manualMicros("1,2463", locale: Locale(identifier: "de_DE")), 1_246_300)
        XCTAssertEqual(ExchangeRateFeed.manualMicros("١٫٢٤٦٣", locale: Locale(identifier: "ar_JO")), 1_246_300)
        XCTAssertNil(ExchangeRateFeed.manualMicros("2.5oops", locale: Locale(identifier: "en_US")))
        XCTAssertNil(ExchangeRateFeed.manualMicros("0", locale: Locale(identifier: "en_US")))
        XCTAssertNil(ExchangeRateFeed.manualMicros("0.0000001", locale: Locale(identifier: "en_US")))
    }

    func testTypedAmountsRoundIntoTheCurrencysMinorUnits() {
        // 1.001 × 1000 is 1000.9999… in a Double: truncating stored 1.000.
        XCTAssertEqual(AmountFormatter.minorUnits(1.001, currency: "JOD"), 1001)
        XCTAssertEqual(AmountFormatter.minorUnits(1.235, currency: "KWD"), 1235)
        XCTAssertEqual(AmountFormatter.minorUnits(12.34, currency: "USD"), 1234)
        XCTAssertEqual(AmountFormatter.minorUnits(-4.5, currency: "INR"), -450)
        // JPY keeps no decimals: a Shortcut's 1.5 is ¥2, which the edit field can load and save.
        XCTAssertEqual(AmountFormatter.minorUnits(1.5, currency: "JPY"), 200)
        XCTAssertEqual(AmountFormatter.editText(minorUnits: 200, currency: "JPY", locale: Locale(identifier: "en_US")), "2")
    }

    func testReopeningAThreeDecimalAmountKeepsIt() {
        let shown = AmountFormatter.plain(minorUnits: 1001, currency: "JOD")
        XCTAssertEqual(shown, "1.001")
        XCTAssertEqual(AmountFormatter.minorUnits(Double(shown)!, currency: "JOD"), 1001)
    }

    func testOutOfRangeAmountsAreRejectedNotTrapped() {
        XCTAssertNil(AmountFormatter.minorUnits(.infinity, currency: "USD"))
        XCTAssertNil(AmountFormatter.minorUnits(.nan, currency: "USD"))
        XCTAssertNil(AmountFormatter.minorUnits(1e17, currency: "JOD"))
        XCTAssertEqual(AmountFormatter.minorUnits(wholeUnits: "250", currency: "JOD"), 250_000)
        XCTAssertNil(AmountFormatter.minorUnits(wholeUnits: "9223372036854775807", currency: "JOD"))
        XCTAssertNil(AmountFormatter.minorUnits(wholeUnits: "abc", currency: "USD"))
        XCTAssertEqual(AmountFormatter.minorUnits(wholeUnits: "", currency: "USD"), 0) // empty is no limit, not an error
    }

    func testARejectedFieldIsNilNeverZero() {
        // An existing JOD balance of 1,000,000,000,000.000 is 10^15 minor units: past the entry range,
        // so the account screen must block Save, not store a balance of 0.
        let shown = AmountFormatter.plain(minorUnits: 1_000_000_000_000_000, currency: "JOD")
        XCTAssertNil(typed(shown, "JOD", us))
        XCTAssertNil(typed("12,5x", "USD", us))
        XCTAssertEqual(typed("", "USD", us), 0)
        XCTAssertEqual(typed(" 1.001 ", "JOD", us), 1001)
    }

    func testAFieldWithMoreDecimalsThanItsCurrencyIsRejected() {
        // 1.235 typed as JOD, then the picker switched to USD: no silent 1.24.
        XCTAssertNil(typed("1.235", "USD", us))
        XCTAssertEqual(typed("1.235", "JOD", us), 1235)
        XCTAssertEqual(typed("1.2350", "JOD", us), 1235)
        XCTAssertEqual(typed("0.1", "USD", us), 10)
    }

    private let us = Locale(identifier: "en_US")
    private let german = Locale(identifier: "de_DE")
    private let french = Locale(identifier: "fr_FR")

    private func typed(_ text: String, _ currency: String, _ locale: Locale) -> Int64? {
        AmountFormatter.minorUnits(field: text, currency: currency, locale: locale)
    }

    func testEitherDecimalMarkWorksWhenItCanOnlyBeADecimal() {
        XCTAssertEqual(typed("12,75", "USD", us), 1275)
        XCTAssertEqual(typed("12,75", "USD", german), 1275)
        XCTAssertEqual(typed("12.75", "USD", german), 1275)
        XCTAssertEqual(typed("0,500", "JOD", us), 500)
        XCTAssertEqual(typed(".5", "USD", us), 50)
        XCTAssertEqual(typed("12.", "USD", us), 1200)
    }

    func testGroupingIsReadAsGroupingNeverAsADecimal() {
        XCTAssertEqual(typed("1,234.50", "USD", us), 123_450)
        XCTAssertEqual(typed("1,234.50", "USD", german), 123_450)
        XCTAssertEqual(typed("1.234,50", "USD", german), 123_450)
        XCTAssertEqual(typed("1.234,50", "USD", us), 123_450)
        XCTAssertEqual(typed("1\u{202F}234,50", "EUR", french), 123_450)
        XCTAssertEqual(typed("1,234,567", "USD", us), 123_456_700)
        XCTAssertEqual(typed("1,234", "USD", us), 123_400) // grouping in English
        XCTAssertEqual(typed("1,234", "JOD", german), 1234) // the decimal mark in German
        XCTAssertEqual(typed("1.234", "JOD", us), 1234)
        XCTAssertEqual(typed("1.234", "EUR", german), 123_400) // grouping in German
        // A period is never grouping where the locale groups with something else: a pasted
        // "10.005" JOD stays 10.005, not 10,005.
        XCTAssertEqual(typed("10.005", "JOD", french), 10_005)
        XCTAssertEqual(typed("1.235", "JOD", Locale(identifier: "ar_JO")), 1235)
        XCTAssertNil(typed("1,234", "USD", Locale(identifier: "ar_JO")))
        // Grouping that isn't in threes, or mixes marks, isn't a number.
        XCTAssertNil(typed("1,2.5", "USD", us))
        XCTAssertEqual(typed("12,34,567.00", "INR", us), 123_456_700) // Indian grouping
        XCTAssertNil(typed("1,23,4567", "INR", us))
        XCTAssertNil(typed("1.234,567.89", "USD", us))
        XCTAssertNil(typed("1,,234", "USD", us))
        XCTAssertNil(typed(".", "USD", us))
        XCTAssertNil(typed("1e3", "USD", us))
        XCTAssertNil(typed("0x10", "USD", us))
    }

    func testOtherDigitsAndMarksFromTheKeyboard() {
        let arabic = Locale(identifier: "ar_JO")
        XCTAssertEqual(typed("\u{0661}\u{0662}\u{066B}\u{0665}", "JOD", arabic), 12_500)
        XCTAssertEqual(typed("-4.5", "USD", us), -450)
        XCTAssertEqual(typed("\u{2212}4.5", "USD", us), -450)
    }

    func testThreeDecimalAndZeroDecimalCurrenciesKeepTheirPrecision() {
        XCTAssertEqual(typed("10.005", "JOD", us), 10_005)
        XCTAssertEqual(typed("10,005", "JOD", german), 10_005)
        XCTAssertEqual(typed("1500", "JPY", us), 150_000) // stored × 100 like every 2-digit code
        XCTAssertEqual(typed("1500.00", "JPY", us), 150_000)
        XCTAssertEqual(AmountFormatter.entry("1500.5", currency: "JPY", locale: us), .tooPrecise(digits: 0))
        XCTAssertEqual(AmountFormatter.entry("10.005", currency: "USD", locale: us), .tooPrecise(digits: 2))
        XCTAssertNotNil(AmountFormatter.entryProblem(field: "10.005", currency: "USD", locale: us))
        XCTAssertNil(AmountFormatter.entryProblem(field: "10.005", currency: "JOD", locale: us))
        XCTAssertEqual(AmountFormatter.format(minorUnits: 150_000, currency: "JPY"), "¥1,500")
    }

    func testAnUnchangedLegacyAmountCanBePreservedWithoutAllowingNewFractions() {
        let stored = AmountFormatter.ExistingEntry(minorUnits: 150_050, currency: "JPY", locale: german)

        XCTAssertEqual(stored.text, "1500,50")
        XCTAssertNil(typed(stored.text, "JPY", german))
        XCTAssertEqual(stored.unchangedMinorUnits(field: stored.text, currency: "JPY"), 150_050)
        XCTAssertNil(stored.unchangedMinorUnits(field: "1500,60", currency: "JPY"))
        XCTAssertNil(stored.unchangedMinorUnits(field: stored.text, currency: "KRW"))
    }

    func testLargeEntriesAreCheckedNotTrapped() {
        XCTAssertEqual(typed("999999999999.999", "JOD", us), 999_999_999_999_999)
        XCTAssertNil(typed("1000000000000.000", "JOD", us))
        XCTAssertNil(typed("99999999999999999999999", "USD", us))
        XCTAssertEqual(typed("0000012.50", "USD", us), 1250)
    }

    func testAnEditFieldReadsBackAsTheSameAmountInItsLocale() {
        for locale in [us, german, french, Locale(identifier: "ar_JO")] {
            for (minor, currency) in [(Int64(10_005), "JOD"), (1250, "USD"), (150_000, "JPY"), (123_456_789, "EUR")] {
                let shown = AmountFormatter.editText(minorUnits: minor, currency: currency, locale: locale)
                XCTAssertEqual(typed(shown, currency, locale), minor, "\(shown) in \(locale.identifier)")
            }
        }
        XCTAssertEqual(AmountFormatter.editText(minorUnits: 10_005, currency: "JOD", locale: german), "10,005")
        XCTAssertEqual(AmountFormatter.editText(minorUnits: 150_000, currency: "JPY", locale: us), "1500")
    }

    func testV1BackupAmountsMoveToTodaysMinorUnits() {
        // v1: JOD 1.24 stored as 124; today JOD is × 1000.
        XCTAssertEqual(BackupPayload.minorUnits(124, currency: "JOD", version: 1), 1240)
        XCTAssertEqual(BackupPayload.minorUnits(-500, currency: "kwd", version: 1), -5000)
        XCTAssertEqual(BackupPayload.minorUnits(45_000, currency: "INR", version: 1), 45_000)
        // v2 is already in today's units.
        XCTAssertEqual(BackupPayload.minorUnits(1235, currency: "JOD", version: 2), 1235)
    }

    func testAV1AmountThatWouldOverflowIsRefused() {
        XCTAssertNil(BackupPayload.minorUnits(Int64.max / 10 + 1, currency: "JOD", version: 1))
        XCTAssertNil(BackupPayload.minorUnits(Int64.min, currency: "BHD", version: 1))
        XCTAssertEqual(BackupPayload.minorUnits(Int64.max, currency: "USD", version: 1), Int64.max)
    }
}
