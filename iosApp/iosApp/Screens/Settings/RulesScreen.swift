import Shared
import SwiftUI
import UniformTypeIdentifiers

extension SharedRuleItem: @retroactive Identifiable {}

struct RulesScreen: View {
    private let facade = PennyWiseSharedFacade.companion.shared

    @Environment(\.scenePhase) private var phase
    @ObservedObject private var lock = AppLockManager.shared
    @StateObject private var viewModel = RulesViewModel()
    @State private var newRule: NewRuleDraft?
    @State private var editingRule: SharedRuleItem?
    @State private var previewRule: SharedRuleItem?
    @State private var historyRule: SharedRuleItem?
    @State private var importingRules = false
    @State private var exportingRules = false
    @State private var fileOperationInProgress = false
    @State private var exportedRules: RuleFile?
    @State private var fileMessage: String?

    private struct NewRuleDraft: Identifiable {
        let id = UUID()
        let preset: RulePreset.Draft?
    }

    private var canAccessRules: Bool {
        phase == .active && !lock.isLocked && facade.isCurrentProfileScope &&
        facade.profileId == PennyWiseSharedFacade.companion.shared.profileId
    }

    var body: some View {
        List {
            if !viewModel.rules.isEmpty {
                rulesList
                Section {
                    NavigationLink {
                        RuleHistoryScreen(facade: facade, ruleId: nil)
                    } label: {
                        Label("Rule History", systemImage: "clock")
                    }
                    .disabled(!canAccessRules)
                }
            }
        }
        .overlay {
            if viewModel.rules.isEmpty {
                EmptyStateView(
                    title: "No Smart Rules",
                    systemImage: "wand.and.stars",
                    message: "Create a rule to categorize incoming transactions using the fields you choose."
                ) {
                    Button("Add Rule") { startNewRule() }
                        .buttonStyle(.borderedProminent)
                        .disabled(!canAccessRules)
                }
            }
        }
        .refreshable {
            viewModel.loadRules()
            if canAccessRules { await viewModel.loadRuleUsage() }
        }
        .navigationTitle("Smart Rules")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Menu {
                    Button("Import Rules", systemImage: "square.and.arrow.down") { importingRules = true }
                    Button("Export Rules", systemImage: "square.and.arrow.up", action: exportRules)
                        .disabled(viewModel.rules.isEmpty)
                } label: {
                    Label("Rule Files", systemImage: "ellipsis.circle")
                }
                .disabled(fileOperationInProgress)
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button("Add Rule") { startNewRule() }
                    Section("Rule Presets") {
                        ForEach(RulePreset.allCases) { preset in
                            Button(preset.name) { startNewRule(preset) }
                        }
                    }
                } label: {
                    Label("Add Rule", systemImage: "plus")
                        .labelStyle(.iconOnly)
                }
                .disabled(!canAccessRules)
            }
        }
        .onAppear {
            viewModel.loadRules()
        }
        .task(id: canAccessRules) {
            if canAccessRules { await viewModel.loadRuleUsage() }
        }
        .onChange(of: canAccessRules) { visible in
            if !visible { historyRule = nil }
        }
        .sheet(item: $newRule) { draft in
            NavigationStack {
                AddEditRuleScreen(
                    viewModel: viewModel,
                    preset: draft.preset,
                    onSave: { viewModel.loadRules() }
                )
            }
        }
        .sheet(item: $editingRule) { rule in
            NavigationStack {
                AddEditRuleScreen(
                    viewModel: viewModel,
                    editingRule: rule,
                    onSave: { viewModel.loadRules() }
                )
            }
        }
        .sheet(item: $previewRule, onDismiss: {
            if canAccessRules { Task { await viewModel.loadRuleUsage() } }
        }) { rule in
            HistoricalRuleSheet(rule: rule)
        }
        .sheet(item: $historyRule) { rule in
            NavigationStack {
                RuleHistoryScreen(facade: facade, ruleId: rule.id)
                    .toolbar {
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Done") { historyRule = nil }
                        }
                    }
            }
        }
        .fileImporter(isPresented: $importingRules, allowedContentTypes: [.json]) { result in
            Task { await importRules(result) }
        }
        .fileExporter(isPresented: $exportingRules, document: exportedRules, contentType: .json,
                      defaultFilename: "pennywise-rules") { result in
            if case .failure = result { fileMessage = String(localized: "Couldn’t export rules.") }
            exportedRules = nil
        }
        .alert("Rule Files", isPresented: Binding(get: { fileMessage != nil }, set: { if !$0 { fileMessage = nil } })) {
            Button("OK") { fileMessage = nil }
        } message: {
            if let fileMessage { Text(fileMessage) }
        }
    }

    private func startNewRule(_ preset: RulePreset? = nil) {
        guard canAccessRules else { return }
        if preset != nil { viewModel.loadCategories() }
        newRule = NewRuleDraft(preset: preset?.draft(availableCategories: viewModel.categories))
    }

    // MARK: - Rules List

    private var rulesList: some View {
        Section {
            ForEach(viewModel.rules) { rule in
                let count = canAccessRules ? viewModel.ruleUsage.map { $0[rule.id, default: 0] } : nil
                RuleRow(rule: rule, usageCount: count, onToggle: { enabled in
                    _ = viewModel.toggleRule(id: rule.id, isEnabled: enabled)
                })
                .contentShape(Rectangle())
                .onTapGesture {
                    editingRule = rule
                }
                .contextMenu {
                    Button("Edit", systemImage: "pencil") { editingRule = rule }
                    if rule.canApplyToPast {
                        Button("Preview Past Transactions", systemImage: "clock.arrow.circlepath") { previewRule = rule }
                    }
                    if canAccessRules {
                        Button("Rule History", systemImage: "clock") { historyRule = rule }
                    }
                }
                .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                    Button(role: .destructive) {
                        _ = viewModel.deleteRule(id: rule.id)
                    } label: {
                        Label("Delete", systemImage: "trash")
                    }
                }
                .swipeActions(edge: .leading) {
                    Button {
                        editingRule = rule
                    } label: {
                        Label("Edit", systemImage: "pencil")
                    }
                    .tint(.orange)
                    if rule.canApplyToPast {
                        Button {
                            previewRule = rule
                        } label: {
                            Label("Preview Past Transactions", systemImage: "clock.arrow.circlepath")
                        }
                        .tint(.indigo)
                    }
                }
            }
        } header: {
            Text("Number of rules: \(viewModel.rules.count)")
        }
    }

    private func exportRules() {
        do {
            exportedRules = try RuleFile(rules: viewModel.rules)
            exportingRules = true
        } catch {
            fileMessage = String(localized: "Some rules cannot be exported by this version of PennyWise.")
        }
    }

    private func importRules(_ result: Result<URL, Error>) async {
        guard !fileOperationInProgress else { return }
        fileOperationInProgress = true
        defer { fileOperationInProgress = false }
        do {
            let url = try result.get()
            let rules = try await Task.detached(priority: .utility) { try RuleFile.read(url) }.value
            let added = try await facade.mergeImportedRules(rules: rules).intValue
            viewModel.loadRules()
            let skipped = rules.count - added
            fileMessage = String(localized: "Added \(added) rules. Skipped \(skipped) with an existing name.")
        } catch {
            fileMessage = String(localized: "Choose a PennyWise rules file with supported conditions and actions.")
        }
    }

}

