import Shared
import SwiftUI

struct RuleEditorCondition: Identifiable, Codable {
    enum Field: String, CaseIterable, Codable {
        case merchant = "MERCHANT"
        case bank = "BANK_NAME"
        case account = "ACCOUNT"
        case narration = "NARRATION"
        case smsText = "SMS_TEXT"
        case category = "CATEGORY"
        case type = "TYPE"
        case amount = "AMOUNT"
        case date = "TRANSACTION_DATE"
        case time = "TRANSACTION_TIME"
        case hour = "TRANSACTION_HOUR"
        case weekday = "TRANSACTION_DAY_OF_WEEK"
        case dayOfMonth = "TRANSACTION_DAY_OF_MONTH"

        var title: LocalizedStringKey {
            switch self {
            case .merchant: return "Merchant"
            case .bank: return "Bank"
            case .account: return "Account"
            case .narration: return "Description"
            case .smsText: return "SMS text"
            case .category: return "Category"
            case .type: return "Transaction type"
            case .amount: return "Amount"
            case .date: return "Transaction date"
            case .time: return "Time of day"
            case .hour: return "Hour of day"
            case .weekday: return "Day of week"
            case .dayOfMonth: return "Day of month"
            }
        }

        var operators: [Comparison] {
            switch self {
            case .type, .account: return [.equals, .notEquals]
            case .amount: return [.lessThan, .greaterThan, .equals]
            case .date, .hour: return [.equals, .lessThan, .greaterThan]
            case .time: return [.lessThan, .greaterThan, .greaterThanOrEqual, .lessThanOrEqual, .equals]
            case .weekday: return [.equals, .isOneOf, .notEquals]
            case .dayOfMonth: return [.equals, .isOneOf, .lessThan, .greaterThan]
            default: return [.contains, .equals, .startsWith]
            }
        }

        var isPrivateText: Bool { self == .narration || self == .smsText }

        var isCalendar: Bool {
            switch self {
            case .date, .time, .hour, .weekday, .dayOfMonth: return true
            default: return false
            }
        }
    }

    enum Comparison: String, Codable {
        case contains = "CONTAINS"
        case equals = "EQUALS"
        case notEquals = "NOT_EQUALS"
        case startsWith = "STARTS_WITH"
        case lessThan = "LESS_THAN"
        case greaterThan = "GREATER_THAN"
        case lessThanOrEqual = "LESS_THAN_OR_EQUAL"
        case greaterThanOrEqual = "GREATER_THAN_OR_EQUAL"
        case isOneOf = "IN"

        var title: LocalizedStringKey {
            switch self {
            case .contains: return "Contains"
            case .equals: return "Equals"
            case .notEquals: return "Does not equal"
            case .startsWith: return "Starts with"
            case .lessThan: return "Less than"
            case .greaterThan: return "Greater than"
            case .lessThanOrEqual: return "At or before"
            case .greaterThanOrEqual: return "At or after"
            case .isOneOf: return "Is one of"
            }
        }
    }

    enum Join: String, Codable {
        case and = "AND"
        case or = "OR"
    }

    var id = UUID()
    var field: Field = .merchant
    var comparison: Comparison = .contains
    var value = ""
    var logicalOperator: Join = .and

    enum CodingKeys: String, CodingKey {
        case field, comparison = "operator", value, logicalOperator
    }

    init(value: String = "") {
        self.value = value
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        field = try container.decode(Field.self, forKey: .field)
        comparison = try container.decode(Comparison.self, forKey: .comparison)
        value = try container.decode(String.self, forKey: .value)
        logicalOperator = try container.decodeIfPresent(Join.self, forKey: .logicalOperator) ?? .and
        if field == .amount, !validAmount {
            throw DecodingError.dataCorruptedError(forKey: .value, in: container, debugDescription: "Invalid amount condition.")
        }
        if field == .account, !validAccount {
            throw DecodingError.dataCorruptedError(forKey: .value, in: container, debugDescription: "Invalid account condition.")
        }
        if field.isCalendar, !validCalendar {
            throw DecodingError.dataCorruptedError(forKey: .value, in: container, debugDescription: "Invalid date or time condition.")
        }
        if field.isPrivateText, !validPrivateText {
            throw DecodingError.dataCorruptedError(forKey: .value, in: container, debugDescription: "Invalid text condition.")
        }
    }

