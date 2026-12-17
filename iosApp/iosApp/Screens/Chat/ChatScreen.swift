import Shared
import SwiftUI
#if canImport(FoundationModels)

@available(iOS 26.0, *)
struct ChatScreen: View {
    @StateObject private var viewModel = ChatViewModel()
    @StateObject private var dictation = ChatDictation()
    @State private var input = ""
    @State private var inputBeforeDictation = ""
    @State private var sourceTransactions: AnalyticsDrillDown?
    @State private var sourcesUnavailable = false
    @State private var confirmingClear = false
    @FocusState private var inputFocused: Bool
    @Environment(\.isAmoledActive) private var isAmoled
    @Environment(\.scenePhase) private var scenePhase

    private static let examples = [
        "Coffee 120 at Starbucks",
        "How much did I spend on food this month?",
        "Compare my spending this month and last month",
        "Which bills are due next?",
    ]

    var body: some View {
        VStack(spacing: 0) {
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: AppSpacing.sm) {
                        if viewModel.lines.isEmpty && !viewModel.isResponding {
                            emptyState
                        }
                        ForEach(viewModel.lines) { line in
                            bubble(line.text, isUser: line.isUser)
                            if !line.sourceIds.isEmpty {
                                Button {
                                    let rows = viewModel.sources(for: line)
                                    if rows.isEmpty {
                                        sourcesUnavailable = true
                                    } else {
                                        sourceTransactions = AnalyticsDrillDown(
                                            title: String(localized: "Source transactions"),
                                            transactions: rows
                                        )
                                    }
                                } label: {
                                    Label("View source transactions", systemImage: "list.bullet.rectangle")
                                        .font(AppTypography.caption)
                                }
                                .padding(.horizontal, AppSpacing.md)
                            }
                        }
                        if let streaming = viewModel.streaming {
                            if streaming.isEmpty {
                                ProgressView().padding(AppSpacing.md)
                            } else {
                                bubble(streaming, isUser: false)
                            }
                        }
                        if let action = viewModel.pending {
                            ConfirmCard(action: action, isBusy: viewModel.isConfirming,
                                        onConfirm: viewModel.confirm, onCancel: viewModel.cancel)
                        }
                        if let error = viewModel.error {
                            Text(error)
                                .font(AppTypography.caption)
                                .foregroundStyle(AppColors.expense)
                                .padding(.horizontal, AppSpacing.md)
                        }
                        Color.clear.frame(height: 1).id("bottom")
                    }
                    .padding(.vertical, AppSpacing.md)
                }
                .scrollDismissesKeyboard(.interactively)
                .onChange(of: viewModel.lines) { _, _ in withAnimation { proxy.scrollTo("bottom") } }
                .onChange(of: viewModel.streaming) { _, _ in proxy.scrollTo("bottom") }
                .onChange(of: viewModel.pending == nil) { _, _ in withAnimation { proxy.scrollTo("bottom") } }
            }
            inputBar
        }
        .background(AppColors.background(isAmoled: isAmoled))
        .navigationTitle("PennyWise AI")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(item: $sourceTransactions) { drill in
            AnalyticsDrillDownSheet(drill: drill)
        }
        .alert("These transactions are no longer available", isPresented: $sourcesUnavailable) {
            Button("OK", role: .cancel) {}
        }
        .confirmationDialog("Start a new chat?", isPresented: $confirmingClear, titleVisibility: .visible) {
            Button("Clear this conversation", role: .destructive) { viewModel.clear() }
            Button("Cancel", role: .cancel) {}
        }
        .alert("Dictation", isPresented: Binding(
            get: { dictation.error != nil },
            set: { if !$0 { dictation.error = nil } }
        )) {
            Button("OK", role: .cancel) { dictation.error = nil }
        } message: {
            if let error = dictation.error { Text(error) }
        }
        .onChange(of: dictation.transcript) { _, text in
            if !text.isEmpty {
                let base = inputBeforeDictation.trimmingCharacters(in: .whitespaces)
                input = base.isEmpty ? text : "\(base) \(text)"
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background { dictation.stop() }
        }
        .onDisappear { dictation.stop() }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Toggle("Keep chat history on this iPhone", isOn: Binding(
                        get: { viewModel.remembersChat }, set: viewModel.setRemembersChat
                    ))
                    Button("New chat", systemImage: "square.and.pencil") {
                        if viewModel.remembersChat && !viewModel.lines.isEmpty {
                            confirmingClear = true
                        } else {
                            viewModel.clear()
                        }
                    }
                    .disabled(viewModel.isBusy || (viewModel.lines.isEmpty && viewModel.error == nil))
                } label: {
                    Label("Chat options", systemImage: "ellipsis.circle")
                }
            }
        }
    }

    private var emptyState: some View {
        VStack(spacing: AppSpacing.md) {
            Image(systemName: "sparkles")
                .font(.system(size: 40))
                .foregroundStyle(.tint)
            Text("Log a spend or ask about your money")
                .font(AppTypography.headline)
                .multilineTextAlignment(.center)
            VStack(spacing: AppSpacing.sm) {
                ForEach(Self.examples, id: \.self) { example in
                    Button {
                        send(example)
                    } label: {
                        Text(example)
                            .font(AppTypography.body)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, AppSpacing.sm + 2)
                            .padding(.horizontal, AppSpacing.md)
                            .background(AppColors.surface(isAmoled: isAmoled),
                                        in: RoundedRectangle(cornerRadius: AppCornerRadius.medium))
                    }
                    .buttonStyle(.plain)
                }
            }
            Label("Runs on your iPhone, nothing leaves it", systemImage: "lock.fill")
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
            Text("Nothing is saved, changed or deleted until you tap the card.")
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(.horizontal, AppSpacing.lg)
        .padding(.top, AppSpacing.xl)
        .frame(maxWidth: .infinity)
    }

    /// Figures in the transcript are masked while amounts are hidden (the model's
    /// own context keeps the real text).
    private func bubble(_ text: String, isUser: Bool) -> some View {
        HStack {
            if isUser { Spacer(minLength: AppSpacing.xl) }
            MaskedText(text)
                .font(AppTypography.body)
                .textSelection(.enabled)
                .padding(.vertical, AppSpacing.sm + 2)
                .padding(.horizontal, AppSpacing.md - 2)
                .foregroundStyle(isUser ? Color.white : Color.primary)
                .background(
                    isUser ? AnyShapeStyle(.tint) : AnyShapeStyle(AppColors.surface(isAmoled: isAmoled)),
                    in: RoundedRectangle(cornerRadius: AppCornerRadius.large)
                )
            if !isUser { Spacer(minLength: AppSpacing.xl) }
        }
        .padding(.horizontal, AppSpacing.md)
    }

    private var inputBar: some View {
        HStack(spacing: AppSpacing.sm) {
            TextField("Message", text: $input, axis: .vertical)
                .lineLimit(1...4)
                .focused($inputFocused)
                .padding(.vertical, AppSpacing.sm)
                .padding(.horizontal, AppSpacing.md - 4)
                .background(AppColors.surface(isAmoled: isAmoled),
                            in: RoundedRectangle(cornerRadius: AppCornerRadius.xl))
                .onSubmit { send(input) }
                .disabled(dictation.isRecording || dictation.isStarting)
            Button {
                if dictation.isRecording || dictation.isStarting {
                    dictation.stop()
                } else {
                    inputFocused = false
                    inputBeforeDictation = input
                    Task { await dictation.start() }
                }
            } label: {
                Image(systemName: dictation.isRecording || dictation.isStarting ? "stop.circle.fill" : "mic.circle")
                    .font(.system(size: 28))
            }
            .disabled(viewModel.isBusy)
            .accessibilityLabel(dictation.isRecording || dictation.isStarting ? "Stop Dictation" : "Dictate")
            Button {
                send(input)
            } label: {
                Image(systemName: "arrow.up.circle.fill")
                    .font(.system(size: 32))
            }
            .disabled(input.trimmingCharacters(in: .whitespaces).isEmpty || viewModel.isBusy || dictation.isStarting || dictation.isRecording)
            .accessibilityLabel("Send")
        }
        .padding(.horizontal, AppSpacing.md)
        .padding(.vertical, AppSpacing.sm)
        .background(.bar)
    }

    private func send(_ text: String) {
        guard !viewModel.isBusy, !dictation.isStarting, !dictation.isRecording else { return }
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-PennyAIDemo") {
            demoSend(text)
            input = ""
            return
        }
        #endif
        viewModel.send(text)
        input = ""
    }

    #if DEBUG
    /// Simulator without Apple Intelligence: stands in for the model's tool call
    /// so the real shared proposal, card and confirm paths can be checked.
    private func demoSend(_ text: String) {
        let lower = text.lowercased()
        if lower.hasPrefix("delete") {
            viewModel.debugProposeDelete(text, words: lower)
        } else if lower.hasPrefix("summary") {
            viewModel.debugMonthSummary(text)
        } else if lower.hasPrefix("how much") {
            viewModel.debugAnswer(text, category: lower.contains("food") ? "Food & Dining" : "Others")
        } else if let amount = text.split(separator: " ").compactMap({ Double($0) }).first {
            let merchant = text.components(separatedBy: " at ").last ?? text
            viewModel.debugPropose(text, amount: amount, merchant: merchant)
        }
    }
    #endif
}

