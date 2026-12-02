import Shared
import SwiftUI

// MARK: - Enums

enum TransactionSortOrder: String, CaseIterable {
    case newestFirst = "Newest"
    case oldestFirst = "Oldest"
    case amountHigh = "Amount (High)"
    case amountLow = "Amount (Low)"
}

enum TransactionTypeFilter: String, CaseIterable {
    case all = "All"
    case income = "INCOME"
    case expense = "EXPENSE"
    case credit = "CREDIT"
    case transfer = "TRANSFER"
    case investment = "INVESTMENT"

    var displayName: String {
        switch self {
        case .all: return "All Types"
        case .income: return "Income"
        case .expense: return "Expense"
        case .credit: return "Credit"
        case .transfer: return "Transfer"
        case .investment: return "Investment"
        }
    }

    var icon: String {
        switch self {
        case .all: return "line.3.horizontal.decrease.circle"
        case .income: return "arrow.down.circle.fill"
        case .expense: return "arrow.up.circle.fill"
        case .credit: return "creditcard.fill"
        case .transfer: return "arrow.left.arrow.right.circle.fill"
        case .investment: return "chart.line.uptrend.xyaxis.circle.fill"
        }
    }

    /// Whether `row` is listed under this filter. A refund lowers spending, so it is listed
    /// under Expense and not Income, as in Analytics and the totals card.
    func matches(_ row: SharedRecentTransactionItem) -> Bool {
        let isRefund = PeriodSpending.shared.isRefund(row: row)
        switch self {
        case .all: return true
        case .income: return row.transactionType == rawValue && !isRefund
        case .expense: return row.transactionType == rawValue || isRefund
        default: return row.transactionType == rawValue
        }
    }
}

enum DatePeriodFilter: String, CaseIterable {
    case thisMonth = "This Month"
    case lastMonth = "Last Month"
    case currentFY = "Current FY"
    case allTime = "All Time"
    case custom = "Custom"

    var icon: String {
        switch self {
        case .thisMonth: return "calendar"
        case .lastMonth: return "calendar.badge.clock"
        case .currentFY: return "calendar.badge.checkmark"
        case .allTime: return "infinity"
        case .custom: return "calendar.badge.plus"
        }
    }

    func dateRange() -> (start: Date, end: Date)? {
        let calendar = Calendar.current
        let today = Date()

        switch self {
        case .thisMonth:
            guard let start = calendar.date(from: calendar.dateComponents([.year, .month], from: today)) else { return nil }
            return (start, today)
        case .lastMonth:
            guard let thisMonthStart = calendar.date(from: calendar.dateComponents([.year, .month], from: today)),
                  let lastMonthStart = calendar.date(byAdding: .month, value: -1, to: thisMonthStart),
                  let lastMonthEnd = calendar.date(byAdding: .day, value: -1, to: thisMonthStart) else { return nil }
            return (lastMonthStart, lastMonthEnd)
        case .currentFY:
            let components = calendar.dateComponents([.year, .month], from: today)
            let year = components.year ?? 2026
            let month = components.month ?? 1
            // Indian Financial Year: April 1 to March 31
            let fyYear = month >= 4 ? year : year - 1
            var fyStartComponents = DateComponents()
            fyStartComponents.year = fyYear
            fyStartComponents.month = 4
            fyStartComponents.day = 1
            guard let fyStart = calendar.date(from: fyStartComponents) else { return nil }
            return (fyStart, today)
        case .allTime:
            return nil
        case .custom:
            return nil
        }
    }
}

// MARK: - TransactionListView

