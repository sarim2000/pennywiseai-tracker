import SwiftUI
import Shared
import UserNotifications

/// Settings › Auto-add bank SMS: how to point a Shortcuts automation at
/// AddBankSmsIntent, diagnostics, and user-initiated message import.
struct BankSmsSetupScreen: View {
    @Environment(\.isAmoledActive) private var isAmoled
    @State private var testResult: String?
    @State private var notificationStatus: UNAuthorizationStatus = .authorized
    @State private var copied: String?
    @State private var lastAttempt: BankSmsAutomationStatus.Record?
    @State private var lastSuccess: BankSmsAutomationStatus.Record?
    private let facade = PennyWiseSharedFacade.companion.shared

    // Most-used Indian banks first. `phrase` appears in the bank's transaction texts (checked
    // against parser-core's sample SMS); `id` is what the parser matches as the sender (canHandle).
    private static let banks: [(bank: String, phrase: String, id: String)] = [
        ("Kotak Mahindra Bank", "Kotak", "KOTAK"),
        ("HDFC Bank", "HDFC Bank", "HDFCBK"),
        ("ICICI Bank", "ICICI Bank", "ICICIB"),
        ("State Bank of India", "SBI", "SBI"),
        ("Axis Bank", "Axis Bank", "AXISBK")
    ]

    // The Message trigger's Sender only takes contacts, so the trigger matches on text instead.
    private static let steps: [LocalizedStringKey] = [
        "Open the Shortcuts app, tap Automation, then tap +.",
        "Choose Message.",
        "Choose Message Contains and type your bank's name as it appears in its texts (below).",
        "Choose Run Immediately, then tap Next.",
        "Add the action \u{201C}Add bank SMS to PennyWise\u{201D}. Set Message to Shortcut Input, then tap the arrow and set Sender to your bank's sender ID (below)."
    ]

