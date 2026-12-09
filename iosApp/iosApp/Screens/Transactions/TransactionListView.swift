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
        case .all: return String(localized: "All Types")
        case .income: return String(localized: "Income")
        case .expense: return String(localized: "Expense")
        case .credit: return String(localized: "Credit")
        case .transfer: return String(localized: "Transfer")
        case .investment: return String(localized: "Investment")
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
    @ObservedObject private var merchantAliases = MerchantAliasStore.shared

    @State private var transactions: [SharedRecentTransactionItem] = []
    @State private var searchText = ""
    @State private var selectedDatePeriod: DatePeriodFilter = .allTime
    @State private var selectedTypeFilter: TransactionTypeFilter = .all
    @State private var selectedCategories: Set<String> = []
    @State private var selectedCurrencies: Set<String> = []
    @State private var selectedAccounts: Set<LedgerAccountFilter> = []
    @State private var sortOrder: TransactionSortOrder = .newestFirst
    @State private var categories: [String] = []
    @State private var categoryTree = CategoryTree()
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
    @State private var showingMoreFilters = false
    @State private var selecting = false
    @State private var selection: Set<Int64> = []
    @State private var editingSelection = false
    @State private var choosingCategory = false
    @State private var confirmingBulkDelete = false
    @State private var bulkFeedback: String?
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
        selectedDatePeriod != .allTime || selectedTypeFilter != .all || moreFilterCount > 0 || selectedTag != nil
    }

    private func clearAllFilters() {
        selectedDatePeriod = .allTime
        selectedTypeFilter = .all
        clearMoreFilters()
        selectTag(nil)
    }

    private func clearMoreFilters() {
        selectedCategories = []
        selectedCurrencies = []
        selectedAccounts = []
    }

    private var moreFilterCount: Int {
        selectedCategories.count + selectedCurrencies.count + selectedAccounts.count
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
                merchantAliases.matches($0, query: query) ||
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
        if !selectedCurrencies.isEmpty {
            result = result.filter { selectedCurrencies.contains($0.currency.uppercased()) }
        }
        if !selectedAccounts.isEmpty {
            result = result.filter { selectedAccounts.contains(LedgerAccountFilter($0)) }
        }
        if !selectedCategories.isEmpty {
            result = PeriodSpending.shared.categoryRows(rows: result).filter { row in
                selectedCategories.contains(row.category) ||
                    (categoryTree.parents[row.category].map(selectedCategories.contains) ?? false)
            }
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

    private var visibleTransactionIDs: Set<Int64> {
        Set(filteredTransactions.map(\.transactionId))
    }

    private var selectedVisibleIDs: Set<Int64> {
        selection.intersection(visibleTransactionIDs)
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
        .navigationTitle(selecting ? String(localized: "\(selectedVisibleIDs.count) selected") : String(localized: "Transactions"))
        .toolbar {
            if selecting {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Done", action: endSelection).disabled(editingSelection)
                }
                ToolbarItem(placement: .topBarTrailing) {
                    Button(selection == visibleTransactionIDs ? "Deselect All" : "Select All") {
                        selection = selection == visibleTransactionIDs ? [] : visibleTransactionIDs
                    }
                    .disabled(editingSelection || visibleTransactionIDs.isEmpty)
                }
            } else {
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
        }
        .safeAreaInset(edge: .bottom) {
            if selecting { bulkToolbar }
        }
        .onAppear { reloadTransactions() }
        .onReceive(NotificationCenter.default.publisher(for: .transactionsDidPost)) { _ in
            reloadTransactions()
        }
        .task { await TransactionReceiptStore.forLedger(facade).purgeDeletedTransactions() }
        .onChange(of: visibleTransactionIDs) { ids in selection.formIntersection(ids) }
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
                    applyEdit(.delete_, to: [item.transactionId])
                    transactionToDelete = nil
                }
            }
        } message: {
            if let item = transactionToDelete {
                Text(deleteMessage(for: item))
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
        .sheet(isPresented: $showingMoreFilters) { moreFilters }
        .sheet(isPresented: $choosingCategory) { bulkCategoryPicker }
        .confirmationDialog("Delete selected transactions?", isPresented: $confirmingBulkDelete, titleVisibility: .visible) {
            Button("Delete Transactions", role: .destructive) { applyEdit(.delete_, to: selectedVisibleIDs) }
        } message: {
            Text("Both sides are deleted when the selection includes a paired transfer.")
        }
        .alert("Transactions", isPresented: Binding(get: { bulkFeedback != nil }, set: { if !$0 { bulkFeedback = nil } })) {
            Button("OK", role: .cancel) { bulkFeedback = nil }
        } message: {
            Text(bulkFeedback ?? "")
        }
    }

    private func deleteMessage(for item: SharedRecentTransactionItem) -> String {
        let name = merchantAliases.displayName(for: item)
        let merchant = AmountPrivacy.spoken(AmountPrivacy.maskAmounts(in: name, hidden: amountsHidden))
        if item.transferPairId != nil {
            return String(localized: "\"\(merchant)\" is one side of a transfer. This deletes both sides.")
        }
        // Filtered to a category, the displayed row is a part but this removes its parent.
        if let original = transactions.first(where: { row in row.transactionId == item.transactionId }), !original.splits.isEmpty {
            return String(localized: "\"\(merchant)\" is split across categories. This deletes the whole transaction, not just this part.")
        }
        return String(localized: "Are you sure you want to delete the transaction \"\(merchant)\"?")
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
                                Label(LocalizedStringKey(period.rawValue), systemImage: "checkmark")
                            } else {
                                Text(LocalizedStringKey(period.rawValue))
                            }
                        }
                    }
                } label: {
                    FilterMenuChipLabel(
                        label: selectedDatePeriod == .custom ? customDateLabel : NSLocalizedString(selectedDatePeriod.rawValue, comment: "Transaction date filter"),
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
                        label: selectedTypeFilter == .all ? String(localized: "Type") : selectedTypeFilter.displayName,
                        icon: selectedTypeFilter == .all ? "line.3.horizontal.decrease" : selectedTypeFilter.icon,
                        isActive: selectedTypeFilter != .all
                    )
                }

                Button {
                    showingMoreFilters = true
                } label: {
                    FilterMenuChipLabel(
                        label: moreFilterCount == 0 ? String(localized: "More Filters") : String(localized: "Filters (\(moreFilterCount))"),
                        icon: "slider.horizontal.3",
                        isActive: moreFilterCount > 0,
                        showsChevron: false
                    )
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
                            label: selectedTag.map { AmountPrivacy.maskAmounts(in: $0.name, hidden: amountsHidden) } ?? String(localized: "Tag"),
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

    private var moreFilters: some View {
        let known = Set(categories)
        let extra = Set(transactions.flatMap { row in [row.category] + row.splits.map(\.category) })
            .subtracting(known).sorted { $0.localizedStandardCompare($1) == .orderedAscending }
        let categoryNames = categories + extra
        let currencies = Set(transactions.map { $0.currency.uppercased() }).sorted()
        let accounts = Set(transactions.map(LedgerAccountFilter.init)).sorted {
            $0.name.localizedStandardCompare($1.name) == .orderedAscending
        }
        return NavigationStack {
            Form {
                if !categoryNames.isEmpty {
                    Section {
                        ForEach(categoryNames, id: \.self) { category in
                            Toggle(isOn: filterChoice(category, in: $selectedCategories)) {
                                CategoryOptionLabel(category: category, title: categoryTree.title(for: category))
                            }
                        }
                    } header: {
                        Text("Categories")
                    } footer: {
                        Text("A parent includes its subcategories. Totals count only matching parts of split transactions.")
                    }
                }
                if !currencies.isEmpty {
                    Section("Currencies") {
                        ForEach(currencies, id: \.self) { currency in
                            Toggle(currency, isOn: filterChoice(currency, in: $selectedCurrencies))
                        }
                    }
                }
                if !accounts.isEmpty {
                    Section("Accounts") {
                        ForEach(accounts, id: \.self) { account in
                            Toggle(isOn: filterChoice(account, in: $selectedAccounts)) {
                                MaskedText(account.name)
                            }
                        }
                    }
                }
            }
            .navigationTitle("More Filters")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Clear", action: clearMoreFilters).disabled(moreFilterCount == 0)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { showingMoreFilters = false }
                }
            }
        }
    }

    private func filterChoice<T: Hashable>(_ value: T, in selection: Binding<Set<T>>) -> Binding<Bool> {
        Binding(get: { selection.wrappedValue.contains(value) }, set: { included in
            if included { selection.wrappedValue.insert(value) }
            else { selection.wrappedValue.remove(value) }
        })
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
            let splitIds = selectedCategories.isEmpty
                ? Set<Int64>()
                : Set(transactions.filter { !$0.splits.isEmpty }.map(\.transactionId))
            List {
                ForEach(groups, id: \.key) { group in
                    Section {
                        ForEach(group.items.map(LedgerListRow.init)) { row in
                            transactionRow(row.item, isSplitPart: splitIds.contains(row.item.transactionId))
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

    @ViewBuilder
    private func transactionRow(_ item: SharedRecentTransactionItem, isSplitPart: Bool) -> some View {
        if selecting {
            let checked = selection.contains(item.transactionId)
            Button {
                if checked { selection.remove(item.transactionId) }
                else { selection.insert(item.transactionId) }
            } label: {
                HStack(spacing: AppSpacing.sm) {
                    Image(systemName: checked ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(checked ? Color.accentColor : Color.secondary)
                        .accessibilityHidden(true)
                    TransactionRow(item: item, isCard: false, isSplitPart: isSplitPart)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(editingSelection)
            .accessibilityAddTraits(checked ? .isSelected : [])
        } else {
            NavigationLink(destination: TransactionDetailView(transactionId: item.transactionId, facade: facade, onUpdate: reloadTransactions)) {
                TransactionRow(item: item, isCard: false, isSplitPart: isSplitPart)
            }
            .contextMenu {
                Button {
                    selection = [item.transactionId]
                    selecting = true
                } label: {
                    Label("Select Transaction", systemImage: "checkmark.circle")
                }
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
    }

    private var bulkToolbar: some View {
        HStack(spacing: AppSpacing.lg) {
            Menu {
                Button {
                    choosingCategory = true
                } label: {
                    Label("Change Category", systemImage: "tag")
                }
                Button {
                    applyEdit(.excludeAnalytics, to: selectedVisibleIDs)
                } label: {
                    Label("Exclude from Analytics", systemImage: "chart.bar.xaxis")
                }
                Button {
                    applyEdit(.includeAnalytics, to: selectedVisibleIDs)
                } label: {
                    Label("Include in Analytics", systemImage: "chart.bar")
                }
            } label: {
                Label("Edit Selected", systemImage: "ellipsis.circle")
            }
            Spacer()
            if editingSelection { ProgressView() }
            Button(role: .destructive) {
                confirmingBulkDelete = true
            } label: {
                Label("Delete", systemImage: "trash")
            }
        }
        .disabled(selectedVisibleIDs.isEmpty || editingSelection)
        .padding(AppSpacing.md)
        .background(.regularMaterial)
    }

    private var bulkCategoryPicker: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(categories, id: \.self) { category in
                        Button {
                            choosingCategory = false
                            applyEdit(.category, to: selectedVisibleIDs, category: category)
                        } label: {
                            CategoryOptionLabel(category: category, title: categoryTree.title(for: category))
                        }
                    }
                } footer: {
                    Text("Transfers and split transactions keep their existing categories.")
                }
            }
            .navigationTitle("Change Category")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { choosingCategory = false }
                }
            }
        }
    }

    private func endSelection() {
        selecting = false
        selection = []
    }

    private func applyEdit(_ action: SharedBulkTransactionAction, to ids: Set<Int64>, category: String? = nil) {
        guard !ids.isEmpty, !editingSelection else { return }
        let wasSelecting = selecting
        editingSelection = true
        Task {
            defer { editingSelection = false }
            do {
                let result = try await facade.bulkEditTransactions(
                    transactionIds: ids.sorted().map { KotlinLong(value: $0) },
                    action: action,
                    category: category
                )
                await TransactionReceiptStore.forLedger(facade).removeDeleted(result.deletedTransactionIds.map(\.int64Value))
                reloadTransactions()
                endSelection()
                if result.affected > 0 { UINotificationFeedbackGenerator().notificationOccurred(.success) }
                if wasSelecting {
                    bulkFeedback = String(localized: "\(result.affected) changed, \(result.skipped) skipped.")
                }
            } catch {
                bulkFeedback = String(localized: "Couldn't update the selected transactions. Nothing was changed.")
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

    private var emptyStateMessage: LocalizedStringKey {
        if !searchText.isEmpty {
            return "No transactions match \"\(searchText)\". Try a different search."
        }
        if selectedDatePeriod != .allTime {
            return "No transactions found for the selected date range."
        }
        if selectedTypeFilter != .all {
            return "No \(selectedTypeFilter.displayName.lowercased()) transactions found."
        }
        if moreFilterCount > 0 {
            return "No transactions match these filters."
        }
        if let selectedTag {
            return "No transactions tagged \(AmountPrivacy.maskAmounts(in: selectedTag.name, hidden: amountsHidden))."
        }
        return "Add your first transaction to start tracking your finances."
    }

    // MARK: - Sort Menu

    private var sortMenu: some View {
        Menu {
            Button {
                selecting = true
            } label: {
                Label("Select Transactions", systemImage: "checkmark.circle")
            }
            .disabled(filteredTransactions.isEmpty)
            Divider()
            ForEach(TransactionSortOrder.allCases, id: \.self) { order in
                Button {
                    sortOrder = order
                } label: {
                    HStack {
                        Text(LocalizedStringKey(order.rawValue))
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
        converter = CurrencyManager.shared.converter(using: facade)
        _ = facade.initializeAndLoadHome()
        categoryTree = CategoryTree(facade.getAllCategories())
        categories = categoryTree.ordered.map(\.name)
        if categories.isEmpty { categories = ["Others"] }
        tags = facade.getTags()
        // A tag nothing carries any more is gone: stop filtering by it.
        selectTag(selectedTag.flatMap { picked in tags.first { $0.id == picked.id } })
        isLoading = false
    }
}

private struct LedgerAccountFilter: Hashable {
    let bank: String?
    let last4: String

    init(_ row: SharedRecentTransactionItem) {
        bank = row.bankName.flatMap { $0.isEmpty ? nil : $0 }
        last4 = bank == nil ? "" : row.accountLast4 ?? ""
    }

    var name: String {
        guard let bank, !bank.isEmpty else { return String(localized: "No Account") }
        return last4.isEmpty ? bank : "\(bank) ••\(last4)"
    }
}

private struct LedgerListRow: Identifiable {
    struct ID: Hashable {
        let transaction: Int64
        let category: String
    }

    let item: SharedRecentTransactionItem

    init(_ item: SharedRecentTransactionItem) { self.item = item }

    var id: ID { ID(transaction: item.transactionId, category: item.category) }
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
    var showsChevron = true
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
            if showsChevron {
                Image(systemName: "chevron.down")
                    .font(.system(size: 9, weight: .semibold))
                    .opacity(0.75)
            }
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