struct TransactionListView: View {
    private let facade: PennyWiseSharedFacade

    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @State private var transactions: [SharedRecentTransactionItem] = []
    @State private var searchText = ""
    @State private var selectedDatePeriod: DatePeriodFilter = .allTime
    @State private var selectedTypeFilter: TransactionTypeFilter = .all
    @State private var selectedCategory: String? = nil
    @State private var sortOrder: TransactionSortOrder = .newestFirst
    @State private var categories: [String] = []
    @State private var tags: [SharedTagItem] = []
    @State private var selectedTag: SharedTagItem? = nil
    /// The rows carrying [selectedTag], read when it is picked and on every reload.
    @State private var taggedIds: Set<Int64> = []
    /// Tag names are free text, so their numbers are masked while amounts are hidden.
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @State private var showDeleteConfirmation = false
    @State private var transactionToDelete: SharedRecentTransactionItem? = nil
    @State private var editingTransactionId: Int64? = nil
    @State private var showCustomDateSheet = false
    @State private var customDateFrom: Date = Calendar.current.date(byAdding: .month, value: -1, to: Date()) ?? Date()
    @State private var customDateTo: Date = Date()
    @State private var isLoading = true
    @State private var csvFileURL: URL? = nil
    @State private var showShareSheet = false
    @State private var converter: CurrencyConverter?
    @Environment(\.isAmoledActive) private var isAmoled

    /// [day]: open on that one device-calendar day (the spending calendar's tap-through)
    /// instead of all time.
    init(facade: PennyWiseSharedFacade, day: Date? = nil) {
        self.facade = facade
        if let day {
            _selectedDatePeriod = State(initialValue: .custom)
            _customDateFrom = State(initialValue: day)
            _customDateTo = State(initialValue: day)
        }
    }

    private var hasActiveFilters: Bool {
        selectedDatePeriod != .allTime || selectedTypeFilter != .all || selectedCategory != nil || selectedTag != nil
    }

    private func clearAllFilters() {
        selectedDatePeriod = .allTime
        selectedTypeFilter = .all
        selectedCategory = nil
        selectTag(nil)
    }

    private func selectTag(_ tag: SharedTagItem?) {
        selectedTag = tag
        taggedIds = tag.map { Set(facade.getTransactionIdsWithTag(tagId: $0.id).map(\.int64Value)) } ?? []
    }

    private var filteredTransactions: [SharedRecentTransactionItem] {
        var result = transactions

        // Date period filter: whole device-calendar days, up to the start of the day after the
        // last one (a fixed 86,399 s end misses the last hour of a day a clock change lengthens).
        if selectedDatePeriod == .custom {
            let days = SpendingPeriod.days(from: customDateFrom, through: customDateTo)
            result = result.filter { days.contains(epochMillis: $0.occurredAtEpochMillis) }
        } else if let range = selectedDatePeriod.dateRange() {
            let days = SpendingPeriod.days(from: range.start, through: range.end)
            result = result.filter { days.contains(epochMillis: $0.occurredAtEpochMillis) }
        }

        if !searchText.isEmpty {
            let query = searchText.lowercased()
            result = result.filter {
                $0.merchantName.lowercased().contains(query) ||
                    ($0.note?.lowercased().contains(query) ?? false) ||
                    $0.category.lowercased().contains(query) ||
                    // A split row is found by the categories of its parts too.
                    $0.splits.contains { $0.category.lowercased().contains(query) }
            }
        }

        if selectedTypeFilter != .all {
            result = result.filter { selectedTypeFilter.matches($0) }
        }

        // The totals above then count the rows carrying the tag, each in its own currency.
        if selectedTag != nil {
            result = result.filter { taggedIds.contains($0.transactionId) }
        }

        // A split row shows as its part in this category, so the totals above count only that part.
        if let category = selectedCategory {
            result = PeriodSpending.shared.categoryRows(rows: result).filter { $0.category == category }
        }

        switch sortOrder {
        case .newestFirst:
            result.sort { $0.occurredAtEpochMillis > $1.occurredAtEpochMillis }
        case .oldestFirst:
            result.sort { $0.occurredAtEpochMillis < $1.occurredAtEpochMillis }
        case .amountHigh:
            result.sort { $0.amountMinor > $1.amountMinor }
        case .amountLow:
            result.sort { $0.amountMinor < $1.amountMinor }
        }

        return result
    }

