import Foundation
import Shared

/// A loan as it's being typed. Amounts are read in the loan's currency's minor units (10.005 JOD
/// is 10005), never through a Double; the shared store checks the same rules again.
struct LoanDraft {
    /// True when the user lent the money (owed to me), false when they borrowed it (I owe).
    var isLent = true
    var personName = ""
    var currency: String
    var amountText = ""
    var date = Date()
    var note = ""
    var locale: Locale = .current
    /// What was already paid back, so the amount can't be edited below it.
    private(set) var paidMinor: Int64 = 0

    init(currency: String, locale: Locale = .current) {
        self.currency = currency
        self.locale = locale
    }

    /// The loan's fields, ready to edit.
    init(loan: SharedLoanItem, locale: Locale = .current) {
        self.init(currency: loan.currency, locale: locale)
        isLent = loan.isLent
        personName = loan.personName
        amountText = AmountFormatter.editText(minorUnits: loan.amountMinor, currency: loan.currency, locale: locale)
        date = Date(epochMillis: loan.occurredAtEpochMillis)
        note = loan.note ?? ""
        paidMinor = loan.paidMinor
    }

    /// The amount, or nil while it isn't an amount above zero.
    var amountMinor: Int64? {
        guard let minor = AmountFormatter.minorUnits(field: amountText, currency: currency, locale: locale), minor > 0 else { return nil }
        return minor
    }

    var amountProblem: String? {
        if let problem = AmountFormatter.entryProblem(field: amountText, currency: currency, locale: locale) { return problem }
        if amountText.trimmingCharacters(in: .whitespaces).isEmpty { return nil }
        guard let amount = amountMinor else { return String(localized: "The amount must be above zero.") }
        if amount < paidMinor { return String(localized: "It can't be less than what was already paid back.") }
        return nil
    }

    var canSave: Bool {
        !personName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && amountMinor != nil && amountProblem == nil
    }
}

/// Money paid back on a loan, in the loan's one currency, never more than is left.
struct LoanPaymentDraft {
    let currency: String
    /// What is left on the loan, so paying more than that is refused before it reaches the store.
    let remainingMinor: Int64
    var amountText = ""
    var date = Date()
    var note = ""
    var locale: Locale = .current

    /// The payment, or nil while the field isn't an amount above zero.
    var amountMinor: Int64? {
        guard let minor = AmountFormatter.minorUnits(field: amountText, currency: currency, locale: locale), minor > 0 else { return nil }
        return minor
    }

    /// Why it can't be saved yet, shown under the field; nil when it can (or the field is empty).
    var problem: String? {
        if let problem = AmountFormatter.entryProblem(field: amountText, currency: currency, locale: locale) { return problem }
        if amountText.trimmingCharacters(in: .whitespaces).isEmpty { return nil }
        guard let amount = amountMinor else { return String(localized: "Enter an amount above zero.") }
        if amount > remainingMinor { return String(localized: "That's more than is left on this loan.") }
        return nil
    }

    var canSave: Bool { amountMinor != nil && problem == nil }

    /// Whether saving this pays the loan off.
    var settles: Bool { amountMinor == remainingMinor }

    /// Types in everything that is left.
    mutating func fillRemaining() {
        amountText = AmountFormatter.editText(minorUnits: remainingMinor, currency: currency, locale: locale)
    }
}
