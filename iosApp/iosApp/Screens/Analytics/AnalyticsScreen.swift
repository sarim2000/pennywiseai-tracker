import SwiftUI
import Shared

struct AnalyticsScreen: View {
    @ObservedObject private var merchantAliases = MerchantAliasStore.shared
    @StateObject private var viewModel = AnalyticsViewModel()
    @State private var drillDown: AnalyticsDrillDown?
    @State private var choosingDates = false
    @State private var showingReview = false
    @State private var showingShareStudio = false
    @State private var firstDate = Date()
    @State private var lastDate = Date()
    @State private var preparedReport: AnalyticsPDF?
    @State private var reportURL: URL?
    @State private var reportError = false
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @AppStorage("displayCurrency") private var displayCurrency = "INR"
    @AppStorage("convertDisplayedTotals") private var convertsTotals = true

    var body: some View {
        ScrollView {
            VStack(spacing: AppSpacing.md) {
                // Period filter chips
                periodFilterSection

                // Type filter chips
                typeFilterSection

                NavigationLink {
                    SpendingInsightsScreen(facade: PennyWiseSharedFacade.companion.shared)
                } label: {
                    HStack {
                        Label("Spending Insights", systemImage: "chart.line.uptrend.xyaxis")
                        Spacer()
                        Image(systemName: "chevron.forward")
                            .font(.caption.weight(.semibold))
                            .accessibilityHidden(true)
                    }
                    .padding(AppSpacing.md)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: AppCornerRadius.medium))
                }

                if viewModel.isLoading {
                    ProgressView()
                        .frame(maxWidth: .infinity, minHeight: 200)
                } else if let summary = viewModel.summary, summary.periodHasRows {
                    // Summary card
                    AnalyticsSummaryCard(summary: summary)

                    // Spending trends bar chart. Bar heights and the axis give the
                    // figures away, so the charts sit out while amounts are hidden.
                    if !viewModel.dailySpending.isEmpty && !amountsHidden {
                        SpendingTrendsChart(data: viewModel.dailySpending, bucket: viewModel.chartBucket) { date, title in
                            drillDown = AnalyticsDrillDown(title: title, transactions: viewModel.transactions(forChartBucket: date))
                        }
                    }

                    // Category pie chart
                    if viewModel.selectedGrouping == .category, !viewModel.categoryBreakdown.isEmpty && !amountsHidden {
                        CategoryPieChart(categories: viewModel.categoryBreakdown) { categories, title in
                            drillDown = AnalyticsDrillDown(title: title, transactions: viewModel.transactions(forChartCategories: categories))
                        }
                    }

                    groupedBreakdown

                    if viewModel.selectedGrouping == .category, !viewModel.merchantRanking.isEmpty {
                        TopMerchantsList(merchants: viewModel.merchantRanking) { item in
                            drillDown = AnalyticsDrillDown(
                                title: merchantAliases.displayName(for: item.name),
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
            ToolbarItemGroup(placement: .topBarTrailing) {
                Button {
                    showingReview = true
                } label: {
                    Image(systemName: "calendar.badge.clock")
                }
                .accessibilityLabel("Period Review")

                Menu {
                    Button("Share Studio", systemImage: "photo") { showingShareStudio = true }
                        .disabled(viewModel.originalSpent.isEmpty)
                    Button("Export PDF report", systemImage: "doc", action: exportReport)
                } label: {
                    Label("Share analytics", systemImage: "square.and.arrow.up")
                }
                .disabled(viewModel.summary?.periodHasRows != true)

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
        .onReceive(NotificationCenter.default.publisher(for: .transactionsDidPost)) { _ in
            viewModel.loadAnalytics()
        }
        .onChange(of: displayCurrency) { _ in viewModel.loadAnalytics() }
        .onChange(of: convertsTotals) { _ in viewModel.loadAnalytics() }
        .sheet(item: $drillDown) { drill in
            AnalyticsDrillDownSheet(drill: drill, onChange: { viewModel.loadAnalytics() })
        }
        .sheet(isPresented: $choosingDates) { dateRangeSheet }
        .sheet(isPresented: $showingReview) { AnalyticsPeriodReviewSheet() }
        .sheet(isPresented: $showingShareStudio) {
            AnalyticsShareStudio(
                totals: viewModel.originalSpent,
                period: viewModel.currentPeriod,
                periodName: viewModel.customPeriod == nil ? viewModel.selectedPeriod.rawValue : nil
            )
        }
        .sheet(item: $preparedReport, onDismiss: removeReport) { report in
            ShareSheet(activityItems: [report.url])
        }
        .alert("Couldn’t create the PDF report", isPresented: $reportError) {
            Button("OK", role: .cancel) {}
        }
    }

    // MARK: - Period Filter

    private var periodFilterSection: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: AppSpacing.sm) {
                filterChip("Custom Dates", selected: viewModel.customPeriod != nil) {
                    let initial = viewModel.customPeriod ?? SpendingPeriod.month()
                    firstDate = initial.start
                    lastDate = viewModel.customPeriod == nil ? Date() : initial.end.addingTimeInterval(-1)
                    choosingDates = true
                }
                ForEach(AnalyticsPeriod.allCases, id: \.self) { period in
                    periodChip(period)
                }
            }
            .padding(.horizontal, AppSpacing.xs)
        }
    }

    private func periodChip(_ period: AnalyticsPeriod) -> some View {
        filterChip(LocalizedStringKey(period.rawValue), selected: viewModel.customPeriod == nil && viewModel.selectedPeriod == period) {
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
        filterChip(LocalizedStringKey(filter.rawValue), selected: viewModel.selectedTypeFilter == filter) {
            viewModel.selectTypeFilter(filter)
        }
    }

    private func filterChip(_ title: LocalizedStringKey, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(AppTypography.caption)
                .fontWeight(selected ? .semibold : .regular)
                .padding(.horizontal, AppSpacing.md)
                .padding(.vertical, AppSpacing.sm)
                .background(selected ? Color.accentColor : Color(.tertiarySystemFill))
                .foregroundStyle(selected ? .white : .primary)
                .clipShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private var dateRangeSheet: some View {
        NavigationStack {
            Form {
                DatePicker("From", selection: $firstDate, displayedComponents: .date)
                DatePicker("Through", selection: $lastDate, in: Calendar.current.startOfDay(for: firstDate)..., displayedComponents: .date)
            }
            .navigationTitle("Custom Dates")
            .navigationBarTitleDisplayMode(.inline)
            .onChange(of: firstDate) { start in
                if Calendar.current.startOfDay(for: start) > lastDate { lastDate = start }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { choosingDates = false }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Apply") {
                        viewModel.selectCustomPeriod(from: firstDate, through: lastDate)
                        choosingDates = false
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private var groupedBreakdown: some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            HStack {
                Text("Breakdown")
                    .font(AppTypography.headline)
                Spacer()
                Picker(
                    "Group by",
                    selection: Binding(get: { viewModel.selectedGrouping }, set: viewModel.selectGrouping)
                ) {
                    ForEach(AnalyticsGrouping.allCases) { grouping in
                        Text(LocalizedStringKey(grouping.rawValue)).tag(grouping)
                    }
                }
                .pickerStyle(.menu)
            }
            if let tags = viewModel.tagBreakdown {
                tagChart(tags)
            }
            if viewModel.groupedTransactions.isEmpty {
                Text("No transactions match this filter.")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            } else {
                ForEach(viewModel.groupedTransactions) { group in
                    Button {
                        drillDown = AnalyticsDrillDown(title: breakdownTitle(group), transactions: group.transactions)
                    } label: {
                        breakdownRow(group)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .padding(AppSpacing.md)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: AppCornerRadius.medium))
    }

    @ViewBuilder
    private func tagChart(_ tags: AnalyticsTagBreakdown) -> some View {
        if !amountsHidden {
            if tags.canShowDonut {
                TagPieChart(breakdown: tags) { buckets, title in
                    drillDown = AnalyticsDrillDown(title: title, transactions: tags.transactions(in: buckets))
                }
                .id(TagChartScope(
                    period: viewModel.selectedPeriod,
                    filter: viewModel.selectedTypeFilter,
                    customStart: viewModel.customPeriod?.startEpochMillis,
                    customEnd: viewModel.customPeriod?.endEpochMillis,
                    currency: displayCurrency,
                    convertsTotals: convertsTotals
                ))
                if tags.hasUnconvertedRows {
                    tagChartNote("The chart excludes transactions that can’t be shown in the display currency.")
                }
            } else if tags.chartHasOverlap {
                tagChartNote("Transactions with multiple tags appear under each tag. The chart is hidden because these groups overlap.")
            } else if tags.hasNegativeGroup {
                tagChartNote("Refunds leave one or more tag totals below zero, so the chart is hidden.")
            }
        }
        if tags.listHasOverlap && (amountsHidden || !tags.chartHasOverlap) {
            tagChartNote("A transaction with several tags appears under each tag.")
        }
    }

    private func tagChartNote(_ text: LocalizedStringKey) -> some View {
        Text(text)
            .font(AppTypography.caption)
            .foregroundStyle(.secondary)
    }

    private struct TagChartScope: Hashable {
        let period: AnalyticsPeriod
        let filter: AnalyticsTypeFilter
        let customStart: Int64?
        let customEnd: Int64?
        let currency: String
        let convertsTotals: Bool
    }

    private func breakdownRow(_ group: AnalyticsGroup) -> some View {
        HStack(spacing: AppSpacing.sm) {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                MaskedText(breakdownTitle(group))
                    .font(AppTypography.body)
                Text("^[\(group.transactions.count) transaction](inflect: true)")
                    .font(AppTypography.caption2)
                    .foregroundStyle(.secondary)
            }
            Spacer()
            VStack(alignment: .trailing, spacing: AppSpacing.xs) {
                ForEach(group.totals, id: \.currency) { amount in
                    MoneyText(minorUnits: amount.amountMinor, currency: amount.currency)
                        .font(AppTypography.amountSmall)
                }
                ForEach(group.unavailableCurrencies, id: \.self) { currency in
                    Text("\(currency) total unavailable")
                        .font(AppTypography.caption2)
                        .foregroundStyle(.secondary)
                }
            }
            Image(systemName: "chevron.right")
                .font(.caption2)
                .foregroundStyle(.tertiary)
                .accessibilityHidden(true)
        }
        .frame(minHeight: 44)
        .contentShape(Rectangle())
    }

    private func breakdownTitle(_ group: AnalyticsGroup) -> String {
        if viewModel.selectedGrouping == .merchant, group.transactions.contains(where: { $0.transactionType != "TRANSFER" }) {
            return merchantAliases.displayName(for: group.title)
        }
        return group.title
    }

    private func exportReport() {
        guard let summary = viewModel.summary else { return }
        do {
            let report = try AnalyticsPDF.create(
                period: viewModel.currentPeriod,
                periodName: viewModel.customPeriod == nil ? viewModel.selectedPeriod.rawValue : nil,
                summary: summary,
                grouping: viewModel.selectedGrouping,
                filter: viewModel.selectedTypeFilter,
                groups: viewModel.groupedTransactions,
                hidden: amountsHidden
            )
            reportURL = report.url
            preparedReport = report
        } catch {
            reportError = true
        }
    }

    private func removeReport() {
        if let reportURL { try? FileManager.default.removeItem(at: reportURL.deletingLastPathComponent()) }
        reportURL = nil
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

@MainActor
private struct AnalyticsShareStudio: View {
    let totals: [CurrencyTotal]
    let period: SpendingPeriod
    let periodName: String?

    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @Environment(\.dismiss) private var dismiss
    @State private var selectedCurrency = ""
    @State private var showAmount = false
    @State private var image: UIImage?
    @State private var renderFailed = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: AppSpacing.lg) {
                    card
                        .frame(maxWidth: 440)
                    Picker("Currency", selection: $selectedCurrency) {
                        ForEach(totals, id: \.currency) { total in
                            Text(verbatim: total.currency).tag(total.currency)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    Toggle("Include spending amount", isOn: $showAmount)
                        .disabled(amountsHidden)
                    Button(action: share) {
                        Label("Share Image", systemImage: "square.and.arrow.up")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                }
                .padding(AppSpacing.lg)
            }
            .navigationTitle("Share Studio")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .onAppear {
                if !totals.contains(where: { $0.currency == selectedCurrency }) {
                    selectedCurrency = totals.first?.currency ?? ""
                }
            }
            .onChange(of: amountsHidden) { hidden in
                if hidden {
                    image = nil
                    showAmount = false
                }
            }
            .sheet(isPresented: Binding(get: { image != nil }, set: { if !$0 { image = nil } })) {
                if let image { ShareSheet(activityItems: [image]) }
            }
            .alert("Couldn’t create the share image", isPresented: $renderFailed) {
                Button("OK", role: .cancel) {}
            }
        }
    }

    private var card: some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            Label("PennyWise", systemImage: "chart.bar.xaxis")
                .font(.headline)
            Text("Spending Summary").font(.largeTitle.bold())
            Text(periodLabel)
                .font(.subheadline)
            if showAmount, !amountsHidden,
               let total = totals.first(where: { $0.currency == selectedCurrency }) {
                Text(CurrencyFormatter.format(amountMinor: total.amountMinor, currencyCode: total.currency))
                    .font(.title.bold().monospacedDigit())
                    .lineLimit(2)
                    .minimumScaleFactor(0.65)
            } else if !selectedCurrency.isEmpty {
                Text(verbatim: selectedCurrency).font(.title2.weight(.semibold))
            }
        }
        .frame(maxWidth: .infinity, minHeight: 230, alignment: .leading)
        .padding(AppSpacing.lg)
        .foregroundStyle(.white)
        .background {
            RoundedRectangle(cornerRadius: 22)
                .fill(LinearGradient(colors: [Color(red: 0.10, green: 0.24, blue: 0.30),
                                              Color(red: 0.07, green: 0.31, blue: 0.27)],
                                     startPoint: .topLeading, endPoint: .bottomTrailing))
        }
    }

    private var periodLabel: String {
        if periodName == AnalyticsPeriod.allTime.rawValue { return String(localized: "All Time") }
        let formatter = DateIntervalFormatter()
        formatter.dateStyle = .medium
        formatter.timeStyle = .none
        return formatter.string(from: period.start, to: period.end.addingTimeInterval(-1))
    }

    private func share() {
        let renderer = ImageRenderer(content: card.frame(width: 360).padding(8))
        renderer.scale = 3
        if let rendered = renderer.uiImage {
            image = rendered
        } else {
            renderFailed = true
        }
    }
}

struct AnalyticsPeriodReviewSheet: View {
    var facade = PennyWiseSharedFacade.companion.shared
    var reminderSummary: LedgerSummaryCadence? = nil

    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @State private var cycle = AnalyticsReviewCycle.month
    @State private var reference = AnalyticsReviewCycle.month.latestCompleted().start
    @State private var figures: [AnalyticsReviewCurrency] = []
    @State private var loading = true
    @State private var drillDown: AnalyticsDrillDown?

    private var interval: DateInterval { reminderSummary?.period() ?? cycle.interval(containing: reference) }

    var body: some View {
        if reminderSummary == nil {
            NavigationStack {
                review.toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Done") { dismiss() }
                    }
                }
            }
        } else {
            review
        }
    }

    private var review: some View {
        List {
            if reminderSummary == nil {
                Picker("Review Period", selection: $cycle) {
                    ForEach(AnalyticsReviewCycle.allCases) { option in
                        Text(LocalizedStringKey(option.rawValue)).tag(option)
                    }
                }
                .pickerStyle(.segmented)
            }
            HStack(spacing: AppSpacing.sm) {
                if reminderSummary == nil {
                    Button {
                        reference = interval.start.addingTimeInterval(-1)
                    } label: {
                        Image(systemName: "chevron.backward")
                    }
                    .accessibilityLabel("Previous period")
                    Spacer(minLength: AppSpacing.xs)
                }
                Text(interval.start, format: .dateTime.month(.abbreviated).day().year())
                if reminderSummary != .daily {
                    Text("–").accessibilityHidden(true)
                    Text(interval.end.addingTimeInterval(-1), format: .dateTime.month(.abbreviated).day().year())
                }
                if reminderSummary == nil {
                    Spacer(minLength: AppSpacing.xs)
                    Button {
                        reference = interval.end
                    } label: {
                        Image(systemName: "chevron.forward")
                    }
                    .accessibilityLabel("Next period")
                    .disabled(interval.start >= cycle.latestCompleted().start)
                }
            }
            .font(AppTypography.caption)
            .buttonStyle(.borderless)

            if loading {
                ProgressView()
            } else if figures.isEmpty {
                Text("No income or spending in these periods.")
                    .foregroundStyle(.secondary)
            } else {
                ForEach(figures) { figure in
                    Section(figure.currency) {
                        amountRow("Spent", value: figure.spentMinor, currency: figure.currency)
                        amountRow("Income", value: figure.incomeMinor, currency: figure.currency)
                        amountRow("Net", value: figure.netMinor, currency: figure.currency)
                        if let change = figure.spendChangeMinor {
                            amountRow("Spending Change", value: change, currency: figure.currency)
                        }
                        if !figure.transactions.isEmpty {
                            Button("View Transactions") {
                                drillDown = AnalyticsDrillDown(title: figure.currency, transactions: figure.transactions)
                            }
                        }
                    }
                }
            }
        }
        .navigationTitle(reminderSummary?.title ?? "Period Review")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: cycle) { option in
            reference = option.latestCompleted().start
        }
        .task(id: interval) { await load(interval: interval) }
        .sheet(item: Binding(
            get: { appLock.isLocked || scenePhase != .active || !facade.isCurrentProfileScope ? nil : drillDown },
            set: { drillDown = $0 }
        ), onDismiss: { Task { await load(interval: interval) } }) {
            AnalyticsDrillDownSheet(drill: $0)
        }
    }

    private func amountRow(_ title: LocalizedStringKey, value: Int64, currency: String) -> some View {
        LabeledContent(title) {
            MoneyText(minorUnits: value, currency: currency)
        }
    }

    private func load(interval: DateInterval) async {
        guard facade.isCurrentProfileScope else { return }
        loading = true
        let prior = reminderSummary?.previousPeriod(before: interval) ?? cycle.interval(containing: interval.start.addingTimeInterval(-1))
        let current = SpendingPeriod(startEpochMillis: interval.start.epochMillis, endEpochMillis: interval.end.epochMillis)
        let previous = SpendingPeriod(startEpochMillis: prior.start.epochMillis, endEpochMillis: interval.start.epochMillis)
        let figures = await Task.detached {
            let combined = SpendingPeriod(startEpochMillis: previous.startEpochMillis, endEpochMillis: current.endEpochMillis)
            let allRows = facade.getPeriodTotals(period: combined).rows
            return AnalyticsReviewCurrency.compare(
                current: PeriodSpending.shared.totals(rows: allRows, period: current),
                previous: PeriodSpending.shared.totals(rows: allRows, period: previous)
            )
        }.value
        guard !Task.isCancelled, facade.isCurrentProfileScope, interval == self.interval else { return }
        self.figures = figures
        loading = false
    }
}

// MARK: - Drill-down (Android-parity: breakdown rows open their transactions)

struct AnalyticsDrillDown: Identifiable {
    let id = UUID()
    let title: String
    let transactions: [SharedRecentTransactionItem]
}

struct AnalyticsDrillDownSheet: View {
    @ObservedObject private var merchantAliases = MerchantAliasStore.shared
    let drill: AnalyticsDrillDown
    /// Called after a transaction is edited or deleted from the detail sheet.
    var onChange: (() -> Void)?
    @State private var selectedDetail: SharedRecentTransactionItem?
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            List {
                ForEach(Array(drill.transactions.enumerated()), id: \.offset) { _, item in
                    Button {
                        selectedDetail = item
                    } label: {
                        HStack(spacing: AppSpacing.sm) {
                            VStack(alignment: .leading, spacing: 2) {
                                MaskedText(merchantAliases.displayName(for: item))
                                    .font(AppTypography.body)
                                    .foregroundStyle(.primary)
                                    .lineLimit(1)
                                // The parent shows the original categories of its contributing parts.
                                MaskedText(item.category)
                                    .font(AppTypography.caption2)
                                    .foregroundStyle(.secondary)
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
            }
            .navigationTitle(AmountPrivacy.maskAmounts(in: drill.title, hidden: amountsHidden))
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
