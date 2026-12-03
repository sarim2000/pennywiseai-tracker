import Shared
import SwiftUI

struct RecurringTemplatesScreen: View {
    var facade = PennyWiseSharedFacade.companion.shared
    @State private var templates: [SharedRecurringTemplateEntity] = []
    @State private var editor: Editor?
    @State private var removing: SharedRecurringTemplateEntity?
    @State private var loading = true
    @State private var error: String?

    private struct Editor: Identifiable {
        let id = UUID()
        var template: SharedRecurringTemplateEntity?
    }

    var body: some View {
        List {
            if loading {
                ProgressView()
            } else if templates.isEmpty {
                Text("No recurring transactions yet.")
                    .foregroundStyle(.secondary)
            } else {
                Section {
                    ForEach(templates, id: \.uid) { template in
                        Button {
                            editor = Editor(template: template)
                        } label: {
                            templateRow(template)
                        }
                        .buttonStyle(.plain)
                        .swipeActions(allowsFullSwipe: false) {
                            Button(role: .destructive) {
                                removing = template
                            } label: {
                                Label("Delete", systemImage: "trash")
                            }
                        }
                    }
                } footer: {
                    Text("PennyWise records the latest due entry when you open the app. Earlier missed dates are skipped.")
                }
            }
        }
        .navigationTitle("Recurring Transactions")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    editor = Editor()
                } label: {
                    Label("Add Recurring Transaction", systemImage: "plus")
                }
            }
        }
        .task { await reload() }
        .refreshable { await reload() }
        .onReceive(NotificationCenter.default.publisher(for: .automaticTransactionsDidPost)) { _ in
            Task { await reload() }
        }
        .sheet(item: $editor) { selection in
            RecurringTemplateEditor(template: selection.template, facade: facade, onSave: { Task { await reload() } })
        }
        .alert("Delete Template?", isPresented: Binding(
            get: { removing != nil },
            set: { if !$0 { removing = nil } }
        )) {
            Button("Cancel", role: .cancel) { removing = nil }
            Button("Delete", role: .destructive) {
                guard let row = removing else { return }
                removing = nil
                Task {
                    do {
                        try await RecurringTemplates.shared.forLedger(facade: facade).delete(uid: row.uid)
                        await reload()
                    } catch {
                        self.error = String(localized: "Couldn’t delete the template.")
                    }
                }
            }
        } message: {
            Text("Transactions already recorded from this template stay in your ledger.")
        }
        .alert("Recurring Transactions", isPresented: Binding(
            get: { error != nil },
            set: { if !$0 { error = nil } }
        )) {
            Button("OK", role: .cancel) { error = nil }
        } message: {
            if let error { Text(error) }
        }
    }

    private func reload() async {
        defer { loading = false }
        do {
            templates = try await RecurringTemplates.shared.forLedger(facade: facade).list()
        } catch {
            self.error = String(localized: "Couldn’t load recurring transactions.")
        }
    }

    private func templateRow(_ template: SharedRecurringTemplateEntity) -> some View {
        HStack(spacing: AppSpacing.md) {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                MaskedText(template.merchantName)
                    .font(AppTypography.body)
                if template.isActive, let next = RecurringDates.date(template.nextDueDate) {
                    Text("Next \(next.formatted(date: .abbreviated, time: .omitted))")
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                } else {
                    Text("Paused")
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                }
            }
            Spacer()
            MoneyText(minorUnits: template.amountMinor, currency: template.currency)
                .font(AppTypography.amountSmall)
        }
        .contentShape(Rectangle())
    }
}

private struct RecurringTemplateEditor: View {
    let template: SharedRecurringTemplateEntity?
    let facade: PennyWiseSharedFacade
    let onSave: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var merchant = ""
    @State private var amount = ""
    @State private var currency = CurrencyManager.shared.displayCurrency
    @State private var transactionType = "EXPENSE"
    @State private var category = "Others"
    @State private var cadence = "MONTHLY"
    @State private var dayOfMonth = 1
    @State private var nextDue = Date()
    @State private var active = true
    @State private var note = ""
    @State private var account: String?
    @State private var accounts: [SharedAccountItem] = []
    @State private var categories: [SharedCategoryItem] = []
    @State private var existingAmount: AmountFormatter.ExistingEntry?
    @State private var saving = false
    @State private var saveError = false

    private var exactAmount: Int64? {
        existingAmount?.unchangedMinorUnits(field: amount, currency: currency)
            ?? AmountFormatter.minorUnits(field: amount, currency: currency)
    }

    private var categoryOptions: [String] {
        let names = categories.filter { $0.isIncome == (transactionType == "INCOME") }.map(\.name)
        return Array(Set(names + [category, "Others"])).sorted()
    }

