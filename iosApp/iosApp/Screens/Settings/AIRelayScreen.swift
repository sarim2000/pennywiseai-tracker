import Shared
import SwiftUI

struct AIRelayScreen: View {
    let facade: PennyWiseSharedFacade
    @ObservedObject private var client: AIRelayClient
    @ObservedObject private var lock = AppLockManager.shared
    @ObservedObject private var profiles = LocalProfilesStore.shared
    @Environment(\.scenePhase) private var phase
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @State private var endpoint = AIRelayServer.standard.url.absoluteString
    @State private var confirmRemove = false
    @State private var connectorToDisconnect: AIRelayConnection?
    @State private var reviewOwner = UUID()
    @State private var reviewStart: ReviewStart?
    @State private var deletionToConfirm: ReviewedDeletion?

    private enum DeletionTarget {
        case budget
        case goal
        case rule(historyCount: Int)

        var buttonTitle: LocalizedStringKey {
            switch self {
            case .budget: "Delete Budget…"
            case .goal: "Delete Goal…"
            case .rule: "Delete Rule…"
            }
        }

        var confirmTitle: LocalizedStringKey {
            switch self {
            case .budget: "Delete Budget"
            case .goal: "Delete Goal"
            case .rule: "Delete Rule"
            }
        }
    }

    private struct ReviewedDeletion {
        let id: String
        let target: DeletionTarget
    }

    private struct ReviewStart {
        let minutes: Int
        let version: AIRelayReviewedVersion
    }

    init(facade: PennyWiseSharedFacade) {
        self.facade = facade
        _client = ObservedObject(wrappedValue: AIRelayClient.forLedger(facade))
    }

    private var visible: Bool {
        phase == .active && !lock.isLocked && facade.isCurrentProfileScope &&
            profiles.activeProfile.id == facade.profileId && profiles.pendingErase?.profileID != facade.profileId
    }

