import Foundation
import SwiftUI

/// The app-wide "hide amounts" switch: Home's eye and the Settings row flip it, and
/// every on-screen money string goes through [display] / [MoneyText], so each screen
/// shows the mask while it's on. It's `@AppStorage`, so any view that reads it
/// (including an open sheet or another tab) redraws when it flips.
///
/// Only what is drawn on the glass is masked. CSV, backup, AI prompts and the
/// Shortcuts result keep real values: they call `AmountFormatter.format` directly.
enum AmountPrivacy {
    static let storageKey = "amountsHidden"
    static let mask = "••••"
    /// What VoiceOver says in place of the mask.
    static let spokenMask = String(localized: "hidden amount")

    /// For code outside a view (the Shortcuts intents); views use `@AppStorage(storageKey)`.
    static var isHidden: Bool {
        UserDefaults.standard.bool(forKey: storageKey)
    }

    /// The hidden-aware money string: the mask while hidden, the formatted amount otherwise.
    static func display(minorUnits: Int64, currency: String, hidden: Bool) -> String {
        hidden ? mask : AmountFormatter.format(minorUnits: minorUnits, currency: currency)
    }

    /// The same text for VoiceOver, with the mask spoken as words rather than "bullet bullet…".
    static func spoken(_ text: String) -> String {
        text.replacingOccurrences(of: mask, with: spokenMask)
    }

    /// [text] with every number in it masked, along with a currency symbol or code beside it
    /// ("$1,200", "JD 4", "1,200 JOD", "coffee 120"), while hidden. For free text that already
    /// has amounts baked in (chat messages, notes). Free text can't tell an amount from any
    /// other number, so all of them go, like Android's `maskAmountsIn`.
    static func maskAmounts(in text: String, hidden: Bool) -> String {
        guard hidden else { return text }
        let range = NSRange(text.startIndex..., in: text)
        return numberInText.stringByReplacingMatches(in: text, range: range, withTemplate: mask)
    }

    private static let numberInText: NSRegularExpression = {
        let currency = (CurrencyFormatter.knownCodes + CurrencyFormatter.knownSymbols)
            .reduce(into: [String]()) { if !$0.contains($1) { $0.append($1) } }
            .sorted { $0.count > $1.count }
            .map(NSRegularExpression.escapedPattern(for:))
            .joined(separator: "|")
        // Any script's digits; ends on a digit, so a full stop after it stays.
        let number = #"\p{Nd}(?:[\p{Nd},.\x{066B}\x{066C}]*\p{Nd})?"#
        let pattern = #"\x{2066}?(?:(?<!\p{L})(?:"# + currency + #")\s?)?-?"# + number
            + #"(?:\s?(?:"# + currency + #")(?!\p{L}))?\x{2069}?"#
        // The pattern is built from fixed parts: it always compiles.
        return try! NSRegularExpression(pattern: pattern)
    }()
}

/// A currency-tagged on-screen amount. A phrase receives the amount after the privacy mask.
struct MoneyText: View {
    enum Wording {
        case ofTotal
        case overBudget
        case remainingGoal

        func localized(_ amount: String, bundle: Bundle? = nil, locale: Locale = .current) -> String {
            switch self {
            case .ofTotal: String(localized: "of \(amount)", bundle: bundle, locale: locale)
            case .overBudget: String(localized: "Over by \(amount)", bundle: bundle, locale: locale)
            case .remainingGoal: String(localized: "\(amount) to go", bundle: bundle, locale: locale)
            }
        }
    }

    let minorUnits: Int64
    let currency: String
    var prefix = ""
    var suffix = ""
    var wording: Wording?
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false
    @Environment(\.locale) private var locale

    var body: some View {
        let amount = AmountPrivacy.display(minorUnits: minorUnits, currency: currency, hidden: hidden)
        let text = wording?.localized(amount, locale: locale) ?? prefix + amount + suffix
        Text(text)
            .accessibilityLabel(AmountPrivacy.spoken(text))
    }
}

/// Free text that may carry amounts (a chat line, a note): numbers masked while hidden.
struct MaskedText: View {
    let text: String
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false

    init(_ text: String) {
        self.text = text
    }

    var body: some View {
        let shown = AmountPrivacy.maskAmounts(in: text, hidden: hidden)
        Text(shown)
            .accessibilityLabel(AmountPrivacy.spoken(shown))
    }
}

private struct HiddenWhileAmountsHidden: ViewModifier {
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false

    @ViewBuilder
    func body(content: Content) -> some View {
        if !hidden { content }
    }
}

extension View {
    /// Leaves out an amount-derived visual (a budget meter, a percentage, a chart) while
    /// amounts are hidden: its size or label would give the figure away.
    func hiddenWhileAmountsHidden() -> some View {
        modifier(HiddenWhileAmountsHidden())
    }
}

/// The eye that hides or shows every amount. Home's toolbar carries it.
struct HideAmountsButton: View {
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false

    var body: some View {
        Button {
            hidden.toggle()
        } label: {
            Image(systemName: hidden ? "eye.slash" : "eye")
        }
        .accessibilityLabel(hidden ? "Show amounts" : "Hide amounts")
    }
}
