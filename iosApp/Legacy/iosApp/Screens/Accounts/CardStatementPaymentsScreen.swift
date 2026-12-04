import Shared
import SwiftUI

struct CardStatementPaymentsScreen: View {
    let facade: PennyWiseSharedFacade
    let bankName: String
    let last4: String
    let currency: String

    @ObservedObject private var appLock = AppLockManager.shared
    @ObservedObject private var profiles = LocalProfilesStore.shared
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @State private var statement: SharedCardStatementStatus?
    @State private var loaded = false
    @State private var statementError = false
    @State private var candidates: [SharedCardStatementPaymentCandidate]?
    @State private var candidateError = false
    @State private var query = ""
    @State private var revision = UUID()
    @State private var statementRequest = UUID()
    @State private var review: PaymentReview?
    @State private var removing: SharedCardStatementLinkedPayment?
    @State private var busy = false
    @State private var feedback: String?

    private struct PaymentReview: Identifiable {
        let candidate: SharedCardStatementPaymentCandidate
        let cardID: Int64
        let statementDate: Int64
        var id: Int64 { candidate.debit.transactionId }
    }

    private struct CandidateLookup: Equatable {
        let cardID: Int64?
        let statementDate: Int64?
        let hasRemaining: Bool
        let query: String
        let revision: UUID
    }

    private var lookup: CandidateLookup {
        CandidateLookup(cardID: statement?.cardId?.int64Value,
                        statementDate: statement?.statementDateEpochMillis?.int64Value,
                        hasRemaining: (statement?.remainingMinor?.int64Value ?? 0) > 0,
                        query: query.trimmingCharacters(in: .whitespacesAndNewlines),
                        revision: revision)
    }

    private var canReadLedger: Bool {
        !appLock.isLocked && profiles.activeProfile.id == facade.profileId &&
            facade.isCurrentProfileScope && !LocalProfilePreferences.isErasePending(facade.profileId)
    }

    var body: some View {
        List {
            if let statement {
                let day = statement.statementDateEpochMillis?.int64Value
                if let day, let amount = statement.statementAmountMinor?.int64Value {
                    statementSection(statement, amount: amount, day: day)
                } else {
                    missingStatement
                }
                linkedPayments(statement, latestDay: day)
                if lookup.hasRemaining, let cardID = lookup.cardID, let day {
                    candidatesSection(cardID: cardID, day: day)
                }
            } else if statementError {
                Section {
                    Button("Retry Loading Statement") { Task { await refresh() } }
                }
            } else if loaded {
                missingStatement
            } else {
                ProgressView()
            }
        }
        .navigationTitle("Statement Payments")
        .navigationBarTitleDisplayMode(.inline)
        .modifier(CardPaymentPrivacyCover())
        .task(id: canReadLedger) {
            guard canReadLedger else { return }
            await refresh()
        }
        .task(id: lookup) { await loadCandidates(lookup) }
        .refreshable { await refresh() }
        .onChange(of: canReadLedger) { visible in
            guard !visible else { return }
            review = nil
            removing = nil
            candidates = nil
            statement = nil
            loaded = false
            feedback = nil
        }
        .sheet(item: $review, onDismiss: {
            if !busy { revision = UUID() }
        }) { review in
            CardPaymentReviewSheet(candidate: review.candidate, currency: currency, statementDate: review.statementDate) {
                try await link(review, counterpart: $0)
            }
        }
        .confirmationDialog("Unlink this payment?", isPresented: Binding(
            get: { removing != nil },
            set: { if !$0 { removing = nil } }
        ), titleVisibility: .visible, presenting: removing) { payment in
            Button("Unlink Payment", role: .destructive) { Task { await unlink(payment) } }
        }
        .alert("Statement Payments", isPresented: Binding(
            get: { feedback != nil },
            set: { if !$0 { feedback = nil } }
        )) {
            Button("OK", role: .cancel) { feedback = nil }
        } message: {
            Text(feedback ?? "")
        }
    }

    private var missingStatement: some View {
        Section {
            Text("Enter the latest statement in Card Schedule & Limit to match a payment.")
                .foregroundStyle(.secondary)
        }
    }