private struct RuleFile: FileDocument {
    static let readableContentTypes: [UTType] = [.json]
    private static let limit = 1_048_576
    private let data: Data

    private struct Envelope: Codable {
        let version: Int
        let rules: [Entry]
    }

    private struct Entry: Codable {
        let name: String
        let priority: Int32?
        let conditions: [RuleEditorCondition]
        let actions: [RuleEditorAction]
        let isActive: Bool?
    }

    init(rules: [SharedRuleItem]) throws {
        let entries = try rules.map { rule in
            guard let conditions = RuleEditorCondition.read(rule.conditionsJson),
                  let actions = RuleEditorAction.read(rule.actionsJson), !actions.isEmpty else {
                throw CocoaError(.fileWriteUnknown)
            }
            return Entry(name: rule.name, priority: rule.priority, conditions: conditions,
                         actions: actions, isActive: rule.isEnabled)
        }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        data = try encoder.encode(Envelope(version: 1, rules: entries))
    }

    init(configuration: ReadConfiguration) throws {
        guard let content = configuration.file.regularFileContents, content.count <= Self.limit else {
            throw CocoaError(.fileReadCorruptFile)
        }
        data = content
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }

    static func read(_ url: URL) throws -> [SharedRuleItem] {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        let bytes = try file.read(upToCount: limit + 1) ?? Data()
        guard bytes.count <= limit else { throw CocoaError(.fileReadCorruptFile) }
        let envelope = try JSONDecoder().decode(Envelope.self, from: bytes)
        guard envelope.version == 1, !envelope.rules.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
        let encoder = JSONEncoder()
        let types = ["EXPENSE", "INCOME", "INVESTMENT", "CREDIT", "TRANSFER"]
        return try envelope.rules.map { rule in
            let name = rule.name.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !name.isEmpty, !rule.conditions.isEmpty, !rule.actions.isEmpty,
                  rule.conditions.allSatisfy({ condition in
                      !condition.value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
                      condition.field.operators.contains(condition.comparison) &&
                      (condition.field != .type || types.contains(condition.value))
                  }),
                  RuleEditorAction.supported(rule.actions),
                  rule.actions.allSatisfy({ action in
                      action.isCaptureBlock || action.isTagAction || action.actionType == "SET" && (
                          (action.field == "CATEGORY" && !action.value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) ||
                          (action.field == "TYPE" && types.contains(action.value))
                      )
                  }) else { throw CocoaError(.fileReadCorruptFile) }
            return SharedRuleItem(id: "file_\(UUID().uuidString)", name: name,
                                  conditionsJson: String(decoding: try encoder.encode(rule.conditions), as: UTF8.self),
                                  actionsJson: String(decoding: try encoder.encode(rule.actions), as: UTF8.self),
                                  isEnabled: rule.isActive ?? true, priority: rule.priority ?? 100)
        }
    }
}

