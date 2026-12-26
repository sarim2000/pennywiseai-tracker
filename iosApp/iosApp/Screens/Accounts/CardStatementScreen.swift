import Shared
import SwiftUI

struct CardStatementScreen: View {
    let facade: PennyWiseSharedFacade
    let bankName: String
    let last4: String
    let currency: String
    var onSave: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var limit = ""
    @State private var statementDay: Int32?
    @State private var dueDay: Int32?
    @State private var hasEnteredStatement = false
    @State private var statementDate = Date.now
    @State private var statementAmount = ""
    @State private var originalLimit: AmountFormatter.ExistingEntry?
    @State private var originalStatement: AmountFormatter.ExistingEntry?
    @State private var savedStatement: (date: Int64, amount: Int64)?
    @State private var hasManagedCard = false
    @State private var reportedCredit: ReportedCardCredit?
    @State private var showCreditReview = false
    @State private var loaded = false
    @State private var saving = false
    @State private var feedback: String?

    private var schedule: CardStatementSettings {
        CardStatementSettings(
            creditLimitMinor: parsed(limit, original: originalLimit).map { KotlinLong(value: $0) },
            statementDay: statementDay.map { KotlinInt(value: $0) },
            dueDay: dueDay.map { KotlinInt(value: $0) },
            statementDateEpochMillis: hasEnteredStatement
                ? KotlinLong(value: CardStatementDate.stored(statementDate)) : nil,
            statementAmountMinor: hasEnteredStatement
                ? parsed(statementAmount, original: originalStatement).map { KotlinLong(value: $0) } : nil
        )
    }

    private var issue: String? {
        if !limit.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && parsed(limit, original: originalLimit) == nil {
            return AmountFormatter.entryProblem(field: limit, currency: currency)
        }
        if hasEnteredStatement, parsed(statementAmount, original: originalStatement) == nil {
            return String(localized: "Enter the statement amount.")
        }
        // Shared returns English; it is the catalogue key for the app language.
        return schedule.problem().map { String(localized: String.LocalizationValue($0)) }
    }

    private var hasUnsavedStatement: Bool {
        guard let savedStatement else { return hasEnteredStatement }
        return !hasEnteredStatement || CardStatementDate.stored(statementDate) != savedStatement.date ||
            parsed(statementAmount, original: originalStatement) != savedStatement.amount
    }

    var body: some View {
        Form {
            Section("Credit Limit") {
                amountField("Limit", value: $limit)
                if let reportedCredit { ReportedCardCreditDetails(credit: reportedCredit) }
                Button {
                    showCreditReview = true
                } label: {
                    Label("Review Bank Message", systemImage: "text.magnifyingglass")
                }
            }
            Section {
                dayPicker("Statement day", selection: $statementDay)
                dayPicker("Payment due day", selection: $dueDay)
            } header: {
                Text("Monthly Schedule")
            } footer: {
                Text("For short months, PennyWise uses the last day. A payment due date falls after its statement.")
            }
            Section("Latest Statement") {
                Toggle("Enter a statement", isOn: $hasEnteredStatement)
                if hasEnteredStatement {
                    DatePicker("Statement date", selection: $statementDate, in: ...Date.now, displayedComponents: .date)
                        .environment(\.calendar, CardStatementDate.calendar)
                    amountField("Statement amount", value: $statementAmount)
                }
                if hasManagedCard {
                    NavigationLink {
                        CardStatementPaymentsScreen(facade: facade, bankName: bankName, last4: last4, currency: currency)
                    } label: {
                        Label("Statement Payments", systemImage: "creditcard.and.123")
                    }
                    .disabled(hasUnsavedStatement)
                }
            }
            if let message = feedback ?? issue {
                Text(message)
                    .foregroundStyle(.secondary)
                    .font(.footnote)
            }
        }
        .navigationTitle("Card Schedule & Limit")
        .navigationBarTitleDisplayMode(.inline)
        .disabled(saving || !loaded)
        .modifier(CardPaymentPrivacyCover())
        .sheet(isPresented: $showCreditReview) {
            CardCreditCorrectionSheet(facade: facade, bankName: bankName, last4: last4, transactionId: nil) { review in
                onSave()
                if review.updatesAvailableCredit {
                    if review.credit.currency == currency {
                        reportedCredit = review.credit
                        hasManagedCard = true
                    } else {
                        dismiss()
                    }
                }
            }
        }
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") { Task { await save() } }
                    .disabled(!loaded || saving || issue != nil)
            }
        }
        .task {
            guard !loaded else { return }
            let card = facade.getAllCards().first {
                $0.bankName == bankName && $0.cardLast4 == last4 && $0.cardType == "CREDIT" && $0.currency == currency
            }
            hasManagedCard = card != nil
            reportedCredit = card?.reportedCredit
            if let details = card?.statementSettings {
                statementDay = details.statementDay?.int32Value
                dueDay = details.dueDay?.int32Value
                if let value = details.creditLimitMinor?.int64Value {
                    let entry = AmountFormatter.ExistingEntry(minorUnits: value, currency: currency)
                    originalLimit = entry
                    limit = entry.text
                }
                if let amount = details.statementAmountMinor?.int64Value, let date = details.statementDateEpochMillis?.int64Value {
                    savedStatement = (date, amount)
                    let entry = AmountFormatter.ExistingEntry(minorUnits: amount, currency: currency)
                    originalStatement = entry
                    statementAmount = entry.text
                    statementDate = CardStatementDate.local(date)
                    hasEnteredStatement = true
                }
            }
            loaded = true
        }
    }

    private func parsed(_ value: String, original: AmountFormatter.ExistingEntry?) -> Int64? {
        guard !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return original?.unchangedMinorUnits(field: value, currency: currency)
            ?? AmountFormatter.minorUnits(field: value, currency: currency)
    }

    private func amountField(_ title: LocalizedStringKey, value: Binding<String>) -> some View {
        LabeledContent(title) {
            TextField(currency, text: value, prompt: Text(currency))
                .keyboardType(.decimalPad)
                .multilineTextAlignment(.trailing)
        }
    }

    private func dayPicker(_ title: LocalizedStringKey, selection: Binding<Int32?>) -> some View {
        Picker(title, selection: selection) {
            Text("Unknown").tag(Int32?.none)
            ForEach(1...31, id: \.self) { day in Text(day, format: .number).tag(Optional(Int32(day))) }
        }
    }

    @MainActor private func save() async {
        guard !saving, issue == nil else { return }
        saving = true
        defer { saving = false }
        do {
            try await facade.saveCardStatement(bankName: bankName, cardLast4: last4, expectedCurrency: currency, settings: schedule)
            onSave()
            dismiss()
        } catch {
            feedback = error.localizedDescription
        }
    }
}

