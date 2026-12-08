import Foundation
import Shared

enum AmountFormatter {
    /// Plain text for an edit field: "12.50", "1.235" for JOD — every stored digit, no symbol.
    static func plain(minorUnits: Int64, currency: String) -> String {
        MinorUnits.shared.toPlain(amountMinor: minorUnits, currency: currency)
    }

    /// A typed amount in `currency`'s minor units (× 1000 for 3-decimal currencies, else × 100),
    /// rounded — 1.001 JOD is 1001, never a truncated 1000 — or nil when it isn't a finite amount
    /// under 10^15 minor units, so `Int64()` can't trap on it. A zero-decimal currency rounds to a
    /// whole unit (1.5 JPY is 200), so the amount reopens in an edit field that takes no decimals.
    static func minorUnits(_ value: Double, currency: String) -> Int64? {
        let factor = Double(MinorUnits.shared.factor(currency: currency))
        let scaled = CurrencyFormatter.zeroDecimalCurrencies.contains(currency.uppercased())
            ? value.rounded() * factor
            : (value * factor).rounded()
        guard scaled.isFinite, abs(scaled) < 1e15 else { return nil }
        return Int64(scaled)
    }

    /// An amount field: 0 when left empty, nil when the text isn't a usable amount (the screen
    /// then blocks Save and says so — a rejected entry is never saved as 0).
    static func minorUnits(field text: String, currency: String, locale: Locale = .current) -> Int64? {
        if case let .amount(minor) = entry(text, currency: currency, locale: locale) { return minor }
        return nil
    }

    /// A calculator operand before currency rounding, using the amount field's decimal separators.
    static func decimalOperand(_ text: String, locale: Locale) -> Decimal? {
        guard let parts = decimalParts(text.trimmingCharacters(in: .whitespacesAndNewlines), locale: locale),
              parts.whole.count + parts.fraction.count <= 38 else { return nil }
        let sign = parts.negative ? "-" : ""
        let whole = parts.whole.isEmpty ? "0" : parts.whole
        let fraction = parts.fraction.isEmpty ? "" : ".\(parts.fraction)"
        return Decimal(string: "\(sign)\(whole)\(fraction)", locale: Locale(identifier: "en_US_POSIX"))
    }

    /// What's wrong with an amount field, or nil when it can be stored (empty counts as fine).
    static func entryProblem(field text: String, currency: String, locale: Locale = .current) -> String? {
        switch entry(text, currency: currency, locale: locale) {
        case .amount: return nil
        case .invalid: return invalidAmountMessage
        case let .tooPrecise(digits):
            return digits == 0
                ? String(localized: "\(currency) has no decimals. Shorten the amount or pick another currency.")
                : String(localized: "\(currency) keeps \(digits) decimals. Shorten the amount or pick another currency.")
        }
    }

    /// Text that loads into an amount field and reads back as the same amount in [locale]:
    /// "1,235" for 1235 JOD with a comma keyboard, "1500" for 150000 JPY.
    static func editText(minorUnits: Int64, currency: String, locale: Locale = .current) -> String {
        var text = plain(minorUnits: minorUnits, currency: currency)
        if CurrencyFormatter.zeroDecimalCurrencies.contains(currency.uppercased()), text.hasSuffix(".00") {
            text.removeLast(3)
        }
        let separator = locale.decimalSeparator ?? "."
        return decimalMarks.contains(separator) ? text.replacingOccurrences(of: ".", with: separator) : text
    }

    /// An amount already in the ledger. Keep it when its field and currency are unchanged,
    /// including fractional yen and won saved before entry validation was tightened.
    struct ExistingEntry {
        private let minorUnits: Int64
        private let currency: String
        let text: String

        init(minorUnits: Int64, currency: String, locale: Locale = .current) {
            self.minorUnits = minorUnits
            self.currency = currency
            self.text = AmountFormatter.editText(minorUnits: minorUnits, currency: currency, locale: locale)
        }

        func unchangedMinorUnits(field: String, currency: String) -> Int64? {
            field == text && currency == self.currency ? minorUnits : nil
        }
    }