    var validAmount: Bool {
        field.operators.contains(comparison) && SharedRuleEvaluator.shared.isValidAmountThreshold(value: value)
    }

    var validCalendar: Bool {
        SharedRuleEvaluator.shared.isValidCalendarCondition(field: field.rawValue, operator: comparison.rawValue, value: value)
    }

    var validAccount: Bool {
        SharedRuleEvaluator.shared.isValidAccountCondition(operator: comparison.rawValue, value: value)
    }

    var validPrivateText: Bool {
        field.operators.contains(comparison) && !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var calendarPrompt: LocalizedStringKey {
        switch field {
        case .date: return "Date (YYYY-MM-DD)"
        case .time: return "Time (HH:mm, 24-hour)"
        case .hour: return "Hour (0–23)"
        case .weekday: return comparison == .isOneOf ? "Weekdays (1–7, comma-separated)" : "Weekday (1 = Monday, 7 = Sunday)"
        case .dayOfMonth: return comparison == .isOneOf ? "Days (1–31, comma-separated)" : "Day (1–31)"
        default: return "Match value"
        }
    }

    func displayValue(hidingAmounts: Bool) -> String {
        if field == .amount && hidingAmounts { return AmountPrivacy.mask }
        if field == .account { return Self.accountLabel(value) }
        if field.isPrivateText { return AmountPrivacy.maskAmounts(in: value, hidden: hidingAmounts) }
        return value
    }

    static func accountLabel(_ key: String) -> String {
        let parts = key.components(separatedBy: "||")
        guard parts.count == 2 else { return key }
        return "\(parts[0]) ••\(parts[1])"
    }

    /// The rule's threshold is kept as decimal text and has no currency-specific rounding.
    func forLocalSave(locale: Locale) -> Self {
        if field.isPrivateText { return self }
        var condition = self
        condition.value = value.trimmingCharacters(in: .whitespacesAndNewlines)
        if field == .amount {
            let separator = locale.decimalSeparator ?? "."
            condition.value = condition.value
                .replacingOccurrences(of: separator, with: ".")
                .replacingOccurrences(of: "٫", with: ".")
                .replacingOccurrences(of: "−", with: "-")
        } else if field.isCalendar {
            condition.value = SharedRuleEvaluator.shared.normalizeCalendarConditionValue(value: condition.value)
        }
        return condition
    }

    static func read(_ json: String) -> [Self]? {
        let data = Data(json.utf8)
        if let conditions = try? JSONDecoder().decode([Self].self, from: data), !conditions.isEmpty { return conditions }
        guard let legacy = try? JSONSerialization.jsonObject(with: data) as? [String: String],
              legacy["type"] == "merchant_contains", let value = legacy["value"] else { return nil }
        return [Self(value: value)]
    }
}

struct RuleEditorAction: Codable {
    let field: String
    let actionType: String
    let value: String

    init(field: String, value: String, actionType: String = "SET") {
        self.field = field
        self.actionType = actionType
        self.value = value
    }

    static let captureBlock = Self(field: "CATEGORY", value: "", actionType: "BLOCK")

    var isCaptureBlock: Bool { field == "CATEGORY" && actionType == "BLOCK" && value.isEmpty }

    var isTagAction: Bool {
        field == "TAGS" && SharedRuleEvaluator.shared.isValidTagAction(actionType: actionType, value: value)
    }

    static func supported(_ actions: [Self]) -> Bool {
        if actions.count == 1, actions[0].isCaptureBlock { return true }
        return !actions.isEmpty && actions.allSatisfy {
            $0.isTagAction || ($0.actionType == "SET" && ["CATEGORY", "TYPE"].contains($0.field))
        }
    }

