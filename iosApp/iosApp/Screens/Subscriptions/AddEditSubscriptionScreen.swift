import Shared
import SwiftUI

struct AddEditSubscriptionScreen: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    @ObservedObject var viewModel: SubscriptionsViewModel
    var editingSubscription: SharedSubscriptionItem?
    var onSave: () -> Void

    @Environment(\.dismiss) private var dismiss

    @State private var merchantName = ""
    @State private var amountText = ""
    @State private var selectedCategory: String?
    // Starts at the display currency for a new subscription; an edit loads
    // the subscription's own currency so saving never re-tags it.
    @State private var selectedCurrency = CurrencyManager.shared.displayCurrency
    @State private var hasNextPayment = false
    @State private var nextPayment = Calendar.current.startOfDay(for: Date())
    /// The stored date as loaded, so saving an edit that leaves it alone writes it back as is.
    @State private var storedNextPayment: Date?
    @State private var existingAmount: AmountFormatter.ExistingEntry?
    @State private var saveError = false
    @State private var billingCycle = BillingCycleOption.manual
    @State private var automaticallyMatch = false
    @State private var direction = "EXPENSE"

    private var isEditing: Bool { editingSubscription != nil }
    private var isIncome: Bool { direction == "INCOME" }
    private var directionSelection: Binding<String> {
        Binding(get: { direction }, set: { newValue in
            direction = newValue
            if newValue == "INCOME" {
                automaticallyMatch = false
                if billingCycle == .manual { billingCycle = .monthly }
            }
        })
    }

    var body: some View {
        Form {
            subscriptionInfoSection
            nextPaymentSection
            categorySection
        }
        .navigationTitle(isEditing ? "Edit Subscription" : "New Subscription")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button(isEditing ? "Save" : "Create") { save() }
                    .disabled(!isValid)
            }
        }
        .onAppear {
            viewModel.loadCategories()
            if let subscription = editingSubscription {
                merchantName = subscription.merchantName
                let amount = AmountFormatter.ExistingEntry(minorUnits: subscription.amountMinor, currency: subscription.currency)
                existingAmount = amount
                amountText = amount.text
                selectedCategory = subscription.category
                selectedCurrency = subscription.currency
                direction = subscription.direction
                billingCycle = BillingCycleOption(rawValue: subscription.billingCadence ?? "") ?? .manual
                automaticallyMatch = subscription.automaticallyMatch
                if let millis = subscription.nextPaymentEpochMillis {
                    hasNextPayment = true
                    nextPayment = Date(epochMillis: millis.int64Value)
                    storedNextPayment = nextPayment
                }
            }
        }
        .alert("Couldn’t save the subscription", isPresented: $saveError) {
            Button("OK", role: .cancel) {}
        }
    }

    // MARK: - Sections

    private var subscriptionInfoSection: some View {
        Section("Subscription Info") {
            Picker("Direction", selection: directionSelection) {
                Text("Expense").tag("EXPENSE")
                Text("Income").tag("INCOME")
            }
            TextField(isIncome ? "Income Source" : "Service Name", text: $merchantName)
            HStack {
                Picker("Currency", selection: $selectedCurrency) {
                    ForEach(CurrencyPickerScreen.currencies.map(\.code), id: \.self) { Text($0).tag($0) }
                }
                .labelsHidden()
                .fixedSize()
                TextField("Amount", text: $amountText)
                    .keyboardType(.decimalPad)
            }
            if amountMinor == nil,
               let problem = AmountFormatter.entryProblem(field: amountText, currency: selectedCurrency) {
                Text(problem)
                    .font(.footnote)
                    .foregroundStyle(.red)
            }
        }
    }

    private var nextPaymentSection: some View {
        Section {
            if !isIncome { Toggle("Next Payment", isOn: $hasNextPayment.animation()) }
            if isIncome || hasNextPayment {
                DatePicker(isIncome ? "Expected Date" : "Due", selection: $nextPayment, displayedComponents: .date)
                Picker("Billing Cycle", selection: $billingCycle) {
                    ForEach(BillingCycleOption.allCases) { cycle in
                        Text(isIncome && cycle == .manual ? "One Time" : cycle.label).tag(cycle)
                    }
                }
                if !isIncome && billingCycle != .manual {
                    Toggle("Match Exact Charges Automatically", isOn: $automaticallyMatch)
                }
            }
        } footer: {
            if isIncome {
                Text("Payday Projection uses the expected date. Record the deposit when you receive it.")
            } else if hasNextPayment && billingCycle != .manual {
                Text("An exact posted charge near its due date can advance this bill. Different prices are reviewed in Subscriptions.")
            } else {
                Text("A payment due in the next 30 days shows on Home.")
            }
        }
    }

    private var categorySection: some View {
        Section("Category") {
            if viewModel.categories.isEmpty {
                Text("Loading categories...")
                    .foregroundStyle(.secondary)
            } else {
                ForEach(viewModel.categories, id: \.self) { category in
                    Button {
                        if selectedCategory == category {
                            selectedCategory = nil
                        } else {
                            selectedCategory = category
                        }
                    } label: {
                        HStack {
                            Circle()
                                .fill(AppColors.categoryColor(for: category))
                                .frame(width: 10, height: 10)
                            Text(category)
                                .foregroundStyle(.primary)
                            Spacer()
                            if selectedCategory == category {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(ThemeManager.shared.accentColor)
                            }
                        }
                    }
                    // A primary label, so a selectable row doesn't read as a link.
                    .tint(.primary)
                }
            }
        }
    }

    // MARK: - Helpers

    private var isValid: Bool {
        !merchantName.trimmingCharacters(in: .whitespaces).isEmpty &&
        (amountMinor ?? 0) > 0
    }

    private var amountMinor: Int64? {
        existingAmount?.unchangedMinorUnits(field: amountText, currency: selectedCurrency)
            ?? AmountFormatter.minorUnits(field: amountText, currency: selectedCurrency)
    }

    /// The chosen day's first instant in the device calendar, so a bill due today counts as today.
    /// An untouched date keeps its stored instant: re-deriving it in another time zone would move it
    /// a day.
    private var nextPaymentDay: Date? {
        guard isIncome || hasNextPayment else { return nil }
        if let storedNextPayment, storedNextPayment == nextPayment { return storedNextPayment }
        return Calendar.current.startOfDay(for: nextPayment)
    }

    private func save() {
        let currency = selectedCurrency
        guard isValid, let amountMinor else { return }
        let cadence = (isIncome || hasNextPayment) && billingCycle != .manual ? billingCycle.rawValue : nil

        let saved: Bool
        if let existing = editingSubscription {
            saved = viewModel.updateSubscription(
                id: existing.id,
                merchantName: merchantName.trimmingCharacters(in: .whitespaces),
                amountMinor: amountMinor,
                category: selectedCategory,
                currency: currency,
                nextPayment: nextPaymentDay,
                billingCadence: cadence,
                automaticallyMatch: !isIncome && cadence != nil && automaticallyMatch,
                expectedUpdatedAt: existing.updatedAtEpochMillis,
                direction: direction
            )
        } else {
            saved = viewModel.createSubscription(
                merchantName: merchantName.trimmingCharacters(in: .whitespaces),
                amountMinor: amountMinor,
                category: selectedCategory,
                currency: currency,
                nextPayment: nextPaymentDay,
                billingCadence: cadence,
                automaticallyMatch: !isIncome && cadence != nil && automaticallyMatch,
                direction: direction
            )
        }
        guard saved else {
            saveError = true
            return
        }
        onSave()
        dismiss()
    }
}