    var body: some View {
        List {
            Section {
                Text("iPhone apps can't read your texts, but a Shortcuts automation can pass each bank SMS to PennyWise. It's read and saved on this phone only.")
                    .font(AppTypography.body)
                    .foregroundStyle(.secondary)
            }

            Section {
                if let lastSuccess {
                    LabeledContent("Last successful bank capture") {
                        Text(lastSuccess.date, format: .dateTime.month().day().hour().minute())
                    }
                    LabeledContent("Successful result") { Text(lastSuccess.status.title) }
                } else if lastAttempt != nil {
                    Text("No successful bank capture yet")
                        .foregroundStyle(.secondary)
                }
                if let lastAttempt {
                    LabeledContent("Last shortcut run") {
                        Text(lastAttempt.date, format: .dateTime.month().day().hour().minute())
                    }
                    LabeledContent("Result") { Text(lastAttempt.status.title) }
                } else if lastSuccess == nil {
                    Text("Waiting for your first shortcut run")
                        .foregroundStyle(.secondary)
                }
                NavigationLink("Paste a bank message") { PasteBankSmsScreen(facade: facade) }
            } header: {
                Text("Tracking status")
            } footer: {
                Text("This status is for this profile. Set the shortcut destination in Local Profiles.")
            }

            Section {
                ForEach(Array(Self.steps.enumerated()), id: \.offset) { index, step in
                    HStack(alignment: .firstTextBaseline, spacing: AppSpacing.md) {
                        Text("\(index + 1)")
                            .font(AppTypography.headline)
                            .foregroundStyle(.tint)
                            .frame(width: 20)
                        Text(step)
                            .font(AppTypography.body)
                    }
                }
                Button("Open Shortcuts") {
                    if let url = URL(string: "shortcuts://") { UIApplication.shared.open(url) }
                }
            } header: {
                Text("Set it up")
            } footer: {
                Text("OTPs and offers that contain the phrase also run the automation. PennyWise skips them with \u{201C}No transaction found\u{201D}; that's expected. Shortcuts can't check who sent a text, so turn on notifications: each saved SMS shows an alert, and you can delete one you don't recognise.")
            }

            Section {
                ForEach(Self.banks, id: \.bank) { bank in
                    VStack(alignment: .leading, spacing: AppSpacing.sm) {
                        Text(bank.bank)
                            .font(AppTypography.headline)
                        copyRow(label: "Message contains", value: bank.phrase)
                        copyRow(label: "Sender ID", value: bank.id)
                    }
                    .padding(.vertical, AppSpacing.xs)
                }
            } header: {
                Text("Your bank")
            } footer: {
                Text("Make one automation per bank. For a bank outside this list, use its name as it appears in its messages and its sender ID.")
            }

            Section {
                Button("Test with a sample message", action: runSample)
                if let testResult {
                    MaskedText(testResult)
                        .font(AppTypography.body)
                }
            } header: {
                Text("Try it")
            } footer: {
                Text("Checks the HDFC Bank parser with a sample. It leaves your transactions and balances intact.")
            }

            if notificationStatus == .notDetermined || notificationStatus == .denied {
                Section {
                    Button("Allow notifications") { requestNotifications() }
                } footer: {
                    Text("Get an alert like \u{201C}Spent ₹450 at GroceryMart\u{201D} each time a bank SMS is saved.")
                }
            }
        }
        .scrollContentBackground(isAmoled ? .hidden : .visible)
        .background(isAmoled ? AppColors.amoledBackground : Color.clear)
        .navigationTitle("Auto-add bank SMS")
        .navigationBarTitleDisplayMode(.inline)
        .task { await refreshStatus() }
        .onReceive(NotificationCenter.default.publisher(for: BankSmsAutomationStatus.didChange)) { _ in
            refreshTrackingStatus()
        }
        // Back from the Settings app, where a denied permission gets switched on.
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.willEnterForegroundNotification)) { _ in
            Task { await refreshStatus() }
        }
    }

    private func copyRow(label: String, value: String) -> some View {
        HStack {
            Text(label)
                .font(AppTypography.caption)
                .foregroundStyle(.secondary)
            Spacer()
            Text(value)
                .font(.body.monospaced().weight(.semibold))
            Button {
                UIPasteboard.general.string = value
                copied = value
            } label: {
                Image(systemName: copied == value ? "checkmark" : "doc.on.doc")
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("Copy \(value)")
        }
    }

    private func runSample() {
        let sample = "Sent Rs.450.00 From HDFC Bank A/C *0000 To Sample Market On 01/01/26 Ref 000011112222 Not You? Call 18000000000/SMS BLOCK UPI to 7000000000"
        let preview = ImportBankSmsUseCase.companion.preview(
            sender: "AX-HDFCBK-S", body: sample, receivedAt: Date().epochMillis
        )
        testResult = preview?.amountMinor != nil
            ? String(localized: "PennyWise read the sample. Your ledger is unchanged.")
            : String(localized: "PennyWise couldn't read the sample.")
    }

    private func requestNotifications() {
        // iOS asks only once; after a "Don't Allow" the switch lives in the app's Settings page.
        if notificationStatus == .denied {
            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            return
        }
        Task {
            _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound])
            await refreshStatus()
        }
    }

    @MainActor
    private func refreshStatus() async {
        refreshTrackingStatus()
        notificationStatus = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
    }

    @MainActor private func refreshTrackingStatus() {
        lastAttempt = BankSmsAutomationStatus.latestAttempt(profileID: facade.profileId)
        lastSuccess = BankSmsAutomationStatus.latestSuccess(profileID: facade.profileId)
    }
}

struct PasteBankSmsScreen: View {
    let onResolved: (() -> Void)?
    private let facade: PennyWiseSharedFacade
    private let messageReceivedAt: Int64?
    @State private var message: String
    @State private var sender: String
    @State private var preview: BankSmsPreview?
    @State private var taughtPreview = false
    @State private var receivedAt: Int64 = 0
    @State private var feedback: String?
    @State private var saving = false
    @FocusState private var field: Field?

    private enum Field: Hashable { case message, sender }

    init(
        initialMessage: String = "", initialSender: String = "", messageReceivedAt: Int64? = nil,
        facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared,
        onResolved: (() -> Void)? = nil
    ) {
        self.facade = facade
        self.onResolved = onResolved
        self.messageReceivedAt = messageReceivedAt
        _message = State(initialValue: initialMessage)
        _sender = State(initialValue: initialSender)
    }

