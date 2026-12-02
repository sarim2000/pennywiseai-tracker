import Shared
import SwiftUI

/// Savings goals: open ones, then archived ones. Tap one for its history and Add Money.
struct GoalsScreen: View {
    @StateObject private var viewModel = GoalsViewModel()
    @State private var showingNewGoal = false

    var body: some View {
        List {
            if viewModel.goals.isEmpty {
                EmptyStateView(
                    title: "No Goals Yet",
                    systemImage: "target",
                    message: "Set an amount to save toward, then add money as you put it aside."
                ) {
                    Button("Add Goal") { showingNewGoal = true }
                        .buttonStyle(.borderedProminent)
                }
                .listRowBackground(Color.clear)
            }

            if !viewModel.openGoals.isEmpty {
                Section {
                    ForEach(viewModel.openGoals) { goal in
                        goalLink(goal)
                    }
                }
            }

            if !viewModel.archivedGoals.isEmpty {
                Section("Archived") {
                    ForEach(viewModel.archivedGoals) { goal in
                        goalLink(goal)
                    }
                }
            }
        }
        .navigationTitle("Savings Goals")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    showingNewGoal = true
                } label: {
                    Image(systemName: "plus")
                }
                .accessibilityLabel("Add Goal")
            }
        }
        // Also on the way back from a goal, which may have changed.
        .onAppear { viewModel.loadGoals() }
        .refreshable { viewModel.loadGoals() }
        .sheet(isPresented: $showingNewGoal) {
            NavigationStack {
                AddEditGoalScreen(viewModel: viewModel) { viewModel.loadGoals() }
            }
        }
    }

    private func goalLink(_ goal: SharedGoalItem) -> some View {
        NavigationLink {
            GoalDetailScreen(goalId: goal.id)
        } label: {
            GoalSummaryRow(goal: goal)
        }
    }
}

/// One goal at a glance: its name, a bar toward the target and "saved of target".
/// The bar is left out while amounts are hidden: its length would give the figure away.
struct GoalSummaryRow: View {
    let goal: SharedGoalItem
    @AppStorage(AmountPrivacy.storageKey) private var hidden = false
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            HStack(alignment: .firstTextBaseline) {
                Text(goal.name)
                    .font(AppTypography.body)
                    .lineLimit(dynamicTypeSize.isAccessibilitySize ? 3 : 1)
                Spacer(minLength: AppSpacing.sm)
                if let due = goal.dueEpochMillis, !dynamicTypeSize.isAccessibilitySize {
                    Text(GoalLabels.byLabel(Date(epochMillis: due.int64Value)))
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            ProgressView(value: goal.progress)
                .tint(goal.progress >= 1 ? AppColors.income : nil)
                .hiddenWhileAmountsHidden()
                .accessibilityHidden(true)
            let figures = GoalLabels.savedOfTarget(goal, hidden: hidden)
            Text(figures)
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
                .accessibilityLabel(AmountPrivacy.spoken(figures))
            // At accessibility sizes the date gets its own line instead of sharing the name's.
            if let due = goal.dueEpochMillis, dynamicTypeSize.isAccessibilitySize {
                Text(GoalLabels.byLabel(Date(epochMillis: due.int64Value)))
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .padding(.vertical, AppSpacing.xs)
        .accessibilityElement(children: .combine)
    }
}

enum GoalLabels {
    /// "JOD 40.000 of JOD 100.000", masked while amounts are hidden.
    static func savedOfTarget(_ goal: SharedGoalItem, hidden: Bool) -> String {
        AmountPrivacy.display(minorUnits: goal.savedMinor, currency: goal.currency, hidden: hidden) + " of "
            + AmountPrivacy.display(minorUnits: goal.targetMinor, currency: goal.currency, hidden: hidden)
    }

    /// "By 1 Mar 2027": when the goal is meant to be reached.
    static func byLabel(_ date: Date) -> String {
        "By " + date.formatted(date: .abbreviated, time: .omitted)
    }
}