/// The card for a proposed add, update or delete. Only its confirm button writes.
@available(iOS 26.0, *)
private struct ConfirmCard: View {
    let action: PendingChatAction
    let isBusy: Bool
    let onConfirm: () -> Void
    let onCancel: () -> Void
    @Environment(\.isAmoledActive) private var isAmoled
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false

    private struct Model {
        let title: String
        let verb: String
        let amount: String
        let isIncome: Bool
        let rows: [(label: String, value: String, masksAmounts: Bool)]
        let destructive: Bool
    }

    private var model: Model {
        switch action {
        case let add as PendingChatAction.Add:
            let d = add.draft
            let income = d.type.name == "INCOME"
            return Model(
                title: income ? String(localized: "Add this income?") : String(localized: "Add this expense?"), verb: String(localized: "Add"),
                amount: AmountPrivacy.display(minorUnits: d.amountMinor, currency: d.currency, hidden: amountsHidden),
                isIncome: income,
                rows: [(String(localized: "Merchant"), d.merchant, true), (String(localized: "Category"), d.category, false),
                       (String(localized: "Date"), String(localized: "Today"), false),
                       (String(localized: "Account"), d.accountLabel, false)],
                destructive: false
            )
        case let delete as PendingChatAction.Delete:
            // Deleting one side of a transfer deletes both.
            let isTransfer = delete.transaction.transferPairId != nil
            return Model(title: isTransfer ? String(localized: "Delete both sides of this transfer?") : String(localized: "Delete this transaction?"),
                         verb: String(localized: "Delete"),
                         amount: amount(of: delete.transaction), isIncome: delete.transaction.transactionType.name == "INCOME",
                         rows: rows(of: delete.transaction), destructive: true)
        case let update as PendingChatAction.Update:
            var rows = rows(of: update.transaction)
            if let m = update.newMerchant { rows.insert((String(localized: "New merchant"), m, true), at: 0) }
            if let c = update.newCategory { rows.insert((String(localized: "New category"), c, false), at: 0) }
            return Model(title: String(localized: "Update this transaction?"), verb: String(localized: "Update"),
                         amount: amount(of: update.transaction), isIncome: update.transaction.transactionType.name == "INCOME",
                         rows: rows, destructive: false)
        default:
            return Model(title: "", verb: String(localized: "OK"), amount: "", isIncome: false, rows: [], destructive: false)
        }
    }