    static func read(_ json: String) -> [Self]? {
        let data = Data(json.utf8)
        if let actions = try? JSONDecoder().decode([Self].self, from: data),
           supported(actions) {
            return actions
        }
        guard let dict = try? JSONSerialization.jsonObject(with: data) as? [String: String] else { return nil }
        return [dict["category"].map { Self(field: "CATEGORY", value: $0) },
                dict["transactionType"].map { Self(field: "TYPE", value: $0) }].compactMap { $0 }
    }
}

private struct RuleTagActionDraft: Identifiable {
    enum Operation: String, CaseIterable {
        case add = "ADD_TAG"
        case remove = "REMOVE_TAG"

        var title: LocalizedStringKey { self == .add ? "Add a tag" : "Remove a tag" }
    }

    let id = UUID()
    var operation: Operation = .add
    var name = ""

    var action: RuleEditorAction { RuleEditorAction(field: "TAGS", value: name, actionType: operation.rawValue) }
}

enum RulePreset: CaseIterable, Hashable, Identifiable {
    case blockOTP, blockSmall, smallFood, markCredits, dailyInvestment

    struct Draft {
        let name: String
        let conditions: [RuleEditorCondition]
        let actions: [RuleEditorAction]
    }

    var id: Self { self }

    var name: String {
        switch self {
        case .blockOTP: String(localized: "Block OTP Messages")
        case .blockSmall: String(localized: "Block Small Transactions")
        case .smallFood: String(localized: "Small Food Payments")
        case .markCredits: String(localized: "Mark Credits as Income")
        case .dailyInvestment: String(localized: "Daily Investment")
        }
    }

    func draft(availableCategories: [String]) -> Draft {
        let conditions: [RuleEditorCondition]
        let actions: [RuleEditorAction]
        switch self {
        case .blockOTP:
            conditions = [condition(.smsText, .contains, "OTP")]
            actions = [.captureBlock]
        case .blockSmall:
            conditions = [condition(.amount, .lessThan, "10")]
            actions = [.captureBlock]
        case .smallFood:
            conditions = [condition(.amount, .lessThan, "200"), condition(.type, .equals, "EXPENSE")]
            actions = categoryAction("Food & Dining", availableCategories: availableCategories)
        case .markCredits:
            conditions = [condition(.smsText, .contains, "credited")]
            actions = [RuleEditorAction(field: "TYPE", value: "INCOME")]
        case .dailyInvestment:
            conditions = [condition(.time, .greaterThanOrEqual, "09:00"), condition(.time, .lessThan, "09:30")]
            actions = categoryAction("Investments", availableCategories: availableCategories)
        }
        return Draft(name: name, conditions: conditions, actions: actions)
    }

    private func condition(_ field: RuleEditorCondition.Field, _ comparison: RuleEditorCondition.Comparison,
                           _ value: String) -> RuleEditorCondition {
        var condition = RuleEditorCondition(value: value)
        condition.field = field
        condition.comparison = comparison
        return condition
    }

    private func categoryAction(_ category: String, availableCategories: [String]) -> [RuleEditorAction] {
        guard availableCategories.contains(category) else { return [] }
        return [RuleEditorAction(field: "CATEGORY", value: category)]
    }
}

struct AddEditRuleScreen: View {
    @ObservedObject var viewModel: RulesViewModel
    var editingRule: SharedRuleItem?
    var onSave: () -> Void
    private let opensFromPreset: Bool

    @Environment(\.dismiss) private var dismiss
    @Environment(\.locale) private var locale
    @Environment(\.scenePhase) private var phase
    @ObservedObject private var lock = AppLockManager.shared
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @State private var ruleName = ""
    @State private var conditions = [RuleEditorCondition()]
    @State private var selectedCategory = ""
    @State private var selectedType = ""
    @State private var tagActions: [RuleTagActionDraft] = []
    @State private var blocksCapture = false
    @State private var isEnabled = true
    @State private var error: LocalizedStringKey?
    @State private var unsupportedRule = false

