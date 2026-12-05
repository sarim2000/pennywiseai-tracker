import Shared
import SwiftUI

struct WebhooksScreen: View {
    @ObservedObject private var delivery: WebhookDelivery
    @ObservedObject private var lock = AppLockManager.shared
    @Environment(\.scenePhase) private var phase
    private let facade: PennyWiseSharedFacade
    @State private var editor: Editor?
    @State private var pending: PendingAction?
    @State private var error: String?

    private struct Editor: Identifiable {
        var id = UUID()
        var destination: WebhookDestination?
        var headers: [WebhookHeaderValue] = []
    }

    private struct PendingAction: Identifiable {
        enum Kind { case test, send, delete }
        var id = UUID()
        let destination: WebhookDestination
        let kind: Kind
    }

    init(facade: PennyWiseSharedFacade = PennyWiseSharedFacade.companion.shared) {
        self.facade = facade
        delivery = .forLedger(facade)
    }

    private var visible: Bool { phase == .active && !lock.isLocked && facade.isCurrentProfileScope }

    var body: some View {
        List {
            Section {
                if delivery.destinations.isEmpty {
                    Text("No webhook destinations").foregroundStyle(.secondary)
                }
                ForEach(delivery.destinations) { destination in
                    destinationRow(destination)
                }
            } footer: {
                Text("Webhooks send only the sections you select to a receiver you control. The sample test uses synthetic data.")
            }
            if let feedback = delivery.feedback {
                Section { Text(feedback) }
            }
            if !delivery.history.isEmpty {
                Section("Delivery History") {
                    ForEach(delivery.history) { item in
                        VStack(alignment: .leading, spacing: 4) {
                            Label(item.test ? "Synthetic Test" : "Ledger Sync",
                                  systemImage: item.success ? "checkmark.circle" : "exclamationmark.circle")
                            Text(item.message)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            if let destination = delivery.destinations.first(where: { $0.id == item.destinationId }) {
                                Text(destination.name).font(.caption)
                            }
                            Text(item.date, format: .dateTime.month().day().hour().minute())
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            }
        }
        .navigationTitle("Webhooks")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button("Add Destination", systemImage: "plus") { editor = Editor() }
                    .disabled(delivery.sending != nil || !visible)
            }
        }
        .sheet(item: $editor) { item in
            if visible {
                WebhookDestinationEditor(destination: item.destination, headers: item.headers, onSave: delivery.save)
                    .privacySensitive()
            }
        }
        .onChange(of: visible) { active in
            if !active {
                editor = nil
                pending = nil
                error = nil
            }
        }
        .confirmationDialog(
            confirmationTitle, isPresented: Binding(get: { pending != nil }, set: { if !$0 { pending = nil } }),
            titleVisibility: .visible, presenting: pending
        ) { action in
            switch action.kind {
            case .test: Button("Send Synthetic Test") { delivery.start(action.destination, synthetic: true) }
            case .send: Button("Send Ledger Data") { delivery.start(action.destination, synthetic: false) }
            case .delete: Button("Remove Destination", role: .destructive) {
                do { try delivery.remove(action.destination.id) }
                catch { self.error = error.localizedDescription }
            }
            }
        } message: { action in
            if action.kind == .send {
                let host = action.destination.endpoint.host ?? ""
                let labels = ListFormatter.localizedString(byJoining: action.destination.sections.map(\.label).sorted())
                Text("PennyWise will send \(labels) in \(action.destination.currency) to \(host). The receiver can retain what it receives.")
            } else if action.kind == .test {
                let host = action.destination.endpoint.host ?? ""
                Text("Send a sample batch with the configured headers to \(host).")
            } else {
                Text("Removing this destination deletes its settings and saved headers from this iPhone.")
            }
        }
        .alert("Webhook Settings", isPresented: Binding(get: { error != nil }, set: { if !$0 { error = nil } })) {
            Button("OK", role: .cancel) {}
        } message: {
            if let error { Text(error) }
        }
    }

    private var confirmationTitle: LocalizedStringKey {
        switch pending?.kind {
        case .send: "Send Ledger Data?"
        case .test: "Send Synthetic Test?"
        case .delete: "Remove Destination?"
        case nil: "Webhook"
        }
    }

    private func destinationRow(_ destination: WebhookDestination) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(destination.name).font(.headline)
            Text("\(destination.endpoint.host ?? "") · \(destination.currency)")
                .font(.caption).foregroundStyle(.secondary)
            if let hours = destination.automaticHours {
                Text("Every \(hours) hours while open").font(.caption)
            }
            HStack {
                if delivery.sending == destination.id {
                    ProgressView()
                    Button("Cancel") { delivery.cancel() }.buttonStyle(.bordered)
                } else {
                    Button("Sync Now") { pending = PendingAction(destination: destination, kind: .send) }
                        .buttonStyle(.borderedProminent)
                    Button("Send Test") { pending = PendingAction(destination: destination, kind: .test) }
                        .buttonStyle(.bordered)
                }
                Spacer(minLength: 0)
                Menu {
                    Button("Edit", systemImage: "pencil") {
                        do { editor = Editor(destination: destination, headers: try delivery.headers(for: destination.id)) }
                        catch { self.error = error.localizedDescription }
                    }
                    Button("Remove", systemImage: "trash", role: .destructive) {
                        pending = PendingAction(destination: destination, kind: .delete)
                    }
                } label: {
                    Label("Destination Options", systemImage: "ellipsis.circle")
                        .labelStyle(.iconOnly)
                }
                .disabled(delivery.sending != nil)
            }
            .disabled(delivery.sending != nil && delivery.sending != destination.id)
        }
        .padding(.vertical, 4)
    }
}