private extension SharedRuleItem {
    var canApplyToPast: Bool {
        guard isEnabled, let actions = RuleEditorAction.read(actionsJson), !actions.isEmpty else { return false }
        return actions.allSatisfy { $0.actionType == "SET" && $0.field == "CATEGORY" }
    }
}

private struct HistoricalRuleSheet: View {
    let rule: SharedRuleItem
    @Environment(\.dismiss) private var dismiss
    @State private var rows: [SharedRecentTransactionItem] = []
    @State private var selected: Set<Int64> = []
    @State private var loading = true
    @State private var saving = false
    @State private var confirming = false
    @State private var failure = false
    @State private var updatedCount: Int32?

    private let facade = PennyWiseSharedFacade.companion.shared
    private let previewLimit = 500

    var body: some View {
        NavigationStack {
            List {
                if loading {
                    ProgressView()
                } else if let updatedCount {
                    Text("^[\(updatedCount) transaction](inflect: true) updated.")
                } else if rows.isEmpty {
                    Text("No past transactions would change.")
                } else {
                    Section {
                        ForEach(rows, id: \.transactionId) { row in
                            Button {
                                if !selected.insert(row.transactionId).inserted {
                                    selected.remove(row.transactionId)
                                }
                            } label: {
                                HStack {
                                    Image(systemName: selected.contains(row.transactionId) ? "checkmark.circle.fill" : "circle")
                                        .foregroundStyle(Color.accentColor)
                                        .accessibilityHidden(true)
                                    TransactionRow(item: row, isCard: false)
                                }
                                .foregroundStyle(.primary)
                            }
                            .accessibilityAddTraits(selected.contains(row.transactionId) ? [.isSelected] : [])
                        }
                        .disabled(saving)
                    } header: {
                        if let category = RuleEditorAction.read(rule.actionsJson)?.last?.value {
                            Text("Change category to \(category)")
                        }
                    } footer: {
                        if rows.count == previewLimit {
                            Text("Showing up to \(previewLimit) recent matches. Run another preview to review more.")
                        }
                    }
                }
            }
            .navigationTitle("Preview Past Transactions")
            .navigationBarTitleDisplayMode(.inline)
            .interactiveDismissDisabled(saving)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(updatedCount == nil ? "Cancel" : "Done") { dismiss() }
                        .disabled(saving)
                }
                if updatedCount == nil && !rows.isEmpty {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Apply (\(selected.count))") { confirming = true }
                            .disabled(selected.isEmpty || saving)
                    }
                }
            }
            .task { await load() }
            .confirmationDialog("Apply the rule to selected transactions?", isPresented: $confirming, titleVisibility: .visible) {
                Button("Apply Rule") { Task { await apply() } }
            }
            .alert("Couldn’t process this rule", isPresented: $failure) {
                Button("OK") { dismiss() }
            } message: {
                Text("Check that the rule is enabled and its category still exists, then open a new preview.")
            }
        }
    }

    private func load() async {
        defer { loading = false }
        do {
            let matching = try await facade.previewHistoricalCategoryRule(rule: rule)
            rows = Array(matching.prefix(previewLimit))
            selected = Set(rows.map(\.transactionId))
        } catch {
            if !Task.isCancelled { failure = true }
        }
    }

    private func apply() async {
        guard !saving else { return }
        saving = true
        defer { saving = false }
        do {
            updatedCount = try await facade.applyHistoricalCategoryRule(
                rule: rule,
                transactionIds: selected.sorted().map { KotlinLong(value: $0) }
            ).int32Value
            NotificationCenter.default.post(name: .statementImportDidCommit, object: nil)
        } catch {
            failure = true
        }
    }
}

private struct RuleHistoryScreen: View {
    let facade: PennyWiseSharedFacade
    let ruleId: String?

    @Environment(\.scenePhase) private var phase
    @ObservedObject private var lock = AppLockManager.shared
    @State private var rows: [SharedRuleHistoryItem]?
    @State private var loadFailed = false

