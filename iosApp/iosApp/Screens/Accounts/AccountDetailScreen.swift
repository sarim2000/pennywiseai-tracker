import Charts
import Shared
import SwiftUI
import UIKit

struct AccountDetailScreen: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    @ObservedObject private var appLock = AppLockManager.shared
    @State var bankName: String
    let accountLast4: String
    @ObservedObject var viewModel: AccountsViewModel
    @State private var showEditSheet = false
    @State private var showLowBalanceAlert = false
    @State private var selectedTransaction: SharedRecentTransactionItem?
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpacing.lg) {
                balanceCard
                if let account = currentAccount, account.isCreditCard, !account.accountLast4.isEmpty {
                    VStack(alignment: .leading, spacing: AppSpacing.md) {
                        if let card = viewModel.cards.first(where: {
                            $0.bankName == account.bankName && $0.cardLast4 == account.accountLast4 &&
                                $0.cardType == "CREDIT" && $0.currency == account.currency
                        }) {
                            CardStatementSummary(
                                settings: card.statementSettings, currency: account.currency,
                                outstanding: account.balanceMinor, reportedCredit: card.reportedCredit
                            )
                            NavigationLink {
                                CardStatementPaymentsScreen(facade: viewModel.facade, bankName: account.bankName,
                                                           last4: account.accountLast4, currency: account.currency)
                            } label: {
                                Label("Statement Payments", systemImage: "creditcard.and.123")
                            }
                        }
                        NavigationLink {
                            CardStatementScreen(
                                facade: viewModel.facade, bankName: account.bankName, last4: account.accountLast4,
                                currency: account.currency, onSave: viewModel.loadAccounts
                            )
                        } label: {
                            Label("Card Schedule & Limit", systemImage: "calendar")
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(AppSpacing.md)
                    .background(AppColors.surface(isAmoled: isAmoled), in: RoundedRectangle(cornerRadius: AppCornerRadius.large))
                }
                if let account = currentAccount {
                    if account.supportsLowBalanceAlert {
                        Button {
                            showLowBalanceAlert = true
                        } label: {
                            HStack {
                                Label("Low Balance Alert", systemImage: "bell.badge")
                                Spacer()
                                if let threshold = account.lowBalanceThresholdMinor?.int64Value {
                                    MoneyText(minorUnits: threshold, currency: account.currency)
                                        .foregroundStyle(.secondary)
                                } else {
                                    Text("Off").foregroundStyle(.secondary)
                                }
                            }
                            .padding(AppSpacing.md)
                            .background(AppColors.surface(isAmoled: isAmoled), in: RoundedRectangle(cornerRadius: AppCornerRadius.large))
                        }
                    }
                    NavigationLink {
                        BalanceHistoryScreen(account: account, facade: viewModel.facade)
                    } label: {
                        Label("Balance History", systemImage: "clock.arrow.circlepath")
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(AppSpacing.md)
                            .background(AppColors.surface(isAmoled: isAmoled), in: RoundedRectangle(cornerRadius: AppCornerRadius.large))
                    }
                }

                transactionsSection
            }
            .padding(.horizontal, AppSpacing.md)
            .padding(.top, AppSpacing.sm)
            .padding(.bottom, AppSpacing.xl)
        }
        .navigationTitle(bankName)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                if let account = currentAccount {
                    let identity = HomeAccountPreferences.Identity(account)
                    let isMain = viewModel.homePreferences.main == identity
                    let isHidden = viewModel.homePreferences.hidden.contains(identity)
                    Menu {
                        if !account.isCreditCard {
                            Button(isMain ? "Unpin Main Account" : "Set as Main Account", systemImage: isMain ? "pin.slash" : "pin") {
                                viewModel.toggleMainAccount(account)
                            }
                        }
                        Button(isHidden ? "Show on Home" : "Hide from Home", systemImage: isHidden ? "eye" : "eye.slash") {
                            viewModel.toggleHomeVisibility(account)
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                            .accessibilityLabel("Home account settings")
                    }
                }
                Button {
                    showEditSheet = true
                } label: {
                    Image(systemName: "pencil")
                }
            }
        }
        .onAppear {
            viewModel.loadAccounts()
            viewModel.loadAccountTransactions(
                bankName: bankName,
                accountLast4: accountLast4
            )
        }
        .sheet(isPresented: $showEditSheet) {
            NavigationStack {
                AddEditAccountScreen(
                    viewModel: viewModel,
                    editAccount: currentAccount,
                    onSave: { savedBank in
                        viewModel.loadAccounts()
                        bankName = savedBank
                        viewModel.loadAccountTransactions(
                            bankName: bankName,
                            accountLast4: accountLast4
                        )
                    }
                )
            }
        }
        .sheet(item: $selectedTransaction) { item in
            TransactionDetailSheet(item: item, onUpdate: {
                // A manual account's balance follows its transactions, so reload it too.
                viewModel.loadAccounts()
                viewModel.loadAccountTransactions(bankName: bankName, accountLast4: accountLast4)
            })
        }
        .sheet(isPresented: $showLowBalanceAlert) {
            if let account = currentAccount, account.supportsLowBalanceAlert, !appLock.isLocked {
                LowBalanceAlertEditor(account: account, facade: viewModel.facade, onSave: viewModel.loadAccounts)
            }
        }
        .onChange(of: appLock.isLocked) { locked in
            if locked { showLowBalanceAlert = false }
        }
    }

    private var currentAccount: SharedAccountItem? {
        viewModel.accounts.first {
            $0.bankName == bankName && $0.accountLast4 == accountLast4
        }
    }

    // MARK: - Balance Card

    @ViewBuilder
    private var balanceCard: some View {
        VStack(spacing: AppSpacing.md) {
            HStack(spacing: AppSpacing.md) {
                BankLogo(
                    bankName: bankName,
                    fallback: currentAccount?.isCreditCard == true ? "creditcard.fill" : "building.columns.fill",
                    size: 28
                )
                    .font(.title2)
                    .foregroundStyle(.blue)

                VStack(alignment: .leading, spacing: AppSpacing.xs) {
                    Text(bankName)
                        .font(AppTypography.headline)
                    HStack(spacing: AppSpacing.xs) {
                        Text("••\(accountLast4)")
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                        if let type = currentAccount?.accountType {
                            AccountTypeBadge(type: type)
                        }
                    }
                }

                Spacer()
            }

            Divider()

            VStack(spacing: AppSpacing.xs) {
                Text(currentAccount?.isCreditCard == true ? "Outstanding" : "Balance")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
                MoneyText(
                    minorUnits: currentAccount?.balanceMinor ?? 0,
                    currency: currentAccount?.currency ?? CurrencyManager.shared.displayCurrency
                )
                .font(AppTypography.amountLarge)
            }

            if let account = currentAccount {
                if let threshold = account.lowBalanceThresholdMinor, account.balanceMinor <= threshold.int64Value {
                    Label("Balance is at or below your alert threshold", systemImage: "exclamationmark.triangle")
                        .font(AppTypography.caption)
                        .foregroundStyle(.orange)
                        .hiddenWhileAmountsHidden()
                }
                Text("Last updated: \(Date(epochMillis: account.lastUpdatedEpochMillis).formatted(as: "dd MMM yyyy, HH:mm"))")
                    .font(AppTypography.caption2)
                    .foregroundStyle(.tertiary)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(AppSpacing.lg)
        .background(AppColors.surface(isAmoled: isAmoled))
        .clipShape(RoundedRectangle(cornerRadius: AppCornerRadius.large))
    }

    // MARK: - Transactions Section

    @ViewBuilder
    private var transactionsSection: some View {
        VStack(alignment: .leading, spacing: AppSpacing.md) {
            HStack {
                Text("Transactions")
                    .font(AppTypography.headline)
                Spacer()
                Text("\(viewModel.detailTransactions.count)")
                    .font(AppTypography.caption)
                    .foregroundStyle(.secondary)
            }

            if viewModel.detailTransactions.isEmpty {
                EmptyStateView(
                    title: "No Transactions",
                    systemImage: "tray",
                    message: "Transactions for this account will show here."
                )
            } else {
                ForEach(viewModel.detailTransactions, id: \.transactionId) { item in
                    Button { selectedTransaction = item } label: {
                        TransactionRow(item: item)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }
}

private struct LowBalanceAlertEditor: View {
    let account: SharedAccountItem
    let facade: PennyWiseSharedFacade
    let onSave: () -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @State private var text = ""
    @State private var error: String?
    @State private var saving = false
    @State private var needsNotificationPermission = false
    private let original: AmountFormatter.ExistingEntry?

    init(account: SharedAccountItem, facade: PennyWiseSharedFacade, onSave: @escaping () -> Void) {
        self.account = account
        self.facade = facade
        self.onSave = onSave
        let original = account.lowBalanceThresholdMinor.map {
            AmountFormatter.ExistingEntry(minorUnits: $0.int64Value, currency: account.currency)
        }
        self.original = original
        _text = State(initialValue: original?.text ?? "")
    }

    private var isBlank: Bool { text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    private var threshold: Int64? {
        guard !isBlank else { return nil }
        return original?.unchangedMinorUnits(field: text, currency: account.currency)
            ?? AmountFormatter.minorUnits(field: text, currency: account.currency)
    }

    private var invalid: Bool { !isBlank && (threshold == nil || (threshold ?? 0) < 0) }
    private var covered: Bool { appLock.isLocked || (appLock.appLockEnabled && scenePhase != .active) }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    LabeledContent("Current balance") {
                        MoneyText(minorUnits: account.balanceMinor, currency: account.currency)
                    }
                    LabeledContent("Balance threshold") {
                        TextField(account.currency, text: $text)
                            .keyboardType(.decimalPad)
                            .multilineTextAlignment(.trailing)
                    }
                    if invalid {
                        Text(AmountFormatter.entryProblem(field: text, currency: account.currency)
                             ?? String(localized: "Enter zero or a positive amount."))
                            .foregroundStyle(.red)
                    }
                } footer: {
                    Text("PennyWise can notify you when a bank message takes this account from above the threshold to at or below it. Leave the field blank to turn the alert off.")
                }
                if let error { Text(error).foregroundStyle(.red) }
                if needsNotificationPermission {
                    Section {
                        Button("Allow Notifications in Settings") {
                            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                        }
                    } footer: {
                        Text("The threshold is saved. Allow notifications to receive low balance alerts.")
                    }
                }
            }
            .navigationTitle("Low Balance Alert")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { Task { await save() } }.disabled(invalid || saving)
                }
            }
            .disabled(saving)
        }
        .accessibilityHidden(covered)
        .allowsHitTesting(!covered)
        .overlay {
            if covered { Rectangle().fill(.background).ignoresSafeArea() }
        }
    }

    @MainActor private func save() async {
        guard !saving, !invalid else { return }
        saving = true
        defer { saving = false }
        do {
            try await facade.setLowBalanceAlert(bankName: account.bankName, accountLast4: account.accountLast4,
                                                currency: account.currency, thresholdMinor: threshold.map { KotlinLong(value: $0) })
            onSave()
            if threshold != nil, !(await BudgetAlerts.requestNotificationPermission()) {
                needsNotificationPermission = true
                return
            }
            dismiss()
        } catch {
            self.error = String(localized: "Couldn’t save this balance alert. Open the account again and retry.")
        }
    }
}

