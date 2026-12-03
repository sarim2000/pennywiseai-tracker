import Shared
import SwiftUI

struct StatementImportFlow: View {
    let document: StatementDocument
    let onImported: (String) -> Void
    private let onCommitted: (() -> Void)?

    init(
        document: StatementDocument, facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared,
        onCommitted: (() -> Void)? = nil, onImported: @escaping (String) -> Void
    ) {
        self.document = document
        self.facade = facade
        self.onImported = onImported
        self.onCommitted = onCommitted
    }

    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject private var appLock = AppLockManager.shared
    @State private var phase = Phase.loading
    @State private var spreadsheet: StatementSpreadsheet?
    @State private var mapping = StatementColumnMapping(rows: [], currency: CurrencyManager.shared.displayCurrency)
    @State private var accounts: [SharedAccountItem] = []
    @State private var preview: SharedStatementPreview?
    @State private var rejected: [Int] = []
    @State private var selected: Set<Int> = []
    @State private var password = ""
    @State private var passwordWasRejected = false
    @State private var saving = false
    @State private var importSummary = ""
    @State private var balanceChecks: [SharedStatementBalanceCheck] = []
    @State private var pendingBalance: SharedStatementBalanceCheck?
    @State private var error: String?

    private let facade: PennyWiseSharedFacade

    private enum Phase { case loading, password, mapping, preview, finished, failed }

