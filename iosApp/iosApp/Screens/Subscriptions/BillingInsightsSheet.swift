import Shared
import SwiftUI

enum BillingCycleOption: String, CaseIterable, Identifiable {
    case manual = ""
    case weekly = "WEEKLY"
    case monthly = "MONTHLY"
    case quarterly = "QUARTERLY"
    case semiannual = "SEMI_ANNUAL"
    case annual = "ANNUAL"

    var id: Self { self }

    var label: LocalizedStringKey {
        switch self {
        case .manual: return "Manual"
        case .weekly: return "Weekly"
        case .monthly: return "Monthly"
        case .quarterly: return "Quarterly"
        case .semiannual: return "Every Six Months"
        case .annual: return "Annual"
        }
    }
}

enum BillingInsight: Identifiable {
    case payment(SubscriptionPaymentReview)
    case suggestion(SubscriptionSuggestion)

    var id: String {
        switch self {
        case .payment(let review): return "payment-\(review.subscriptionId)-\(review.charge.id)"
        case .suggestion(let suggestion): return "suggestion-\(suggestion.key)"
        }
    }

    var title: LocalizedStringKey {
        switch self {
        case .payment(let review): return review.priceChanged ? "Review New Price" : "Review Payment"
        case .suggestion: return "Suggested Subscription"
        }
    }
}

struct BillingInsightsSheet: View {
    let insight: BillingInsight
    @ObservedObject var viewModel: SubscriptionsViewModel
    @Environment(\.dismiss) private var dismiss
    @State private var saving = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            List {
                switch insight {
                case .payment(let payment):
                    paymentContent(payment)
                case .suggestion(let suggestion):
                    suggestionContent(suggestion)
                }
            }
            .navigationTitle(insight.title)
            .navigationBarTitleDisplayMode(.inline)
            .interactiveDismissDisabled(saving)
            .disabled(saving)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
            .alert("Couldn’t Update Subscription", isPresented: Binding(
                get: { error != nil }, set: { if !$0 { error = nil } }
            )) {
                Button("OK", role: .cancel) {}
            } message: {
                if let error { Text(error) }
            }
        }
    }

    @ViewBuilder
    private func paymentContent(_ payment: SubscriptionPaymentReview) -> some View {
        Section {
            MaskedText(payment.merchantName).font(AppTypography.headline)
            LabeledContent("Due", value: date(payment.scheduledAt))
            LabeledContent("Tracked Price") {
                MoneyText(minorUnits: payment.previousAmountMinor, currency: payment.charge.currency)
            }
            LabeledContent("Posted Charge") {
                MoneyText(minorUnits: payment.charge.amountMinor, currency: payment.charge.currency)
            }
            chargeLink(payment.charge)
        }
        Section {
            if payment.priceChanged {
                Button("Update Price and Mark Paid") {
                    save { try await viewModel.confirm(payment, updatePrice: true) }
                }
                Button("Keep Price and Mark Paid") {
                    save { try await viewModel.confirm(payment, updatePrice: false) }
                }
            } else {
                Button("Mark Paid") {
                    save { try await viewModel.confirm(payment, updatePrice: false) }
                }
            }
        } footer: {
            Text("Use this posted charge to complete the scheduled payment.")
        }
    }

    @ViewBuilder
    private func suggestionContent(_ suggestion: SubscriptionSuggestion) -> some View {
        let latest = suggestion.latest
        Section {
            MaskedText(latest.merchantName).font(AppTypography.headline)
            if let cycle = BillingCycleOption(rawValue: suggestion.cadence) {
                LabeledContent("Billing Cycle") { Text(cycle.label) }
            }
            LabeledContent("Track At") {
                MoneyText(minorUnits: latest.amountMinor, currency: latest.currency)
            }
            if suggestion.minimumMinor != suggestion.maximumMinor {
                LabeledContent("Observed Range") {
                    HStack(spacing: 0) {
                        MoneyText(minorUnits: suggestion.minimumMinor, currency: latest.currency, suffix: " – ")
                        MoneyText(minorUnits: suggestion.maximumMinor, currency: latest.currency)
                    }
                }
            }
            LabeledContent("Next Payment", value: date(suggestion.nextDueEpochMillis))
        }
        Section("Posted Charges") {
            ForEach(suggestion.charges.reversed(), id: \.id) { charge in
                chargeLink(charge)
            }
        }
        Section {
            Button("Track Subscription") { save { try await viewModel.track(suggestion) } }
        }
    }

    private func chargeLink(_ charge: SubscriptionCharge) -> some View {
        NavigationLink {
            TransactionDetailView(transactionId: charge.id, facade: viewModel.facade)
        } label: {
            HStack {
                Text(date(charge.occurredAtEpochMillis))
                Spacer()
                MoneyText(minorUnits: charge.amountMinor, currency: charge.currency)
            }
        }
    }

    private func date(_ millis: Int64) -> String {
        Date(epochMillis: millis).formatted(date: .abbreviated, time: .omitted)
    }

    private func save(_ action: @escaping () async throws -> String?) {
        guard !saving else { return }
        saving = true
        Task {
            defer { saving = false }
            do {
                if let problem = try await action() {
                    error = problem
                } else {
                    dismiss()
                }
            } catch {
                self.error = String(localized: "Couldn’t update this subscription.")
            }
        }
    }
}