    private func statementSection(_ statement: SharedCardStatementStatus, amount: Int64, day: Int64) -> some View {
        Section("Latest Statement") {
            LabeledContent("Statement date") { civilDay(day) }
            if let due = statement.dueDateEpochMillis?.int64Value {
                LabeledContent("Payment due") { civilDay(due) }
            }
            LabeledContent("Statement amount") { MoneyText(minorUnits: amount, currency: currency) }
            LabeledContent("Paid toward statement") { MoneyText(minorUnits: statement.paidMinor, currency: currency) }
            if let remaining = statement.remainingMinor?.int64Value {
                LabeledContent("Remaining") {
                    MoneyText(minorUnits: remaining, currency: currency)
                        .foregroundStyle(statement.isOverdue && !amountsHidden ? .red : .primary)
                }
            }
            if statement.isOverdue {
                Label("Overdue", systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.orange)
                    .hiddenWhileAmountsHidden()
            }
            if statement.isPartial {
                Text("Payment records for this statement are incomplete.")
                    .foregroundStyle(.secondary)
            }
        }
    }

    @ViewBuilder
    private func linkedPayments(_ statement: SharedCardStatementStatus, latestDay: Int64?) -> some View {
        let latest = statement.linkedPayments.filter { $0.statementDateEpochMillis == latestDay }
        let earlier = statement.linkedPayments.filter { $0.statementDateEpochMillis != latestDay }
        if !latest.isEmpty {
            Section("Linked Payments") {
                ForEach(latest, id: \.debit.transactionId) { payment in linkedPaymentRow(payment, showStatement: false) }
            }
        }
        if !earlier.isEmpty {
            Section("Earlier Statement Payments") {
                ForEach(earlier, id: \.debit.transactionId) { payment in linkedPaymentRow(payment, showStatement: true) }
            }
        }
    }

    private func linkedPaymentRow(_ payment: SharedCardStatementLinkedPayment, showStatement: Bool) -> some View {
        NavigationLink {
            TransactionDetailView(transactionId: payment.debit.transactionId, facade: facade) {
                Task { await refresh() }
            }
        } label: {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                CardPaymentRow(transaction: payment.debit, currency: currency)
                if let receipt = payment.counterpart {
                    Text("Card receipt on \(Date(epochMillis: receipt.occurredAtEpochMillis), format: .dateTime.month(.abbreviated).day())")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                if showStatement {
                    Text("Statement on \(CardStatementDate.local(payment.statementDateEpochMillis), format: .dateTime.year().month(.abbreviated).day())")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .swipeActions(allowsFullSwipe: false) {
            Button(role: .destructive) {
                removing = payment
            } label: {
                Label("Unlink", systemImage: "link.badge.minus")
            }
            .disabled(busy)
        }
        .accessibilityAction(named: Text("Unlink")) { if !busy { removing = payment } }
    }

    private func candidatesSection(cardID: Int64, day: Int64) -> some View {
        Section {
            TextField("Find a payment by merchant", text: $query)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            if candidateError {
                Button("Retry Loading Payments") { revision = UUID() }
            } else if let candidates {
                if candidates.isEmpty {
                    Text("No eligible payments found.")
                        .foregroundStyle(.secondary)
                }
                ForEach(candidates, id: \.debit.transactionId) { candidate in
                    Button {
                        review = PaymentReview(candidate: candidate, cardID: cardID, statementDate: day)
                    } label: {
                        CardPaymentRow(transaction: candidate.debit, currency: currency)
                    }
                    .disabled(busy)
                }
            } else {
                ProgressView()
            }
        } header: {
            Text("Match an Existing Payment")
        } footer: {
            Text("Choose the expense from the account you paid from. You can include a matching card receipt if your bank sent one.")
        }
    }

    private func civilDay(_ day: Int64) -> some View {
        Text(CardStatementDate.local(day), format: .dateTime.year().month(.abbreviated).day())
    }

    @MainActor private func refresh() async {
        guard canReadLedger else { return }
        let request = UUID()
        statementRequest = request
        do {
            let latest = try await facade.readCardStatementStatus(bankName: bankName, cardLast4: last4, currency: currency)
            guard canReadLedger, statementRequest == request, !Task.isCancelled else { return }
            statement = latest
            statementError = false
            loaded = true
            revision = UUID()
        } catch {
            guard canReadLedger, statementRequest == request, !Task.isCancelled else { return }
            statement = nil
            statementError = true
            loaded = true
        }
    }

    @MainActor private func loadCandidates(_ request: CandidateLookup) async {
        candidates = nil
        candidateError = false
        guard canReadLedger, request.hasRemaining, let cardID = request.cardID, let day = request.statementDate else { return }
        do {
            if !request.query.isEmpty { try await Task.sleep(for: .milliseconds(250)) }
            let result = try await facade.readCardStatementPaymentCandidates(cardId: cardID, statementDateEpochMillis: day,
                                                                           query: request.query)
            guard canReadLedger, !Task.isCancelled, lookup == request else { return }
            candidates = result
        } catch {
            guard canReadLedger, !Task.isCancelled, lookup == request else { return }
            candidateError = true
        }
    }

    @MainActor private func link(_ review: PaymentReview, counterpart: Int64?) async throws {
        guard canReadLedger else { throw CardPaymentUIError.unavailable }
        busy = true
        defer { busy = false }
        try await facade.linkCardStatementPayment(cardId: review.cardID, statementDateEpochMillis: review.statementDate,
                                                 transactionId: review.id, expectedAmountMinor: review.candidate.debit.amountMinor,
                                                 counterpartTransactionId: counterpart.map { KotlinLong(value: $0) })
        await refresh()
    }

    @MainActor private func unlink(_ payment: SharedCardStatementLinkedPayment) async {
        guard canReadLedger, !busy, let id = statement?.cardId?.int64Value else { return }
        busy = true
        defer { busy = false }
        do {
            let unlinked = try await facade.unlinkCardStatementPayment(cardId: id, transactionId: payment.debit.transactionId)
            if !unlinked.boolValue {
                feedback = String(localized: "That payment is no longer linked.")
            }
        } catch {
            feedback = String(localized: "Couldn’t unlink this payment. Try again.")
        }
        await refresh()
    }
}

private struct CardPaymentRow: View {
    let transaction: SharedCardPaymentTransaction
    let currency: String

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                MaskedText(transaction.merchantName)
                    .foregroundStyle(.primary)
                Text(Date(epochMillis: transaction.occurredAtEpochMillis), format: .dateTime.year().month(.abbreviated).day())
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            Spacer()
            MoneyText(minorUnits: transaction.amountMinor, currency: currency)
                .foregroundStyle(.primary)
        }
        .accessibilityElement(children: .combine)
    }
}

private struct CardPaymentReviewSheet: View {
    let candidate: SharedCardStatementPaymentCandidate
    let currency: String
    let statementDate: Int64
    let onConfirm: (Int64?) async throws -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var counterpart: Int64?
    @State private var saving = false
    @State private var feedback: String?

