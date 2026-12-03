import Shared
import SwiftUI

struct AIRelayScreen: View {
    let facade: PennyWiseSharedFacade
    @ObservedObject private var client: AIRelayClient
    @ObservedObject private var lock = AppLockManager.shared
    @ObservedObject private var profiles = LocalProfilesStore.shared
    @Environment(\.scenePhase) private var phase
    @State private var endpoint = AIRelayServer.standard.url.absoluteString
    @State private var confirmRemove = false
    @State private var connectorToDisconnect: AIRelayConnection?
    @State private var reviewOwner = UUID()
    @State private var reviewDuration: Int?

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
                reviewDuration = nil
                connectorToDisconnect = nil
                confirmRemove = false
            }
        }
        .onDisappear { client.stopReviewed(owner: reviewOwner) }
        .confirmationDialog("Start a reviewed session?", isPresented: Binding(
            get: { visible && reviewDuration != nil },
            set: { if !$0 { reviewDuration = nil } }
        ), titleVisibility: .visible, presenting: reviewDuration) { minutes in
            Button("Allow Category Proposals") {
                guard visible else { return }
                client.startReviewed(minutes: minutes, owner: reviewOwner)
            }
            Button("Cancel", role: .cancel) {}
        } message: { _ in
            Text("A connected AI app can suggest a category. You review each request on this iPhone.")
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
                        ForEach([15, 30, 60], id: \.self) { minutes in
                            Button("\(minutes) minutes") { reviewDuration = minutes }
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

    @ViewBuilder private var reviewedSection: some View {
        if let review = client.reviewPrompt {
            Section("Review Category Request") {
                LabeledContent("Profile", value: profiles.activeProfile.name)
                LabeledContent("Category", value: review.proposal.name)
                LabeledContent("Category Type") {
                    Text(review.proposal.isIncome ? LocalizedStringKey("Income") : LocalizedStringKey("Expense"))
                }
                LabeledContent("Current state") {
                    Text(review.alreadyExists ? LocalizedStringKey("Category already exists") : LocalizedStringKey("No existing category"))
                }
                Button("Approve Category") { client.approveReview(review.id, owner: reviewOwner) }
                Button("Decline Request", role: .cancel) { client.rejectReview(review.id, owner: reviewOwner) }
            }
        } else if client.reviewApplying {
            Section { ProgressView("Applying approved category…") }
        } else {
            Section("Reviewed Changes") {
                Text(client.reviewReady ? LocalizedStringKey("Ready for category proposals.")
                     : LocalizedStringKey("Checking relay support for reviewed changes…"))
                    .foregroundStyle(.secondary)
            }
        }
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
