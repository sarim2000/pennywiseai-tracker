import SwiftUI
import Shared

struct AnalyticsScreen: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    @StateObject private var viewModel = AnalyticsViewModel()
    @State private var drillDown: AnalyticsDrillDown?
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false

    var body: some View {
        ScrollView {
            VStack(spacing: AppSpacing.md) {
                // Period filter chips
                periodFilterSection

                // Type filter chips
                typeFilterSection

                if viewModel.isLoading {
                    ProgressView()
                        .frame(maxWidth: .infinity, minHeight: 200)
                } else if let summary = viewModel.summary, summary.periodHasRows {
                    // Summary card
                    AnalyticsSummaryCard(summary: summary)

                    // Spending trends bar chart. Bar heights and the axis give the
                    // figures away, so the charts sit out while amounts are hidden.
                    if !viewModel.dailySpending.isEmpty && !amountsHidden {
                        SpendingTrendsChart(data: viewModel.dailySpending, bucket: viewModel.chartBucket)
                    }

                    // Category pie chart
                    if !viewModel.categoryBreakdown.isEmpty && !amountsHidden {
                        CategoryPieChart(categories: viewModel.categoryBreakdown)
                    }

                    // Category breakdown list — rows drill through to their
                    // transactions, like Android's breakdowns.
                    if !viewModel.categoryBreakdown.isEmpty {
                        CategoryBreakdownList(categories: viewModel.categoryBreakdown) { item in
                            drillDown = AnalyticsDrillDown(
                                title: item.name,
                                transactions: viewModel.transactions(inCategory: item.name)
                            )
                        }
                    }

                    // Top merchants
                    if !viewModel.merchantRanking.isEmpty {
                        TopMerchantsList(merchants: viewModel.merchantRanking) { item in
                            drillDown = AnalyticsDrillDown(
                                title: item.name,
                                transactions: viewModel.transactions(forMerchant: item.name)
                            )
                        }
                    }
                } else {
                    emptyState
                }
            }
            .padding(.horizontal, AppSpacing.md)
            .padding(.bottom, AppSpacing.xl)
        }
        .navigationTitle("Analytics")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                NavigationLink {
                    SpendingCalendarScreen()
                } label: {
                    Image(systemName: "calendar")
                }
                .accessibilityLabel("Spending Calendar")
            }
        }
        .onAppear {
            viewModel.loadAnalytics()
        }
        .sheet(item: $drillDown) { drill in
            AnalyticsDrillDownSheet(drill: drill, onChange: { viewModel.loadAnalytics() })
        }
    }

    // MARK: - Period Filter

    private var periodFilterSection: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: AppSpacing.sm) {
                ForEach(AnalyticsPeriod.allCases, id: \.self) { period in
                    periodChip(period)
                }
            }
            .padding(.horizontal, AppSpacing.xs)
        }
    }

    private func periodChip(_ period: AnalyticsPeriod) -> some View {
        let isSelected = viewModel.selectedPeriod == period
        return Text(period.rawValue)
            .font(AppTypography.caption)
            .fontWeight(isSelected ? .semibold : .regular)
            .padding(.horizontal, AppSpacing.sm + 4)
            .padding(.vertical, AppSpacing.sm)
            .background(isSelected ? Color.accentColor : Color(.tertiarySystemFill))
            .foregroundStyle(isSelected ? .white : .primary)
            .clipShape(Capsule())
            .onTapGesture {
                viewModel.selectPeriod(period)
            }
    }

    // MARK: - Type Filter

    private var typeFilterSection: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: AppSpacing.sm) {
                ForEach(AnalyticsTypeFilter.allCases, id: \.self) { filter in
                    typeChip(filter)
                }
            }
            .padding(.horizontal, AppSpacing.xs)
        }
    }

    private func typeChip(_ filter: AnalyticsTypeFilter) -> some View {
        let isSelected = viewModel.selectedTypeFilter == filter
        return Text(filter.rawValue)
            .font(AppTypography.caption)
            .fontWeight(isSelected ? .semibold : .regular)
            .padding(.horizontal, AppSpacing.sm + 4)
            .padding(.vertical, AppSpacing.sm)
            .background(isSelected ? Color.accentColor.opacity(0.8) : Color(.tertiarySystemFill))
            .foregroundStyle(isSelected ? .white : .primary)
            .clipShape(Capsule())
            .onTapGesture {
                viewModel.selectTypeFilter(filter)
            }
    }

    // MARK: - Empty State

    private var emptyState: some View {
        VStack(spacing: AppSpacing.md) {
            Image(systemName: "chart.bar.fill")
                .font(.system(size: 48))
                .foregroundStyle(.secondary)
            Text("No data yet")
                .font(AppTypography.title)
            Text("Your spending analytics will appear here once you have transactions.")
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity, minHeight: 300)
        .padding(AppSpacing.lg)
    }
}

// MARK: - Drill-down (Android-parity: breakdown rows open their transactions)

struct AnalyticsDrillDown: Identifiable {
    let id = UUID()
    let title: String
    let transactions: [SharedRecentTransactionItem]
}

struct AnalyticsDrillDownSheet: View {
    let drill: AnalyticsDrillDown
    /// Called after a transaction is edited or deleted from the detail sheet.
    var onChange: (() -> Void)?
    @State private var selectedDetail: SharedRecentTransactionItem?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List(drill.transactions) { item in
                Button {
                    selectedDetail = item
                } label: {
                    HStack(spacing: AppSpacing.sm) {
                        VStack(alignment: .leading, spacing: 2) {
                            MaskedText(item.merchantName)
                                .font(AppTypography.body)
                                .foregroundStyle(.primary)
                                .lineLimit(1)
                            // A refund says so: it is what brings the category's figure down.
                            (Text(Date(epochMillis: item.occurredAtEpochMillis), style: .date)
                                + Text(PeriodSpending.shared.isRefund(row: item) ? " \u{00B7} Refund" : ""))
                                .font(AppTypography.caption2)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        MoneyText(minorUnits: item.amountMinor, currency: item.currency)
                            .font(AppTypography.amountSmall)
                            .foregroundStyle(item.transactionType == "INCOME" ? .green : .primary)
                    }
                }
                .buttonStyle(.plain)
            }
            .navigationTitle(drill.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Done") { dismiss() }
                }
            }
            .sheet(item: $selectedDetail) { item in
                // The drill-down holds a copy of the rows, so after an edit or
                // delete, refresh Analytics and close it instead of showing stale rows.
                TransactionDetailSheet(item: item, onUpdate: {
                    onChange?()
                    dismiss()
                })
            }
        }
    }
}