enum AccountBalanceHistory {
    struct Point: Identifiable {
        let id: Int64
        let date: Date
        let balanceMinor: Int64
    }

    static func points(_ checkpoints: [SharedBalanceCheckpoint], currency: String) -> [Point] {
        let ordered = checkpoints.filter { $0.currency.caseInsensitiveCompare(currency) == .orderedSame }
            .sorted {
                if $0.timestampEpochMillis != $1.timestampEpochMillis {
                    return $0.timestampEpochMillis < $1.timestampEpochMillis
                }
                return $0.id > $1.id
            }
        // The latest checkpoint ID at a shared timestamp is the balance the ledger reports.
        var seen = Set<Int64>()
        return ordered.compactMap {
            guard seen.insert($0.timestampEpochMillis).inserted else { return nil }
            return Point(id: $0.id, date: Date(epochMillis: $0.timestampEpochMillis), balanceMinor: $0.balanceMinor)
        }
    }

    static func nearest(to date: Date, in points: [Point]) -> Point? {
        points.min {
            abs($0.date.timeIntervalSince(date)) < abs($1.date.timeIntervalSince(date))
        }
    }

    static func axisDates(for points: [Point], calendar: Calendar = .current) -> [Date] {
        var days = Set<Date>()
        let checkpoints = points.map(\.date).filter { days.insert(calendar.startOfDay(for: $0)).inserted }
        guard checkpoints.count > 4 else { return checkpoints }
        return (0..<4).map { checkpoints[$0 * (checkpoints.count - 1) / 3] }
    }

