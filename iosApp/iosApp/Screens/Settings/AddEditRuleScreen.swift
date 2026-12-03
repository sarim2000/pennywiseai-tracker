import Shared
import SwiftUI

struct RuleEditorCondition: Identifiable, Codable {
    enum Field: String, CaseIterable, Codable {
        case merchant = "MERCHANT"
        case bank = "BANK_NAME"
        case category = "CATEGORY"
        case type = "TYPE"

        var title: LocalizedStringKey {
            switch self {
            case .merchant: return "Merchant"
            case .bank: return "Bank"
            case .category: return "Category"
            case .type: return "Transaction type"
            }
        }

        var operators: [Comparison] {
            switch self {
            case .type: return [.equals, .notEquals]
            default: return [.contains, .equals, .startsWith]
            }
        }
    }

    enum Comparison: String, Codable {
        case contains = "CONTAINS"
        case equals = "EQUALS"
        case notEquals = "NOT_EQUALS"
        case startsWith = "STARTS_WITH"

        var title: LocalizedStringKey {
            switch self {
            case .contains: return "Contains"
            case .equals: return "Equals"
            case .notEquals: return "Does not equal"
            case .startsWith: return "Starts with"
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

    static func supported(_ actions: [Self]) -> Bool {
        if actions.count == 1, actions[0].isCaptureBlock { return true }
        return !actions.isEmpty && actions.allSatisfy { $0.actionType == "SET" && ["CATEGORY", "TYPE"].contains($0.field) }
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

struct AddEditRuleScreen: View {
    @ObservedObject var viewModel: RulesViewModel
    var editingRule: SharedRuleItem?
    var onSave: () -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var ruleName = ""
    @State private var conditions = [RuleEditorCondition()]
    @State private var selectedCategory = ""
    @State private var selectedType = ""
    @State private var blocksCapture = false
    @State private var isEnabled = true
    @State private var error: LocalizedStringKey?
    @State private var unsupportedRule = false

    private let transactionTypes = ["EXPENSE", "INCOME", "INVESTMENT", "CREDIT", "TRANSFER"]

    var body: some View {
        Form {
            if unsupportedRule {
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
                Button("Save", action: save).disabled(!isValid)
            }
        }
        .onAppear {
            viewModel.loadCategories()
            loadRule()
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
            Text("Conditions are evaluated from top to bottom, using the And or Or you choose.")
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
        conditions.allSatisfy { !$0.value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } &&
        (blocksCapture || !selectedCategory.isEmpty || !selectedType.isEmpty)
    }

    private func save() {
        let cleaned = conditions.map { condition in
            var copy = condition
            copy.value = condition.value.trimmingCharacters(in: .whitespacesAndNewlines)
            return copy
        }
        let actions: [RuleEditorAction] = blocksCapture ? [.captureBlock] : [
            selectedCategory.isEmpty ? nil : RuleEditorAction(field: "CATEGORY", value: selectedCategory),
            selectedType.isEmpty ? nil : RuleEditorAction(field: "TYPE", value: selectedType)
        ].compactMap { $0 }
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
    }
}