    private let transactionTypes = ["EXPENSE", "INCOME", "INVESTMENT", "CREDIT", "TRANSFER"]

    init(viewModel: RulesViewModel, editingRule: SharedRuleItem? = nil, preset: RulePreset.Draft? = nil, onSave: @escaping () -> Void) {
        self.viewModel = viewModel
        self.editingRule = editingRule
        self.onSave = onSave
        opensFromPreset = editingRule == nil && preset != nil
        if opensFromPreset, let preset {
            _ruleName = State(initialValue: preset.name)
            _conditions = State(initialValue: preset.conditions)
            _selectedCategory = State(initialValue: preset.actions.first { $0.field == "CATEGORY" && !$0.isCaptureBlock }?.value ?? "")
            _selectedType = State(initialValue: preset.actions.first { $0.field == "TYPE" }?.value ?? "")
            _blocksCapture = State(initialValue: preset.actions.contains { $0.isCaptureBlock })
        }
    }

    private var canAccessDraft: Bool {
        !opensFromPreset || (phase == .active && !lock.isLocked && viewModel.isActiveLedger)
    }

    var body: some View {
        Form {
            if !canAccessDraft {
                EmptyView()
            } else if unsupportedRule {
                Section {
                    Text("This rule uses a condition or action this version can't edit.")
                }
            } else {
                Section("Rule Info") {
                    TextField("Rule name", text: $ruleName)
                    if editingRule != nil { Toggle("Rule Enabled", isOn: $isEnabled) }
                }
                matchSection
                Section {
                    Toggle("Skip matching transaction messages", isOn: $blocksCapture)
                    if !blocksCapture {
                        Picker("Category", selection: $selectedCategory) {
                            Text("Keep current").tag("")
                            ForEach(viewModel.categories, id: \.self) { CategoryOptionLabel(category: $0).tag($0) }
                            if !selectedCategory.isEmpty && !viewModel.categories.contains(selectedCategory) {
                                CategoryOptionLabel(category: selectedCategory).tag(selectedCategory)
                            }
                        }
                        typePicker("Transaction Type", selection: $selectedType, keepCurrent: true)
                    }
                } header: {
                    Text("Action")
                } footer: {
                    if blocksCapture {
                        Text("PennyWise skips the transaction and any balance included in the same message.")
                    }
                }
                if !blocksCapture { tagActionFields }
            }
            if let error { Section { Text(error).foregroundStyle(.red) } }
        }
        .navigationTitle(editingRule == nil ? "New Rule" : "Edit Rule")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }
            }
            ToolbarItem(placement: .confirmationAction) {
                Button(opensFromPreset ? LocalizedStringKey("Save and Enable") : "Save", action: save)
                    .disabled(!canAccessDraft || !isValid)
            }
        }
        .onAppear {
            viewModel.loadCategories()
            loadRule()
        }
        .task { await viewModel.loadAccountsForRules() }
    }

    private var tagActionFields: some View {
        Section {
            ForEach($tagActions) { $tag in
                Picker("Tag action", selection: $tag.operation) {
                    ForEach(RuleTagActionDraft.Operation.allCases, id: \.self) { operation in
                        Text(operation.title).tag(operation)
                    }
                }
                if amountsHidden {
                    SecureField("Tag name", text: $tag.name)
                } else {
                    TextField("Tag name", text: $tag.name)
                }
                Button("Remove this action", role: .destructive) {
                    let id = tag.id
                    tagActions.removeAll { $0.id == id }
                }
            }
            Button {
                tagActions.append(RuleTagActionDraft())
            } label: {
                Label("Add tag action", systemImage: "plus")
            }
        } header: {
            Text("Tags")
        } footer: {
            if !tagActions.isEmpty {
                Text("Tag actions run in order when PennyWise imports a matching transaction.")
            }
        }
    }

    private var matchSection: some View {
        Section {
            ForEach($conditions) { $condition in
                VStack(alignment: .leading, spacing: AppSpacing.sm) {
                    if condition.id != conditions.first?.id {
                        Picker("Combine", selection: $condition.logicalOperator) {
                            Text("And").tag(RuleEditorCondition.Join.and)
                            Text("Or").tag(RuleEditorCondition.Join.or)
                        }
                    }
                    Picker("Field", selection: $condition.field) {
                        ForEach(RuleEditorCondition.Field.allCases, id: \.self) { field in
                            Text(field.title).tag(field)
                        }
                    }
                    .onChange(of: condition.field) { field in
                        condition.comparison = field.operators[0]
                        condition.value = field == .type ? "EXPENSE" : ""
                    }
                    Picker("Comparison", selection: $condition.comparison) {
                        ForEach(condition.field.operators, id: \.self) { comparison in
                            Text(comparison.title).tag(comparison)
                        }
                    }
                    if condition.field == .type {
                        typePicker("Match type", selection: $condition.value, keepCurrent: false)
                    } else if condition.field == .account {
                        accountPicker(selection: $condition.value)
                    } else if condition.field == .amount {
                        Group {
                            if amountsHidden {
                                SecureField("Match amount", text: $condition.value)
                            } else {
                                TextField("Match amount", text: $condition.value)
                            }
                        }
                        .keyboardType(.numbersAndPunctuation)
                    } else if condition.field.isPrivateText {
                        if amountsHidden {
                            SecureField("Match value", text: $condition.value)
                        } else {
                            TextField("Match value", text: $condition.value, axis: .vertical)
                                .lineLimit(1...4)
                                .autocorrectionDisabled()
                        }
                    } else if condition.field.isCalendar {
                        TextField(condition.calendarPrompt, text: $condition.value)
                            .keyboardType(.numbersAndPunctuation)
                    } else {
                        TextField("Match value", text: $condition.value)
                    }
                    if conditions.count > 1 {
                        Button("Remove condition", role: .destructive) {
                            let id = condition.id
                            conditions.removeAll { $0.id == id }
                        }
                        .buttonStyle(.borderless)
                    }
                }
            }
            Button {
                conditions.append(RuleEditorCondition())
            } label: {
                Label("Add condition", systemImage: "plus")
            }
            .disabled(conditions.count >= 12)
        } header: {
            Text("Match Conditions")
        } footer: {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text("Conditions are evaluated from top to bottom, using the And or Or you choose.")
                if conditions.contains(where: { $0.field == .amount }) {
                    Text("Amount conditions compare each transaction in its own currency.")
                }
                if conditions.contains(where: { $0.field == .time || $0.field == .hour }) {
                    Text("Time and hour conditions require a known transaction time.")
                }
                if conditions.contains(where: { $0.field == .account }) {
                    Text("Account conditions require a named bank and the last four account digits.")
                }
                if conditions.contains(where: { $0.field == .narration }) {
                    Text("Description matches a transaction’s note or statement description.")
                }
                if conditions.contains(where: { $0.field == .smsText }) {
                    Text("SMS text is available only while importing the original bank message.")
                }
            }
            Button {
                conditions.append(RuleEditorCondition())
            } label: {
                Label("Add condition", systemImage: "plus")
            }
            .disabled(conditions.count >= 12)
        } header: {
            Text("Match Conditions")
        } footer: {
            Text("Conditions are evaluated from top to bottom, using the And or Or you choose.")
        }
    }

    private func accountPicker(selection: Binding<String>) -> some View {
        Picker("Match account", selection: selection) {
            Text("Choose account").tag("")
            ForEach(viewModel.accountRuleValues, id: \.self) { key in
                Text(RuleEditorCondition.accountLabel(key)).tag(key)
            }
            let saved = selection.wrappedValue
            if !saved.isEmpty && !viewModel.accountRuleValues.contains(saved) {
                Text(RuleEditorCondition.accountLabel(saved)).tag(saved)
            }
        }
    }

    private func typePicker(_ title: LocalizedStringKey, selection: Binding<String>, keepCurrent: Bool) -> some View {
        Picker(title, selection: selection) {
            if keepCurrent { Text("Keep current").tag("") }
            ForEach(transactionTypes, id: \.self) { type in
                Text(LocalizedStringKey(type.capitalized)).tag(type)
            }
            let other = selection.wrappedValue
            if !other.isEmpty && !transactionTypes.contains(other) { Text(other.capitalized).tag(other) }
        }
    }

    private var isValid: Bool {
        !unsupportedRule && !ruleName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
        conditions.map { $0.forLocalSave(locale: locale) }.allSatisfy {
            if $0.field == .amount { return $0.validAmount }
            if $0.field == .account { return $0.validAccount }
            if $0.field.isCalendar { return $0.validCalendar }
            if $0.field.isPrivateText { return $0.validPrivateText }
            return !$0.value.isEmpty
        } &&
        (blocksCapture || (
            (!selectedCategory.isEmpty || !selectedType.isEmpty || !tagActions.isEmpty) &&
            tagActions.allSatisfy { $0.action.isTagAction }
        ))
    }

    private func save() {
        guard canAccessDraft else { return }
        let cleaned = conditions.map { $0.forLocalSave(locale: locale) }
        let actions: [RuleEditorAction] = blocksCapture ? [.captureBlock] : [
            selectedCategory.isEmpty ? nil : RuleEditorAction(field: "CATEGORY", value: selectedCategory),
            selectedType.isEmpty ? nil : RuleEditorAction(field: "TYPE", value: selectedType)
        ].compactMap { $0 } + tagActions.map(\.action)
        let encoder = JSONEncoder()
        guard let conditionsData = try? encoder.encode(cleaned),
              let actionsData = try? encoder.encode(actions) else {
            error = "Couldn't encode this rule."
            return
        }
        let name = ruleName.trimmingCharacters(in: .whitespacesAndNewlines)
        let conditionsJson = String(decoding: conditionsData, as: UTF8.self)
        let actionsJson = String(decoding: actionsData, as: UTF8.self)
        let saved: Bool
        if let existing = editingRule {
            saved = viewModel.updateRule(
                id: existing.id, name: name, conditionsJson: conditionsJson, actionsJson: actionsJson,
                isEnabled: isEnabled, priority: existing.priority
            )
        } else {
            saved = viewModel.createRule(name: name, conditionsJson: conditionsJson, actionsJson: actionsJson, priority: 0)
        }
        guard saved else {
            error = "Couldn't save this rule."
            return
        }
        onSave()
        dismiss()
    }

    private func loadRule() {
        guard let rule = editingRule else { return }
        ruleName = rule.name
        isEnabled = rule.isEnabled
        guard let decodedConditions = RuleEditorCondition.read(rule.conditionsJson),
              let decodedActions = RuleEditorAction.read(rule.actionsJson) else {
            unsupportedRule = true
            return
        }
        conditions = decodedConditions
        blocksCapture = decodedActions.first?.isCaptureBlock == true
        selectedCategory = decodedActions.last(where: { $0.field == "CATEGORY" })?.value ?? ""
        selectedType = decodedActions.last(where: { $0.field == "TYPE" })?.value ?? ""
        tagActions = decodedActions.compactMap { action in
            guard action.isTagAction, let operation = RuleTagActionDraft.Operation(rawValue: action.actionType) else { return nil }
            return RuleTagActionDraft(operation: operation, name: action.value)
        }
        conditions = decodedConditions
        selectedCategory = decodedActions.last(where: { $0.field == "CATEGORY" })?.value ?? ""
        selectedType = decodedActions.last(where: { $0.field == "TYPE" })?.value ?? ""
    }
}