    private var groupedByMonth: [(key: String, items: [SharedRecentTransactionItem])] {
        let formatter = DateFormatter()
        formatter.dateFormat = "MMMM yyyy"

        var groups: [String: [SharedRecentTransactionItem]] = [:]
        var order: [String] = []

        for item in filteredTransactions {
            let date = Date(timeIntervalSince1970: Double(item.occurredAtEpochMillis) / 1000.0)
            let monthKey = formatter.string(from: date)
            if groups[monthKey] == nil {
                groups[monthKey] = []
                order.append(monthKey)
            }
            groups[monthKey]?.append(item)
        }

        // Sort items within each group by date (most recent first)
        for key in order {
            groups[key]?.sort { $0.occurredAtEpochMillis > $1.occurredAtEpochMillis }
        }

        return order.map { (key: $0, items: groups[$0] ?? []) }
    }

    /// Income / Expense / Net of the filtered rows, per currency and then
    /// converted to the display currency (never one cross-currency sum).
    private var totals: (income: ConvertedTotal, expense: ConvertedTotal, net: ConvertedTotal)? {
        guard let converter else { return nil }
        // Counted by the shared rule Home and Analytics use (PeriodSpending).
        let totals = converter.totalsOf(period: PeriodSpending.shared.totals(rows: filteredTransactions))
        return (totals.income, totals.spent, totals.net)
    }