    var body: some View {
        List {
            if visible {
                if let server = client.server {
                    sessionSection
                    if client.reviewOwner == reviewOwner { reviewedSection }
                    pairingSection(server)
                    connectionsSection
                    Section {
                        Button("Remove Relay Registration", role: .destructive) { confirmRemove = true }
                            .disabled(client.busy)
                    }
                } else {
                    registrationSection
                }
                if client.busy {
                    ProgressView().accessibilityLabel("Contacting relay")
                }
                if let problem = client.problem {
                    Section { Label(problem, systemImage: "exclamationmark.circle") }
                }
            }
        }
        .accessibilityHidden(!visible)
        .allowsHitTesting(visible)
        .overlay {
            if !visible { Color(uiColor: .systemBackground).ignoresSafeArea() }
        }
        .navigationTitle("AI Access")
        .task(id: visible) {
            if visible { client.loadRegistration() }
        }
        .onChange(of: visible) { shown in
            if !shown {
                client.stopReviewed(owner: reviewOwner)
                reviewStart = nil
                deletionToConfirm = nil
                connectorToDisconnect = nil
                confirmRemove = false
            }
        }
        .onDisappear { client.stopReviewed(owner: reviewOwner) }
        .onChange(of: client.reviewPrompt?.id) { _ in deletionToConfirm = nil }
        .onChange(of: amountsHidden) { if $0 { deletionToConfirm = nil } }
        .confirmationDialog("Start a reviewed session?", isPresented: Binding(
            get: { visible && reviewStart != nil },
            set: { if !$0 { reviewStart = nil } }
        ), titleVisibility: .visible, presenting: reviewStart) { selection in
            Button(selection.version == .categories ? LocalizedStringKey("Allow Category Proposals")
                   : LocalizedStringKey("Allow Reviewed Proposals")) {
                guard visible else { return }
                client.startReviewed(minutes: selection.minutes, owner: reviewOwner, version: selection.version)
            }
            Button("Cancel", role: .cancel) {}
        } message: { selection in
            if selection.version == .categories {
                Text("A connected AI app can suggest a category. You review each request on this iPhone.")
            } else if selection.version == .includingInvestmentBudgets {
                Text("A connected AI app can suggest budgets with investment transactions, alongside other supported edits. You review each request on this iPhone.")
            } else if selection.version == .includingRules {
                Text("A connected AI app can suggest rule and merchant category changes alongside other supported edits. You review each request on this iPhone.")
            } else if selection.version == .includingPlanning {
                Text("A connected AI app can suggest changes to budgets, goals, transaction details, categories and merchant display names. You review each request on this iPhone.")
            } else if selection.version == .includingTransactions {
                Text("A connected AI app can suggest transaction edits, categories and merchant display names. You review each request on this iPhone.")
            } else {
                Text("A connected AI app can suggest new categories or changes to merchant display names. You review each request on this iPhone.")
            }
        }
        .alert("Remove relay registration?", isPresented: $confirmRemove) {
            Button("Remove Registration", role: .destructive) { client.removeRegistration() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This ends the session and disconnects every AI app paired with this profile.")
        }
        .alert("Disconnect AI app?", isPresented: Binding(
            get: { connectorToDisconnect != nil },
            set: { if !$0 { connectorToDisconnect = nil } }
        ), presenting: connectorToDisconnect) { item in
            Button("Disconnect", role: .destructive) { client.disconnect(item.id) }
            Button("Cancel", role: .cancel) {}
        } message: { item in
            Text(String(item.clientName.prefix(100)))
        }
    }

    private var registrationSection: some View {
        Section {
            TextField("Relay address", text: $endpoint)
                .keyboardType(.URL)
                .textContentType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
            Button("Register with Relay") { client.register(address: endpoint) }
                .disabled(client.busy)
        } header: {
            Text("Relay")
        } footer: {
            Text("In a read-only session, AI apps can read transactions, accounts and plans from this profile. SMS text, notes and receipts stay on this iPhone. The AI app’s provider receives the answers.")
        }
    }

    private var sessionSection: some View {
        Section {
            if let ends = client.sessionEnds {
                if client.online {
                    LabeledContent("Session ends") { Text(ends, style: .time) }
                } else {
                    ProgressView("Connecting")
                }
                Button("End Session", role: .destructive) { client.stop() }
            } else {
                Menu {
                    ForEach([15, 30, 60], id: \.self) { minutes in
                        Button("\(minutes) minutes") { client.start(minutes: minutes) }
                    }
                } label: {
                    Label("Start Read-Only Session", systemImage: "play.circle")
                }
                .disabled(client.busy)
                if AIRelayAccess.reviewedWritesAvailable {
                    Menu {
                        Menu("Investment Budgets and Other Edits") {
                            reviewedDurations(version: .includingInvestmentBudgets)
                        }
                        Menu("Rules, Merchant Categories and Other Edits") {
                            reviewedDurations(version: .includingRules)
                        }
                        Menu("Budgets, Goals and Other Edits") {
                            reviewedDurations(version: .includingPlanning)
                        }
                        Menu("Transactions, Categories and Merchant Names") {
                            reviewedDurations(version: .includingTransactions)
                        }
                        Menu("Categories and Merchant Names") {
                            reviewedDurations(version: .categoriesAndAliases)
                        }
                        Menu("Categories Only (Compatible Mode)") {
                            reviewedDurations(version: .categories)
                        }
                    } label: {
                        Label("Start Reviewed Session", systemImage: "checkmark.shield")
                    }
                    .disabled(client.busy)
                }
            }
        } header: {
            Text("Current Profile")
        } footer: {
            if client.reviewOwner != nil {
                Text("Keep AI Access open to review requests. Leaving this screen ends the reviewed session.")
            } else {
                Text("The session ends when you lock the app, leave it, or switch profiles.")
            }
        }
    }

    private func reviewedDurations(version: AIRelayReviewedVersion) -> some View {
        ForEach([15, 30, 60], id: \.self) { minutes in
            Button("\(minutes) minutes") { reviewStart = ReviewStart(minutes: minutes, version: version) }
        }
    }

    @ViewBuilder private var reviewedSection: some View {
        if let review = client.reviewPrompt {
            switch review.details {
            case let .category(category, alreadyExists):
                Section("Review Category Request") {
                    LabeledContent("Profile", value: profiles.activeProfile.name)
                    LabeledContent("Category", value: category.name)
                    LabeledContent("Category Type") {
                        Text(category.isIncome ? LocalizedStringKey("Income") : LocalizedStringKey("Expense"))
                    }
                    LabeledContent("Current state") {
                        Text(alreadyExists ? LocalizedStringKey("Category already exists") : LocalizedStringKey("No existing category"))
                    }
                    Button("Approve Category") { client.approveReview(review.id, owner: reviewOwner) }
                    Button("Decline Request", role: .cancel) { client.rejectReview(review.id, owner: reviewOwner) }
                }
            case let .merchantAliases(items):
                merchantAliasesReview(review, items: items)
            case let .transactions(items):
                transactionsReview(review, items: items)
            case let .budget(change):
                budgetReview(review, change: change)
            case let .goal(change):
                goalReview(review, change: change)
            case let .rule(change):
                ruleReview(review, change: change)
            case let .merchantCategories(items):
                merchantCategoryReview(review, items: items)
            }
        } else if client.reviewApplying {
            Section { ProgressView("Applying approved changes…") }
        } else {
            Section("Reviewed Changes") {
                if client.reviewReady {
                    if client.reviewVersion == .includingInvestmentBudgets {
                        Text("Ready for reviewed changes, including investment budgets.")
                    } else if client.reviewVersion == .includingRules {
                        Text("Ready for reviewed changes, including rules and merchant categories.")
                    } else if client.reviewVersion == .includingPlanning {
                        Text("Ready for budget, goal, transaction, category and merchant display name proposals.")
                    } else if client.reviewVersion == .includingTransactions {
                        Text("Ready for transaction, category and merchant display name proposals.")
                    } else if client.reviewVersion == .categoriesAndAliases {
                        Text("Ready for category and merchant display name proposals.")
                    } else {
                        Text("Ready for category proposals.")
                    }
                } else {
                    Text("Checking relay support for reviewed changes…")
                }
            }
            .foregroundStyle(.secondary)
        }
    }

    private func merchantAliasesReview(_ review: AIRelayReviewPrompt, items: [AIRelayMerchantAliasReviewItem]) -> some View {
        let namesVisible = review.details.isFullyVisible(hidingAmounts: amountsHidden)
        return Section {
            LabeledContent("Profile", value: profiles.activeProfile.name)
            ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                VStack(alignment: .leading, spacing: 6) {
                    LabeledContent("Original merchant") { MaskedText(item.merchant) }
                    LabeledContent("Before") { MaskedText(item.previousAlias ?? item.merchant) }
                    LabeledContent("After") { MaskedText(item.alias ?? item.merchant) }
                    if item.alias == nil {
                        Text("Remove the custom display name").font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            if !namesVisible {
                Text("Show amounts to review the full names.").foregroundStyle(.secondary)
                Button("Show Amounts") { amountsHidden = false }
            }
            Button("Approve Display Names") { client.approveReview(review.id, owner: reviewOwner) }
                .disabled(!namesVisible)
            Button("Decline Request", role: .cancel) { client.rejectReview(review.id, owner: reviewOwner) }
        } header: {
            Text("Review Merchant Display Names")
        } footer: {
            Text("Display names apply to existing and future transactions with the same merchant name.")
        }
    }

    private func transactionsReview(_ review: AIRelayReviewPrompt, items: [AIRelayTransactionReviewItem]) -> some View {
        Section("Review Transaction Edits") {
            LabeledContent("Profile", value: profiles.activeProfile.name)
            ForEach(items) { item in
                VStack(alignment: .leading, spacing: AppSpacing.sm) {
                    MaskedText(item.merchant).font(AppTypography.headline)
                    HStack {
                        Text(item.date, style: .date)
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                        Spacer()
                        MoneyText(minorUnits: item.amountMinor, currency: item.currency)
                    }
                    if let previous = item.beforeCategory, let category = item.category {
                        changeSummary("Category") { MaskedText(previous) } after: { MaskedText(category) }
                    }
                    if let previous = item.beforeTags, let tags = item.tags {
                        changeSummary("Tags") { tagLabels(previous) } after: { tagLabels(tags) }
                    }
                    if let excluded = item.excludedFromAnalytics {
                        changeSummary("Analytics") { analyticsVisibility(item.beforeExcluded) } after: { analyticsVisibility(excluded) }
                    }
                }
            }
            if amountsHidden {
                Text("Show amounts to identify the transactions before approving.").foregroundStyle(.secondary)
                Button("Show Amounts") { amountsHidden = false }
            }
            Button("Approve Transaction Edits") { client.approveReview(review.id, owner: reviewOwner) }
                .disabled(amountsHidden)
            Button("Decline Request", role: .cancel) { client.rejectReview(review.id, owner: reviewOwner) }
        }
    }

    @ViewBuilder private func budgetReview(_ review: AIRelayReviewPrompt, change: AIRelayBudgetReview) -> some View {
        Section("Review Budget Change") {
            LabeledContent("Profile", value: profiles.activeProfile.name)
            LabeledContent("Action") { Text(planningAction(change.operation)) }
        }
        if let before = change.before { Section("Before") { budgetFields(before) } }
        if let after = change.after { Section("After") { budgetFields(after) } }
        if change.resetsRollover {
            Section { Label("Rollover restarts with the updated budget.", systemImage: "arrow.clockwise") }
        }
        if change.operation.deletes {
            Section("Items to Remove") {
                LabeledContent("Category limits") { Text(change.deletedCategoryCount, format: .number) }
                LabeledContent("Saved history entries") { Text(change.deletedHistoryCount, format: .number) }
                Text("Existing transactions stay in your ledger.").foregroundStyle(.secondary)
            }
        }
        scopedReviewActions(review, deletion: change.operation.deletes ? (change.operation.isBudget ? .budget : .goal) : nil)
    }

    @ViewBuilder private func budgetFields(_ state: AIRelayBudgetReviewState) -> some View {
        LabeledContent("Budget") { MaskedText(state.name) }
        LabeledContent("Currency") { Text(verbatim: state.currency) }
        LabeledContent("Budget type") {
            let label: LocalizedStringKey = switch state.kind {
            case "target": "Target"
            case "expected": "Expected"
            default: "Spending Limit"
            }
            Text(label)
        }
        LabeledContent("Limit") { MoneyText(minorUnits: state.limitMinor, currency: state.currency) }
        LabeledContent("Period") {
            let label: LocalizedStringKey = switch state.period {
            case "weekly": "Weekly"
            case "monthly": "Monthly"
            default: "One-time"
            }
            Text(label)
        }
        if let week = state.weekStartDay, (1...7).contains(week) {
            LabeledContent("Week starts on") { Text(Calendar.current.standaloneWeekdaySymbols[week % 7]) }
        }
        if let day = state.monthStartDay {
            LabeledContent("Month starts on") {
                if day == -1 { Text("Last Working Day") } else { Text(day, format: .number) }
            }
        }
        if let startDate = state.startDate {
            LabeledContent("Start Date") { planningDate(startDate) }
        }
        if let endDate = state.endDate {
            LabeledContent("End Date") { planningDate(endDate) }
        }
        LabeledContent("Rollover") { Text(state.rollover ? LocalizedStringKey("On") : LocalizedStringKey("Off")) }
        if state.categories.isEmpty {
            LabeledContent("Categories") { Text("All spending") }
        } else {
            ForEach(Array(state.categories.enumerated()), id: \.offset) { _, item in
                LabeledContent {
                    if item.limitMinor > 0 { MoneyText(minorUnits: item.limitMinor, currency: state.currency) }
                    else { Text("No separate allowance").foregroundStyle(.secondary) }
                } label: {
                    if item.isInvestment {
                        Label("Investment transactions", systemImage: "chart.line.uptrend.xyaxis")
                    } else {
                        MaskedText(item.name)
                    }
                }
            }
        }
    }

    @ViewBuilder private func goalReview(_ review: AIRelayReviewPrompt, change: AIRelayGoalReview) -> some View {
        Section("Review Goal Change") {
            LabeledContent("Profile", value: profiles.activeProfile.name)
            LabeledContent("Action") { Text(planningAction(change.operation)) }
        }
        if let before = change.before { Section("Before") { goalFields(before) } }
        if let after = change.after { Section("After") { goalFields(after) } }
        if change.operation.deletes, let before = change.before {
            Section("Items to Remove") {
                LabeledContent("Recorded contributions") { Text(before.contributionCount, format: .number) }
                LabeledContent("Linked transactions retained") { Text(before.linkedTransactionCount, format: .number) }
            }
        }
        scopedReviewActions(review, deletion: change.operation.deletes ? (change.operation.isBudget ? .budget : .goal) : nil)
    }

    @ViewBuilder private func goalFields(_ state: AIRelayGoalReviewState) -> some View {
        LabeledContent("Goal") { MaskedText(state.name) }
        LabeledContent("Currency") { Text(verbatim: state.currency) }
        LabeledContent("Savings Target") { MoneyText(minorUnits: state.targetMinor, currency: state.currency) }
        LabeledContent("Already Saved") { MoneyText(minorUnits: state.alreadySavedMinor, currency: state.currency) }
        LabeledContent("Saved So Far") { MoneyText(minorUnits: state.savedMinor, currency: state.currency) }
        LabeledContent("Target Date") {
            if let dueDate = state.dueDate { planningDate(dueDate) } else { Text("None") }
        }
        LabeledContent("Status") { Text(state.isArchived ? LocalizedStringKey("Archived") : LocalizedStringKey("Active")) }
    }

    private func scopedReviewActions(_ review: AIRelayReviewPrompt, deletion: DeletionTarget? = nil) -> some View {
        let fullyVisible = review.details.isFullyVisible(hidingAmounts: amountsHidden)
        return Section {
            if !fullyVisible {
                Text("Show amounts to review this change.").foregroundStyle(.secondary)
                Button("Show Amounts") { amountsHidden = false }
            }
            if let deletion {
                Button(deletion.buttonTitle, role: .destructive) {
                    deletionToConfirm = ReviewedDeletion(id: review.id, target: deletion)
                }
                .disabled(!fullyVisible)
            } else {
                Button("Approve Change") { client.approveReview(review.id, owner: reviewOwner) }
                    .disabled(!fullyVisible)
            }
            Button("Decline Request", role: .cancel) { client.rejectReview(review.id, owner: reviewOwner) }
        }
        .confirmationDialog("Confirm permanent deletion", isPresented: Binding(
            get: { visible && fullyVisible && deletionToConfirm?.id == client.reviewPrompt?.id && deletionToConfirm != nil },
            set: { if !$0 { deletionToConfirm = nil } }
        ), titleVisibility: .visible, presenting: deletionToConfirm) { deletion in
            Button(deletion.target.confirmTitle, role: .destructive) {
                guard visible, fullyVisible, client.reviewPrompt?.id == deletion.id else { return }
                client.approveReview(deletion.id, owner: reviewOwner, confirmedDeletion: true)
            }
            Button("Cancel", role: .cancel) {}
        } message: { deletion in
            switch deletion.target {
            case .budget:
                Text("This permanently removes the budget and the category limits shown in the review. Existing transactions stay in your ledger.")
            case .goal:
                Text("This permanently removes the goal and the recorded contributions shown in the review. Existing transactions stay in your ledger.")
            case let .rule(historyCount):
                Text("This permanently removes the rule. Rule history entries to remove: \(historyCount). Past transactions stay unchanged.")
            }
        }
    }

    @ViewBuilder private func ruleReview(_ review: AIRelayReviewPrompt, change: AIRelayRuleReview) -> some View {
        Section("Review Rule Change") {
            LabeledContent("Profile", value: profiles.activeProfile.name)
            LabeledContent("Action") {
                let title: LocalizedStringKey = switch change.operation {
                case .create: "Create Rule"
                case .update: "Edit Rule"
                case .delete: "Delete Rule"
                }
                Text(title)
            }
        }
        if let before = change.before { Section("Before") { ruleFields(before) } }
        if let after = change.after { Section("After") { ruleFields(after) } }
        if change.operation == .delete {
            Section("Items to Remove") {
                LabeledContent("Rule history entries") { Text(change.deletedHistoryCount, format: .number) }
                Text("Past transactions stay unchanged.").foregroundStyle(.secondary)
            }
        } else {
            Section("Past Transactions") {
                LabeledContent("Apply to past") {
                    let scope: LocalizedStringKey = switch change.applyToPast {
                    case "uncategorized": "Only uncategorized matches"
                    case "all": "All matching transactions"
                    default: "None"
                    }
                    Text(scope)
                }
                LabeledContent("Affected transactions") { Text(change.historicalChanges.count, format: .number) }
                historicalDetails(change.historicalChanges)
            }
        }
        scopedReviewActions(review, deletion: change.operation == .delete ? .rule(historyCount: change.deletedHistoryCount) : nil)
    }

    @ViewBuilder private func ruleFields(_ state: AIRelayRuleReviewState) -> some View {
        LabeledContent("Rule Name") { MaskedText(state.name) }
        LabeledContent("Priority") { Text(state.priority, format: .number) }
        LabeledContent("Status") { Text(state.isEnabled ? LocalizedStringKey("Enabled") : LocalizedStringKey("Disabled")) }
        Text("Conditions").font(AppTypography.caption.weight(.semibold))
        ForEach(Array(state.conditions.enumerated()), id: \.offset) { index, condition in
            VStack(alignment: .leading, spacing: AppSpacing.xs) {
                if index > 0 {
                    Text(condition.logicalOperator == "OR" ? LocalizedStringKey("Or") : LocalizedStringKey("And"))
                        .font(AppTypography.caption)
                        .foregroundStyle(.secondary)
                }
                LabeledContent(ruleFieldLabel(condition.field)) {
                    VStack(alignment: .trailing, spacing: AppSpacing.xs) {
                        Text(ruleOperatorLabel(condition.operatorName)).font(AppTypography.caption)
                        ruleValue(field: condition.field, value: condition.value)
                    }
                }
            }
            .accessibilityElement(children: .combine)
        }
        Text("Actions").font(AppTypography.caption.weight(.semibold))
        ForEach(Array(state.actions.enumerated()), id: \.offset) { _, action in
            LabeledContent(ruleFieldLabel(action.field)) {
                VStack(alignment: .trailing, spacing: AppSpacing.xs) {
                    Text("Set").font(AppTypography.caption)
                    ruleValue(field: action.field, value: action.value)
                }
            }
        }
    }

    private func ruleFieldLabel(_ field: String) -> LocalizedStringKey {
        RuleEditorCondition.Field(rawValue: field)?.title ?? "Field"
    }

    private func ruleOperatorLabel(_ operation: String) -> LocalizedStringKey {
        RuleEditorCondition.Comparison(rawValue: operation)?.title ?? "Comparison"
    }

    @ViewBuilder private func ruleValue(field: String, value: String) -> some View {
        if field == "TYPE" {
            let label: LocalizedStringKey = switch value {
            case "EXPENSE": "Expense"
            case "INCOME": "Income"
            case "CREDIT": "Credit"
            case "TRANSFER": "Transfer"
            case "INVESTMENT": "Investment"
            default: "Unknown"
            }
            Text(label)
        } else {
            MaskedText(value)
        }
    }

    @ViewBuilder private func merchantCategoryReview(
        _ review: AIRelayReviewPrompt, items: [AIRelayMerchantCategoryReviewItem]
    ) -> some View {
        Section("Review Merchant Categories") {
            LabeledContent("Profile", value: profiles.activeProfile.name)
            LabeledContent("Affected transactions") { Text(items.map(\.pastTransactionCount).reduce(0, +), format: .number) }
        }
        ForEach(Array(items.enumerated()), id: \.offset) { _, item in
            Section {
                LabeledContent("Merchant") { MaskedText(item.merchant) }
                changeSummary("Category for new transactions") {
                    if let previous = item.previousCategory { MaskedText(previous) }
                    else { Text("No existing mapping") }
                } after: {
                    MaskedText(item.category)
                }
                LabeledContent("Source category for past transactions") { MaskedText(item.fromCategory) }
                LabeledContent("Affected transactions") { Text(item.pastTransactionCount, format: .number) }
                historicalDetails(item.pastTransactions)
            }
        }
        scopedReviewActions(review)
    }

    @ViewBuilder private func historicalDetails(_ items: [AIRelayClassificationHistoryItem]) -> some View {
        if !items.isEmpty {
            DisclosureGroup("Affected transaction details") {
                ForEach(items) { item in
                    VStack(alignment: .leading, spacing: AppSpacing.xs) {
                        MaskedText(item.merchant).font(AppTypography.headline)
                        LabeledContent {
                            MoneyText(minorUnits: item.amountMinor, currency: item.currency)
                        } label: {
                            Text(item.date, style: .date)
                        }
                        changeSummary("Category") { MaskedText(item.beforeCategory) } after: {
                            MaskedText(item.afterCategory)
                        }
                    }
                }
            }
        }
    }

    private func planningAction(_ operation: AIRelayPlanningOperation) -> LocalizedStringKey {
        switch operation {
        case .createBudget: "Create Budget"
        case .updateBudget: "Edit Budget"
        case .deleteBudget: "Delete Budget"
        case .createGoal: "Create Goal"
        case .updateGoal: "Edit Goal"
        case .deleteGoal: "Delete Goal"
        }
    }

    @ViewBuilder private func planningDate(_ civilDate: String) -> some View {
        if let date = AIRelayPlanningDate.parse(civilDate) {
            Text(date, format: Date.FormatStyle(date: .abbreviated, time: .omitted,
                                                calendar: Calendar(identifier: .gregorian), timeZone: .gmt))
        } else {
            Text(verbatim: civilDate)
        }
    }

    private func changeSummary<Before: View, After: View>(
        _ field: LocalizedStringKey, @ViewBuilder before: () -> Before, @ViewBuilder after: () -> After
    ) -> some View {
        VStack(alignment: .leading, spacing: AppSpacing.xs) {
            Text(field).font(AppTypography.caption.weight(.semibold))
            LabeledContent("Before", content: before)
            LabeledContent("After", content: after)
        }
        .font(AppTypography.caption)
    }

    @ViewBuilder private func tagLabels(_ tags: [String]) -> some View {
        if tags.isEmpty { Text("None") } else { MaskedText(tags.joined(separator: ", ")) }
    }

    private func analyticsVisibility(_ excluded: Bool) -> Text {
        Text(excluded ? LocalizedStringKey("Excluded from analytics") : LocalizedStringKey("Included in analytics"))
    }

    private func pairingSection(_ server: AIRelayServer) -> some View {
        Section {
            Text(server.connector.absoluteString)
                .font(.footnote)
                .textSelection(.enabled)
                .accessibilityLabel("Connector address \(server.connector.absoluteString)")
            Button("Get Pairing Code") { client.issuePairingCode() }
                .disabled(client.busy)
            if let pairing = client.pairing, let expiry = client.pairingExpires {
                TimelineView(.periodic(from: .now, by: 1)) { context in
                    if expiry > context.date {
                        LabeledContent("Pairing code", value: pairing.code)
                            .monospacedDigit()
                            .privacySensitive()
                        LabeledContent("Expires") { Text(expiry, style: .timer) }
                    } else {
                        Text("Pairing code expired")
                    }
                }
            }
        } header: {
            Text("Pair an AI App")
        } footer: {
            Text("Add this address as a custom connector, then enter the one-time code when prompted.")
        }
    }

    private var connectionsSection: some View {
        Section("Connected Apps") {
            Button("Refresh Connected Apps") { client.reloadConnections() }
                .disabled(client.busy)
            ForEach(client.connections) { item in
                HStack {
                    Text(String(item.clientName.prefix(100)))
                        .lineLimit(2)
                    Spacer()
                    Button("Disconnect", role: .destructive) { connectorToDisconnect = item }
                        .buttonStyle(.borderless)
                        .disabled(client.busy)
                }
            }
        }
    }
}
