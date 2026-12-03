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

    private var isEditing: Bool { editingSubscription != nil }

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
            TextField("Service Name", text: $merchantName)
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
            Toggle("Next Payment", isOn: $hasNextPayment.animation())
            if hasNextPayment {
                DatePicker("Due", selection: $nextPayment, displayedComponents: .date)
            }
        } footer: {
            Text("A payment due in the next 30 days shows on Home.")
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
        guard hasNextPayment else { return nil }
        if let storedNextPayment, storedNextPayment == nextPayment { return storedNextPayment }
        return Calendar.current.startOfDay(for: nextPayment)
    }

    private func save() {
        let currency = selectedCurrency
        guard isValid, let amountMinor else { return }

        let saved: Bool
        if let existing = editingSubscription {
            saved = viewModel.updateSubscription(
                id: existing.id,
                merchantName: merchantName.trimmingCharacters(in: .whitespaces),
                amountMinor: amountMinor,
                category: selectedCategory,
                currency: currency,
                nextPayment: nextPaymentDay
            )
        } else {
            saved = viewModel.createSubscription(
                merchantName: merchantName.trimmingCharacters(in: .whitespaces),
                amountMinor: amountMinor,
                category: selectedCategory,
                currency: currency,
                nextPayment: nextPaymentDay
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