    static func transactions(
        _ rows: [SharedRecentTransactionItem], bankName: String, last4: String, currency: String,
        on date: Date, calendar: Calendar = .current
    ) -> [SharedRecentTransactionItem] {
        guard let day = calendar.dateInterval(of: .day, for: date) else { return [] }
        return rows.filter {
            $0.bankName == bankName && ($0.accountLast4 ?? "") == last4 &&
                $0.currency.caseInsensitiveCompare(currency) == .orderedSame &&
                $0.occurredAtEpochMillis >= day.start.epochMillis && $0.occurredAtEpochMillis < day.end.epochMillis
        }.sorted {
            if $0.occurredAtEpochMillis != $1.occurredAtEpochMillis {
                return $0.occurredAtEpochMillis > $1.occurredAtEpochMillis
            }
            return $0.transactionId > $1.transactionId
        }
    }
}

private struct BalanceHistoryScreen: View {
    let account: SharedAccountItem
    let facade: PennyWiseSharedFacade

    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @ObservedObject private var profiles = LocalProfilesStore.shared
    @State private var checkpoints: [SharedBalanceCheckpoint] = []
    @State private var points: [AccountBalanceHistory.Point] = []
    @State private var cursor: SharedBalanceCheckpoint?
    @State private var selectedID: Int64?
    @State private var hasMore = true
    @State private var loading = false
    @State private var loadFailed = false