    private var bodyText: String { message.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var senderHint: String? {
        let trimmed = sender.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    var body: some View {
        Form {
            Section("Bank message") {
                TextEditor(text: $message)
                    .frame(minHeight: 120)
                    .accessibilityLabel("Message text")
                    .focused($field, equals: .message)
                TextField("Sender ID (optional)", text: $sender)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.characters)
                    .focused($field, equals: .sender)
                Button("Preview message", action: read)
                    .disabled(bodyText.isEmpty || saving)
            }
            if let preview {
                Section("Preview") {
                    LabeledContent("Bank", value: preview.bankName)
                    if let name = preview.merchantName {
                        LabeledContent("Merchant") { MaskedText(name) }
                    }
                    if let amount = preview.amountMinor {
                        LabeledContent("Amount") {
                            AmountText(amountMinor: amount.int64Value, currency: preview.currency)
                        }
                    } else {
                        Text("Balance update")
                    }
                    if taughtPreview {
                        Text("Read using your bank message template. Check the amount and payee before saving.")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Button(preview.amountMinor == nil ? "Update balance" : "Save transaction") {
                        Task { await save() }
                    }
                    .disabled(saving)
                }
            }
            if let feedback {
                Section { MaskedText(feedback) }
            }
        }
        .navigationTitle("Paste bank message")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: message) { _ in clearPreview() }
        .onChange(of: sender) { _ in clearPreview() }
        .disabled(saving)
    }

    private func read() {
        field = nil
        let at = messageReceivedAt ?? Date().epochMillis
        let supported = ImportBankSmsUseCase.companion.preview(sender: senderHint, body: bodyText, receivedAt: at)
        let taught = supported == nil ? TaughtBankSms.shared.preview(
            catalog: TaughtBankSmsPreferences.raw(profileId: facade.profileId), sender: senderHint, body: bodyText, receivedAt: at
        ) : nil
        let result = supported ?? taught
        taughtPreview = taught != nil
        receivedAt = at
        preview = result
        feedback = result == nil ? String(localized: "No supported bank transaction was found. Check the message or add it manually.") : nil
    }

    @MainActor private func save() async {
        guard preview != nil, !saving else { return }
        saving = true
        defer { saving = false }
        let outcome = await BankSmsImport.run(
            sender: senderHint, body: bodyText, receivedAt: receivedAt, allowQueue: false, holdUnread: false, facade: facade,
            confirmTaught: taughtPreview
        )
        if outcome.automationStatus != .retry { preview = nil }
        feedback = outcome.dialog
        switch outcome.automationStatus {
        case .saved, .duplicate, .balance, .balanceUnchanged: onResolved?()
        default: break
        }
    }

    private func clearPreview() {
        preview = nil
        taughtPreview = false
        feedback = nil
    }
}

private struct PasteBankSmsScreen: View {
    @State private var message = ""
    @State private var sender = ""
    @State private var preview: BankSmsPreview?
    @State private var receivedAt: Int64 = 0
    @State private var feedback: String?
    @State private var saving = false

    private var bodyText: String { message.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var senderHint: String? {
        let trimmed = sender.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }

    var body: some View {
        Form {
            Section("Bank message") {
                TextEditor(text: $message)
                    .frame(minHeight: 120)
                    .accessibilityLabel("Message text")
                TextField("Sender ID (optional)", text: $sender)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.characters)
                Button("Preview message", action: read)
                    .disabled(bodyText.isEmpty || saving)
            }
            if let preview {
                Section("Preview") {
                    LabeledContent("Bank", value: preview.bankName)
                    if let name = preview.merchantName {
                        LabeledContent("Merchant") { MaskedText(name) }
                    }
                    if let amount = preview.amountMinor {
                        LabeledContent("Amount") {
                            AmountText(amountMinor: amount.int64Value, currency: preview.currency)
                        }
                    } else {
                        Text("Balance update")
                    }
                    Button(preview.amountMinor == nil ? "Update balance" : "Save transaction") {
                        Task { await save() }
                    }
                    .disabled(saving)
                }
            }
            if let feedback {
                Section { MaskedText(feedback) }
            }
        }
        .navigationTitle("Paste bank message")
        .navigationBarTitleDisplayMode(.inline)
        .onChange(of: message) { _ in clearPreview() }
        .onChange(of: sender) { _ in clearPreview() }
        .disabled(saving)
    }

    private func read() {
        let at = Date().epochMillis
        let result = ImportBankSmsUseCase.companion.preview(sender: senderHint, body: bodyText, receivedAt: at)
        receivedAt = at
        preview = result
        feedback = result == nil ? String(localized: "No supported bank transaction was found. Check the message or add it manually.") : nil
    }

    @MainActor private func save() async {
        guard preview != nil, !saving else { return }
        saving = true
        defer { saving = false }
        let outcome = await BankSmsImport.run(sender: senderHint, body: bodyText, receivedAt: receivedAt, allowQueue: false, holdUnread: false)
        if outcome.automationStatus != .retry { preview = nil }
        feedback = outcome.dialog
    }

    private func clearPreview() {
        preview = nil
        feedback = nil
    }
}
