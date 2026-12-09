import Foundation
import Shared

/// A savings goal as it's being typed. Amounts are read in the goal's currency's minor units
/// (10.005 JOD is 10005), never through a Double; the shared store checks the same rules again.
struct GoalDraft {
    var name = ""
    var currency: String
    var targetText = ""
    var alreadySavedText = ""
    var hasDue = false
    var due = Calendar.current.startOfDay(for: Date())
    var locale: Locale = .current
    /// The stored due instant as loaded, so saving an edit that leaves it alone writes it back as is.
    private var storedDue: Date?

    init(currency: String, locale: Locale = .current) {
        self.currency = currency
        self.locale = locale
    }

    /// The goal's fields, ready to edit.
    init(goal: SharedGoalItem, locale: Locale = .current) {
        self.init(currency: goal.currency, locale: locale)
        name = goal.name
        targetText = AmountFormatter.editText(minorUnits: goal.targetMinor, currency: goal.currency, locale: locale)
        if goal.alreadySavedMinor != 0 {
            alreadySavedText = AmountFormatter.editText(minorUnits: goal.alreadySavedMinor, currency: goal.currency, locale: locale)
        }
        if let millis = goal.dueEpochMillis {
            hasDue = true
            due = Date(epochMillis: millis.int64Value)
            storedDue = due
        }
    }

    /// The target, or nil while it isn't an amount above zero.
    var targetMinor: Int64? {
        guard let minor = AmountFormatter.minorUnits(field: targetText, currency: currency, locale: locale), minor > 0 else { return nil }
        return minor
    }

    /// What was set aside before the goal was tracked: 0 when left empty, nil while it isn't an
    /// amount of zero or more.
    var alreadySavedMinor: Int64? {
        guard let minor = AmountFormatter.minorUnits(field: alreadySavedText, currency: currency, locale: locale), minor >= 0 else { return nil }
        return minor
    }

    var targetProblem: String? {
        if let problem = AmountFormatter.entryProblem(field: targetText, currency: currency, locale: locale) { return problem }
        if targetText.trimmingCharacters(in: .whitespaces).isEmpty { return nil }
        return targetMinor == nil ? String(localized: "The target must be above zero.") : nil
    }

    var alreadySavedProblem: String? {
        if let problem = AmountFormatter.entryProblem(field: alreadySavedText, currency: currency, locale: locale) { return problem }
        return alreadySavedMinor == nil ? String(localized: "The amount already saved can't be below zero.") : nil
    }

    var canSave: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && targetMinor != nil && alreadySavedMinor != nil
    }

    /// The chosen day's first instant in the device calendar; an untouched date keeps its stored instant.
    var dueDay: Date? {
        guard hasDue else { return nil }
        if let storedDue, storedDue == due { return storedDue }
        return Calendar.current.startOfDay(for: due)
    }

    /// The settings list, then every other currency the app can format (JOD isn't in the settings
    /// list), the display currency, every account's currency and the goal's own, each once.
    static func currencyOptions(display: String, accounts: [String], current: String) -> [String] {
        var codes = CurrencyPickerScreen.currencies.map(\.code)
        for code in CurrencyFormatter.knownCodes.sorted() + [current, display] + accounts where !code.isEmpty && !codes.contains(code) {
            codes.append(code)
        }
        return codes
    }
}

/// Money put toward a goal, or taken back out, in the goal's one currency.
struct GoalContributionDraft {
    enum Direction: String, CaseIterable, Identifiable {
        case add = "Add"
        case takeOut = "Take Out"
        var id: String { rawValue }
    }

    let currency: String
    /// What the goal holds now, so taking out more than that is refused before it reaches the store.
    let savedMinor: Int64
    var direction: Direction = .add
    var amountText = ""
    var date = Date()
    var note = ""
    var locale: Locale = .current

    /// The contribution as stored: positive when added, negative when taken out. Nil while the
    /// field isn't an amount above zero.
    var signedMinor: Int64? {
        guard let minor = AmountFormatter.minorUnits(field: amountText, currency: currency, locale: locale), minor > 0 else { return nil }
        return direction == .add ? minor : -minor
    }

    /// Why it can't be saved yet, shown under the field; nil when it can (or the field is empty).
    var problem: String? {
        if let problem = AmountFormatter.entryProblem(field: amountText, currency: currency, locale: locale) { return problem }
        if amountText.trimmingCharacters(in: .whitespaces).isEmpty { return nil }
        guard let signed = signedMinor else { return String(localized: "Enter an amount above zero.") }
        if signed < 0, -signed > savedMinor { return String(localized: "That's more than this goal has saved.") }
        return nil
    }

    var canSave: Bool { signedMinor != nil && problem == nil }
}
