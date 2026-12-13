import Shared
import SwiftUI

/// A split as it's being typed: the parts of one transaction's amount, each in its own category,
/// checked in minor units against that amount (10.005 KWD is 10005). Parts have no currency of
/// their own; they are always in the transaction's.
struct SplitDraft {
    struct Part: Identifiable, Equatable {
        let id = UUID()
        var category: String
        var amountText: String
    }

    let totalMinor: Int64
    let currency: String
    var parts: [Part]
    var locale: Locale = .current

    /// The saved split, or a new one: the row's own category and a second one, half each.
    init(
        totalMinor: Int64,
        currency: String,
        category: String,
        saved: [SharedTransactionSplit],
        categories: [String],
        locale: Locale = .current
    ) {
        self.totalMinor = totalMinor
        self.currency = currency
        self.locale = locale
        if !saved.isEmpty {
            parts = saved.map {
                Part(category: $0.category, amountText: AmountFormatter.editText(minorUnits: $0.amountMinor, currency: currency, locale: locale))
            }
            return
        }
        let first = category.isEmpty ? "Others" : category
        let others = categories.filter { $0.caseInsensitiveCompare(first) != .orderedSame }
        let second = others.first { $0 == "Others" } ?? others.first ?? ""
        // Halve in the smallest amount a person can type: ¥101 is ¥51 and ¥50, never ¥50.50.
        let step = Self.typableStep(currency: currency)
        let units = totalMinor / step
        let half = (units - units / 2) * step
        parts = [
            Part(category: first, amountText: AmountFormatter.editText(minorUnits: half, currency: currency, locale: locale)),
            Part(category: second, amountText: AmountFormatter.editText(minorUnits: totalMinor - half, currency: currency, locale: locale))
        ]
    }

    /// The smallest typable amount in minor units: one yen is 100 stored minor units, one fils is 1.
    static func typableStep(currency: String) -> Int64 {
        let code = currency.uppercased()
        return CurrencyFormatter.zeroDecimalCurrencies.contains(code) ? MinorUnits.shared.factor(currency: code) : 1
    }

    /// Whether `totalMinor` can be shared into two parts above zero that a person can type. A
    /// total that isn't whole typable units (¥2.50 from an old backup) has no parts that add up.
    static func canSplit(totalMinor: Int64, currency: String) -> Bool {
        let step = typableStep(currency: currency)
        return totalMinor % step == 0 && totalMinor / step >= 2
    }

    /// Each part in minor units, or nil while a field isn't a usable amount (an empty one is 0).
    var partMinors: [Int64]? {
        var result: [Int64] = []
        for part in parts {
            guard let minor = AmountFormatter.minorUnits(field: part.amountText, currency: currency, locale: locale) else { return nil }
            result.append(minor)
        }
        return result
    }

    /// What's still to share out: above zero while the parts fall short, below zero when they go
    /// over. Nil while a field can't be read.
    var remainingMinor: Int64? {
        guard let minors = partMinors else { return nil }
        var sum: Int64 = 0
        for minor in minors {
            let (next, overflow) = sum.addingReportingOverflow(minor)
            if overflow { return nil }
            sum = next
        }
        let (remaining, overflow) = totalMinor.subtractingReportingOverflow(sum)
        return overflow ? nil : remaining
    }

    /// The parts to save, or nil while a field can't be read.
    var splits: [SharedTransactionSplit]? {
        guard let minors = partMinors else { return nil }
        return zip(parts, minors).map { SharedTransactionSplit(category: $0.category, amountMinor: $1) }
    }

    /// Why this can't be saved yet, or nil when it can: the same rule the database write checks.
    var problem: String? {
        guard let splits else { return String(localized: "Enter an amount for each part.") }
        // Shared returns English; it is the catalogue key for the app language.
        return TransactionSplits.shared.problem(parentAmountMinor: totalMinor, parts: splits)
            .map { String(localized: String.LocalizationValue($0)) }
    }