    var body: some View {
        NavigationStack {
            ZStack {
                switch phase {
                case .loading:
                    ProgressView("Reading statement…")
                case .password:
                    passwordForm
                case .mapping:
                    mappingForm
                case .preview:
                    if let preview { previewList(preview) }
                case .finished:
                    balanceReview
                case .failed:
                    Text(error ?? String(localized: "Could not read this statement."))
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .padding(AppSpacing.lg)
                }
                if appLock.isLocked {
                    LockScreenView()
                } else if appLock.appLockEnabled && scenePhase != .active {
                    Rectangle().fill(.ultraThickMaterial).ignoresSafeArea()
                }
            }
            .navigationTitle(phase == .preview ? "Preview" : "Import Statement")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(phase == .finished ? "Done" : "Cancel", role: .cancel) {
                        dismiss()
                        if phase == .finished { onImported(importSummary) }
                    }
                        .disabled(saving || appLock.isLocked)
                }
                if phase == .preview, spreadsheet != nil {
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Map Columns") { phase = .mapping }
                            .disabled(saving || appLock.isLocked)
                    }
                }
            }
            .alert("Couldn’t Continue", isPresented: Binding(
                get: { error != nil && phase != .failed && !appLock.isLocked },
                set: { if !$0 { error = nil } }
            )) {
                Button("OK") { error = nil }
            } message: {
                Text(error ?? "")
            }
            .confirmationDialog("Use the Statement Balance?", isPresented: Binding(
                get: { pendingBalance != nil && !appLock.isLocked },
                set: { if !$0 { pendingBalance = nil } }
            ), titleVisibility: .visible, presenting: pendingBalance) { check in
                Button("Update Balance") { Task { await applyBalance(check) } }
            } message: { check in
                MaskedText(String(localized: "Use the reported balance for \(balanceAccountTitle(check))."))
            }
        }
        .interactiveDismissDisabled(saving)
        .task { await readFile() }
    }

    private var passwordForm: some View {
        Form {
            Section("Protected PDF") {
                SecureField("PDF password", text: $password)
                    .textContentType(.password)
                    .submitLabel(.go)
                    .onSubmit { unlock() }
                if passwordWasRejected {
                    Text("This password did not unlock the PDF.")
                        .foregroundStyle(.red)
                }
                Button("Unlock PDF", action: unlock).disabled(password.isEmpty)
            }
        }
    }

    private func unlock() {
        guard !password.isEmpty, !appLock.isLocked else { return }
        let entered = password
        password = ""
        phase = .loading
        Task { await readFile(password: entered) }
    }

    private var mappingForm: some View {
        Form {
            if let spreadsheet {
                Section("Spreadsheet") {
                    Picker("Header row", selection: Binding(
                        get: { mapping.headerIndex },
                        set: { index in
                            mapping.headerIndex = index
                            mapping.guessColumns(from: spreadsheet.rows[index])
                        }
                    )) {
                        ForEach(0..<min(spreadsheet.rows.count, 30), id: \.self) { index in
                            Text("Row \(index + 1)").tag(index)
                        }
                    }
                    spreadsheetSample(spreadsheet)
                }
                Section("Columns") {
                    columnPicker(.date, in: spreadsheet)
                    if !spreadsheet.isExcel || mapping.columns[.date] != nil {
                        Picker("Date order", selection: $mapping.dateStyle) {
                            ForEach(StatementColumnMapping.DateStyle.allCases, id: \.self) { style in
                                Text(style.title).tag(style)
                            }
                        }
                    }
                    columnPicker(.description, in: spreadsheet)
                    columnPicker(.debit, in: spreadsheet)
                    columnPicker(.credit, in: spreadsheet)
                    if !mapping.usesSplitAmounts {
                        columnPicker(.amount, in: spreadsheet)
                        columnPicker(.direction, in: spreadsheet)
                        if mapping.columns[.direction] == nil {
                            Picker("Positive amounts", selection: $mapping.positiveIsIncome) {
                                Text("Income").tag(true)
                                Text("Expenses").tag(false)
                            }
                        }
                    }
                    columnPicker(.balance, in: spreadsheet)
                    columnPicker(.reference, in: spreadsheet)
                    Picker("Decimal mark", selection: $mapping.decimalComma) {
                        Text("Period").tag(false)
                        Text("Comma").tag(true)
                    }
                    .disabled(spreadsheet.isExcel)
                }
                Section("Account") {
                    Picker("Import into", selection: $mapping.accountKey) {
                        Text("No account").tag(String?.none)
                        ForEach(accounts, id: \.accountKey) { account in
                            MaskedText(accountTitle(account)).tag(Optional(account.accountKey))
                        }
                    }
                    if selectedAccount == nil {
                        Picker("Currency", selection: $mapping.currency) {
                            ForEach(availableCurrencies, id: \.self) { code in Text(code).tag(code) }
                        }
                    }
                }
                Button("Preview Transactions") {
                    let draft = mapping
                    let account = selectedAccount
                    phase = .loading
                    Task { await previewTable(spreadsheet, mapping: draft, account: account) }
                }
                .disabled(!mapping.isValid)
            }
        }
    }

    private var selectedAccount: SharedAccountItem? {
        accounts.first { $0.accountKey == mapping.accountKey }
    }

    private var availableCurrencies: [String] {
        Set(CurrencyPickerScreen.currencies.map(\.code) + [mapping.currency, "JOD", "IRR", "TZS", "MZN", "BYN"]).sorted()
    }

    private var balanceReview: some View {
        List {
            Section { Text(importSummary) }
            ForEach(balanceChecks, id: \.self) { check in
                Section {
                    LabeledContent("Recorded balance") {
                        MoneyText(minorUnits: check.recordedBalanceMinor, currency: check.currency)
                    }
                    LabeledContent("Statement balance") {
                        MoneyText(minorUnits: check.statementBalanceMinor, currency: check.currency)
                    }
                    Text("Reported on \(Date(epochMillis: check.statementTimestamp).formatted(date: .abbreviated, time: .omitted))")
                        .foregroundStyle(.secondary)
                        .font(.footnote)
                    if check.canApply && check.recordedBalanceMinor != check.statementBalanceMinor {
                        Button("Use Statement Balance") { pendingBalance = check }.disabled(saving)
                    } else if check.recordedBalanceMinor != check.statementBalanceMinor {
                        Text("A newer record or a card balance prevents updating this account from the statement.")
                            .foregroundStyle(.secondary)
                            .font(.footnote)
                    }
                } header: {
                    MaskedText(balanceAccountTitle(check))
                }
            }
        }
    }

    private func balanceAccountTitle(_ check: SharedStatementBalanceCheck) -> String {
        check.accountLast4.isEmpty ? check.bankName : "\(check.bankName) ••\(check.accountLast4)"
    }

    private func accountTitle(_ account: SharedAccountItem) -> String {
        account.accountLast4.isEmpty ? account.bankName : "\(account.bankName) ••\(account.accountLast4)"
    }

    private func columnPicker(_ role: StatementColumnMapping.Role, in spreadsheet: StatementSpreadsheet) -> some View {
        let header = spreadsheet.rows[mapping.headerIndex]
        let rows = spreadsheet.rows.dropFirst(mapping.headerIndex).prefix(12)
        let count = rows.map(\.count).max() ?? header.count
        return Picker(role.title, selection: Binding(
            get: { mapping.columns[role] ?? -1 },
            set: { mapping.columns[role] = $0 == -1 ? nil : $0 }
        )) {
            Text("None").tag(-1)
            ForEach(0..<count, id: \.self) { index in
                if header.indices.contains(index), !header[index].isEmpty {
                    MaskedText(header[index]).tag(index)
                } else {
                    Text("Column \(index + 1)").tag(index)
                }
            }
        }
    }

    private func spreadsheetSample(_ spreadsheet: StatementSpreadsheet) -> some View {
        let rows = Array(spreadsheet.rows.dropFirst(mapping.headerIndex + 1).prefix(3))
        let header = spreadsheet.rows[mapping.headerIndex]
        let columns = max(header.count, rows.map(\.count).max() ?? 0)
        return ScrollView(.horizontal) {
            LazyHStack(alignment: .top, spacing: AppSpacing.lg) {
                ForEach(0..<columns, id: \.self) { index in
                    VStack(alignment: .leading, spacing: AppSpacing.xs) {
                        if header.indices.contains(index), !header[index].isEmpty {
                            MaskedText(header[index]).font(.caption.bold())
                        } else {
                            Text("Column \(index + 1)").font(.caption.bold())
                        }
                        ForEach(rows.indices, id: \.self) { rowIndex in
                            MaskedText(rows[rowIndex].indices.contains(index) ? rows[rowIndex][index] : "–")
                                .lineLimit(1)
                                .font(.caption)
                        }
                    }
                }
            }
        }
        .accessibilityLabel("Sample spreadsheet rows")
    }

    private func previewList(_ preview: SharedStatementPreview) -> some View {
        let duplicates = preview.rows.filter(\.isDuplicate).count
        let possible = preview.rows.filter(\.isPossibleDuplicate).count
        let blocked = preview.rows.filter(\.isBlocked).count
        return List {
            Section {
                LabeledContent("Selected", value: selected.count.formatted())
                if blocked > 0 { LabeledContent("Blocked by rules", value: blocked.formatted()) }
                if duplicates > 0 { LabeledContent("Already imported", value: duplicates.formatted()) }
                if possible > 0 {
                    LabeledContent("Possible duplicates", value: possible.formatted())
                    Text("Possible duplicates are unchecked. Select any that are separate transactions.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                if preview.invalidRows > 0 {
                    LabeledContent("Couldn’t read", value: preview.invalidRows.formatted())
                    if !rejected.isEmpty {
                        let examples = rejected.prefix(8).map(String.init).joined(separator: ", ")
                        Text("Check the values in rows \(examples).")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                }
                if let issue = preview.issue { Text(statementIssue(issue)).foregroundStyle(.secondary) }
                if preview.rows.isEmpty && preview.issue == nil {
                    Text("There are no transactions to import. Check the date, type and amount columns.")
                        .foregroundStyle(.secondary)
                }
            }
            if !preview.rows.isEmpty {
                Section {
                    ForEach(preview.rows, id: \.index) { row in
                        previewRow(row)
                    }
                } header: {
                    HStack {
                        Text("Transactions")
                        Spacer()
                        if !selected.isEmpty {
                            Button("Deselect All") { selected.removeAll() }
                                .font(.caption)
                                .disabled(saving)
                        } else {
                            Button("Select New") { selectNew(preview) }
                                .font(.caption)
                                .disabled(saving || preview.rows.allSatisfy { $0.isDuplicate || $0.isPossibleDuplicate || $0.isBlocked })
                        }
                    }
                }
            }
        }
        .safeAreaInset(edge: .bottom) {
            if !preview.rows.isEmpty {
                Button {
                    Task { await save(preview) }
                } label: {
                    HStack {
                        if saving { ProgressView().tint(.white) }
                        Text("Import Selected")
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, AppSpacing.xs)
                }
                .buttonStyle(.borderedProminent)
                .padding(AppSpacing.md)
                .background(.regularMaterial)
                .disabled(selected.isEmpty || saving || appLock.isLocked)
            }
        }
    }

    private func previewRow(_ row: SharedStatementPreviewRow) -> some View {
        let index = Int(row.index)
        let isSelected = selected.contains(index)
        let unavailable = row.isDuplicate || row.isBlocked
        return Button {
            if isSelected { selected.remove(index) } else { selected.insert(index) }
        } label: {
            HStack(alignment: .top, spacing: AppSpacing.sm) {
                Image(systemName: row.isBlocked ? "nosign" : row.isDuplicate ? "checkmark.circle" : isSelected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(unavailable ? Color.secondary : Color.accentColor)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: AppSpacing.xs) {
                    MaskedText(row.merchantName)
                        .font(.body)
                    Text(Date(epochMillis: row.occurredAtEpochMillis), style: .date)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    MaskedText(row.category)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    if !row.isDuplicate && !row.addedTags.isEmpty {
                        Label {
                            MaskedText(row.addedTags.joined(separator: " · "))
                        } icon: {
                            Image(systemName: "tag")
                        }
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    }
                    if row.isBlocked {
                        Text("Skipped by a smart rule")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    } else if row.isDuplicate || row.isPossibleDuplicate {
                        Text(row.isDuplicate ? "Already imported" : "Possible duplicate")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer()
                VStack(alignment: .trailing, spacing: AppSpacing.xs) {
                    MoneyText(minorUnits: row.amountMinor, currency: row.currency)
                    Text(statementTransactionType(row.transactionType))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    if let balance = row.balanceAfterMinor {
                        MoneyText(minorUnits: balance.int64Value, currency: row.currency, prefix: String(localized: "Balance "))
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .disabled(unavailable || saving)
    }

    private func statementTransactionType(_ type: String) -> String {
        switch type {
        case "EXPENSE": return String(localized: "Expense")
        case "INCOME": return String(localized: "Income")
        case "TRANSFER": return String(localized: "Transfer")
        case "CREDIT": return String(localized: "Credit")
        case "INVESTMENT": return String(localized: "Investment")
        default: return type.capitalized
        }
    }

    private func statementIssue(_ message: String) -> String {
        switch message {
        case "Unsupported PDF statement layout.":
            return String(localized: "Unsupported PDF statement layout.")
        case "No readable transactions found in the statement.":
            return String(localized: "No readable transactions found in the statement.")
        case "Select a transaction to import.":
            return String(localized: "Select a transaction to import.")
        default: return message
        }
    }

    private func selectNew(_ preview: SharedStatementPreview) {
        selected = Set(preview.rows.filter { !$0.isDuplicate && !$0.isPossibleDuplicate && !$0.isBlocked }.map { Int($0.index) })
    }

    private func show(_ pending: SharedStatementPreview) {
        preview = pending
        selectNew(pending)
        phase = .preview
    }

    @MainActor
    private func readFile(password enteredPassword: String? = nil) async {
        let url = document.url
        do {
            let input = try await Task.detached(priority: .userInitiated) {
                try StatementImportService.read(url, password: enteredPassword)
            }.value
            try Task.checkCancellation()
            switch input {
            case .passwordRequired:
                passwordWasRejected = enteredPassword != nil
                phase = .password
            case .text(let text):
                let pending = try await facade.previewStatementText(statementText: text)
                try Task.checkCancellation()
                show(pending)
            case .spreadsheet(let table):
                spreadsheet = table
                mapping = StatementColumnMapping(rows: table.rows, currency: CurrencyManager.shared.displayCurrency)
                let ledger = facade
                accounts = await Task.detached { ledger.getAllAccounts() }.value
                try Task.checkCancellation()
                if table.isPennyWiseExport {
                    await previewTable(table)
                } else {
                    phase = .mapping
                }
            }
        } catch is CancellationError {
            return
        } catch {
            self.error = (error as? StatementImportError)?.errorDescription ?? String(localized: "Could not read this statement.")
            phase = .failed
        }
    }

    @MainActor
    private func previewTable(
        _ table: StatementSpreadsheet, mapping draft: StatementColumnMapping? = nil, account: SharedAccountItem? = nil
    ) async {
        let currency = CurrencyManager.shared.displayCurrency
        let parsed = await Task.detached(priority: .userInitiated) {
            if let draft { return StatementSpreadsheetRows.mapped(table, mapping: draft, account: account) }
            return StatementSpreadsheetRows.exported(table, defaultCurrency: currency)
        }.value
        do {
            try Task.checkCancellation()
            let pending = try await facade.previewStatementRows(rows: parsed.rows, invalidRows: Int32(parsed.invalidRows.count))
            try Task.checkCancellation()
            rejected = parsed.invalidRows
            show(pending)
        } catch is CancellationError {
            return
        } catch {
            phase = .mapping
            self.error = String(localized: "Could not prepare the transaction preview. Try again.")
        }
    }

    @MainActor
    private func save(_ pending: SharedStatementPreview) async {
        guard !saving, !selected.isEmpty, !appLock.isLocked else { return }
        saving = true
        defer { saving = false }
        do {
            let result = try await facade.commitStatement(
                preview: pending,
                selectedIndices: selected.sorted().map { KotlinInt(value: Int32($0)) }
            )
            if let success = result as? SharedStatementImportResult.Success {
                onCommitted?()
                let count = Int(success.imported)
                let skipped = Int(success.skippedDuplicates)
                let imported = count == 1
                    ? String(localized: "One transaction imported.")
                    : String(localized: "\(count) transactions imported.")
                let summary = skipped == 0
                    ? imported
                    : imported + " " + String(localized: "\(skipped) already saved.")
                if count > 0 { NotificationCenter.default.post(name: .statementImportDidCommit, object: nil) }
                balanceChecks = (try? await facade.statementBalanceChecks(preview: pending)) ?? []
                if balanceChecks.isEmpty {
                    dismiss()
                    onImported(summary)
                } else {
                    importSummary = summary
                    phase = .finished
                }
            } else if let changed = result as? SharedStatementImportResult.RulesChanged {
                preview = changed.preview
                let eligible = changed.preview.rows.filter { !$0.isDuplicate && !$0.isBlocked }.map { Int($0.index) }
                selected.formIntersection(eligible)
                error = String(localized: "Some selected rows are now blocked by a smart rule. Review your selection and import again.")
            } else if let failure = result as? SharedStatementImportResult.Error {
                error = statementIssue(failure.message)
            } else {
                error = String(localized: "Could not save the selected transactions.")
            }
        } catch {
            self.error = String(localized: "Could not save the selected transactions. Try again.")
        }
    }

    @MainActor
    private func applyBalance(_ check: SharedStatementBalanceCheck) async {
        guard !saving, !appLock.isLocked, let preview else { return }
        saving = true
        defer { saving = false }
        do {
            if try await facade.applyStatementBalance(check: check).boolValue {
                NotificationCenter.default.post(name: .statementImportDidCommit, object: nil)
            } else {
                error = String(localized: "This balance can’t be applied now. Review the updated balances.")
            }
            balanceChecks = try await facade.statementBalanceChecks(preview: preview)
        } catch {
            self.error = String(localized: "Could not update the account balance.")
        }
    }
}

extension Notification.Name {
    static let statementImportDidCommit = Notification.Name("pennywise.statementImportDidCommit")
}