    private var canReadLedger: Bool {
        scenePhase == .active && !appLock.isLocked && facade.isCurrentProfileScope &&
            profiles.activeProfile.id == facade.profileId && !LocalProfilePreferences.isErasePending(facade.profileId)
    }

    private var needsPrivacyCover: Bool {
        appLock.isLocked || !facade.isCurrentProfileScope || profiles.activeProfile.id != facade.profileId ||
            (appLock.appLockEnabled && scenePhase != .active)
    }

    var body: some View {
        List {
            if !amountsHidden, !points.isEmpty {
                Section {
                    AccountBalanceTrend(points: points, currency: account.currency, selection: $selectedID)
                    if let selected = points.first(where: { $0.id == selectedID }) {
                        selectionRow(selected)
                    }
                } header: {
                    Text("Balance Trend")
                }
            }

            Section {
                ForEach(checkpoints, id: \.id) { checkpoint in
                    LabeledContent {
                        AmountText(amountMinor: checkpoint.balanceMinor, currency: account.currency)
                    } label: {
                        Text(Date(epochMillis: checkpoint.timestampEpochMillis), format: .dateTime.year().month().day().hour().minute())
                    }
                }
                if loading || (cursor == nil && hasMore && !loadFailed) {
                    ProgressView()
                } else if loadFailed {
                    Button("Retry loading balances") { Task { await loadNextPage() } }
                } else if checkpoints.isEmpty {
                    Text("No balance checkpoints")
                        .foregroundStyle(.secondary)
                }
                if hasMore && !loading && !loadFailed && cursor != nil {
                    Button("Load more") { Task { await loadNextPage() } }
                }
            } footer: {
                Text("Shows saved balance checkpoints for this account. The current balance can also reflect transactions added since the latest checkpoint.")
            }
        }
        .navigationTitle("Balance History")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if canReadLedger { ToolbarItem(placement: .topBarTrailing) { HideAmountsButton() } }
        }
        .allowsHitTesting(!needsPrivacyCover)
        .accessibilityHidden(needsPrivacyCover)
        .overlay {
            if needsPrivacyCover { Color(uiColor: .systemBackground).ignoresSafeArea() }
        }
        .task(id: canReadLedger) {
            if canReadLedger, cursor == nil, hasMore { await loadNextPage() }
        }
        .onChange(of: needsPrivacyCover) { if $0 { selectedID = nil } }
        .onChange(of: amountsHidden) { if $0 { selectedID = nil } }
    }

    private func selectionRow(_ point: AccountBalanceHistory.Point) -> some View {
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            LabeledContent {
                MoneyText(minorUnits: point.balanceMinor, currency: account.currency)
            } label: {
                Text(point.date, format: .dateTime.year().month().day().hour().minute())
            }
            NavigationLink {
                BalanceHistoryTransactions(account: account, facade: facade, date: point.date)
            } label: {
                Text("View Transactions on This Day")
            }
            .disabled(!canReadLedger)
            Button("Clear Selection") { selectedID = nil }
                .font(AppTypography.caption)
        }
    }

    private func loadNextPage() async {
        guard canReadLedger, hasMore, !loading else { return }
        loading = true
        defer { loading = false }
        do {
            let more = try await facade.accountBalanceHistory(
                bankName: account.bankName, accountLast4: account.accountLast4,
                beforeTime: cursor?.timestampEpochMillis ?? .max, beforeId: cursor?.id ?? .max
            )
            guard !Task.isCancelled, canReadLedger else { return }
            cursor = more.last ?? cursor
            checkpoints += more.filter { $0.currency.caseInsensitiveCompare(account.currency) == .orderedSame }
            points = AccountBalanceHistory.points(checkpoints, currency: account.currency)
            loadFailed = false
            hasMore = more.count == 50
        } catch {
            if !Task.isCancelled && canReadLedger { loadFailed = true }
        }
    }
}

