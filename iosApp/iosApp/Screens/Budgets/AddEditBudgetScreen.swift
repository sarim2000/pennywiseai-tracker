import SwiftUI
import Shared

struct AddEditBudgetScreen: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    @ObservedObject var viewModel: BudgetViewModel
    var editingBudget: BudgetItem?

    @Environment(\.dismiss) private var dismiss
    @Environment(\.locale) private var locale
    @Environment(\.scenePhase) private var scenePhase

    @State private var name = ""
    @State private var totalLimitText = ""
    @State private var periodType = "monthly"
    @State private var groupType = "LIMIT"
    @State private var selectedBuckets: [BudgetBucket.ID: BudgetBucket] = [:]
    @State private var categoryAmounts: [BudgetBucket.ID: String] = [:]
    @State private var originalLimit: AmountFormatter.ExistingEntry?
    @State private var originalCategoryLimits: [BudgetBucket.ID: AmountFormatter.ExistingEntry] = [:]
    @State private var startDate = Date()
    @State private var endDate = Date()
    @State private var saveError = false
    @State private var repeats = true
    @State private var weeklyAnchor = (Calendar.current.firstWeekday + 5) % 7 + 1
    @State private var monthlyAnchor = 1
    @State private var rolloverEnabled = false
    @State private var weekendRegion = Locale.current.region?.identifier ?? ""
    @State private var previewAsOf = Date()

    private var isEditing: Bool { editingBudget != nil }
    /// An edited budget keeps its own currency: re-reading its limit in the display
    /// currency would rescale it (USD 100.00 saved as KWD 100.000) and move its
    /// spending to other transactions.
    private var budgetCurrency: String { editingBudget?.currency ?? currencyManager.displayCurrency }
    private var repeatAnchor: Int? {
        guard repeats, periodType != "custom" else { return nil }
        return periodType == "weekly" ? weeklyAnchor : monthlyAnchor
    }

    var body: some View {
        Form {
            budgetInfoSection
            periodSection
            transactionTypeSection
            categorySection
            if !selectedBuckets.isEmpty {
                categoryLimitsSection
            }
        }
        .navigationTitle(isEditing ? "Edit Budget" : "New Budget")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button(isEditing ? "Save" : "Create") { saveBudget() }
                    .disabled(!isValid)
            }
        }
        .onAppear {
            viewModel.loadCategories()
            if let budget = editingBudget {
                name = budget.name
                let limit = AmountFormatter.ExistingEntry(minorUnits: budget.configuredLimitMinor, currency: budgetCurrency)
                originalLimit = limit
                totalLimitText = limit.text
                periodType = budget.periodType.lowercased()
                groupType = budget.groupType
                repeats = budget.repeatAnchor != nil
                if let anchor = budget.repeatAnchor {
                    if periodType == "weekly" { weeklyAnchor = anchor } else { monthlyAnchor = anchor }
                    weekendRegion = budget.weekendRegion
                }
                rolloverEnabled = budget.rolloverEnabled
                if budget.startEpochMillis > 0, budget.endEpochMillis > budget.startEpochMillis, budget.endEpochMillis != .max {
                    startDate = Date(epochMillis: budget.startEpochMillis)
                    endDate = Date(epochMillis: budget.endEpochMillis).addingTimeInterval(-1)
                }
                for cat in budget.categoryBreakdowns {
                    let bucket = cat.bucket
                    selectedBuckets[bucket.id] = bucket
                    let limit = AmountFormatter.ExistingEntry(minorUnits: cat.limitMinor, currency: budgetCurrency)
                    originalCategoryLimits[bucket.id] = limit
                    categoryAmounts[bucket.id] = limit.text
                }
            }
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active { previewAsOf = Date() }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.significantTimeChangeNotification)) { _ in
            previewAsOf = Date()
        }
        .alert("Couldn’t save the budget", isPresented: $saveError) {
            Button("OK", role: .cancel) {}
        }
    }

    // MARK: - Sections

    private var budgetInfoSection: some View {
        Section("Budget Info") {
            TextField("Budget Name", text: $name)
            HStack {
                Text(budgetCurrency)
                    .foregroundStyle(.secondary)
                TextField("Total Limit", text: $totalLimitText)
                    .keyboardType(.decimalPad)
            }
            if totalLimitMinor == nil,
               let problem = AmountFormatter.entryProblem(field: totalLimitText, currency: budgetCurrency) {
                Text(problem)
                    .font(.footnote)
                    .foregroundStyle(.red)
            }
            Picker("Type", selection: $groupType) {
                Text("Spending Limit").tag("LIMIT")
                Text("Savings Target").tag("TARGET")
                Text("Expected").tag("EXPECTED")
            }
        }
    }

    private var periodSection: some View {
        Section {
            Picker("Period", selection: $periodType) {
                Text("Monthly").tag("monthly")
                Text("Weekly").tag("weekly")
                Text("One-time").tag("custom")
            }
            .pickerStyle(.segmented)
            if periodType == "custom" {
                DatePicker("From", selection: $startDate, displayedComponents: .date)
                    .onChange(of: startDate) { start in
                        if Calendar.current.startOfDay(for: start) > endDate { endDate = start }
                    }
                DatePicker("Through", selection: $endDate, in: Calendar.current.startOfDay(for: startDate)..., displayedComponents: .date)
            } else {
                Toggle("Repeat", isOn: $repeats)
                if repeats {
                    if periodType == "weekly" {
                        Picker("Starts On", selection: $weeklyAnchor) {
                            ForEach(1 ... 7, id: \.self) { day in
                                Text(weekdayNames[day % 7]).tag(day)
                            }
                        }
                    } else {
                        Picker("Starts On", selection: $monthlyAnchor) {
                            ForEach(1 ... 31, id: \.self) { day in Text(day, format: .number).tag(day) }
                            Text("Last Working Day").tag(-1)
                        }
                    }
                    if groupType == "LIMIT" {
                        Toggle("Rollover", isOn: $rolloverEnabled)
                    }
                }
            }
            schedulePreview
        } header: {
            Text("Period")
        } footer: {
            if groupType == "LIMIT" && repeatAnchor != nil && rolloverEnabled {
                Text("One previous period’s leftover or overspend carries forward, up to one budget limit. Your first period starts with no rollover.")
            }
        }
    }

    private var weekdayNames: [String] {
        var calendar = Calendar.current
        calendar.locale = locale
        return calendar.standaloneWeekdaySymbols
    }

    @ViewBuilder private var schedulePreview: some View {
        if let window = draftWindow, window.startEpochMillis > 0,
           window.startEpochMillis < window.endEpochMillis, window.endEpochMillis < Int64.max {
            let repeats = repeatAnchor != nil
            let formatter = previewFormatter(repeating: repeats)
            let last = Date(epochMillis: window.endEpochMillis - 1)
            let title: LocalizedStringKey = repeats ? "Current cycle" : "Budget dates"
            LabeledContent(title, value: formatter.string(from: window.start, to: last))
            if repeats {
                LabeledContent("Next reset", value: formatter.string(from: window.end, to: window.end))
            }
        }
    }

    private func previewFormatter(repeating: Bool) -> DateIntervalFormatter {
        let formatter = DateIntervalFormatter()
        formatter.locale = locale
        formatter.calendar = repeating ? Calendar(identifier: .gregorian) : .current
        formatter.timeZone = .current
        formatter.dateStyle = .medium
        formatter.timeStyle = .none
        return formatter
    }

    private var draftWindow: SpendingPeriod? {
        guard let anchor = repeatAnchor else { return budgetPeriod(at: previewAsOf) }
        return BudgetCyclePreview.shared.repeatingWindow(
            periodType: periodType, anchor: Int32(anchor), weekendRegion: weekendRegion,
            atEpochMillis: previewAsOf.epochMillis, timeZoneId: TimeZone.current.identifier
        )
    }

    private var transactionTypeSection: some View {
        Section {
            bucketButton(.investments)
        } header: {
            Text("Transaction Type")
        } footer: {
            Text("Includes transactions recorded as investments, regardless of category.")
        }
    }

    private var categorySection: some View {
        Section {
            if viewModel.categories.isEmpty {
                Text("Loading categories...")
                    .foregroundStyle(.secondary)
            } else {
                ForEach(viewModel.categories, id: \.self) { category in
                    bucketButton(BudgetBucket(categoryName: category))
                }
            }
        } header: {
            Text("Categories")
        } footer: {
            Text("A parent includes its subcategories. A subcategory selected here gets its own total.")
        }
    }

    private func bucketButton(_ bucket: BudgetBucket) -> some View {
        let selected = selectedBuckets[bucket.id] != nil
        return Button {
            toggleBucket(bucket)
        } label: {
            HStack {
                bucketLabel(bucket)
                Spacer()
                if selected {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(ThemeManager.shared.accentColor)
                        .accessibilityHidden(true)
                }
            }
        }
        .tint(.primary)
        .accessibilityAddTraits(selected ? [.isSelected] : [])
    }

    private func bucketLabel(_ bucket: BudgetBucket) -> some View {
        BudgetBucketLabel(bucket: bucket, categoryTitle: viewModel.categoryTree.title(for: bucket.categoryName))
    }

    private var orderedBuckets: [BudgetBucket] {
        selectedBuckets.values.sorted {
            if $0.categoryName != $1.categoryName { return $0.categoryName < $1.categoryName }
            return $0.matchType == nil && $1.matchType != nil
        }
    }

    private var categoryLimitsSection: some View {
        Section("Category Limits") {
            ForEach(orderedBuckets) { bucket in
                HStack {
                    bucketLabel(bucket)
                        .font(AppTypography.body)
                    Spacer()
                    HStack {
                        Text(budgetCurrency)
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                        TextField("Amount", text: binding(for: bucket.id))
                            .keyboardType(.decimalPad)
                            .frame(width: 80)
                            .multilineTextAlignment(.trailing)
                    }
                }
            }
            if categoryLimitsInvalid {
                Text(AmountFormatter.invalidAmountMessage)
                    .font(.footnote)
                    .foregroundStyle(.red)
            }
        }
    }

    // MARK: - Helpers

    private var isValid: Bool {
        !name.trimmingCharacters(in: .whitespaces).isEmpty &&
        (totalLimitMinor ?? 0) > 0 &&
        !categoryLimitsInvalid
    }

    private var totalLimitMinor: Int64? {
        originalLimit?.unchangedMinorUnits(field: totalLimitText, currency: budgetCurrency)
            ?? AmountFormatter.minorUnits(field: totalLimitText, currency: budgetCurrency)
    }

    private func categoryLimitMinor(for id: BudgetBucket.ID) -> Int64? {
        let text = categoryAmounts[id] ?? ""
        return originalCategoryLimits[id]?.unchangedMinorUnits(field: text, currency: budgetCurrency)
            ?? AmountFormatter.minorUnits(field: text, currency: budgetCurrency)
    }

    private var categoryLimitsInvalid: Bool {
        selectedBuckets.keys.contains { categoryLimitMinor(for: $0) == nil }
    }

    private func toggleBucket(_ bucket: BudgetBucket) {
        let id = bucket.id
        if selectedBuckets.removeValue(forKey: id) == nil {
            selectedBuckets[id] = bucket
        } else {
            categoryAmounts.removeValue(forKey: id)
            originalCategoryLimits.removeValue(forKey: id)
        }
    }

    private func binding(for id: BudgetBucket.ID) -> Binding<String> {
        Binding(
            get: { categoryAmounts[id] ?? "" },
            set: { categoryAmounts[id] = $0 }
        )
    }

    private func saveBudget() {
        guard isValid, let totalMinor = totalLimitMinor else { return }
        let period = budgetPeriod(at: Date())

        var catLimits: [(BudgetBucket, Int64)] = []
        let quantum = CurrencyFormatter.zeroDecimalCurrencies.contains(budgetCurrency)
            ? MinorUnits.shared.factor(currency: budgetCurrency) : 1
        let ordered = orderedBuckets
        let blank = Set(ordered.map(\.id).filter { (categoryAmounts[$0] ?? "").trimmingCharacters(in: .whitespaces).isEmpty })
        let remainingMinor = ordered.reduce(totalMinor) { remaining, bucket in
            remaining - min(remaining, categoryLimitMinor(for: bucket.id) ?? 0)
        }
        let count = Int64(max(1, blank.count))
        let units = remainingMinor / quantum
        var blankIndex: Int64 = 0
        for bucket in ordered {
            guard let amount = categoryLimitMinor(for: bucket.id) else { return }
            if blank.contains(bucket.id) {
                let proportionalLimit = (units / count + (blankIndex < units % count ? 1 : 0)) * quantum
                catLimits.append((bucket, proportionalLimit))
                blankIndex += 1
            } else {
                catLimits.append((bucket, amount))
            }
        }

        let saved: Bool
        if let existing = editingBudget {
            saved = viewModel.updateBudget(
                id: existing.id,
                name: name.trimmingCharacters(in: .whitespaces),
                limitMinor: totalMinor,
                periodType: periodType,
                startEpochMillis: period.startEpochMillis,
                endEpochMillis: period.endEpochMillis,
                groupType: groupType,
                currency: budgetCurrency,
                categoryLimits: catLimits,
                repeatAnchor: repeatAnchor,
                rolloverEnabled: rolloverEnabled,
                weekendRegion: weekendRegion
            )
        } else {
            saved = viewModel.createBudget(
                name: name.trimmingCharacters(in: .whitespaces),
                limitMinor: totalMinor,
                periodType: periodType,
                startEpochMillis: period.startEpochMillis,
                endEpochMillis: period.endEpochMillis,
                groupType: groupType,
                currency: budgetCurrency,
                categoryLimits: catLimits,
                repeatAnchor: repeatAnchor,
                rolloverEnabled: rolloverEnabled,
                weekendRegion: weekendRegion
            )
        }
        guard saved else {
            saveError = true
            return
        }
        dismiss()
    }

    private func budgetPeriod(at now: Date) -> SpendingPeriod {
        if periodType == "custom" { return .days(from: startDate, through: endDate) }
        if let existing = editingBudget, existing.periodType.lowercased() == periodType {
            return SpendingPeriod(startEpochMillis: existing.startEpochMillis, endEpochMillis: existing.endEpochMillis)
        }
        if periodType == "weekly", let week = Calendar.current.dateInterval(of: .weekOfYear, for: now) {
            return SpendingPeriod(startEpochMillis: week.start.epochMillis, endEpochMillis: week.end.epochMillis)
        }
        return .month(containing: now)
    }
}

struct BudgetBucketLabel: View {
    let bucket: BudgetBucket
    let categoryTitle: String

    var body: some View {
        HStack(spacing: AppSpacing.sm) {
            if bucket.isInvestment {
                Image(systemName: "chart.line.uptrend.xyaxis")
                    .foregroundStyle(AppColors.investment)
                    .accessibilityHidden(true)
                Text("Investment transactions")
            } else {
                Circle()
                    .fill(AppColors.categoryColor(for: bucket.categoryName))
                    .frame(width: AppSpacing.sm, height: AppSpacing.sm)
                    .accessibilityHidden(true)
                Text(verbatim: categoryTitle)
            }
        }
        .foregroundStyle(.primary)
    }
}
