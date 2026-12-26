import Shared
import SwiftUI

/// Money lent and borrowed: what's owed to me, what I owe, then settled loans.
struct LoansScreen: View {
    @StateObject private var viewModel = LoansViewModel()
    @State private var showingNewLoan = false

    var body: some View {
        List {
            if viewModel.loans.isEmpty {
                EmptyStateView(
                    title: "No Loans Yet",
                    systemImage: "arrow.left.arrow.right",
                    message: "Keep track of money you lent or borrowed, and what has been paid back."
                ) {
                    Button("Add Loan") { showingNewLoan = true }
                        .buttonStyle(.borderedProminent)
                }
                .listRowBackground(Color.clear)
            }

            section("Owed to Me", viewModel.owedToMe)
            section("I Owe", viewModel.iOwe)
            section("Settled", viewModel.settled)
            section("Archived", viewModel.archived)
        }
        .navigationTitle("Loans")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    showingNewLoan = true
                } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Add Loan")
            }
        }
        // Also on the way back from a loan, which may have changed.
        .onAppear { viewModel.loadLoans() }
        .refreshable { viewModel.loadLoans() }
        .sheet(isPresented: $showingNewLoan) {
            NavigationStack {
                AddEditLoanScreen(viewModel: viewModel) { viewModel.loadLoans() }
            }
        }
    }

    @ViewBuilder
    private func section(_ title: LocalizedStringKey, _ loans: [SharedLoanItem]) -> some View {
        if !loans.isEmpty {
            Section(title) {
                ForEach(loans) { loan in
                    NavigationLink {
                        LoanDetailScreen(loanId: loan.id, facade: viewModel.facade)
                    } label: {
                        LoanSummaryRow(loan: loan)
                    }
                }
            }
        }
    }
}

/// One loan at a glance: who it's with, what's left, and when it was made.
struct LoanSummaryRow: View {
    let loan: SharedLoanItem
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: AppSpacing.xs))
            : AnyLayout(HStackLayout(alignment: .firstTextBaseline))
        layout {
            VStack(alignment: .leading, spacing: 2) {
                Text(loan.personName)
                    .font(AppTypography.body)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? 3 : 1)
                Text(LoanLabels.subtitle(loan))
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            }
            if !dynamicTypeSize.isAccessibilitySize { Spacer(minLength: AppSpacing.sm) }
            if loan.isSettled {
                MoneyText(minorUnits: loan.amountMinor, currency: loan.currency)
                    .font(AppTypography.amountSmall)
                    .foregroundStyle(.secondary)
            } else {
                MoneyText(minorUnits: loan.remainingMinor, currency: loan.currency, suffix: loan.paymentCount > 0 ? String(localized: " left") : "")
                    .font(AppTypography.amountSmall)
                    .foregroundStyle(loan.isLent ? AppColors.income : AppColors.expense)
            }
        }
        .padding(.vertical, AppSpacing.xs)
        .accessibilityElement(children: .combine)
    }
}

enum LoanLabels {
    /// "Lent 3 Nov 2026", "Borrowed 3 Nov 2026" or "Settled 9 Nov 2026".
    static func subtitle(_ loan: SharedLoanItem) -> String {
        if loan.isSettled {
            let day = loan.lastPaymentEpochMillis?.int64Value ?? loan.occurredAtEpochMillis
            return String(localized: "Settled \(Date(epochMillis: day).formatted(date: .abbreviated, time: .omitted))")
        }
        return madeLabel(loan)
    }

    /// "Lent 3 Nov 2026" or "Borrowed 3 Nov 2026": when the money changed hands.
    static func madeLabel(_ loan: SharedLoanItem) -> String {
        let date = Date(epochMillis: loan.occurredAtEpochMillis).formatted(date: .abbreviated, time: .omitted)
        return loan.isLent ? String(localized: "Lent \(date)") : String(localized: "Borrowed \(date)")
    }
}