    var body: some View {
        VStack(spacing: 0) {
            // Pinned header: opaque, so the list's sticky month header can't
            // show through or peek out from under the totals card.
            VStack(spacing: AppSpacing.xs) {
                filterBar
                if !filteredTransactions.isEmpty, let totals {
                    TransactionTotalsCard(income: totals.income, expense: totals.expense, net: totals.net)
                        .padding(.horizontal, AppSpacing.md)
                }
            }
            .padding(.bottom, AppSpacing.sm)
            .background(AppColors.background(isAmoled: isAmoled))
            .zIndex(1)
            transactionList
                .clipped()
        }
        .searchable(text: $searchText, prompt: "Search transactions")
        .navigationTitle("Transactions")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                NavigationLink(destination: AddEditTransactionView(facade: facade, onSave: reloadTransactions)) {
                    Image(systemName: "plus")
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                sortMenu
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button {
                    if let url = CsvExporter.generateCSV(from: filteredTransactions) {
                        csvFileURL = url
                        showShareSheet = true
                    }
                } label: {
                    Image(systemName: "square.and.arrow.up")
                }
                .disabled(filteredTransactions.isEmpty)
            }
        }
        .onAppear { reloadTransactions() }
        .navigationDestination(isPresented: Binding(
            get: { editingTransactionId != nil },
            set: { if !$0 { editingTransactionId = nil } }
        )) {
            if let editId = editingTransactionId {
                AddEditTransactionView(
                    facade: facade,
                    editingTransactionId: editId,
                    onSave: reloadTransactions
                )
            }
        }
        .alert("Delete Transaction", isPresented: $showDeleteConfirmation) {
            Button("Cancel", role: .cancel) {
                transactionToDelete = nil
            }
            Button("Delete", role: .destructive) {
                if let item = transactionToDelete {
                    let generator = UINotificationFeedbackGenerator()
                    generator.notificationOccurred(.success)
                    _ = facade.deleteTransaction(transactionId: item.transactionId)
                    reloadTransactions()
                    transactionToDelete = nil
                }
            }
        } message: {
            if let item = transactionToDelete {
                let merchant = AmountPrivacy.spoken(AmountPrivacy.maskAmounts(in: item.merchantName, hidden: amountsHidden))
                // Filtered to a category, a split row shows one part; deleting it deletes the whole purchase.
                if item.transferPairId != nil {
                    Text("\"\(merchant)\" is one side of a transfer. This deletes both sides.")
                } else if transactions.first(where: { $0.transactionId == item.transactionId })?.splits.isEmpty == false {
                    Text("\"\(merchant)\" is split across categories. This deletes the whole transaction, not just this part.")
                } else {
                    Text("Are you sure you want to delete the transaction \"\(merchant)\"?")
                }
            }
        }
        .sheet(isPresented: $showShareSheet) {
            if let url = csvFileURL {
                ShareSheet(activityItems: [url])
            }
        }
        .sheet(isPresented: $showCustomDateSheet) {
            customDateRangeSheet
        }
    }

    // MARK: - Filter Bar

    /// Android-parity filter header: ONE row of dropdown chips (period, type,
    /// category), each opening an anchored menu with checkmarks — instead of
    /// three stacked always-expanded chip rows. "Clear filters" lives in the
    /// toolbar's sort menu, same as Android's overflow.
    @ViewBuilder
    private var filterBar: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: AppSpacing.sm) {
                // Period — always highlighted, like Android's calendar chip.
                Menu {
                    ForEach(DatePeriodFilter.allCases, id: \.self) { period in
                        Button {
                            let generator = UIImpactFeedbackGenerator(style: .light)
                            generator.impactOccurred()
                            if period == .custom {
                                showCustomDateSheet = true
                            } else {
                                selectedDatePeriod = period
                            }
                        } label: {
                            if selectedDatePeriod == period {
                                Label(period.rawValue, systemImage: "checkmark")
                            } else {
                                Text(period.rawValue)
                            }
                        }
                    }
                } label: {
                    FilterMenuChipLabel(
                        label: selectedDatePeriod == .custom ? customDateLabel : selectedDatePeriod.rawValue,
                        icon: "calendar",
                        isActive: true
                    )
                }

                // Type — highlighted only when narrowed.
                Menu {
                    ForEach(TransactionTypeFilter.allCases, id: \.self) { filter in
                        Button {
                            let generator = UIImpactFeedbackGenerator(style: .light)
                            generator.impactOccurred()
                            selectedTypeFilter = filter
                        } label: {
                            if selectedTypeFilter == filter {
                                Label(filter.displayName, systemImage: "checkmark")
                            } else {
                                Label(filter.displayName, systemImage: filter.icon)
                            }
                        }
                    }
                } label: {
                    FilterMenuChipLabel(
                        label: selectedTypeFilter == .all ? "Type" : selectedTypeFilter.displayName,
                        icon: selectedTypeFilter == .all ? "line.3.horizontal.decrease" : selectedTypeFilter.icon,
                        isActive: selectedTypeFilter != .all
                    )
                }

                // Category — Android's "more filters" chip, minus profiles
                // (iOS has none yet).
                if !categories.isEmpty || selectedCategory != nil {
                    Menu {
                        Button {
                            selectedCategory = nil
                        } label: {
                            if selectedCategory == nil {
                                Label("All Categories", systemImage: "checkmark")
                            } else {
                                Text("All Categories")
                            }
                        }
                        Divider()
                        ForEach(categories, id: \.self) { category in
                            Button {
                                let generator = UIImpactFeedbackGenerator(style: .light)
                                generator.impactOccurred()
                                selectedCategory = category
                            } label: {
                                if selectedCategory == category {
                                    Label(category, systemImage: "checkmark")
                                } else {
                                    Text(category)
                                }
                            }
                        }
                    } label: {
                        FilterMenuChipLabel(
                            label: selectedCategory ?? "Category",
                            dotColor: selectedCategory.map { AppColors.categoryColor(for: $0) },
                            icon: selectedCategory == nil ? "slider.horizontal.3" : nil,
                            isActive: selectedCategory != nil
                        )
                    }
                }

                // Tag — only once a transaction carries one.
                if !tags.isEmpty || selectedTag != nil {
                    Menu {
                        Button {
                            selectTag(nil)
                        } label: {
                            if selectedTag == nil {
                                Label("All Tags", systemImage: "checkmark")
                            } else {
                                Text("All Tags")
                            }
                        }
                        Divider()
                        ForEach(tags, id: \.id) { tag in
                            Button {
                                let generator = UIImpactFeedbackGenerator(style: .light)
                                generator.impactOccurred()
                                selectTag(tag)
                            } label: {
                                let name = AmountPrivacy.maskAmounts(in: tag.name, hidden: amountsHidden)
                                if selectedTag?.id == tag.id {
                                    Label(name, systemImage: "checkmark")
                                } else {
                                    Text(name)
                                }
                            }
                        }
                    } label: {
                        FilterMenuChipLabel(
                            label: selectedTag.map { AmountPrivacy.maskAmounts(in: $0.name, hidden: amountsHidden) } ?? "Tag",
                            icon: "number",
                            isActive: selectedTag != nil
                        )
                    }
                }
            }
            .padding(.horizontal, AppSpacing.md)
        }
        .padding(.vertical, AppSpacing.sm)
    }

    // MARK: - Custom Date Label

    private var customDateLabel: String {
        let formatter = DateFormatter()
        formatter.dateFormat = "dd MMM"
        if Calendar.current.isDate(customDateFrom, inSameDayAs: customDateTo) {
            return formatter.string(from: customDateFrom)
        }
        return "\(formatter.string(from: customDateFrom)) - \(formatter.string(from: customDateTo))"
    }

    // MARK: - Custom Date Range Sheet

    private var customDateRangeSheet: some View {
        NavigationStack {
            Form {
                DatePicker("From", selection: $customDateFrom, displayedComponents: .date)
                DatePicker("To", selection: $customDateTo, in: customDateFrom..., displayedComponents: .date)
            }
            .navigationTitle("Custom Range")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        showCustomDateSheet = false
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Apply") {
                        selectedDatePeriod = .custom
                        showCustomDateSheet = false
                    }
                }
            }
        }
        .presentationDetents([.medium])
    }

    // MARK: - Transaction List

    @ViewBuilder
    private var transactionList: some View {
        if isLoading {
            TransactionSkeletonList()
        } else if filteredTransactions.isEmpty {
            emptyState
                .frame(maxHeight: .infinity)
        } else {
            let groups = groupedByMonth
            // Filtered to a category, a split row shows as its part there: say it's a part.
            let splitIds = selectedCategory == nil
                ? Set<Int64>()
                : Set(transactions.filter { !$0.splits.isEmpty }.map(\.transactionId))
            List {
                ForEach(groups, id: \.key) { group in
                    Section {
                        ForEach(group.items, id: \.transactionId) { item in
                            NavigationLink(destination: TransactionDetailView(transactionId: item.transactionId, facade: facade, onUpdate: reloadTransactions)) {
                                TransactionRow(item: item, isCard: false, isSplitPart: splitIds.contains(item.transactionId))
                            }
                            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                Button(role: .destructive) {
                                    transactionToDelete = item
                                    showDeleteConfirmation = true
                                } label: {
                                    Label("Delete", systemImage: "trash")
                                }
                            }
                            .swipeActions(edge: .leading, allowsFullSwipe: true) {
                                Button {
                                    editingTransactionId = item.transactionId
                                } label: {
                                    Label("Edit", systemImage: "pencil")
                                }
                                .tint(.blue)
                            }
                        }
                    } header: {
                        SectionHeaderView(title: group.key)
                            .listRowInsets(EdgeInsets())
                    }
                }
            }
            .listStyle(.plain)
            .refreshable {
                reloadTransactions()
            }
        }
    }

    // MARK: - Empty State

    @ViewBuilder
    private var emptyState: some View {
        let filtered = hasActiveFilters || !searchText.isEmpty
        EmptyStateView(
            title: filtered ? "No Results" : "No Transactions Yet",
            systemImage: filtered ? "magnifyingglass" : "tray",
            message: emptyStateMessage
        ) {
            if filtered {
                Button("Clear Filters") {
                    clearAllFilters()
                    searchText = ""
                }
                .buttonStyle(.bordered)
            } else {
                NavigationLink("Add Transaction") {
                    AddEditTransactionView(facade: facade, onSave: reloadTransactions)
                }
                .buttonStyle(.borderedProminent)
            }
        }
    }

    private var emptyStateMessage: String {
        if !searchText.isEmpty {
            return "No transactions match \"\(searchText)\". Try a different search."
        }
        if selectedDatePeriod != .allTime {
            return "No transactions found for the selected date range."
        }
        if selectedTypeFilter != .all {
            return "No \(selectedTypeFilter.displayName.lowercased()) transactions found."
        }
        if selectedCategory != nil {
            return "No transactions in this category."
        }
        if let selectedTag {
            return "No transactions tagged \(AmountPrivacy.maskAmounts(in: selectedTag.name, hidden: amountsHidden))."
        }
        return "Add your first transaction to start tracking your finances."
    }

    // MARK: - Sort Menu

    private var sortMenu: some View {
        Menu {
            ForEach(TransactionSortOrder.allCases, id: \.self) { order in
                Button {
                    sortOrder = order
                } label: {
                    HStack {
                        Text(order.rawValue)
                        if sortOrder == order {
                            Image(systemName: "checkmark")
                        }
                    }
                }
            }
            // Android keeps "Clear filters" in this same overflow.
            if hasActiveFilters {
                Divider()
                Button(role: .destructive) {
                    let generator = UIImpactFeedbackGenerator(style: .medium)
                    generator.impactOccurred()
                    clearAllFilters()
                } label: {
                    Label("Clear filters", systemImage: "xmark.circle")
                }
            }
        } label: {
            Image(systemName: "arrow.up.arrow.down")
        }
    }

    // MARK: - Data

    private func reloadTransactions() {
        transactions = facade.getAllTransactions()
        converter = facade.currencyConverter(baseCurrency: CurrencyManager.shared.displayCurrency)
        let snapshot = facade.initializeAndLoadHome()
        let snapshotCategories = snapshot.categories
        categories = snapshotCategories.isEmpty ? ["Others"] : snapshotCategories
        tags = facade.getTags()
        // A tag nothing carries any more is gone: stop filtering by it.
        selectTag(selectedTag.flatMap { picked in tags.first { $0.id == picked.id } })
        isLoading = false
    }
}