    enum Entry: Equatable {
        case amount(Int64)
        /// A real number with more decimals than [currency] keeps: refused, never rounded.
        case tooPrecise(digits: Int)
        case invalid
    }

    /// Parses typed text without a Double. The keyboard's own decimal mark always works, and so
    /// does the other one when it can only be a decimal ("12,75" anywhere); grouping must sit in
    /// threes ("1,234.50", "1.234,50", "1 234,50"). Extra trailing zeros are fine ("1.2350" JOD);
    /// other extra digits are `.tooPrecise`, so switching 1.235 JOD to USD never stores 1.24.
    static func entry(_ text: String, currency: String, locale: Locale = .current) -> Entry {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return .amount(0) }
        guard let parts = decimalParts(trimmed, locale: locale) else { return .invalid }

        let code = currency.uppercased()
        let storedDigits = Int(MinorUnits.shared.digits(currency: code))
        let typableDigits = CurrencyFormatter.zeroDecimalCurrencies.contains(code) ? 0 : storedDigits
        var fraction = parts.fraction
        while fraction.last == "0" { fraction.removeLast() }
        if fraction.count > typableDigits { return .tooPrecise(digits: typableDigits) }
        fraction += String(repeating: "0", count: storedDigits - fraction.count)

        let whole = parts.whole.drop { $0 == "0" }
        // Under 10^15 minor units, like every other entry path: checked, never trapped.
        guard whole.count <= 15, let wholeValue = Int64(whole.isEmpty ? "0" : String(whole)),
              let fractionValue = Int64(fraction.isEmpty ? "0" : fraction) else { return .invalid }
        let (scaled, overflow) = wholeValue.multipliedReportingOverflow(by: MinorUnits.shared.factor(currency: code))
        let (minor, overflow2) = scaled.addingReportingOverflow(fractionValue)
        guard !overflow, !overflow2, minor < 1_000_000_000_000_000 else { return .invalid }
        return .amount(parts.negative ? -minor : minor)
    }

    private static let decimalMarks: Set<String> = [".", ",", "\u{066B}"]
    private static let groupOnlyMarks: Set<Character> = [" ", "\u{00A0}", "\u{202F}", "'", "\u{2019}", "\u{066C}"]

    /// ASCII digits either side of the decimal mark, or nil when the text isn't one plain number.
    private static func decimalParts(_ text: String, locale: Locale) -> (negative: Bool, whole: String, fraction: String)? {
        var body = Substring(text)
        let negative = body.first == "-" || body.first == "\u{2212}"
        if negative { body = body.dropFirst() }

        // Digits (any script: an Arabic keyboard types ٠–٩) and the separators between them.
        var runs: [String] = [""]
        var marks: [Character] = []
        for char in body {
            if let digit = asciiDigit(char) {
                runs[runs.count - 1].append(digit)
            } else if char == "." || char == "," || char == "\u{066B}" || groupOnlyMarks.contains(char) {
                marks.append(char)
                runs.append("")
            } else {
                return nil
            }
        }
        guard runs.contains(where: { !$0.isEmpty }) else { return nil }
        if marks.isEmpty { return (negative, runs[0], "") }

        // Which mark (if any) is the decimal one: only ever the last.
        let last = marks[marks.count - 1]
        let lastIsDecimal: Bool
        if last == "\u{066B}" {
            lastIsDecimal = true
        } else if groupOnlyMarks.contains(last) || marks.filter({ $0 == last }).count > 1 {
            lastIsDecimal = false
        } else if marks.count > 1 {
            lastIsDecimal = true // "1,234.50": a different mark before it was the grouping
        } else if String(last) == (locale.decimalSeparator ?? ".") {
            lastIsDecimal = true
        } else {
            // The other mark alone: grouping only when it is this locale's grouping mark and looks
            // like it ("1,234" in English, "1.234" in German), else a decimal ("12,75"; "10.005" in
            // French, which never groups with a period).
            let after = runs[1], before = runs[0]
            let groupsWithIt = String(last) == locale.groupingSeparator
            lastIsDecimal = !(groupsWithIt && after.count == 3 && !before.isEmpty && before.first != "0" && before.count <= 3)
        }

        let groupRuns = lastIsDecimal ? Array(runs.dropLast()) : runs
        let groupMarks = lastIsDecimal ? Array(marks.dropLast()) : marks
        if !groupMarks.isEmpty {
            // One grouping character and a 1–3 digit lead, then threes ("1,234,567") or Indian
            // pairs ending in a three ("12,34,567").
            let rest = groupRuns.dropFirst().map(\.count)
            guard Set(groupMarks).count == 1, !groupMarks.contains("\u{066B}"),
                  (1 ... 3).contains(groupRuns[0].count),
                  rest.allSatisfy({ $0 == 3 }) || (rest.last == 3 && rest.dropLast().allSatisfy { $0 == 2 } && groupRuns[0].count <= 2)
            else { return nil }
        }
        let whole = groupRuns.joined()
        let fraction = lastIsDecimal ? runs[runs.count - 1] : ""
        guard !(whole.isEmpty && fraction.isEmpty) else { return nil }
        return (negative, whole, fraction)
    }

    private static func asciiDigit(_ char: Character) -> Character? {
        guard char.unicodeScalars.count == 1, let scalar = char.unicodeScalars.first,
              scalar.properties.numericType == .decimal,
              let value = scalar.properties.numericValue else { return nil }
        return Character(String(Int(value)))
    }

    /// Whole units typed in a budget field ("250") in `currency`'s minor units: 0 when left empty,
    /// nil when it isn't a number or would overflow.
    static func minorUnits(wholeUnits text: String, currency: String) -> Int64? {
        if text.isEmpty { return 0 }
        guard let units = Int64(text) else { return nil }
        let (minor, overflow) = units.multipliedReportingOverflow(by: MinorUnits.shared.factor(currency: currency))
        return overflow ? nil : minor
    }

    static var invalidAmountMessage: String { String(localized: "Enter a valid amount") }

    static func format(minorUnits: Int64, currency: String) -> String {
        CurrencyFormatter.format(amountMinor: minorUnits, currencyCode: currency)
    }
}