private struct WebhookDestinationEditor: View {
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var endpoint: String
    @State private var currency: String
    @State private var sections: Set<WebhookSection>
    @State private var range: WebhookRange
    @State private var from: Date
    @State private var through: Date
    @State private var automaticHours: Int
    @State private var headers: [WebhookHeaderValue]
    @State private var confirming = false
    @State private var error: String?
    private let id: UUID
    let onSave: (WebhookDestination, [WebhookHeaderValue]) throws -> Void

    init(destination: WebhookDestination?, headers: [WebhookHeaderValue],
         onSave: @escaping (WebhookDestination, [WebhookHeaderValue]) throws -> Void) {
        id = destination?.id ?? UUID()
        _name = State(initialValue: destination?.name ?? "")
        _endpoint = State(initialValue: destination?.endpoint.absoluteString ?? "")
        _currency = State(initialValue: destination?.currency ?? CurrencyManager.shared.displayCurrency)
        _sections = State(initialValue: destination?.sections ?? [.transactions])
        _range = State(initialValue: destination?.range ?? .incremental)
        _from = State(initialValue: destination?.customStart ?? .now)
        _through = State(initialValue: destination?.customEnd ?? .now)
        _automaticHours = State(initialValue: destination?.automaticHours ?? 0)
        _headers = State(initialValue: headers)
        self.onSave = onSave
    }

    private var draft: WebhookDestination? {
        guard let url = WebhookDestination.validatedURL(endpoint) else { return nil }
        let item = WebhookDestination(id: id, name: name.trimmingCharacters(in: .whitespacesAndNewlines),
                                      endpoint: url, currency: currency, sections: sections, range: range,
                                      customStart: from, customEnd: through, automaticHours: automaticHours == 0 ? nil : automaticHours)
        return item.isValid && WebhookHeaderValue.validate(headers) ? item : nil
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Destination name", text: $name)
                    TextField("HTTPS URL", text: $endpoint)
                        .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    Picker("Currency", selection: $currency) {
                        ForEach(CurrencyPickerScreen.currencies, id: \.code) { Text($0.code).tag($0.code) }
                    }
                    Picker("Date Range", selection: $range) {
                        ForEach(WebhookRange.allCases) { Text($0.label).tag($0) }
                    }
                    if range == .custom {
                        DatePicker("From", selection: $from, in: ...Date.now, displayedComponents: .date)
                        DatePicker("Through", selection: $through, in: ...Date.now, displayedComponents: .date)
                    }
                } header: {
                    Text("Receiver")
                }

                Section("Data to Send") {
                    ForEach(WebhookSection.allCases) { section in
                        Toggle(section.label, isOn: Binding(
                            get: { sections.contains(section) },
                            set: { enabled in
                                if enabled { sections.insert(section) } else { sections.remove(section) }
                            }
                        ))
                    }
                }
                Section {
                    Picker("Automatic Sync", selection: $automaticHours) {
                        Text("Off").tag(0)
                        ForEach(1...24, id: \.self) { Text("\($0) hours").tag($0) }
                    }
                } footer: {
                    Text("Automatic sync runs only while PennyWise is open and this profile is unlocked.")
                }
                Section {
                    ForEach($headers) { $header in
                        VStack(alignment: .leading) {
                            TextField("Header name", text: $header.name)
                                .textInputAutocapitalization(.never).autocorrectionDisabled()
                            SecureField("Header value", text: $header.value)
                        }
                    }
                    .onDelete { headers.remove(atOffsets: $0) }
                    Button("Add Header") { headers.append(WebhookHeaderValue()) }.disabled(headers.count >= 8)
                } header: {
                    Text("Authentication Headers")
                } footer: {
                    Text("Header values stay in this iPhone’s Keychain.")
                }
                if let error { Text(error).foregroundStyle(.red) }
            }
            .navigationTitle("Webhook Destination")
            .navigationBarTitleDisplayMode(.inline)
            .scrollDismissesKeyboard(.interactively)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        if automaticHours == 0 { save() } else { confirming = true }
                    }
                    .disabled(draft == nil)
                }
            }
            .confirmationDialog("Enable Automatic Sync?", isPresented: $confirming, titleVisibility: .visible) {
                Button("Save and Enable", action: save)
            } message: {
                if let draft, let host = draft.endpoint.host {
                    let labels = ListFormatter.localizedString(byJoining: draft.sections.map(\.label).sorted())
                    Text("While this profile is open and unlocked, PennyWise may send \(labels) in \(draft.currency) to \(host).")
                }
            }
        }
    }

    private func save() {
        guard let draft else { return }
        do {
            try onSave(draft, headers)
            dismiss()
        } catch {
            self.error = error.localizedDescription
        }
    }
}