private struct AccountBalanceTrend: View {
    let points: [AccountBalanceHistory.Point]
    let currency: String
    @Binding var selection: Int64?

    private var selected: AccountBalanceHistory.Point? { points.first { $0.id == selection } }
    private var factor: Double { Double(MinorUnits.shared.factor(currency: currency)) }

    var body: some View {
        Chart {
            ForEach(points) { point in
                LineMark(x: .value("Date", point.date), y: .value("Balance", Double(point.balanceMinor) / factor))
                    .foregroundStyle(Color.accentColor)
                if points.count == 1 || point.id == selection {
                    PointMark(x: .value("Date", point.date), y: .value("Balance", Double(point.balanceMinor) / factor))
                        .foregroundStyle(Color.accentColor)
                }
            }
            if let selected {
                RuleMark(x: .value("Selected date", selected.date))
                    .foregroundStyle(Color.secondary.opacity(0.55))
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [3, 3]))
            }
        }
        .chartYScale(domain: .automatic(includesZero: false))
        .chartXScale(range: .plotDimension(startPadding: AppSpacing.xl, endPadding: AppSpacing.xl))
        .chartXAxis {
            AxisMarks(values: AccountBalanceHistory.axisDates(for: points)) { mark in
                AxisGridLine()
                if let date = mark.as(Date.self) {
                    AxisValueLabel {
                        Text(date.formatted(axisDateFormat)).font(.caption2)
                    }
                }
            }
        }
        .chartYAxis {
            AxisMarks(position: .leading, values: .automatic(desiredCount: 4)) { mark in
                AxisGridLine()
                if let value = mark.as(Double.self), let minor = Int64(exactly: (value * factor).rounded()) {
                    AxisValueLabel {
                        MoneyText(minorUnits: minor, currency: currency).font(.caption2)
                    }
                }
            }
        }
        .chartOverlay { proxy in
            GeometryReader { geometry in
                Rectangle()
                    .fill(.clear)
                    .contentShape(Rectangle())
                    .gesture(SpatialTapGesture().onEnded { value in
                        select(at: value.location, proxy: proxy, geometry: geometry, toggle: true)
                    })
                    .simultaneousGesture(DragGesture(minimumDistance: AppSpacing.sm).onChanged { value in
                        guard abs(value.translation.width) > abs(value.translation.height),
                              plotFrame(proxy, geometry).contains(value.startLocation) else { return }
                        select(at: value.location, proxy: proxy, geometry: geometry, toggle: false)
                    })
                    .accessibilityHidden(true)
            }
        }
        .frame(height: 192)
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Balance Trend")
        .accessibilityValue(accessibilityValue)
        .accessibilityAdjustableAction { direction in
            guard !points.isEmpty else { return }
            let current = points.firstIndex { $0.id == selection }
            switch direction {
            case .increment: selection = points[min((current ?? -1) + 1, points.count - 1)].id
            case .decrement: selection = points[max((current ?? points.count) - 1, 0)].id
            @unknown default: break
            }
        }
    }

    private var axisDateFormat: Date.FormatStyle {
        if let first = points.first?.date, let last = points.last?.date,
           !Calendar.current.isDate(first, equalTo: last, toGranularity: .year) {
            return .dateTime.month(.abbreviated).day().year(.twoDigits)
        }
        return .dateTime.month(.abbreviated).day()
    }

    private var accessibilityValue: String {
        guard let point = selected else { return String(localized: "Choose a balance checkpoint.") }
        let time = point.date.formatted(date: .abbreviated, time: .shortened)
        let balance = AmountFormatter.format(minorUnits: point.balanceMinor, currency: currency)
        return String(localized: "\(time), \(balance)")
    }

    private func plotFrame(_ proxy: ChartProxy, _ geometry: GeometryProxy) -> CGRect {
        if #available(iOS 17, *) {
            return proxy.plotFrame.map { geometry[$0] } ?? .null
        }
        return geometry[proxy.plotAreaFrame]
    }

    private func select(at location: CGPoint, proxy: ChartProxy, geometry: GeometryProxy, toggle: Bool) {
        let plot = plotFrame(proxy, geometry)
        guard toggle ? plot.contains(location) : !plot.isNull else { return }
        if points.count == 1, let point = points.first {
            selection = toggle && selection == point.id ? nil : point.id
            return
        }
        let x = min(max(location.x - plot.minX, 0), plot.width)
        guard let date: Date = proxy.value(atX: x), let point = AccountBalanceHistory.nearest(to: date, in: points) else { return }
        selection = toggle && selection == point.id ? nil : point.id
    }
}

