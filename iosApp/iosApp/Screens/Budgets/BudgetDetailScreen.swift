import SwiftUI

struct BudgetDetailScreen: View {
    let budgetId: Int64
    @ObservedObject var viewModel: BudgetViewModel
    @State private var showingEditSheet = false
    @State private var showingDeleteAlert = false
    @State private var showingHistory = false
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Group {
            if let budget = viewModel.selectedBudget {
                budgetContent(budget)
            } else {
                ProgressView()
            }
        }
        .navigationTitle(viewModel.selectedBudget?.name ?? String(localized: "Budget"))
        .navigationBarTitleDisplayMode(.large)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Menu {
                    Button {
                        showingEditSheet = true
                    } label: {
                        Label("Edit", systemImage: "pencil")
                    }
                    Button(role: .destructive) {
                        showingDeleteAlert = true
                    } label: {
                        Label("Delete", systemImage: "trash")
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
            }
        }
        .sheet(isPresented: $showingEditSheet, onDismiss: { viewModel.loadBudgetDetail(id: budgetId) }) {
            NavigationStack {
                AddEditBudgetScreen(viewModel: viewModel, editingBudget: viewModel.selectedBudget)
            }
        }
        .sheet(isPresented: $showingHistory) {
            BudgetHistoryScreen(budgetId: budgetId, viewModel: viewModel)
        }
        .alert("Delete Budget?", isPresented: $showingDeleteAlert) {
            Button("Cancel", role: .cancel) { }
            Button("Delete", role: .destructive) {
                if viewModel.deleteBudget(id: budgetId) {
                    dismiss()
                }
            }
        } message: {
            Text("This will permanently delete this budget.")
        }
        .onAppear {
            viewModel.loadBudgetDetail(id: budgetId)
        }
    }

    @ViewBuilder
    private func budgetContent(_ budget: BudgetItem) -> some View {
        ScrollView {
            VStack(spacing: AppSpacing.lg) {
                overallProgressCard(budget)

                if !budget.categoryBreakdowns.isEmpty {
                    categoryBreakdownSection(budget)
                }

                if let pace = viewModel.spendPace {
                    dailyAllowanceCard(budget, pace: pace)
                }
                if budget.repeatAnchor != nil {
                    Button {
                        showingHistory = true
                    } label: {
                        Label("Budget History", systemImage: "calendar.badge.clock")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.bordered)
                }
            }
            .padding(AppSpacing.md)
        }
    }

    private func overallProgressCard(_ budget: BudgetItem) -> some View {
        VStack(spacing: AppSpacing.md) {
            VStack(spacing: AppSpacing.xs) {
                Text("Total Spent")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                MoneyText(minorUnits: budget.spentMinor, currency: budget.currency)
                    .font(AppTypography.amountLarge)
                    .foregroundStyle(tint(for: budget.progress))
                MoneyText(minorUnits: budget.limitMinor, currency: budget.currency, wording: .ofTotal)
                    .font(AppTypography.body)
                    .foregroundStyle(.secondary)
            }

            BudgetProgressBar(progress: budget.progress)
                .frame(height: 12)
                .hiddenWhileAmountsHidden()

            HStack {
                Label(budgetPeriodTitle(budget.periodType), systemImage: "calendar")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                Spacer()
                Text("\(budget.percentUsed)% used")
                    .font(AppTypography.caption)
                    .foregroundStyle(tint(for: budget.progress))
                    .hiddenWhileAmountsHidden()
            }
            if budget.startEpochMillis > 0, budget.endEpochMillis != .max, budget.endEpochMillis > budget.startEpochMillis {
                Text(budgetWindowLabel(budget))
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            if budget.rolloverEnabled {
                Divider()
                HStack {
                    Text("Rollover")
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                    Spacer()
                    MoneyText(minorUnits: budget.rolloverMinor, currency: budget.currency)
                        .font(AppTypography.amountSmall)
                }
            }
        }
        .padding(AppSpacing.md)
        .background(.regularMaterial)
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.large))
    }

    private func categoryBreakdownSection(_ budget: BudgetItem) -> some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            Text(budget.categoryBreakdowns.contains { $0.bucket.isInvestment }
                 ? LocalizedStringKey("Budget Breakdown") : LocalizedStringKey("Category Breakdown"))
                .font(AppTypography.headline)
                .padding(.horizontal, AppSpacing.xs)

            ForEach(budget.categoryBreakdowns) { cat in
                categoryRow(cat, currency: budget.currency)
            }
        }
    }

    private func categoryRow(_ cat: BudgetCategoryBreakdown, currency: String) -> some View {
        VStack(spacing: AppSpacing.sm) {
            HStack {
                BudgetBucketLabel(bucket: cat.bucket, categoryTitle: cat.categoryName)
                    .font(AppTypography.body)
                    .fixedSize(horizontal: false, vertical: true)
                Spacer()
                MoneyText(minorUnits: cat.spentMinor, currency: currency)
                    .font(AppTypography.amountSmall)
                    .foregroundStyle(tint(for: cat.progress))
                    .fixedSize()
                MoneyText(minorUnits: cat.limitMinor, currency: currency, prefix: "/ ")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                    .fixedSize()
            }

            BudgetProgressBar(progress: cat.progress)
                .frame(height: 6)
                .hiddenWhileAmountsHidden()
        }
        .padding(AppSpacing.sm)
        .background(.regularMaterial)
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.small))
    }

    /// The budget's red/amber/green, or plain while amounts are hidden: the colour alone
    /// would say how far along the budget is.
    private func tint(for progress: Double) -> Color {
        amountsHidden ? .primary : budgetColor(for: progress)
    }

    private func dailyAllowanceCard(_ budget: BudgetItem, pace: BudgetSpendPace) -> some View {
        VStack(spacing: AppSpacing.sm) {
            HStack {
                Image(systemName: "calendar.badge.clock")
                    .foregroundStyle(.secondary)
                Text("Daily Allowance")
                    .font(AppTypography.headline)
                Spacer()
            }
            HStack(alignment: .firstTextBaseline) {
                MoneyText(minorUnits: pace.allowanceMinor, currency: budget.currency)
                    .font(AppTypography.amountMedium)
                    .foregroundStyle(tint(for: budget.progress))
                Text("/ day")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                Spacer()
                Text("^[\(pace.remainingDays) day](inflect: true) left")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            }
            Divider()
            HStack {
                Text("Projected Spend")
                    .font(AppTypography.body)
                Spacer()
                MoneyText(minorUnits: pace.projectedMinor, currency: budget.currency)
                    .font(AppTypography.amountMedium)
            }
            Text("Based on spending so far in this budget period.")
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(AppSpacing.md)
        .background(.regularMaterial)
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.large))
    }

}

