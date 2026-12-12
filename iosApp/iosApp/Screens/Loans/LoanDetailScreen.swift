import Shared
import SwiftUI

/// One loan: what's left, Record Payment, and everything paid back.
struct LoanDetailScreen: View {
    let loanId: Int64
    @StateObject private var viewModel: LoansViewModel
    @State private var showingPayment = false
    @State private var showingEdit = false
    @State private var showingDelete = false
    @State private var error: String?
    @State private var loaded = false
    @Environment(\.dismiss) private var dismiss

    init(loanId: Int64, facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        self.loanId = loanId
        _viewModel = StateObject(wrappedValue: LoansViewModel(facade: facade))
    }

    var body: some View {
        Group {
            if let loan = viewModel.loan {
                content(loan)
            } else if loaded {
                EmptyStateView(title: "Loan Not Found", systemImage: "arrow.left.arrow.right", message: "It may have been deleted.") {}
            } else {
                ProgressView()
            }
        }
        .navigationTitle(viewModel.loan?.personName ?? String(localized: "Loan"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let loan = viewModel.loan {
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Button {
                            showingEdit = true
                        } label: {
                            Label("Edit", systemImage: "pencil")
                        }
                        Button {
                            toggleArchive(loan)
                        } label: {
                            Label(loan.isArchived ? "Restore" : "Archive", systemImage: loan.isArchived ? "arrow.uturn.backward" : "archivebox")
                        }
                        Button(role: .destructive) {
                            showingDelete = true
                        } label: {
                            Label("Delete", systemImage: "trash")
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                    .accessibilityLabel("More")
                }
            }
        }
        .onAppear {
            viewModel.loadLoan(id: loanId)
            loaded = true
        }
        .sheet(isPresented: $showingPayment) {
            if let loan = viewModel.loan {
                NavigationStack {
                    RecordLoanPaymentSheet(loan: loan, viewModel: viewModel)
                }
            }
        }
        .sheet(isPresented: $showingEdit) {
            if let loan = viewModel.loan {
                NavigationStack {
                    AddEditLoanScreen(
                        viewModel: viewModel,
                        editing: loan,
                        firstPayment: viewModel.payments.map(\.occurredAtEpochMillis).min().map { Date(epochMillis: $0) }
                    ) { viewModel.loadLoan(id: loanId) }
                }
            }
        }
        .alert("Delete Loan?", isPresented: $showingDelete) {
            Button("Delete", role: .destructive) {
                guard let loan = viewModel.loan else { return }
                if let problem = viewModel.delete(loan) { error = problem } else { dismiss() }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This deletes the loan, its payments and any recorded bill shares.")
        }
        .alert("Couldn't Update Loan", isPresented: Binding(
            get: { error != nil },
            set: { if !$0 { error = nil } }
        )) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }

    private func content(_ loan: SharedLoanItem) -> some View {
        List {
            Section {
                summary(loan)
            } footer: {
                if let note = loan.note {
                    MaskedText(note)
                }
            }

            Section("History") {
                ForEach(viewModel.payments) { payment in
                    linkedPaymentRow(payment)
                    .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                        Button(role: .destructive) {
                            error = viewModel.deletePayment(payment)
                        } label: {
                            Label("Delete", systemImage: "trash")
                        }
                        if payment.transactionId != nil {
                            Button {
                                unlink(payment)
                            } label: {
                                Label("Unlink", systemImage: "link.badge.minus")
                            }
                            .tint(.indigo)
                        }
                    }
                }
                historyRow(
                    title: day(loan.occurredAtEpochMillis),
                    subtitle: loan.isLent ? String(localized: "Lent") : String(localized: "Borrowed"),
                    amountMinor: loan.amountMinor,
                    currency: loan.currency,
                    sign: ""
                )
            }
            BillShareSection(context: .loan(loan), facade: viewModel.facade)
        }
    }

    private func toggleArchive(_ loan: SharedLoanItem) {
        Task {
            do {
                error = try await viewModel.facade.billSharing()
                    .archiveLoan(loanId: loan.id, archived: !loan.isArchived)
                viewModel.loadLoan(id: loanId)
            } catch {
                self.error = String(localized: "Couldn’t update the loan.")
            }
        }
    }

    @ViewBuilder
    private func linkedPaymentRow(_ payment: SharedLoanPaymentItem) -> some View {
        if let source = payment.transactionId {
            NavigationLink {
                TransactionDetailView(
                    transactionId: source.int64Value, facade: viewModel.facade,
                    onUpdate: { viewModel.loadLoan(id: loanId) }
                )
            } label: {
                paymentRow(payment)
            }
            .accessibilityHint("Opens the linked transaction")
        } else {
            paymentRow(payment)
        }
    }

    private func paymentRow(_ payment: SharedLoanPaymentItem) -> some View {
        historyRow(
            title: day(payment.occurredAtEpochMillis),
            subtitle: payment.note ?? String(localized: "Paid back"),
            amountMinor: payment.amountMinor,
            currency: payment.currency,
            sign: "\u{2212} "
        )
    }

    private func unlink(_ payment: SharedLoanPaymentItem) {
        Task {
            do {
                error = try await viewModel.planning.unlinkLoanRepayment(id: payment.id)
                viewModel.loadLoan(id: loanId)
            } catch {
                self.error = String(localized: "Couldn’t unlink the transaction.")
            }
        }
    }

    private func summary(_ loan: SharedLoanItem) -> some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text(loan.isLent ? "Owed to me" : "I owe")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                MoneyText(minorUnits: loan.remainingMinor, currency: loan.currency)
                    .font(AppTypography.amountLarge)
                // Until something is paid back, what's left is the whole amount.
                if loan.paidMinor > 0 {
                    MoneyText(minorUnits: loan.amountMinor, currency: loan.currency, wording: .ofTotal)
                        .font(AppTypography.body)
                        .foregroundStyle(.secondary)
                }
            }

            if loan.isSettled {
                Label("Settled", systemImage: "checkmark.seal.fill")
                    .font(AppTypography.caption)
                    .foregroundStyle(AppColors.income)
            } else {
                if loan.paidMinor > 0 {
                    MoneyText(minorUnits: loan.paidMinor, currency: loan.currency, suffix: String(localized: " paid back"))
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                }
                Button {
                    showingPayment = true
                } label: {
                    Label("Record Payment", systemImage: "plus")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
            }
        }
        .padding(.vertical, AppSpacing.sm)
    }

    private func day(_ millis: Int64) -> String {
        Date(epochMillis: millis).formatted(date: .abbreviated, time: .omitted)
    }

    private func historyRow(title: String, subtitle: String, amountMinor: Int64, currency: String, sign: String) -> some View {
        HStack(alignment: .firstTextBaseline) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(AppTypography.body)
                MaskedText(subtitle)
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: AppSpacing.sm)
            MoneyText(minorUnits: amountMinor, currency: currency, prefix: sign)
                .font(AppTypography.amountSmall)
                .fixedSize()
        }
        .accessibilityElement(children: .combine)
    }
}