/// Transaction form arithmetic, rounded only when putting the result back in the amount field.
enum AmountCalculation {
    enum Problem: Error, Equatable {
        case unfinished, divisionByZero, outOfRange, nonPositive

        var message: String {
            switch self {
            case .unfinished: return String(localized: "Complete the expression to calculate an amount.")
            case .divisionByZero: return String(localized: "Cannot divide by zero.")
            case .outOfRange: return String(localized: "This amount is too large to enter.")
            case .nonPositive: return String(localized: "The amount must be above zero.")
            }
        }
    }

    static let lengthLimit = 64

    static func evaluate(_ expression: String, currency: String, locale: Locale = .current) -> Result<Int64, Problem> {
        guard !expression.isEmpty, expression.count <= lengthLimit else { return .failure(.unfinished) }
        var parser = Parser(expression: expression, locale: locale)
        do {
            let result = try parser.parse()
            return .success(try result.minorUnits(currency: currency))
        } catch let problem as Problem {
            return .failure(problem)
        } catch {
            return .failure(.unfinished)
        }
    }

    /// Preserve fractions through division so e.g. (1 ÷ 3) × 0.015 rounds to 0.01 USD.
    private struct Fraction {
        let numerator: Decimal
        let denominator: Decimal

        init(_ numerator: Decimal, _ denominator: Decimal = 1) {
            self.numerator = numerator
            self.denominator = denominator
        }

        func applying(_ operation: Character, to rhs: Fraction) throws -> Fraction {
            switch operation {
            case "+", "-", "−":
                let left = try decimal("*", numerator, rhs.denominator)
                let right = try decimal("*", rhs.numerator, denominator)
                return Fraction(try decimal(operation, left, right), try decimal("*", denominator, rhs.denominator))
            case "*", "×":
                return Fraction(try decimal("*", numerator, rhs.numerator), try decimal("*", denominator, rhs.denominator))
            default:
                guard rhs.numerator != 0 else { throw Problem.divisionByZero }
                return Fraction(try decimal("*", numerator, rhs.denominator), try decimal("*", denominator, rhs.numerator))
            }
        }