    /// What `part`'s picker offers: its own category and any no other part uses.
    func categories(for part: Part, from all: [String]) -> [String] {
        let taken = Set(parts.filter { $0.id != part.id }.map { $0.category.lowercased() })
        var options = all.filter { !taken.contains($0.lowercased()) }
        if !part.category.isEmpty, !options.contains(part.category) { options.insert(part.category, at: 0) }
        return options
    }

    private func unusedCategory(from all: [String]) -> String? {
        let taken = Set(parts.map { $0.category.lowercased() })
        return all.first { !taken.contains($0.lowercased()) }
    }

    func canAddPart(from all: [String]) -> Bool {
        unusedCategory(from: all) != nil
    }

    /// A new part in the next unused category, holding whatever is still left to share out.
    mutating func addPart(from all: [String]) {
        guard let category = unusedCategory(from: all) else { return }
        let left = remainingMinor ?? 0
        let text = left > 0 ? AmountFormatter.editText(minorUnits: left, currency: currency, locale: locale) : ""
        parts.append(Part(category: category, amountText: text))
    }

    /// A split always keeps two parts: removing the split is its own action.
    var canRemovePart: Bool { parts.count > 2 }
}

/// Shares one transaction's amount out across categories. Save stays off until the parts add up
/// to the amount exactly; a saved split can be edited or removed here.
struct SplitTransactionSheet: View {
    let transaction: SharedRecentTransactionItem
    let facade: PennyWiseSharedFacade
    var onSaved: () -> Void

    @ObservedObject private var themeManager = ThemeManager.shared
    @Environment(\.dismiss) private var dismiss
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var draft: SplitDraft?
    @State private var categories: [String] = []
    @State private var categoryTree = CategoryTree()
    @State private var errorMessage: String?
    @State private var confirmingRemove = false
    /// One write per sheet: a second tap while it closes must not try again.
    @State private var saved = false

    private var isSplit: Bool { !transaction.splits.isEmpty }

