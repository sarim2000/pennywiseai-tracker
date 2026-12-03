import ImageIO
import PDFKit
import PhotosUI
import Shared
import SwiftUI
import UniformTypeIdentifiers
import UIKit

struct ReceiptArchiveItem: Codable, Sendable {
    let transactionIndex: Int
    let data: Data
}

/// Receipts are private files, keyed only by the ledger's non-reused row IDs.
actor TransactionReceiptStore {
    struct Content: Identifiable, Sendable {
        enum Kind: Sendable { case photo, pdf }
        let id: Int64
        let kind: Kind
        let data: Data
    }

    enum ReceiptError: LocalizedError {
        case invalidTransaction, tooLarge, unreadable

        var errorDescription: String? {
            switch self {
            case .invalidTransaction: return "This transaction is unavailable."
            case .tooLarge: return "The receipt is too large. Choose a smaller photo or a PDF under 5 MB."
            case .unreadable: return "This receipt couldn't be read. Choose a photo or an unlocked PDF."
            }
        }
    }

    static let shared = TransactionReceiptStore()
    nonisolated static let maxAttachmentBytes = 5 * 1024 * 1024
    nonisolated static let maxArchiveBytes = 50 * 1024 * 1024
    private static let maxInputPhotoBytes = 24 * 1024 * 1024
    private let overrideDirectory: URL?
    private let manager = FileManager.default

    init(directory: URL? = nil) {
        overrideDirectory = directory
    }

    func exists(_ id: Int64) -> Bool {
        guard let url = try? fileURL(id) else { return false }
        return manager.fileExists(atPath: url.path)
    }

    func load(_ id: Int64) throws -> Content {
        let data = try Data(contentsOf: fileURL(id), options: .mappedIfSafe)
        return Content(id: id, kind: try Self.validate(data), data: data)
    }

    func savePhoto(_ data: Data, to id: Int64) throws {
        guard data.count <= Self.maxInputPhotoBytes else { throw ReceiptError.tooLarge }
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let thumbnail = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceThumbnailMaxPixelSize: 2_400
              ] as CFDictionary) else { throw ReceiptError.unreadable }
        // Re-encoding only the pixels omits original EXIF and location metadata.
        let encoded = NSMutableData()
        guard let target = CGImageDestinationCreateWithData(encoded, UTType.jpeg.identifier as CFString, 1, nil) else {
            throw ReceiptError.unreadable
        }
        CGImageDestinationAddImage(target, thumbnail, [kCGImageDestinationLossyCompressionQuality: 0.85] as CFDictionary)
        guard CGImageDestinationFinalize(target) else { throw ReceiptError.unreadable }
        try store(encoded as Data, to: id)
    }

    func savePDF(at accessURL: URL, to id: Int64) throws {
        let data = try Self.readPDF(at: accessURL)
        guard try Self.validate(data) == .pdf else { throw ReceiptError.unreadable }
        try store(data, to: id)
    }

    func remove(_ id: Int64) throws {
        let url = try fileURL(id)
        if manager.fileExists(atPath: url.path) { try manager.removeItem(at: url) }
    }

    func removeDeleted(_ ids: [Int64]) {
        for id in ids { try? remove(id) }
    }

    func purgeDeletedTransactions() async {
        let ids = storedIDs()
        guard !ids.isEmpty,
              let missing = try? await PennyWiseSharedFacade.companion.shared.missingReceiptTransactions(
                  transactionIds: ids.map { KotlinLong(value: $0) }
              ) else { return }
        removeDeleted(missing.map(\.int64Value))
    }

    func storedIDs() -> Set<Int64> {
        guard let urls = try? manager.contentsOfDirectory(at: directory(), includingPropertiesForKeys: nil) else { return [] }
        return Set(urls.compactMap { url in
            guard url.pathExtension == "receipt", let id = Int64(url.deletingPathExtension().lastPathComponent), id > 0 else { return nil }
            return id
        })
    }

    func archive(transactionIDs: [Int64]) -> (items: [ReceiptArchiveItem], omitted: Int) {
        var total = 0
        var omitted = 0
        var items: [ReceiptArchiveItem] = []
        for (index, id) in transactionIDs.enumerated() where exists(id) {
            guard let item = try? load(id), item.data.count <= Self.maxArchiveBytes - total else {
                omitted += 1
                continue
            }
            total += item.data.count
            items.append(ReceiptArchiveItem(transactionIndex: index, data: item.data))
        }
        return (items, omitted)
    }

    nonisolated static func validateArchive(_ items: [ReceiptArchiveItem], transactionCount: Int) throws {
        var total = 0
        var seen: Set<Int> = []
        for item in items {
            guard (0 ..< transactionCount).contains(item.transactionIndex), seen.insert(item.transactionIndex).inserted else {
                throw ReceiptError.unreadable
            }
            guard item.data.count <= maxArchiveBytes - total else { throw ReceiptError.tooLarge }
            _ = try validate(item.data)
            total += item.data.count
        }
    }

    /// Called only after Room's replacement transaction has committed and returned the new IDs.
    func restore(_ items: [ReceiptArchiveItem], transactionIDs: [Int64], removing previous: Set<Int64>) -> Int {
        var failures = 0
        for item in items {
            guard transactionIDs.indices.contains(item.transactionIndex) else {
                failures += 1
                continue
            }
            do {
                try store(item.data, to: transactionIDs[item.transactionIndex])
            } catch {
                failures += 1
            }
        }
        // ID allocation is monotonic. The difference also protects an attachment
        // if an old fixture or a future database adapter explicitly preserves IDs.
        for id in previous.subtracting(transactionIDs) {
            do { try remove(id) } catch { failures += 1 }
        }
        return failures
    }

    private func store(_ data: Data, to id: Int64) throws {
        _ = try Self.validate(data)
        let url = try fileURL(id)
        try manager.createDirectory(
            at: url.deletingLastPathComponent(),
            withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.complete]
        )
        try data.write(to: url, options: [.atomic, .completeFileProtection])
    }

    private func directory() throws -> URL {
        if let overrideDirectory { return overrideDirectory }
        return try manager.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: false)
            .appendingPathComponent("TransactionReceipts", isDirectory: true)
    }

    private func fileURL(_ id: Int64) throws -> URL {
        guard id > 0 else { throw ReceiptError.invalidTransaction }
        return try directory().appendingPathComponent("\(id).receipt", isDirectory: false)
    }

    private nonisolated static func validate(_ data: Data) throws -> Content.Kind {
        guard data.count <= maxAttachmentBytes else { throw ReceiptError.tooLarge }
        if data.starts(with: [0x25, 0x50, 0x44, 0x46, 0x2D]),
           let document = PDFDocument(data: data), !document.isLocked, (1 ... 300).contains(document.pageCount) {
            return .pdf
        }
        if data.starts(with: [0xFF, 0xD8, 0xFF]),
           let image = CGImageSourceCreateWithData(data as CFData, nil),
           CGImageSourceGetCount(image) == 1,
           let size = CGImageSourceCopyPropertiesAtIndex(image, 0, nil) as? [CFString: Any],
           let width = size[kCGImagePropertyPixelWidth] as? Int,
           let height = size[kCGImagePropertyPixelHeight] as? Int,
           (1 ... 2_400).contains(width), (1 ... 2_400).contains(height),
           CGImageSourceGetStatus(image) == .statusComplete {
            return .photo
        }
        throw ReceiptError.unreadable
    }

    private nonisolated static func readPDF(at url: URL) throws -> Data {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }

        let coordinator = NSFileCoordinator()
        var coordinationError: NSError?
        var result: Result<Data, Error>?
        coordinator.coordinate(readingItemAt: url, options: [], error: &coordinationError) { readyURL in
            result = Result {
                let handle = try FileHandle(forReadingFrom: readyURL)
                defer { try? handle.close() }
                var data = Data()
                while let chunk = try handle.read(upToCount: min(256 * 1024, maxAttachmentBytes + 1 - data.count)), !chunk.isEmpty {
                    data.append(chunk)
                    guard data.count <= maxAttachmentBytes else { throw ReceiptError.tooLarge }
                }
                return data
            }
        }
        if let coordinationError { throw coordinationError }
        guard let result else { throw ReceiptError.unreadable }
        return try result.get()
    }
}

