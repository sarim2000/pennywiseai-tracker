import Shared
import SwiftUI

struct SpendingInsightsScreen: View {
    let facade: PennyWiseSharedFacade

    @ObservedObject private var aliases: MerchantAliasStore
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @AppStorage private var nudgesEnabled: Bool
    @Environment(\.scenePhase) private var scenePhase
    @State private var query = SpendingInsightQuery()
    @State private var ledger: SpendingInsightLedger?
    @State private var report: SpendingInsightReport?
    @State private var requestID = UUID()
    @State private var snapshotID = UUID()
    @State private var selected: SpendingInsight?
    @State private var payday: [PaydayProjectionRow] = []
    @State private var paydayUnavailable = false
    @State private var requestingNudges = false
    @State private var nudgePermissionDenied = false

    init(facade: PennyWiseSharedFacade) {
        self.facade = facade
        _aliases = ObservedObject(wrappedValue: MerchantAliasStore.forProfile(facade.profileId))
        _nudgesEnabled = AppStorage(
            wrappedValue: false, LocalProfilePreferences.key(SpendingInsightNudges.enabledKey, profileId: facade.profileId)
        )
    }

    private struct Work: Hashable {
        let query: SpendingInsightQuery
        let snapshot: UUID
    }

    var body: some View {
        List {
            if amountsHidden {
                Section {
                    Label("Show amounts to view spending insights.", systemImage: "eye.slash")
                        .foregroundStyle(.secondary)
                }
            } else {
                paydaySection
                filters
                if let report {
                    findings(report)
                } else {
                    ProgressView("Checking completed periods…")
                }
            }
            nudgeSettings
        }
        .navigationTitle("Spending Insights")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) { HideAmountsButton() }
        }
        .alert("Notifications Are Off", isPresented: $nudgePermissionDenied) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Allow notifications in Settings to receive spending nudges.")
        }
        .task(id: requestID) {
            let pinnedFacade = facade
            let snapshot = await Task.detached(priority: .userInitiated) {
                SpendingInsightLedger(
                    rows: pinnedFacade.getAllTransactions(),
                    categoryParents: CategoryHierarchy.shared.parents(categories: pinnedFacade.getAllCategories()),
                    trackedPayments: pinnedFacade.getAllSubscriptions()
                )
            }.value
            guard !Task.isCancelled else { return }
            ledger = snapshot
            if let currency = query.currency, !snapshot.currencies.contains(currency) { query.currency = nil }
            if let account = query.account, !snapshot.accounts.contains(account) { query.account = nil }
            if let category = query.category, !snapshot.categories.contains(category) { query.category = nil }
            snapshotID = UUID()
            await aliases.loadIfNeeded()
        }
        .task(id: Work(query: query, snapshot: snapshotID)) {
            guard let ledger else { return }
            report = nil
            let selectedQuery = query
            let result = await Task.detached(priority: .userInitiated) {
                SpendingInsights.evaluate(ledger, query: selectedQuery)
            }.value
            if !Task.isCancelled { report = result }
        }
        .task(id: requestID) {
            do {
                let projections = try await facade.readPaydayProjection()
                guard !Task.isCancelled else { return }
                payday = projections
                paydayUnavailable = false
            } catch {
                guard !Task.isCancelled else { return }
                payday = []
                paydayUnavailable = true
            }
        }
        .refreshable { requestID = UUID() }
        .onChange(of: scenePhase) { phase in
            if phase == .active { requestID = UUID() }
        }
        .onReceive(NotificationCenter.default.publisher(for: .automaticTransactionsDidPost)) { _ in
            requestID = UUID()
        }
        .onReceive(NotificationCenter.default.publisher(for: .subscriptionScheduleDidChange)) { event in
            if event.object as? String == facade.profileId { requestID = UUID() }
        }
        .onChange(of: amountsHidden) { hidden in
            if hidden { selected = nil }
        }
        .sheet(item: $selected) { insight in
            SpendingInsightEvidenceSheet(facade: facade, aliases: aliases, insight: insight) {
                selected = nil
                requestID = UUID()
            }
        }
    }

    private var nudgeSettings: some View {
        Section {
            Toggle(isOn: Binding(get: { nudgesEnabled }, set: setNudgesEnabled)) {
                Label("Spending Nudges", systemImage: "bell")
            }
            .disabled(requestingNudges)
        } footer: {
            Text("After you open PennyWise, it can schedule a weekly reminder when it finds an unusual spending pattern. The notification asks you to review Spending Insights.")
        }
    }

    private func setNudgesEnabled(_ enabled: Bool) {
        guard enabled else {
            nudgesEnabled = false
            Task { await SpendingInsightNudges.cancelProfile(facade.profileId) }
            return
        }
        requestingNudges = true
        Task {
            let permitted = await SpendingInsightNudges.requestPermission()
            requestingNudges = false
            guard SpendingInsightNudges.canChangePreference(facade) else { return }
            nudgesEnabled = permitted
            nudgePermissionDenied = !permitted
        }
    }

    @ViewBuilder private var paydaySection: some View {
        if !payday.isEmpty || paydayUnavailable {
            Section {
                ForEach(payday, id: \.currency) { row in paydayRow(row) }
                if paydayUnavailable {
                    Text("Couldn’t load payday projections.")
                        .foregroundStyle(.secondary)
                }
            } header: {
                Text("Payday Projection")
            } footer: {
                Text("Uses recorded cash and scheduled bills before the next income or through calendar month-end. Card balances reflect recorded card payments.")
            }
        }
    }

    private func paydayRow(_ row: PaydayProjectionRow) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(row.currency).font(.headline)
            if let name = row.incomeName, let date = row.incomeOn?.int64Value {
                LabeledContent("Next income") {
                    Text("\(aliases.displayName(for: name)) · \(CardStatementDate.local(date), format: .dateTime.month(.abbreviated).day())")
                }
            } else {
                LabeledContent("Through calendar month-end") {
                    Text(CardStatementDate.local(row.monthEnd), format: .dateTime.month(.abbreviated).day())
                }
            }
            if let balance = row.balanceMinor?.int64Value {
                LabeledContent("Recorded cash") { MoneyText(minorUnits: balance, currency: row.currency) }
            }
            if row.billsCount > 0 {
                LabeledContent("Scheduled payments") { Text(row.billsCount, format: .number) }
            }
            if let lowest = row.lowestMinor?.int64Value, let date = row.lowestOn?.int64Value {
                LabeledContent("Lowest projected balance") { MoneyText(minorUnits: lowest, currency: row.currency) }
                if let below = row.belowZeroFrom?.int64Value {
                    Label {
                        Text("Below zero from \(CardStatementDate.local(below), format: .dateTime.month(.abbreviated).day())")
                    } icon: { Image(systemName: "exclamationmark.triangle") }
                    .font(.footnote)
                    .foregroundStyle(.red)
                } else {
                    Text("Lowest on \(CardStatementDate.local(date), format: .dateTime.month(.abbreviated).day())")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            if row.isPartial {
                Text("Incomplete coverage. Check your account balances and card statements.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
        }
        .font(.subheadline)
    }

    private var filters: some View {
        Section {
            Picker("Compare completed", selection: $query.cycle) {
                Text("Weeks").tag(AnalyticsReviewCycle.week)
                Text("Months").tag(AnalyticsReviewCycle.month)
            }
            .onChange(of: query.cycle) { _ in query.olderBy = 0 }

            if let ledger {
                if !ledger.currencies.isEmpty {
                    Picker("Currency", selection: $query.currency) {
                        Text("All currencies").tag(String?.none)
                        ForEach(ledger.currencies, id: \.self) { Text($0).tag(Optional($0)) }
                    }
                }
                if !ledger.accounts.isEmpty {
                    Picker("Account", selection: $query.account) {
                        Text("All accounts").tag(SpendingInsightAccount?.none)
                        ForEach(ledger.accounts) { account in
                            MaskedText(account.title).tag(Optional(account))
                        }
                    }
                }
                if !ledger.categories.isEmpty {
                    Picker("Category", selection: $query.category) {
                        Text("All categories").tag(String?.none)
                        ForEach(ledger.categories, id: \.self) { category in
                            MaskedText(ledger.categoryTitle(category)).tag(Optional(category))
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder private func findings(_ report: SpendingInsightReport) -> some View {
        Section {
            HStack(spacing: AppSpacing.md) {
                Button {
                    query.olderBy += 1
                } label: {
                    Image(systemName: "chevron.backward")
                        .frame(minWidth: 44, minHeight: 44)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Previous completed period")
                .disabled(ledger?.earliest.map { $0 >= report.period.start.epochMillis } ?? true)

                Spacer(minLength: 0)
                Text(periodTitle(report.period))
                    .font(.subheadline.weight(.semibold))
                    .multilineTextAlignment(.center)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)

                Button {
                    query.olderBy -= 1
                } label: {
                    Image(systemName: "chevron.forward")
                        .frame(minWidth: 44, minHeight: 44)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Next completed period")
                .disabled(query.olderBy == 0)
            }
        }
        if report.insights.isEmpty {
            Section {
                Text("No spending insights for these filters.")
                Text("Spending patterns need comparable transactions from earlier completed periods.")
                    .foregroundStyle(.secondary)
                    .font(.footnote)
            }
        } else {
            ForEach(currencies(in: report), id: \.self) { currency in
                Section(currency) {
                    ForEach(report.insights.filter { $0.currency == currency }) { insight in
                        Button {
                            selected = insight
                        } label: {
                            InsightFindingRow(insight: insight, aliases: aliases)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }

    private func currencies(in report: SpendingInsightReport) -> [String] {
        Array(Set(report.insights.map(\.currency))).sorted()
    }

    private func periodTitle(_ interval: DateInterval) -> String {
        let start = interval.start.formatted(date: .abbreviated, time: .omitted)
        let last = interval.end.addingTimeInterval(-1).formatted(date: .abbreviated, time: .omitted)
        return String(localized: "\(start) – \(last)")
    }
}

private struct InsightFindingRow: View {
    let insight: SpendingInsight
    @ObservedObject var aliases: MerchantAliasStore

    var body: some View {
        HStack(alignment: .top, spacing: AppSpacing.sm) {
            Image(systemName: insight.fact.icon)
                .foregroundStyle(Color.accentColor)
                .frame(width: 26)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: AppSpacing.sm) {
                Text(insight.fact.title)
                    .font(.headline)
                details
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Image(systemName: "chevron.forward")
                .foregroundStyle(.secondary)
                .font(.caption.weight(.semibold))
                .accessibilityHidden(true)
        }
        .padding(.vertical, AppSpacing.sm)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityHint("Opens the underlying transactions")
    }

    @ViewBuilder private var details: some View {
        switch insight.fact {
        case let .categorySpike(category, spent, typical, cycles):
            MaskedText(category).font(.subheadline)
            money("Selected period", spent)
            money("Typical spending", typical)
            Text("Based on \(cycles) earlier periods, adjusted for the number of days.")
                .font(.footnote)
                .foregroundStyle(.secondary)
        case let .unusualExpense(merchant, category, spent, median):
            MaskedText(aliases.displayName(for: merchant)).font(.subheadline)
            MaskedText(category).font(.caption).foregroundStyle(.secondary)
            money("Your spending", spent)
            money("Typical purchase", median)
        case let .savingsRate(income, saved, percent):
            money("Income", income)
            money("Income after spending", saved)
            if percent != 0 && abs(percent) < 999 {
                Text(Decimal(percent) / 100, format: .percent)
                    .font(.subheadline.weight(.semibold))
            }
        }
    }

    private func money(_ title: LocalizedStringKey, _ amount: Int64) -> some View {
        LabeledContent(title) { MoneyText(minorUnits: amount, currency: insight.currency) }
            .font(.subheadline)
    }
}

private extension SpendingInsight.Fact {
    var title: LocalizedStringKey {
        switch self {
        case .categorySpike: "Category spending rose"
        case .unusualExpense: "Unusually large purchase"
        case .savingsRate(_, let saved, _):
            saved < 0 ? "Spending exceeded income" : "Income left after spending"
        }
    }

    var icon: String {
        switch self {
        case .categorySpike: "chart.line.uptrend.xyaxis"
        case .unusualExpense: "cart"
        case .savingsRate: "arrow.up.arrow.down.circle"
        }
    }
}

private struct SpendingInsightEvidenceSheet: View {
    let facade: PennyWiseSharedFacade
    @ObservedObject var aliases: MerchantAliasStore
    let insight: SpendingInsight
    let onChange: () -> Void

    @Environment(\.dismiss) private var dismiss
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @State private var selected: SharedRecentTransactionItem?

    var body: some View {
        NavigationStack {
            List {
                if amountsHidden {
                    Label("Show amounts to view spending insights.", systemImage: "eye.slash")
                } else {
                    evidence(insight.current, title: "Selected period")
                    if !insight.earlier.isEmpty {
                        evidence(insight.earlier, title: "Earlier periods")
                    }
                }
            }
            .navigationTitle("Supporting Transactions")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } }
            }
        }
        .sheet(item: $selected) { row in
            NavigationStack {
                TransactionDetailView(transactionId: row.transactionId, facade: facade, onUpdate: {
                    selected = nil
                    onChange()
                })
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button("Done") { selected = nil } }
                }
            }
        }
    }

    private func evidence(_ rows: [SpendingInsight.Evidence], title: LocalizedStringKey) -> some View {
        Section(title) {
            ForEach(Array(rows.enumerated()), id: \.offset) { _, entry in
                Button {
                    selected = entry.row
                } label: {
                    HStack(spacing: AppSpacing.sm) {
                        VStack(alignment: .leading, spacing: AppSpacing.xs) {
                            MaskedText(aliases.displayName(for: entry.row)).font(.body)
                            MaskedText(entry.row.category).font(.caption).foregroundStyle(.secondary)
                            Text(Date(epochMillis: entry.row.occurredAtEpochMillis), style: .date)
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        VStack(alignment: .trailing, spacing: AppSpacing.xs) {
                            MoneyText(minorUnits: entry.minor, currency: entry.row.currency)
                                .font(AppTypography.amountSmall)
                            Text(entry.isIncome ? "Income" : entry.minor < 0 ? "Refund" : "Spending")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .combine)
            }
        }
    }
}
