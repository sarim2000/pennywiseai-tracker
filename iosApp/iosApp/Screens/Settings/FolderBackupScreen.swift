import SwiftUI
import UniformTypeIdentifiers

struct FolderBackupScreen: View {
    @ObservedObject private var backup = FolderBackup.shared
    @State private var destination: FolderBackupDestination?
    @State private var daily = false
    @State private var includeReceipts = false
    @State private var encrypted = true
    @State private var replacingPassphrase = false
    @State private var passphrase = ""
    @State private var confirmation = ""
    @State private var initialized = false
    @State private var showingPicker = false
    @State private var showingForget = false
    @State private var error: String?

    var body: some View {
        Form {
            Section {
                if let destination {
                    LabeledContent("Folder") { MaskedText(destination.name) }
                }
                Button(destination == nil ? "Choose Backup Folder" : "Change Folder") { showingPicker = true }
                Toggle("Back up daily when PennyWise opens", isOn: $daily)
                Toggle("Include receipts", isOn: $includeReceipts)
            } footer: {
                Text("A due backup runs the next time you open and unlock PennyWise. Files providers may sync the backups you save there.")
            }

            Section {
                Toggle("Encrypt backups", isOn: $encrypted)
                if encrypted {
                    if needsPassphrase {
                        SecureField("Passphrase", text: $passphrase)
                            .textContentType(.newPassword)
                        SecureField("Confirm passphrase", text: $confirmation)
                            .textContentType(.newPassword)
                    } else {
                        Button("Change Passphrase") { replacingPassphrase = true }
                    }
                }
            } footer: {
                if encrypted {
                    Text("Keep the passphrase somewhere safe. You’ll need it to restore these backups.")
                } else {
                    Text("Anyone with access to your backup files can read them.")
                }
            }

            Section {
                Button("Save Backup Settings", action: save)
                    .disabled(!canSave)
                if let settings = backup.settings {
                    Button {
                        Task { await backup.runNow() }
                    } label: {
                        if backup.isRunning { ProgressView("Backing up…") }
                        else { Text("Back Up Now") }
                    }
                    .disabled(hasChanges)
                    if let lastBackup = settings.lastBackup {
                        LabeledContent("Last backup") {
                            Text(lastBackup.formatted(date: .abbreviated, time: .shortened))
                        }
                    }
                    if let omitted = settings.lastOmittedReceipts, omitted > 0 {
                        Text("Receipts omitted from the last backup: \(omitted)")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                    if let failure = settings.failure {
                        Text(failure.localizedDescription)
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    }
                }
            }

            if backup.settings != nil {
                Section {
                    Button("Forget Backup Folder", role: .destructive) { showingForget = true }
                } footer: {
                    Text("This removes the folder connection and saved passphrase from PennyWise. Existing files stay in the folder.")
                }
            }
        }
        .disabled(backup.isRunning)
        .navigationTitle("Folder Backups")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            guard !initialized else { return }
            loadSettings()
            initialized = true
        }
        .sheet(isPresented: $showingPicker) {
            BackupFolderPicker { selection in
                do { destination = try FolderBackupDestination(url: selection) }
                catch { self.error = FolderBackupFailure.folderUnavailable.localizedDescription }
                showingPicker = false
            }
        }
        .alert("Folder Backups", isPresented: Binding(
            get: { error != nil }, set: { if !$0 { error = nil } }
        )) {
            Button("OK") { error = nil }
        } message: {
            Text(error ?? "")
        }
        .confirmationDialog("Forget Backup Folder?", isPresented: $showingForget, titleVisibility: .visible) {
            Button("Forget Folder", role: .destructive, action: forget)
        }
    }

    private var needsPassphrase: Bool { backup.settings?.encrypted != true || replacingPassphrase }

    private var hasChanges: Bool {
        guard let settings = backup.settings else { return true }
        return destination?.bookmark != settings.destination.bookmark ||
            daily != settings.daily || includeReceipts != settings.includeReceipts || encrypted != settings.encrypted ||
            encrypted && replacingPassphrase
    }

    private var canSave: Bool {
        guard destination != nil, hasChanges else { return false }
        return !encrypted || !needsPassphrase ||
            passphrase.utf16.count >= AndroidBackupReader.minimumNewPassphraseLength && passphrase == confirmation
    }

    private func loadSettings() {
        let settings = backup.settings
        destination = settings?.destination
        daily = settings?.daily ?? false
        includeReceipts = settings?.includeReceipts ?? false
        encrypted = settings?.encrypted ?? true
        replacingPassphrase = false
        passphrase = ""
        confirmation = ""
    }

    private func save() {
        guard let destination, canSave else { return }
        let protection: FolderBackup.Protection
        if !encrypted {
            protection = .unencrypted
        } else if needsPassphrase {
            protection = .newPassphrase(passphrase)
        } else {
            protection = .keepSavedPassphrase
        }
        do {
            try backup.configure(
                destination: destination, daily: daily, includeReceipts: includeReceipts, protection: protection
            )
            loadSettings()
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func forget() {
        do {
            try backup.forget()
            loadSettings()
        } catch {
            self.error = error.localizedDescription
        }
    }
}

private struct BackupFolderPicker: UIViewControllerRepresentable {
    let didPick: (URL) -> Void

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.folder], asCopy: false)
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ controller: UIDocumentPickerViewController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(didPick: didPick) }

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let didPick: (URL) -> Void

        init(didPick: @escaping (URL) -> Void) { self.didPick = didPick }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            if let first = urls.first { didPick(first) }
        }
    }
}
