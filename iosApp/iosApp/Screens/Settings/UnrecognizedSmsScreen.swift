import Shared
import SwiftUI

extension SharedUnrecognizedSmsItem: @retroactive Identifiable {}

/// Bank texts the Shortcut handed over that no parser could read: the user adds each one as a
/// transaction or dismisses it. Both delete the text.
struct UnrecognizedSmsScreen: View {
    private let facade = PennyWiseSharedFacade.companion.shared
    @Environment(\.scenePhase) private var scenePhase
    @State private var messages: [SharedUnrecognizedSmsItem] = []
    @State private var reviewing: SharedUnrecognizedSmsItem?
    @State private var reporting: SharedUnrecognizedSmsItem?
    @State private var confirmingRemoveAll = false

    var body: some View {
        List {
            if messages.isEmpty {
                EmptyStateView(
                    title: "Nothing to Review",
                    systemImage: "checkmark.message",
                    message: "Bank texts PennyWise can't read show up here, so you can add them yourself."
                )
                .listRowBackground(Color.clear)
            } else {
                Section {
                    ForEach(messages) { message in
                        Button {
                            reviewing = message
                        } label: {
                            UnrecognizedSmsRow(message: message)
                        }
                        .tint(.primary)
                        .swipeActions(edge: .leading, allowsFullSwipe: false) {
                            Button {
                                reporting = message
                            } label: {
                                Label("Report Parser Issue", systemImage: "exclamationmark.bubble")
                            }
                            .tint(.blue)
                        }
                        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                            Button(role: .destructive) {
                                dismiss(message)
                            } label: {
                                Label("Dismiss", systemImage: "trash")
                            }
                        }
                    }
                } footer: {
                    Text("Tap a message to add it, or swipe for report and dismiss options. Messages aren't included in PennyWise backups, and each is deleted once added or dismissed.")
                }
            }
        }
        .navigationTitle("Unrecognized SMS")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if !messages.isEmpty {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("Remove All") { confirmingRemoveAll = true }
                }
            }
        }
        .confirmationDialog("Remove all messages?", isPresented: $confirmingRemoveAll, titleVisibility: .visible) {
            Button("Remove All", role: .destructive) {
                _ = facade.deleteAllUnrecognizedSms()
                load()
            }
        } message: {
            Text("They're deleted from this iPhone. Nothing is added.")
        }
        .sheet(item: $reviewing, onDismiss: load) { message in
            NavigationStack {
                if TaughtBankSms.shared.preview(
                    catalog: TaughtBankSmsPreferences.raw(profileId: facade.profileId), sender: message.sender,
                    body: message.body, receivedAt: message.receivedAtEpochMillis
                ) != nil {
                    PasteBankSmsScreen(
                        initialMessage: message.body, initialSender: message.sender, messageReceivedAt: message.receivedAtEpochMillis,
                        facade: facade, onResolved: { reviewing = nil }
                    )
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("Done") { reviewing = nil } }
                    }
                } else {
                    AddEditTransactionView(facade: facade, showsCancel: true, reviewing: message)
                }
            }
        }
        .sheet(item: $reporting) { message in
            NavigationStack {
                ParserReportScreen(sourceMessage: message.body, suggestedBank: message.bankName ?? "")
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("Done") { reporting = nil } }
                    }
            }
        }
        .onAppear(perform: load)
        // A Shortcut may have held another one while the app was away.
        .onChange(of: scenePhase) { phase in
            if phase == .active { load() }
        }
    }

    private func load() {
        messages = facade.getUnrecognizedSms()
    }

    private func dismiss(_ message: SharedUnrecognizedSmsItem) {
        _ = facade.deleteUnrecognizedSms(id: message.id)
        load()
    }
}

private struct UnrecognizedSmsRow: View {
    let message: SharedUnrecognizedSmsItem

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpacing.xs) {
            // Bank and date side by side, stacked when large text leaves no room.
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline) {
                    title
                    Spacer()
                    date
                }
                VStack(alignment: .leading, spacing: AppSpacing.xs) {
                    title
                    date
                }
            }
            // The text carries its amount: masked with every other figure while amounts are hidden.
            MaskedText(message.body)
                .font(.footnote)
                .foregroundStyle(.secondary)
                .lineLimit(4)
        }
        .padding(.vertical, AppSpacing.xs)
    }

    private var title: some View {
        Text(UnrecognizedSmsDraft.title(of: message))
            .font(AppTypography.body.weight(.semibold))
            .lineLimit(1)
    }

    private var date: some View {
        Text(UnrecognizedSmsDraft.receivedAt(message).formatted(date: .abbreviated, time: .shortened))
            .font(AppTypography.caption)
            .foregroundStyle(.secondary)
            .lineLimit(1)
    }
}

/// What a waiting text starts its Add with: whatever reading it again found. Often that's
/// only the bank and the date; the rest is the user's to fill in.
struct UnrecognizedSmsDraft: Equatable {
    var merchantName = ""
    var amountMinor: Int64?
    var currency: String?
    var transactionType: String?
    var category: String?
    var date: Date
    /// An account the app already knows with the bank and last four the text names.
    var account: SharedAccountItem?

    static func title(of message: SharedUnrecognizedSmsItem) -> String {
        message.bankName ?? (message.sender.isEmpty ? String(localized: "Bank message") : message.sender)
    }

    static func receivedAt(_ message: SharedUnrecognizedSmsItem) -> Date {
        Date(timeIntervalSince1970: TimeInterval(message.receivedAtEpochMillis) / 1000)
    }

    /// Only what fits the form: a type it offers and a category the user has.
    init(_ message: SharedUnrecognizedSmsItem, types: [String], categories: [String], accounts: [SharedAccountItem]) {
        merchantName = message.merchantName ?? ""
        transactionType = message.transactionType.flatMap { types.contains($0) ? $0 : nil }
        category = message.category.flatMap { categories.contains($0) ? $0 : nil }
        date = Self.receivedAt(message)
        // No last four in the text matches an account kept under the bank alone (stored as "").
        if let bank = message.bankName {
            let last4 = message.accountLast4 ?? ""
            account = accounts.first { $0.bankName == bank && $0.accountLast4 == last4 }
        }
        // An amount always comes with its currency; without one, the account's currency is the best guess.
        if let amount = message.amountMinor?.int64Value, let code = message.currency {
            amountMinor = amount
            currency = code
        } else {
            currency = account?.currency
        }
    }
}