// MARK: - Section Header

/// Opaque, full-width: rows scrolling under the pinned header don't show
/// through it.
private struct SectionHeaderView: View {
    let title: String
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        Text(title)
            .font(AppTypography.caption)
            .fontWeight(.semibold)
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .padding(.horizontal, AppSpacing.md)
            .padding(.vertical, AppSpacing.sm)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(AppColors.background(isAmoled: isAmoled))
    }
}

// MARK: - Filter Chip (dropdown style, Android parity)

/// The label half of a filter dropdown chip: current selection + a chevron so
/// it reads as a menu, highlighted while its filter is narrowing the list.
private struct FilterMenuChipLabel: View {
    let label: String
    var dotColor: Color? = nil
    var icon: String? = nil
    let isActive: Bool
    @Environment(\.isAmoledActive) private var isAmoled

    var body: some View {
        HStack(spacing: AppSpacing.xs) {
            if let dotColor {
                Circle()
                    .fill(dotColor)
                    .frame(width: 8, height: 8)
            }
            if let icon {
                Image(systemName: icon)
                    .font(.caption2)
            }
            Text(label)
                .font(AppTypography.caption)
                .lineLimit(1)
            Image(systemName: "chevron.down")
                .font(.system(size: 9, weight: .semibold))
                .opacity(0.75)
        }
        .padding(.horizontal, AppSpacing.md)
        .padding(.vertical, 6)
        .background(isActive ? Color.accentColor : AppColors.surface(isAmoled: isAmoled))
        .foregroundStyle(isActive ? .white : .primary)
        .clipShape(Capsule())
        .overlay(
            Capsule()
                .strokeBorder(isActive ? Color.accentColor : Color(.separator).opacity(0.5), lineWidth: 1)
        )
        .animation(.easeInOut(duration: 0.2), value: isActive)
    }
}