    private var accountOptions: [SharedAccountItem] {
        accounts.filter { !$0.isCreditCard && $0.currency == currency }
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("Transaction") {
                    TextField("Name", text: $merchant)
                    Picker("Type", selection: Binding(get: { transactionType }, set: selectType)) {
                        Text("Expense").tag("EXPENSE")
                        Text("Income").tag("INCOME")
                    }
                    HStack {
                        Picker("Currency", selection: Binding(get: { currency }, set: selectCurrency)) {
                            ForEach(Array(Set(CurrencyPickerScreen.currencies.map(\.code) + [currency])).sorted(), id: \.self) {
                                Text($0).tag($0)
                            }
                        }
                        .labelsHidden()
                        .fixedSize()
                        TextField("Amount", text: $amount)
                            .keyboardType(.decimalPad)
                    }
                    if exactAmount == nil, let error = AmountFormatter.entryProblem(field: amount, currency: currency) {
                        Text(error).font(AppTypography.caption).foregroundStyle(.red)
                    }
                    Picker("Category", selection: $category) {
                        ForEach(categoryOptions, id: \.self) { Text($0).tag($0) }
                    }
                    Picker("Account", selection: $account) {
                        Text("None").tag(String?.none)
                        ForEach(accountOptions, id: \.recurringKey) { row in
                            Text(row.recurringLabel).tag(Optional(row.recurringKey))
                        }
                    }
                    TextField("Note", text: $note)
                }
                Section {
                    Toggle("Automatic Entry", isOn: $active)
                    Picker("Repeat", selection: $cadence) {
                        Text("Daily").tag("DAILY")
                        Text("Weekly").tag("WEEKLY")
                        Text("Monthly").tag("MONTHLY")
                    }
                    DatePicker("Next Due", selection: Binding(get: { nextDue }, set: { date in
                        nextDue = date
                        dayOfMonth = RecurringDates.dayOfMonth(date)
                    }), displayedComponents: .date)
                    if cadence == "MONTHLY" {
                        Picker("Day of Month", selection: $dayOfMonth) {
                            ForEach(1 ... 31, id: \.self) { day in Text(day, format: .number).tag(day) }
                        }
                    }
                } footer: {
                    Text("Use this for transactions you want PennyWise to add automatically. The next due date is recorded as shown. Later months use the selected day, or the last day of a shorter month.")
                }
            }
            .navigationTitle(template == nil ? "New Recurring Transaction" : "Edit Recurring Transaction")
            .navigationBarTitleDisplayMode(.inline)
            .interactiveDismissDisabled(saving)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }.disabled(saving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save", action: save)
                        .disabled(saving || merchant.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || (exactAmount ?? 0) <= 0)
                }
            }
            .onAppear(perform: load)
            .alert("Couldn’t save the template", isPresented: $saveError) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("If the schedule changed while you were editing, reopen the template and try again.")
            }
        }
    }

    private func selectCurrency(_ code: String) {
        currency = code
        if !accountOptions.contains(where: { $0.recurringKey == account }) { account = nil }
    }

    private func selectType(_ type: String) {
        transactionType = type
        if !categories.contains(where: { $0.name == category && $0.isIncome == (type == "INCOME") }) {
            category = "Others"
        }
    }

    private func load() {
        categories = facade.getAllCategories()
        accounts = facade.getAllAccounts()
        guard let template else {
            let tomorrow = Calendar.current.date(byAdding: .day, value: 1, to: Date()) ?? Date()
            nextDue = tomorrow
            dayOfMonth = RecurringDates.dayOfMonth(tomorrow)
            return
        }
        merchant = template.merchantName
        let storedAmount = AmountFormatter.ExistingEntry(minorUnits: template.amountMinor, currency: template.currency)
        existingAmount = storedAmount
        amount = storedAmount.text
        currency = template.currency
        transactionType = template.transactionType
        category = template.category
        cadence = template.cadence
        nextDue = RecurringDates.date(template.nextDueDate) ?? Date()
        dayOfMonth = Int(template.dayOfMonth)
        active = template.isActive
        note = template.note ?? ""
        account = accounts.first { $0.bankName == template.bankName && $0.accountLast4 == (template.accountLast4 ?? "") }?.recurringKey
    }

    private func save() {
        guard let exactAmount, exactAmount > 0 else { return }
        let selectedAccount = accountOptions.first { $0.recurringKey == account }
        let row = SharedRecurringTemplateEntity(
            uid: template?.uid ?? UUID().uuidString, merchantName: merchant, amountMinor: exactAmount,
            currency: currency, category: category, transactionType: transactionType, cadence: cadence,
            dayOfMonth: Int32(dayOfMonth), nextDueDate: RecurringDates.iso(nextDue),
            bankName: selectedAccount?.bankName, accountLast4: selectedAccount?.accountLast4,
            note: note.isEmpty ? nil : note, isActive: active, updatedAtEpochMillis: 0
        )
        let revision = template.map { KotlinLong(value: $0.updatedAtEpochMillis) }
        saving = true
        Task {
            defer { saving = false }
            do {
                let saved = try await RecurringTemplates.shared.forLedger(facade: facade)
                    .save(template: row, expectedRevision: revision)
                guard saved.boolValue else {
                    saveError = true
                    return
                }
                onSave()
                dismiss()
            } catch {
                saveError = true
            }
        }
    }
}

private extension SharedAccountItem {
    var recurringKey: String { "\(bankName.utf8.count):\(bankName):\(accountLast4)" }
    var recurringLabel: String { accountLast4.isEmpty ? bankName : "\(bankName) ••\(accountLast4)" }
}

private enum RecurringDates {
    private static func formatter() -> DateFormatter {
        let result = DateFormatter()
        result.calendar = Calendar(identifier: .gregorian)
        result.locale = Locale(identifier: "en_US_POSIX")
        result.timeZone = .current
        result.dateFormat = "yyyy-MM-dd"
        return result
    }

    static func date(_ iso: String) -> Date? { formatter().date(from: iso) }
    static func iso(_ date: Date) -> String { formatter().string(from: date) }
    static func dayOfMonth(_ date: Date) -> Int { Calendar(identifier: .gregorian).component(.day, from: date) }
}