private struct BalanceHistoryTransactions: View {
    let account: SharedAccountItem
    let facade: PennyWiseSharedFacade
    let date: Date

    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @ObservedObject private var profiles = LocalProfilesStore.shared
    @State private var rows: [SharedRecentTransactionItem]?
    @State private var reloadID = UUID()

    private struct LoadRequest: Hashable {
        let canRead: Bool
        let revision: UUID
    }

    private var canReadLedger: Bool {
        scenePhase == .active && !appLock.isLocked && facade.isCurrentProfileScope &&
            profiles.activeProfile.id == facade.profileId && !LocalProfilePreferences.isErasePending(facade.profileId)
    }

    private var needsPrivacyCover: Bool {
        appLock.isLocked || !facade.isCurrentProfileScope || profiles.activeProfile.id != facade.profileId ||
            (appLock.appLockEnabled && scenePhase != .active)
    }

    var body: some View {
        List {
            if let rows {
                if rows.isEmpty {
                    Text("No transactions for this account and currency on this day.")
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(rows) { row in
                        NavigationLink {
                            TransactionDetailView(transactionId: row.transactionId, facade: facade, onUpdate: { reloadID = UUID() })
                        } label: {
                            TransactionRow(item: row)
                        }
                    }
                }
            } else {
                ProgressView()
            }
        }
        .navigationTitle(date.formatted(date: .abbreviated, time: .omitted))
        .navigationBarTitleDisplayMode(.inline)
        .accessibilityHidden(needsPrivacyCover)
        .allowsHitTesting(!needsPrivacyCover)
        .overlay {
            if needsPrivacyCover { Color(uiColor: .systemBackground).ignoresSafeArea() }
        }
        .task(id: LoadRequest(canRead: canReadLedger, revision: reloadID)) {
            if canReadLedger { await load() }
        }
        .onChange(of: needsPrivacyCover) { if $0 { rows = nil } }
    }

    private func load() async {
        guard canReadLedger else { return }
        let ledger = facade
        let bank = account.bankName
        let suffix = account.accountLast4
        let currency = account.currency
        let localDay = date
        let result = await Task.detached(priority: .userInitiated) {
            AccountBalanceHistory.transactions(
                ledger.getAccountTransactions(bankName: bank, accountLast4: suffix),
                bankName: bank, last4: suffix, currency: currency, on: localDay
            )
        }.value
        guard !Task.isCancelled, canReadLedger else { return }
        rows = result
    }
}