    /// An existing row in its own currency.
    private func amount(of t: SharedTransaction) -> String {
        AmountPrivacy.display(minorUnits: t.amountMinor, currency: t.currency, hidden: amountsHidden)
    }

    private func rows(of t: SharedTransaction) -> [(label: String, value: String, masksAmounts: Bool)] {
        let date = Date(timeIntervalSince1970: TimeInterval(t.occurredAtEpochMillis) / 1000)
        let account = t.bankName.map { name in t.accountLast4.map { "\(name) ••\($0)" } ?? name } ?? String(localized: "Cash / manual")
        return [(String(localized: "Merchant"), t.merchantName, true), (String(localized: "Category"), t.category, false),
                (String(localized: "Date"), date.formatted(date: .abbreviated, time: .omitted), false),
                (String(localized: "Account"), account, false)]
    }

    var body: some View {
        let m = model
        VStack(alignment: .leading, spacing: AppSpacing.sm) {
            Text(m.title)
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
            Text(m.amount)
                .accessibilityLabel(AmountPrivacy.spoken(m.amount))
                .font(AppTypography.amountLarge)
                .foregroundStyle(m.isIncome ? AppColors.income : AppColors.expense)
            ForEach(m.rows, id: \.label) { row in
                HStack(alignment: .firstTextBaseline) {
                    Text(row.label).foregroundStyle(.secondary)
                    Spacer()
                    Group {
                        if row.masksAmounts { MaskedText(row.value) } else { Text(row.value) }
                    }
                    .multilineTextAlignment(.trailing)
                }
                .font(AppTypography.body)
            }
            HStack(spacing: AppSpacing.sm) {
                Button(action: onCancel) {
                    Text("Cancel").frame(maxWidth: .infinity)
                }
                .buttonStyle(.bordered)
                Button(role: m.destructive ? .destructive : nil, action: onConfirm) {
                    Group {
                        if isBusy { ProgressView() } else { Text(m.verb).bold() }
                    }
                    .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(m.destructive ? AppColors.expense : nil)
            }
            .controlSize(.large)
            .disabled(isBusy)
            .padding(.top, AppSpacing.xs)
        }
        .padding(AppSpacing.md)
        .background(AppColors.surface(isAmoled: isAmoled),
                    in: RoundedRectangle(cornerRadius: AppCornerRadius.large))
        .padding(.horizontal, AppSpacing.md)
    }
}
#endif