struct CardStatementSummary: View {
    let settings: CardStatementSettings
    let currency: String
    var outstanding: Int64? = nil
    var reportedCredit: ReportedCardCredit? = nil

    var body: some View {
        if settings.hasSettings || reportedCredit != nil {
            VStack(alignment: .leading, spacing: AppSpacing.sm) {
                if let reportedCredit { ReportedCardCreditDetails(credit: reportedCredit) }
                if let limit = settings.creditLimitMinor?.int64Value {
                    LabeledContent("Credit limit") { MoneyText(minorUnits: limit, currency: currency) }
                    if let outstanding, outstanding >= 0 {
                        LabeledContent("Available from recorded balance") {
                            MoneyText(minorUnits: max(0, limit - outstanding), currency: currency)
                        }
                    }
                }
                if let amount = settings.statementAmountMinor?.int64Value,
                   let date = settings.statementDateEpochMillis?.int64Value {
                    LabeledContent("Latest statement") { MoneyText(minorUnits: amount, currency: currency) }
                    LabeledContent("Statement date") { dateText(date) }
                    if let due = settings.dueDay?.int32Value,
                       let dueDate = CardStatements.shared.dueAfter(statementDate: date, dueDay: due)?.int64Value {
                        LabeledContent("Statement payment due") { dateText(dueDate) }
                    }
                }
                if let statementDay = settings.statementDay?.int32Value,
                   let next = CardStatements.shared.nextStatement(onOrAfter: CardStatementDate.stored(.now), statementDay: statementDay)?.int64Value {
                    LabeledContent("Next statement") { dateText(next) }
                    if let due = settings.dueDay?.int32Value,
                       let dueDate = CardStatements.shared.dueAfter(statementDate: next, dueDay: due)?.int64Value {
                        LabeledContent("Due after next statement") { dateText(dueDate) }
                    }
                }
                if let due = settings.dueDay?.int32Value {
                    LabeledContent("Monthly due day") { Text(due, format: .number) }
                }
            }
        }
    }

    private func dateText(_ day: Int64) -> some View {
        Text(CardStatementDate.local(day), format: .dateTime.year().month(.abbreviated).day())
    }
}

private struct ReportedCardCreditDetails: View {
    let credit: ReportedCardCredit

