import SwiftUI
import Shared

struct AddEditBudgetScreen: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    @ObservedObject var viewModel: BudgetViewModel
    var editingBudget: BudgetItem?

    @Environment(\.dismiss) private var dismiss

    @State private var name = ""
    @State private var totalLimitText = ""
    @State private var periodType = "monthly"
    @State private var groupType = "LIMIT"
    @State private var selectedCategories: Set<String> = []
    @State private var categoryAmounts: [String: String] = [:]
    @State private var originalLimit: AmountFormatter.ExistingEntry?
    @State private var originalCategoryLimits: [String: AmountFormatter.ExistingEntry] = [:]
    @State private var startDate = Date()
    @State private var endDate = Date()
    @State private var saveError = false
    @State private var repeats = true
    @State private var weeklyAnchor = (Calendar.current.firstWeekday + 5) % 7 + 1
    @State private var monthlyAnchor = 1
    @State private var rolloverEnabled = false
    @State private var weekendRegion = Locale.current.region?.identifier ?? ""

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
            categorySection
            if !selectedCategories.isEmpty {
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
                    selectedCategories.insert(cat.categoryName)
                    let limit = AmountFormatter.ExistingEntry(minorUnits: cat.limitMinor, currency: budgetCurrency)
                    originalCategoryLimits[cat.categoryName] = limit
                    categoryAmounts[cat.categoryName] = limit.text
                }
            }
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
                                Text(Calendar.current.standaloneWeekdaySymbols[day % 7]).tag(day)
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
        } header: {
            Text("Period")
        } footer: {
            if groupType == "LIMIT" && repeatAnchor != nil && rolloverEnabled {
                Text("One previous period’s leftover or overspend carries forward, up to one budget limit. Your first period starts with no rollover.")
            }
        }
    }

    private var categorySection: some View {
        Section {
            if viewModel.categories.isEmpty {
                Text("Loading categories...")
                    .foregroundStyle(.secondary)
            } else {
                ForEach(viewModel.categories, id: \.self) { (category: String) in
                    Button {
                        toggleCategory(category)
                    } label: {
                        HStack {
                            Circle()
                                .fill(AppColors.categoryColor(for: category))
                                .frame(width: 10, height: 10)
                            Text(viewModel.categoryTree.title(for: category))
                                .foregroundStyle(.primary)
                            Spacer()
                            if selectedCategories.contains(category) {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(ThemeManager.shared.accentColor)
                            }
                        }
                    }
                    // A primary label, so a selectable row doesn't read as a link.
                    .tint(.primary)
                }
            }
        } header: {
            Text("Categories")
        } footer: {
            Text("A parent includes its subcategories. A subcategory selected here gets its own total.")
        }
    }

    private var categoryLimitsSection: some View {
        Section("Category Limits") {
            ForEach(Array(selectedCategories).sorted(), id: \.self) { (category: String) in
                HStack {
                    Circle()
                        .fill(AppColors.categoryColor(for: category))
                        .frame(width: 8, height: 8)
                    Text(viewModel.categoryTree.title(for: category))
                        .font(AppTypography.body)
                    Spacer()
                    HStack {
                        Text(budgetCurrency)
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                        TextField("Amount", text: binding(for: category))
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

    private func categoryLimitMinor(for category: String) -> Int64? {
        let text = categoryAmounts[category] ?? ""
        return originalCategoryLimits[category]?.unchangedMinorUnits(field: text, currency: budgetCurrency)
            ?? AmountFormatter.minorUnits(field: text, currency: budgetCurrency)
    }

    private var categoryLimitsInvalid: Bool {
        selectedCategories.contains { categoryLimitMinor(for: $0) == nil }
    }

    private func toggleCategory(_ category: String) {
        if selectedCategories.contains(category) {
            selectedCategories.remove(category)
            categoryAmounts.removeValue(forKey: category)
            originalCategoryLimits.removeValue(forKey: category)
        } else {
            selectedCategories.insert(category)
        }
    }

    private func binding(for category: String) -> Binding<String> {
        Binding(
            get: { categoryAmounts[category] ?? "" },
            set: { categoryAmounts[category] = $0 }
        )
    }

    private func saveBudget() {
        guard isValid, let totalMinor = totalLimitMinor else { return }
        let period = budgetPeriod

        var catLimits: [(String, Int64)] = []
        let quantum = CurrencyFormatter.zeroDecimalCurrencies.contains(budgetCurrency)
            ? MinorUnits.shared.factor(currency: budgetCurrency) : 1
        let ordered = selectedCategories.sorted()
        let blank = ordered.filter { (categoryAmounts[$0] ?? "").trimmingCharacters(in: .whitespaces).isEmpty }
        let remainingMinor = ordered.reduce(totalMinor) { remaining, category in
            remaining - min(remaining, categoryLimitMinor(for: category) ?? 0)
        }
        let count = Int64(max(1, blank.count))
        let units = remainingMinor / quantum
        var blankIndex: Int64 = 0
        for cat in ordered {
            guard let amount = categoryLimitMinor(for: cat) else { return }
            if blank.contains(cat) {
                let proportionalLimit = (units / count + (blankIndex < units % count ? 1 : 0)) * quantum
                catLimits.append((cat, proportionalLimit))
                blankIndex += 1
            } else {
                catLimits.append((cat, amount))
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

    private var budgetPeriod: SpendingPeriod {
        if periodType == "custom" { return .days(from: startDate, through: endDate) }
        if let existing = editingBudget, existing.periodType.lowercased() == periodType {
            return SpendingPeriod(startEpochMillis: existing.startEpochMillis, endEpochMillis: existing.endEpochMillis)
        }
        if periodType == "weekly", let week = Calendar.current.dateInterval(of: .weekOfYear, for: Date()) {
            return SpendingPeriod(startEpochMillis: week.start.epochMillis, endEpochMillis: week.end.epochMillis)
        }
        return .month()
    }
}