private struct BudgetHistoryScreen: View {
    let budgetId: Int64
    @ObservedObject var viewModel: BudgetViewModel
    @Environment(\.dismiss) private var dismiss
    @State private var history: [BudgetItem]?

    var body: some View {
        NavigationStack {
            List {
                if let history {
                    if history.isEmpty {
                        Text("No completed periods are available.")
                            .foregroundStyle(.secondary)
                    } else {
                        Section {
                            ForEach(history, id: \.startEpochMillis) { budget in
                                VStack(alignment: .leading, spacing: AppSpacing.sm) {
                                    Text(budgetWindowLabel(budget))
                                        .font(AppTypography.headline)
                                    LabeledContent("Spent") {
                                        MoneyText(minorUnits: budget.spentMinor, currency: budget.currency)
                                    }
                                    LabeledContent("Limit") {
                                        MoneyText(minorUnits: budget.limitMinor, currency: budget.currency)
                                    }
                                    if budget.rolloverEnabled {
                                        LabeledContent("Rollover") {
                                            MoneyText(minorUnits: budget.rolloverMinor, currency: budget.currency)
                                        }
                                    }
                                    if budget.categoryBreakdowns.contains(where: { $0.bucket.isInvestment }) {
                                        DisclosureGroup("Budget Breakdown") {
                                            ForEach(budget.categoryBreakdowns) { bucket in
                                                LabeledContent {
                                                    MoneyText(minorUnits: bucket.spentMinor, currency: budget.currency)
                                                } label: {
                                                    BudgetBucketLabel(bucket: bucket.bucket, categoryTitle: bucket.categoryName)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } footer: {
                            Text("Completed periods are calculated from your transactions using the current budget settings.")
                        }
                    }
                } else {
                    ProgressView()
                }
            }
            .navigationTitle("Budget History")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .task { history = await viewModel.history(for: budgetId) }
        }
    }
}

private func budgetWindowLabel(_ budget: BudgetItem) -> String {
    let start = Date(epochMillis: budget.startEpochMillis)
    let last = Date(epochMillis: budget.endEpochMillis).addingTimeInterval(-1)
    return "\(start.formatted(date: .abbreviated, time: .omitted)) – \(last.formatted(date: .abbreviated, time: .omitted))"
}