struct TransactionReceiptSection: View {
    let transactionID: Int64
    @AppStorage(AmountPrivacy.storageKey) private var amountsHidden = false
    @Environment(\.scenePhase) private var scenePhase
    @State private var hasReceipt = false
    @State private var photo: PhotosPickerItem?
    @State private var choosingPDF = false
    @State private var showingRemoveConfirmation = false
    @State private var preview: TransactionReceiptStore.Content?
    @State private var busy = false
    @State private var failure: String?

    private let store = TransactionReceiptStore.shared

    var body: some View {
        Section {
            if hasReceipt {
                Button {
                    work {
                        let content = try await store.load(transactionID)
                        if scenePhase == .active && !amountsHidden { preview = content }
                    }
                } label: {
                    Label("View Receipt", systemImage: "doc.text.magnifyingglass")
                }
                .disabled(amountsHidden || busy)
            }
            PhotosPicker(selection: $photo, matching: .images) {
                Label(hasReceipt ? "Replace with Photo" : "Attach Photo", systemImage: "photo")
            }
            .disabled(busy)
            Button {
                choosingPDF = true
            } label: {
                Label(hasReceipt ? "Replace with PDF" : "Attach PDF", systemImage: "doc")
            }
            .disabled(busy)
            if hasReceipt {
                Button(role: .destructive) {
                    showingRemoveConfirmation = true
                } label: {
                    Label("Remove Receipt", systemImage: "trash")
                }
                .disabled(busy)
            }
            if busy { ProgressView() }
        } header: {
            Text("Receipt")
        } footer: {
            if hasReceipt && amountsHidden {
                Text("Show amounts to view this receipt.")
            }
        }
        .task(id: transactionID) { hasReceipt = await store.exists(transactionID) }
        .onChange(of: photo) { item in
            guard let item else { return }
            work {
                defer { photo = nil }
                guard let data = try await item.loadTransferable(type: Data.self) else {
                    throw TransactionReceiptStore.ReceiptError.unreadable
                }
                try await store.savePhoto(data, to: transactionID)
            }
        }
        .fileImporter(isPresented: $choosingPDF, allowedContentTypes: [.pdf]) { result in
            work { try await store.savePDF(at: result.get(), to: transactionID) }
        }
        .sheet(item: $preview) { item in ReceiptPreview(content: item) }
        .onChange(of: amountsHidden) { hidden in if hidden { preview = nil } }
        .onChange(of: scenePhase) { phase in if phase != .active { preview = nil } }
        .confirmationDialog("Remove this receipt?", isPresented: $showingRemoveConfirmation, titleVisibility: .visible) {
            Button("Remove Receipt", role: .destructive) { work { try await store.remove(transactionID) } }
        }
        .alert("Receipt", isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })) {
            Button("OK", role: .cancel) { failure = nil }
        } message: {
            Text(failure ?? "")
        }
    }

    private func work(_ action: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        Task { @MainActor in
            defer { busy = false }
            do {
                try await action()
            } catch {
                failure = (error as? TransactionReceiptStore.ReceiptError)?.localizedDescription ?? String(localized: "Couldn't access the receipt.")
            }
            hasReceipt = await store.exists(transactionID)
        }
    }
}

private struct ReceiptPreview: View {
    let content: TransactionReceiptStore.Content
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Group {
                switch content.kind {
                case .pdf:
                    ReceiptPDFView(data: content.data)
                case .photo:
                    if let image = UIImage(data: content.data) {
                        ScrollView {
                            Image(uiImage: image)
                                .resizable()
                                .scaledToFit()
                                .accessibilityLabel("Receipt photo")
                                .padding()
                        }
                    }
                }
            }
            .privacySensitive()
            .navigationTitle("Receipt")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
    }
}

private struct ReceiptPDFView: UIViewRepresentable {
    let data: Data

    func makeUIView(context: Context) -> PDFView {
        let view = PDFView()
        view.autoScales = true
        view.document = PDFDocument(data: data)
        return view
    }

    func updateUIView(_ view: PDFView, context: Context) {}
}