    var body: some View {
        NavigationStack {
            Group {
                if let draft = Binding($draft) {
                    form(draft)
                }
            }
            .navigationTitle(isSplit ? "Edit Split" : "Split Transaction")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    // An empty write removes the split, so Save only ever sends a valid one.
                    Button("Save") {
                        guard let draft, draft.problem == nil, let splits = draft.splits, !splits.isEmpty else { return }
                        save(splits)
                    }
                    .disabled(draft == nil || draft?.problem != nil || saved)
                }
            }
            .alert("Can't Save", isPresented: Binding(
                get: { errorMessage != nil },
                set: { if !$0 { errorMessage = nil } }
            )) {
                Button("OK") { errorMessage = nil }
            } message: {
                if let errorMessage { Text(errorMessage) }
            }
            .confirmationDialog("Remove the split?", isPresented: $confirmingRemove, titleVisibility: .visible) {
                Button("Remove Split", role: .destructive) { save([]) }
            } message: {
                Text("The whole amount goes back to \(transaction.category).")
            }
        }
        // Sheets don't inherit the TabView's tint.
        .tint(themeManager.accentColor)
        .onAppear(perform: load)
    }

    @ViewBuilder
    private func form(_ draft: Binding<SplitDraft>) -> some View {
        Form {
            Section {
                LabeledContent("Amount") {
                    MoneyText(minorUnits: transaction.amountMinor, currency: transaction.currency)
                        .font(AppTypography.amountSmall)
                }
            } footer: {
                Text("Each part counts in its own category. Totals still count \(transaction.merchantName) once.")
            }

            Section {
                ForEach(draft.parts) { $part in
                    partRow($part, options: draft.wrappedValue.categories(for: part, from: categories))
                }
                .onDelete(perform: draft.wrappedValue.canRemovePart ? { draft.wrappedValue.parts.remove(atOffsets: $0) } : nil)

                Button {
                    draft.wrappedValue.addPart(from: categories)
                } label: {
                    Label("Add Category", systemImage: "plus.circle.fill")
                }
                .disabled(!draft.wrappedValue.canAddPart(from: categories))
            } header: {
                Text("Categories")
            } footer: {
                if let problem = draft.wrappedValue.parts.lazy.compactMap({
                    AmountFormatter.entryProblem(field: $0.amountText, currency: transaction.currency)
                }).first {
                    Text(problem).foregroundStyle(.red)
                }
            }

            Section {
                remainingRow(draft.wrappedValue)
            } footer: {
                // Short or over is said by the row itself; anything else the rule refuses is said here.
                if draft.wrappedValue.remainingMinor == 0, let problem = draft.wrappedValue.problem {
                    Text(problem).foregroundStyle(.red)
                }
            }

            if isSplit {
                Section {
                    Button(role: .destructive) {
                        confirmingRemove = true
                    } label: {
                        HStack {
                            Spacer()
                            Text("Remove Split")
                            Spacer()
                        }
                    }
                    .disabled(saved)
                }
            }
        }
        .scrollDismissesKeyboard(.interactively)
    }

    @ViewBuilder
    private func partRow(_ part: Binding<SplitDraft.Part>, options: [String]) -> some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: AppSpacing.xs))
            : AnyLayout(HStackLayout(spacing: AppSpacing.sm))
        layout {
            Picker("Category", selection: part.category) {
                ForEach(options, id: \.self) { category in
                    CategoryOptionLabel(category: category, title: categoryTree.title(for: category)).tag(category)
                }
            }
            .labelsHidden()
            .pickerStyle(.menu)
            // Its full name when there's room; a long one truncates before the amount gets squeezed.
            .layoutPriority(1)

            Spacer(minLength: 0)

            TextField("0.00", text: part.amountText)
                .frame(minWidth: 96)
                .keyboardType(.decimalPad)
                .multilineTextAlignment(dynamicTypeSize.isAccessibilitySize ? .leading : .trailing)
                .font(AppTypography.amountSmall)
                .accessibilityLabel("Amount for \(part.wrappedValue.category)")
        }
    }

    @ViewBuilder
    private func remainingRow(_ draft: SplitDraft) -> some View {
        if let remaining = draft.remainingMinor {
            if remaining == 0 {
                Label("Adds up to the amount", systemImage: "checkmark.circle.fill")
                    .foregroundStyle(.green)
            } else {
                LabeledContent {
                    MoneyText(minorUnits: abs(remaining), currency: transaction.currency)
                        .font(AppTypography.amountSmall)
                        .foregroundStyle(.red)
                } label: {
                    Label(remaining > 0 ? "Left to split" : "Over the amount", systemImage: "exclamationmark.circle.fill")
                        .foregroundStyle(.red)
                }
            }
        } else {
            Label("Enter an amount for each part", systemImage: "exclamationmark.circle.fill")
                .foregroundStyle(.red)
        }
    }

    private func load() {
        guard draft == nil else { return }
        // Spending categories, plus whatever this row already uses (an income category, a renamed one).
        categoryTree = CategoryTree(facade.getAllCategories())
        var names = categoryTree.ordered.filter { !$0.isIncome }.map(\.name)
        for name in [transaction.category] + transaction.splits.map(\.category)
            where !name.isEmpty && !names.contains(name) {
            names.append(name)
        }
        if names.isEmpty { names = ["Others"] }
        categories = names
        draft = SplitDraft(
            totalMinor: transaction.amountMinor,
            currency: transaction.currency,
            category: transaction.category,
            saved: transaction.splits,
            categories: names
        )
    }

    private func save(_ splits: [SharedTransactionSplit]) {
        guard !saved else { return }
        if let problem = facade.replaceTransactionSplits(transactionId: transaction.transactionId, splits: splits) {
            // The split rule and "deleted" messages are catalogue keys; an unexpected failure's text stays as given.
            errorMessage = String(localized: String.LocalizationValue(problem))
            return
        }
        saved = true
        onSaved()
        dismiss()
    }
}