    private var visible: Bool {
        phase == .active && !lock.isLocked && facade.isCurrentProfileScope &&
        facade.profileId == PennyWiseSharedFacade.companion.shared.profileId
    }

    var body: some View {
        List {
            if visible {
                if let rows {
                    if rows.isEmpty {
                        Text("No rule changes recorded yet.")
                            .foregroundStyle(.secondary)
                    } else {
                        Section {
                            ForEach(rows, id: \.id) { row in
                                VStack(alignment: .leading, spacing: AppSpacing.xs) {
                                    MaskedText(row.ruleName)
                                        .font(AppTypography.body)
                                    changeLabel(row)
                                        .font(AppTypography.caption)
                                        .foregroundStyle(.secondary)
                                    Text(Date(timeIntervalSince1970: Double(row.appliedAtEpochMillis) / 1000),
                                         format: .dateTime.year().month(.abbreviated).day().hour().minute())
                                        .font(AppTypography.caption)
                                        .foregroundStyle(.secondary)
                                }
                                .accessibilityElement(children: .combine)
                            }
                        } footer: {
                            if rows.count == 50 { Text("Showing the 50 most recent changes.") }
                        }
                    }
                } else if loadFailed {
                    Text("Couldn’t load rule history. Pull to refresh.")
                } else {
                    ProgressView()
                        .accessibilityLabel("Loading rule history")
                }
            }
        }
        .navigationTitle("Rule History")
        .task(id: visible) { await reload() }
        .refreshable { await reload() }
    }

    private func reload() async {
        guard visible else {
            rows = nil
            loadFailed = false
            return
        }
        do {
            let history = try await facade.recentRuleApplications(ruleId: ruleId)
            guard visible, !Task.isCancelled else { return }
            rows = history
            loadFailed = false
        } catch {
            if visible && !Task.isCancelled { loadFailed = true }
        }
    }

    private func changeLabel(_ row: SharedRuleHistoryItem) -> Text {
        if row.tagsChanged {
            return row.categoryChanged || row.typeChanged ? Text("Changed tags and classification") : Text("Changed tags")
        }
        if row.categoryChanged && row.typeChanged { return Text("Changed category and type") }
        if row.categoryChanged { return Text("Changed category") }
        return Text("Changed transaction type")
    }
}

// MARK: - Rule Row

private struct RuleRow: View {
    let rule: SharedRuleItem
    let usageCount: Int32?
    let onToggle: (Bool) -> Void
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false

    var body: some View {
        let actions = RuleEditorAction.read(rule.actionsJson)
        HStack(spacing: AppSpacing.md) {
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                Text(rule.name)
                    .font(AppTypography.body)
                    .lineLimit(1)

                if let usageCount {
                    Text("^[\(usageCount) recorded application](inflect: true)")
                        .font(AppTypography.caption2)
                        .foregroundStyle(.secondary)
                }

                HStack(spacing: AppSpacing.sm) {
                    if let keyword = extractKeyword(from: rule.conditionsJson) {
                        Label(keyword, systemImage: "text.magnifyingglass")
                            .accessibilityLabel(AmountPrivacy.spoken(keyword))
                            .font(AppTypography.caption2)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }

                    // Primary text with a colour dot: category-coloured text on
                    // its own pale tint was ~2.5:1.
                    if actions?.first?.isCaptureBlock == true {
                        Label("Skips transaction messages", systemImage: "slash.circle")
                            .font(AppTypography.caption2)
                            .foregroundStyle(.secondary)
                    } else if let category = actions?.last(where: { $0.field == "CATEGORY" })?.value {
                        HStack(spacing: 4) {
                            Circle()
                                .fill(AppColors.categoryColor(for: category))
                                .frame(width: 6, height: 6)
                            Text(category)
                                .font(AppTypography.caption2)
                                .foregroundStyle(.primary)
                                .lineLimit(1)
                        }
                        .padding(.horizontal, AppSpacing.sm)
                        .padding(.vertical, 2)
                        .background(Color(.tertiarySystemFill), in: Capsule())
                    }
                    if actions?.contains(where: \.isTagAction) == true {
                        Label("Changes tags", systemImage: "tag")
                            .font(AppTypography.caption2)
                            .foregroundStyle(.secondary)
                    }
                }
            }

            Spacer()

            Toggle("", isOn: Binding(
                get: { rule.isEnabled },
                set: { onToggle($0) }
            ))
            .labelsHidden()
        }
        .padding(.vertical, AppSpacing.xs)
    }

    private func extractKeyword(from json: String) -> String? {
        RuleEditorCondition.read(json)?.map { $0.displayValue(hidingAmounts: amountsHidden) }.joined(separator: " · ")
    }

}