    var body: some View {
        NavigationStack {
            Form {
                Section("Payment") {
                    CardPaymentRow(transaction: candidate.debit, currency: currency)
                    LabeledContent("Statement date") {
                        Text(CardStatementDate.local(statementDate), format: .dateTime.year().month(.abbreviated).day())
                    }
                }
                if !candidate.possibleCounterparts.isEmpty {
                    Section {
                        Picker("Matching card receipt", selection: $counterpart) {
                            Text("None Selected").tag(nil as Int64?)
                            ForEach(candidate.possibleCounterparts, id: \.transactionId) { receipt in
                                HStack {
                                    MaskedText(receipt.merchantName)
                                    Text(Date(epochMillis: receipt.occurredAtEpochMillis), format: .dateTime.month(.abbreviated).day())
                                }
                                .tag(Optional(receipt.transactionId))
                            }
                        }
                    } footer: {
                        Text("Select the receipt only if it confirms this same payment.")
                    }
                }
                if let feedback { Text(feedback).foregroundStyle(.red) }
            }
            .navigationTitle("Review Card Payment")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .disabled(saving)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Link Payment") { Task { await confirm() } }
                        .disabled(saving)
                }
            }
            .disabled(saving)
        }
        .interactiveDismissDisabled(saving)
        .modifier(CardPaymentPrivacyCover())
    }

    @MainActor private func confirm() async {
        guard !saving else { return }
        saving = true
        defer { saving = false }
        do {
            try await onConfirm(counterpart)
            dismiss()
        } catch {
            feedback = String(localized: "Couldn’t link this payment. Review the current statement and try again.")
        }
    }
}

private enum CardPaymentUIError: Error { case unavailable }

struct CardPaymentPrivacyCover: ViewModifier {
    @Environment(\.scenePhase) private var phase
    @ObservedObject private var lock = AppLockManager.shared

    func body(content: Content) -> some View {
        let covered = lock.isLocked || (lock.appLockEnabled && phase != .active)
        return content
            .accessibilityHidden(covered)
            .allowsHitTesting(!covered)
            .overlay {
                if covered { Rectangle().fill(.background).ignoresSafeArea() }
            }
    }
}
