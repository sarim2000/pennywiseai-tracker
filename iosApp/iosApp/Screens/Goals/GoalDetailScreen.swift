import Shared
import SwiftUI

/// One goal: how far it is, Add Money, and everything put toward it.
struct GoalDetailScreen: View {
    let goalId: Int64
    @StateObject private var viewModel = GoalsViewModel()
    @State private var showingAddMoney = false
    @State private var showingEdit = false
    @State private var showingDelete = false
    @State private var error: String?
    @State private var loaded = false
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Group {
            if let goal = viewModel.goal {
                content(goal)
            } else if loaded {
                EmptyStateView(title: "Goal Not Found", systemImage: "target", message: "It may have been deleted.") {}
            } else {
                ProgressView()
            }
        }
        .navigationTitle(viewModel.goal?.name ?? String(localized: "Goal"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let goal = viewModel.goal {
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Button {
                            showingEdit = true
                        } label: {
                            Label("Edit", systemImage: "pencil")
                        }
                        Button {
                            error = viewModel.setArchived(goal, !goal.isArchived)
                        } label: {
                            if goal.isArchived {
                                Label("Restore", systemImage: "arrow.uturn.backward")
                            } else {
                                Label("Archive", systemImage: "archivebox")
                            }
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
            viewModel.loadGoal(id: goalId)
            loaded = true
        }
        .sheet(isPresented: $showingAddMoney) {
            if let goal = viewModel.goal {
                NavigationStack {
                    AddGoalMoneySheet(goal: goal, viewModel: viewModel)
                }
            }
        }
        .sheet(isPresented: $showingEdit) {
            if let goal = viewModel.goal {
                NavigationStack {
                    AddEditGoalScreen(viewModel: viewModel, editing: goal) { viewModel.loadGoal(id: goalId) }
                }
            }
        }
        .alert("Delete Goal?", isPresented: $showingDelete) {
            Button("Delete", role: .destructive) {
                guard let goal = viewModel.goal else { return }
                if let problem = viewModel.delete(goal) { error = problem } else { dismiss() }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This deletes the goal and its history. Your transactions and accounts stay as they are.")
        }
        .alert("Couldn't Update Goal", isPresented: Binding(
            get: { error != nil },
            set: { if !$0 { error = nil } }
        )) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
    }

    private func content(_ goal: SharedGoalItem) -> some View {
        List {
            Section {
                summary(goal)
            } footer: {
                if goal.isArchived {
                    Text("Archived. Restore it from the menu to add money.")
                }
            }

            Section("History") {
                if viewModel.contributions.isEmpty && goal.alreadySavedMinor == 0 {
                    Text("Nothing added yet.")
                        .foregroundStyle(.secondary)
                }
                ForEach(viewModel.contributions) { contribution in
                    linkedContributionRow(contribution)
                        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                            Button(role: .destructive) {
                                error = viewModel.deleteContribution(contribution)
                            } label: {
                                Label("Delete", systemImage: "trash")
                            }
                            if contribution.transactionId != nil {
                                Button {
                                    unlink(contribution)
                                } label: {
                                    Label("Unlink", systemImage: "link.badge.minus")
                                }
                                .tint(.indigo)
                            }
                        }
                }
                if goal.alreadySavedMinor > 0 {
                    historyRow(
                        title: String(localized: "Already Saved"),
                        subtitle: String(localized: "When the goal was made"),
                        amountMinor: goal.alreadySavedMinor,
                        currency: goal.currency
                    )
                }
            }
        }
    }

    @ViewBuilder
    private func linkedContributionRow(_ contribution: SharedGoalContributionItem) -> some View {
        if let source = contribution.transactionId {
            NavigationLink {
                TransactionDetailView(
                    transactionId: source.int64Value, facade: viewModel.facade,
                    onUpdate: { viewModel.loadGoal(id: goalId) }
                )
            } label: {
                contributionRow(contribution)
            }
            .accessibilityHint("Opens the linked transaction")
        } else {
            contributionRow(contribution)
        }
    }

    private func unlink(_ contribution: SharedGoalContributionItem) {
        Task {
            do {
                error = try await viewModel.planning.unlinkGoalContribution(id: contribution.id)
                viewModel.loadGoal(id: goalId)
            } catch {
                self.error = String(localized: "Couldn’t unlink the transaction.")
            }
        }
    }

    private func summary(_ goal: SharedGoalItem) -> some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text("Saved")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                MoneyText(minorUnits: goal.savedMinor, currency: goal.currency)
                    .font(AppTypography.amountLarge)
                MoneyText(minorUnits: goal.targetMinor, currency: goal.currency, wording: .ofTotal)
                    .font(AppTypography.body)
                    .foregroundStyle(.secondary)
            }

            ProgressView(value: goal.progress)
                .tint(goal.progress >= 1 ? AppColors.income : nil)
                .hiddenWhileAmountsHidden()
                .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                // How far along it is would give the figures away while amounts are hidden.
                if hidden {
                    EmptyView()
                } else if goal.progress >= 1 {
                    Label("Goal reached", systemImage: "checkmark.seal.fill")
                        .foregroundStyle(AppColors.income)
                } else {
                    Text("\(Int(goal.progress * 100))% saved")
                    MoneyText(minorUnits: goal.targetMinor - goal.savedMinor, currency: goal.currency, wording: .remainingGoal)
                        .foregroundStyle(.secondary)
                }
                if let due = goal.dueEpochMillis {
                    Text(GoalLabels.byLabel(Date(epochMillis: due.int64Value)))
                        .foregroundStyle(.secondary)
                }
            }
            .font(AppTypography.caption)

            if !goal.isArchived {
                Button {
                    showingAddMoney = true
                } label: {
                    Label("Add Money", systemImage: "plus")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
            }
        }
        .padding(.vertical, AppSpacing.sm)
    }

    private func contributionRow(_ contribution: SharedGoalContributionItem) -> some View {
        historyRow(
            title: Date(epochMillis: contribution.occurredAtEpochMillis).formatted(date: .abbreviated, time: .omitted),
            subtitle: contribution.note ?? (contribution.amountMinor < 0 ? String(localized: "Taken out") : nil),
            amountMinor: contribution.amountMinor,
            currency: contribution.currency
        )
    }

    private func historyRow(title: String, subtitle: String?, amountMinor: Int64, currency: String) -> some View {
        HStack(alignment: .firstTextBaseline) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(AppTypography.body)
                if let subtitle {
                    MaskedText(subtitle)
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: AppSpacing.sm)
            // magnitude, not abs: abs(Int64.min) would trap on a damaged restored row.
            MoneyText(minorUnits: Int64(clamping: amountMinor.magnitude), currency: currency, prefix: amountMinor < 0 ? "\u{2212} " : "+ ")
                .font(AppTypography.amountSmall)
                .fixedSize()
        }
        .accessibilityElement(children: .combine)
    }
}
