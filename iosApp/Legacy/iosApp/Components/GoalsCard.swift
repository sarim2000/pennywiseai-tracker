import Shared
import SwiftUI

/// Home's savings goals: the open ones, newest first. Home shows it only when there is one.
struct GoalsCard: View {
    private static let maxRows = 3

    let goals: [SharedGoalItem]
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            HStack {
                Text("Savings Goals")
                    .font(AppTypography.headline)
                Spacer()
                NavigationLink("See All") {
                    GoalsScreen()
                }
                .font(AppTypography.caption)
            }

            VStack(spacing: AppSpacing.sm) {
                ForEach(Array(goals.prefix(Self.maxRows).enumerated()), id: \.element.id) { index, goal in
                    if index > 0 { Divider() }
                    NavigationLink {
                        GoalDetailScreen(goalId: goal.id)
                    } label: {
                        GoalSummaryRow(goal: goal)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(AppSpacing.md)
            .background(RoundedRectangle(cornerRadius: 12).fill(AppColors.surface(isAmoled: isAmoled)))
        }
    }
}