    var body: some View {
        LabeledContent("Reported available credit") {
            MoneyText(minorUnits: credit.availableMinor, currency: credit.currency)
        }
        LabeledContent("Reported on") {
            Text(Date(epochMillis: credit.reportedAtEpochMillis), format: .dateTime.year().month().day().hour().minute())
        }
    }
}

enum CardStatementDate {
    static var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        return calendar
    }

    static func stored(_ date: Date) -> Int64 { TripDraft.stored(day: date, calendar: calendar) }
    static func local(_ day: Int64) -> Date { TripDraft.localDay(stored: day, calendar: calendar) }
}

struct CardCreditCorrectionSheet: View {
    let facade: PennyWiseSharedFacade
    let bankName: String
    let last4: String
    let transactionId: Int64?
    var onSave: (CardCreditCorrectionReview) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @State private var bodyText = ""
    @State private var sender = ""
    @State private var review: CardCreditCorrectionReview?
    @State private var failure: String?
    @State private var work: Task<Void, Never>?

    var body: some View {
        NavigationStack {
            Form {
                if let review {
                    Section("Bank Message Review") {
                        LabeledContent("Original transaction") {
                            MoneyText(minorUnits: review.transactionAmountMinor, currency: review.transactionCurrency)
                        }
                        if review.updatesAvailableCredit {
                            ReportedCardCreditDetails(credit: review.credit)
                        } else {
                            LabeledContent("Available credit in message") {
                                MoneyText(minorUnits: review.credit.availableMinor, currency: review.credit.currency)
                            }
                        }
                    }
                    Section("Changes") {
                        if review.updatesAvailableCredit {
                            Text("Save the bank’s available credit at the original capture time.")
                        }
                        if review.clearsLegacyBalance {
                            if review.removesBalanceCheckpoint {
                                Text("Remove the account balance that was saved from this message’s available credit.")
                            } else {
                                Text("Clear the balance recorded on this transaction from its available credit.")
                            }
                        }
                    }
                } else {
                    Section {
                        TextEditor(text: $bodyText)
                            .frame(minHeight: 100)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .accessibilityLabel("Original bank message")
                            .privacySensitive()
                        TextField("Sender ID (optional)", text: $sender)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                    } header: {
                        Text("Original Bank Message")
                    } footer: {
                        Text("Paste the complete message as imported for this card. PennyWise matches it to a saved transaction to review its available credit.")
                    }
                }
                if let failure { Text(failure).foregroundStyle(.red) }
            }
            .disabled(work != nil)
            .navigationTitle(review == nil ? "Review Card Credit" : "Review")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        clear()
                        dismiss()
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if let review {
                        Button("Apply Correction") { apply(review) }.disabled(work != nil || !active)
                    } else {
                        Button("Review") { preview() }
                            .disabled(work != nil || !active || bodyText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            }
        }
        .modifier(CardPaymentPrivacyCover())
        .onDisappear { clear() }
        .onChange(of: scenePhase) { _ in closeIfUnavailable() }
        .onChange(of: appLock.isLocked) { _ in closeIfUnavailable() }
    }

    private var active: Bool {
        scenePhase == .active && !appLock.isLocked && facade.isCurrentProfileScope &&
            facade.profileId == PennyWiseSharedFacade.companion.shared.profileId
    }

    @MainActor private func preview() {
        guard active, work == nil else { return }
        failure = nil
        work = Task {
            defer { work = nil }
            do {
                let preview = try await facade.reviewCardCreditCorrection(
                    bankName: bankName, cardLast4: last4, transactionId: transactionId.map { KotlinLong(value: $0) },
                    sender: sender.isEmpty ? nil : sender, body: bodyText
                )
                guard !Task.isCancelled, active else { return }
                bodyText = ""
                sender = ""
                review = preview
            } catch {
                guard !Task.isCancelled, active else { return }
                failure = String(localized: "No matching card transaction has a correctable balance or a newer reported amount. Check the original message and sender ID.")
            }
        }
    }

    @MainActor private func apply(_ review: CardCreditCorrectionReview) {
        guard active, work == nil else { return }
        failure = nil
        work = Task {
            defer { work = nil }
            do {
                try await facade.saveCardCreditCorrection(review: review)
                guard !Task.isCancelled, active else { return }
                onSave(review)
                dismiss()
            } catch {
                guard !Task.isCancelled, active else { return }
                self.review = nil
                failure = String(localized: "The card or balance changed. Paste the original message to review it again.")
            }
        }
    }

    private func closeIfUnavailable() {
        guard !active else { return }
        clear()
        dismiss()
    }

    private func clear() {
        work?.cancel()
        work = nil
        bodyText = ""
        sender = ""
        review = nil
        failure = nil
    }
}
