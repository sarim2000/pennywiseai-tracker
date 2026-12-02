import Shared
import SwiftUI

/// Money paid out that someone pays back: what is still owed, per currency, and each expense
/// waiting or paid back. Swipe a row to change it; tap it for its details.
struct ReimbursementsScreen: View {
    @StateObject private var viewModel = ReimbursementsViewModel()
    @State private var error: String?

    var body: some View {
        List {
            // Nothing to show and the last read failed: say so, not that there is nothing.
            if viewModel.loadFailed && viewModel.waiting.isEmpty && viewModel.paidBack.isEmpty {
                EmptyStateView(
                    title: "Couldn't Load Reimbursements",
                    systemImage: "exclamationmark.triangle",
                    message: "Pull down to try again."
                )
                .listRowBackground(Color.clear)
            } else if viewModel.loaded && viewModel.waiting.isEmpty && viewModel.paidBack.isEmpty {
                EmptyStateView(
                    title: "No Reimbursements",
                    systemImage: "clock.arrow.circlepath",
                    message: "Mark an expense as reimbursable from its details to keep track of money you're owed, like a work expense."
                )
                .listRowBackground(Color.clear)
            } else {
                if viewModel.loadFailed {
                    Section {
                        Label("Couldn't refresh. Pull down to try again.", systemImage: "exclamationmark.triangle")
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                    }
                }

                if !viewModel.owed.isEmpty {
                    Section {
                        owedSummary
                    } footer: {
                        Text("Marking an expense doesn't change how it counts, and marking it paid back adds no "
                            + "income: the money you get back is its own transaction.")
                    }
                }

                if !viewModel.waiting.isEmpty {
                    Section("Waiting") {
                        ForEach(viewModel.waiting, id: \.transactionId) { row in
                            link(row)
                                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                    Button {
                                        error = viewModel.set(row, to: .reimbursed)
                                    } label: {
                                        Label("Paid Back", systemImage: "checkmark.circle")
                                    }
                                    .tint(.green)
                                }
                        }
                    }
                }

                if !viewModel.paidBack.isEmpty {
                    Section("Paid Back") {
                        ForEach(viewModel.paidBack, id: \.transactionId) { row in
                            link(row)
                                .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                    Button {
                                        error = viewModel.set(row, to: .pending)
                                    } label: {
                                        Label("Not Paid", systemImage: "arrow.uturn.backward")
                                    }
                                    .tint(.orange)
                                }
                        }
                    }
                }
            }
        }
        .navigationTitle("Reimbursements")
        .navigationBarTitleDisplayMode(.inline)
        // Also on the way back from a transaction, which may have changed.
        .onAppear { viewModel.load() }
        .refreshable { viewModel.load() }
        .alert("Couldn't Update", isPresented: Binding(
            get: { error != nil },
            set: { if !$0 { error = nil } }
        )) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }

    private var owedSummary: some View {
        VStack(alignment: .leading, spacing: AppSpacing.xs) {
            Text("Waiting to be paid back")
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
            // One figure per currency, never added together.
            ForEach(viewModel.owed, id: \.currency) { line in
                MoneyText(minorUnits: line.amountMinor, currency: line.currency)
                    .font(AppTypography.amountLarge)
            }
        }
        .padding(.vertical, AppSpacing.sm)
        .accessibilityElement(children: .combine)
    }

    private func link(_ row: SharedRecentTransactionItem) -> some View {
        NavigationLink {
            TransactionDetailView(
                transactionId: row.transactionId,
                facade: PennyWiseSharedFacade.companion.shared,
                onUpdate: { viewModel.load() }
            )
        } label: {
            TransactionRow(item: row, isCard: false)
        }
    }
}
