import SwiftUI
import UniformTypeIdentifiers
import UIKit

final class ShareViewController: UIViewController {
    override func viewDidLoad() {
        super.viewDidLoad()
        let input = (extensionContext?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        let view = ShareCompose(providers: input, finish: { [weak self] in
            self?.extensionContext?.completeRequest(returningItems: nil)
        }, cancel: { [weak self] in
            self?.extensionContext?.cancelRequest(withError: CocoaError(.userCancelled))
        })
        let child = UIHostingController(rootView: view)
        addChild(child)
        child.view.translatesAutoresizingMaskIntoConstraints = false
        self.view.addSubview(child.view)
        NSLayoutConstraint.activate([
            child.view.leadingAnchor.constraint(equalTo: self.view.leadingAnchor),
            child.view.trailingAnchor.constraint(equalTo: self.view.trailingAnchor),
            child.view.topAnchor.constraint(equalTo: self.view.topAnchor),
            child.view.bottomAnchor.constraint(equalTo: self.view.bottomAnchor)
        ])
        child.didMove(toParent: self)
    }
}

private struct ShareCompose: View {
    let providers: [NSItemProvider]
    let finish: () -> Void
    let cancel: () -> Void

    @State private var working = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Label("Review in PennyWise", systemImage: "tray.and.arrow.down")
                        .font(.headline)
                    Text("The item stays on this device. Open PennyWise to review it.")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                if let error { Text(error).foregroundStyle(.red) }
                Button {
                    Task { await queue() }
                } label: {
                    if working {
                        ProgressView()
                    } else {
                        Text("Save for Review")
                    }
                }
                .disabled(working)
            }
            .navigationTitle("PennyWise")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel", role: .cancel, action: cancel).disabled(working)
                }
            }
        }
    }

    @MainActor private func queue() async {
        guard !working else { return }
        working = true
        defer { working = false }
        do {
            let (kind, bytes) = try await SharedSource.read(providers)
            try await Task.detached(priority: .userInitiated) {
                try ShareInbox().enqueue(bytes, kind: kind)
            }.value
            finish()
        } catch {
            self.error = (error as? ShareInbox.QueueError)?.errorDescription ?? String(localized: "Could not save this item for review.")
        }
    }
}

private enum SharedSource {
    static func read(_ providers: [NSItemProvider]) async throws -> (ShareInbox.Kind, Data) {
        let formats: [(ShareInbox.Kind, UTType)] = [
            (.pdf, .pdf),
            (.csv, .commaSeparatedText),
            (.xlsx, UTType("org.openxmlformats.spreadsheetml.sheet") ?? .spreadsheet),
            (.image, .image),
            (.text, .plainText)
        ]
        guard providers.count == 1, let provider = providers.first else {
            throw ShareInbox.QueueError.unsupported
        }
        guard let (kind, type) = formats.first(where: { _, type in provider.hasItemConformingToTypeIdentifier(type.identifier) }) else {
            return try await readFileURL(provider, formats: formats)
        }
        if kind == .text, provider.canLoadObject(ofClass: NSString.self) {
            let text: String = try await withCheckedThrowingContinuation { continuation in
                provider.loadObject(ofClass: NSString.self) { text, _ in
                    if let text = text as? NSString {
                        continuation.resume(returning: text as String)
                    } else {
                        continuation.resume(throwing: ShareInbox.QueueError.unsupported)
                    }
                }
            }
            let cleaned = text.trimmingCharacters(in: .whitespacesAndNewlines)
            guard cleaned.utf8.count <= kind.maximumBytes else { throw ShareInbox.QueueError.tooLarge }
            return (kind, Data(cleaned.utf8))
        }
        let identifier = provider.registeredTypeIdentifiers.first { id in UTType(id)?.conforms(to: type) == true } ?? type.identifier
        if kind == .image {
            return (.image, try await readImage(provider, identifier: identifier))
        }
        return (kind, try await readFile(provider, identifier: identifier, limit: kind.maximumBytes))
    }

    private static func readFile(_ provider: NSItemProvider, identifier: String, limit: Int) async throws -> Data {
        let bytes: Data = try await withCheckedThrowingContinuation { continuation in
            provider.loadFileRepresentation(forTypeIdentifier: identifier) { url, _ in
                continuation.resume(with: Result {
                    // The provider URL is valid only inside this completion.
                    guard let url else { throw ShareInbox.QueueError.unsupported }
                    return try ShareInbox.read(url, limit: limit)
                })
            }
        }
        return bytes
    }

    private static func readImage(_ provider: NSItemProvider, identifier: String) async throws -> Data {
        var providerBytes: Data?
        do {
            let file = try await readFile(provider, identifier: identifier, limit: ShareInbox.Kind.image.maximumBytes)
            providerBytes = file
            return try SharedImagePayload.normalized(file)
        } catch ShareInbox.QueueError.unsupported {
            // Generic representations can be secure UIKit archives rather than image files.
        }
        if provider.canLoadObject(ofClass: UIImage.self) {
            do {
                let decoded: Data = try await withCheckedThrowingContinuation { continuation in
                    provider.loadObject(ofClass: UIImage.self) { object, _ in
                        continuation.resume(with: Result {
                            guard let image = object as? UIImage else { throw ShareInbox.QueueError.unsupported }
                            return try SharedImagePayload.normalized(image)
                        })
                    }
                }
                return decoded
            } catch ShareInbox.QueueError.unsupported {
                // Consult the already bounded file bytes if this provider can't transfer the object.
            }
        }
        guard let providerBytes else { throw ShareInbox.QueueError.unsupported }
        return try SharedImagePayload.normalizedProviderArchive(providerBytes)
    }

    private static func readFileURL(_ provider: NSItemProvider, formats: [(ShareInbox.Kind, UTType)]) async throws -> (ShareInbox.Kind, Data) {
        guard provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) else {
            throw ShareInbox.QueueError.unsupported
        }
        return try await withCheckedThrowingContinuation { continuation in
            provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier) { item, _ in
                continuation.resume(with: Result {
                    let url = (item as? URL) ?? (item as? Data).flatMap { URL(dataRepresentation: $0, relativeTo: nil) }
                    guard let url, url.isFileURL, let type = UTType(filenameExtension: url.pathExtension),
                          let kind = formats.first(where: { type.conforms(to: $0.1) })?.0 else {
                        throw ShareInbox.QueueError.unsupported
                    }
                    let scoped = url.startAccessingSecurityScopedResource()
                    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
                    let bytes = try ShareInbox.read(url, limit: kind.maximumBytes)
                    return (kind, try kind == .image ? SharedImagePayload.normalized(bytes) : bytes)
                })
            }
        }
    }
}