        func minorUnits(currency: String) throws -> Int64 {
            let positive = denominator > 0 ? numerator > 0 : numerator < 0
            guard positive else { throw Problem.nonPositive }
            let factor = Decimal(MinorUnits.shared.factor(currency: currency))
            let zeroDecimal = CurrencyFormatter.zeroDecimalCurrencies.contains(currency.uppercased())
            let denominator = abs(self.denominator)
            let scaled = try decimal("*", abs(numerator), zeroDecimal ? 1 : factor)
            var approximate = try decimal("/", scaled, denominator, rounding: .down)
            guard approximate < 1_000_000_000_000_000 else { throw Problem.outOfRange }
            var whole = Decimal()
            NSDecimalRound(&whole, &approximate, 0, .down)
            let portion = try decimal("*", whole, denominator)
            let remainder = try decimal("-", scaled, portion)
            if try decimal("*", remainder, 2) >= denominator { whole += 1 }
            let minor = try decimal("*", whole, zeroDecimal ? factor : 1)
            guard minor > 0 else { throw Problem.nonPositive }
            guard minor < 1_000_000_000_000_000 else { throw Problem.outOfRange }
            return NSDecimalNumber(decimal: minor).int64Value
        }

        private func decimal(
            _ operation: Character,
            _ lhs: Decimal,
            _ rhs: Decimal,
            rounding: Decimal.RoundingMode = .plain
        ) throws -> Decimal {
            var left = lhs
            var right = rhs
            var result = Decimal()
            let status: Decimal.CalculationError
            switch operation {
            case "+": status = NSDecimalAdd(&result, &left, &right, rounding)
            case "-", "−": status = NSDecimalSubtract(&result, &left, &right, rounding)
            case "*": status = NSDecimalMultiply(&result, &left, &right, rounding)
            default: status = NSDecimalDivide(&result, &left, &right, rounding)
            }
            guard status == .noError || (operation == "/" && status == .lossOfPrecision) else { throw Problem.outOfRange }
            return result
        }
    }

    /// Expression = terms joined by +/−, term = factors joined by ×/÷.
    private struct Parser {
        private static let operators: Set<Character> = ["+", "-", "−", "*", "×", "/", "÷", "(", ")"]
        private let characters: [Character]
        private let locale: Locale
        private var offset = 0

        init(expression: String, locale: Locale) {
            characters = Array(expression)
            self.locale = locale
        }

        mutating func parse() throws -> Fraction {
            let value = try expression()
            guard peek() == nil else { throw Problem.unfinished }
            return value
        }

        private mutating func expression() throws -> Fraction {
            var left = try term()
            while let operation = take(["+", "-", "−"]) {
                left = try left.applying(operation, to: term())
            }
            return left
        }

        private mutating func term() throws -> Fraction {
            var left = try factor()
            while let operation = take(["*", "×", "/", "÷"]) {
                left = try left.applying(operation, to: factor())
            }
            return left
        }

        private mutating func factor() throws -> Fraction {
            if let sign = take(["+", "-", "−"]) {
                let value = try factor()
                return sign == "+" ? value : Fraction(-value.numerator, value.denominator)
            }
            if take(["("]) != nil {
                let value = try expression()
                guard take([")"]) != nil else { throw Problem.unfinished }
                return value
            }
            _ = peek()
            let start = offset
            while offset < characters.count && !Self.operators.contains(characters[offset]) {
                offset += 1
            }
            let number = String(characters[start ..< offset])
            guard !number.isEmpty, let value = AmountFormatter.decimalOperand(number, locale: locale) else {
                throw Problem.unfinished
            }
            return Fraction(value)
        }

        private mutating func peek() -> Character? {
            while offset < characters.count && characters[offset].isWhitespace { offset += 1 }
            return offset < characters.count ? characters[offset] : nil
        }

        private mutating func take(_ symbols: Set<Character>) -> Character? {
            guard let symbol = peek(), symbols.contains(symbol) else { return nil }
            offset += 1
            return symbol
        }

    }
}
