import Foundation
import ImageIO
import UIKit
import UniformTypeIdentifiers

struct ShareInbox {
    enum Kind: String, CaseIterable {
        case text = "txt", pdf, csv, xlsx, image = "image"

        var isStatement: Bool { self == .pdf || self == .csv || self == .xlsx }

        var maximumBytes: Int { self == .text ? 16_384 : 12 * 1_024 * 1_024 }
    }

    struct Item: Identifiable {
        let id: UUID
        let kind: Kind
        let date: Date
        let url: URL

        var title: String {
            switch kind {
            case .text: String(localized: "Shared text")
            case .pdf: String(localized: "Shared PDF")
            case .csv: String(localized: "Shared CSV")
            case .xlsx: String(localized: "Shared Excel file")
            case .image: String(localized: "Shared image")
            }
        }
    }

    enum QueueError: LocalizedError {
        case unavailable, unsupported, empty, tooLarge, full

        var errorDescription: String? {
            switch self {
            case .unavailable: return String(localized: "The PennyWise inbox is unavailable on this device.")
            case .unsupported: return String(localized: "Share a bank message, PDF, CSV, Excel file or photo.")
            case .empty: return String(localized: "This item is empty.")
            case .tooLarge: return String(localized: "This item is too large to share.")
            case .full: return String(localized: "Open PennyWise to review an item and make room in the inbox.")
            }
        }
    }

    private let root: URL?
    private static let maxItems = 8
    private static let maxTotalBytes = 36 * 1_024 * 1_024
    private static let maximumAge: TimeInterval = 7 * 24 * 3_600

    init(root: URL? = ExtensionContainer.root) {
        self.root = root
    }

    func enqueue(_ bytes: Data, kind: Kind) throws {
        guard !bytes.isEmpty else { throw QueueError.empty }
        guard bytes.count <= kind.maximumBytes else { throw QueueError.tooLarge }
        try coordinate { directory in
            let queued = try entries(in: directory, removingExpired: true)
            let byteCount = queued.reduce(0) { $0 + $1.bytes }
            guard queued.count < Self.maxItems, byteCount <= Self.maxTotalBytes - bytes.count else { throw QueueError.full }
            let url = directory.appendingPathComponent(UUID().uuidString).appendingPathExtension(kind.rawValue)
            try ExtensionContainer.writeProtected(bytes, to: url)
        }
    }

    func pending() -> [Item] {
        (try? coordinate { directory in
            try entries(in: directory, removingExpired: true).map(\.item)
        }) ?? []
    }

    func remove(_ item: Item) throws {
        try coordinate { directory in
            let file = directory.appendingPathComponent(item.id.uuidString).appendingPathExtension(item.kind.rawValue)
            if FileManager.default.fileExists(atPath: file.path) { try FileManager.default.removeItem(at: file) }
        }
    }

    static func read(_ url: URL, limit: Int) throws -> Data {
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var buffer = Data()
        while let chunk = try handle.read(upToCount: 256 * 1_024), !chunk.isEmpty {
            guard buffer.count <= limit - chunk.count else { throw QueueError.tooLarge }
            buffer.append(chunk)
        }
        guard !buffer.isEmpty else { throw QueueError.empty }
        return buffer
    }

    private func coordinate<T>(_ body: (URL) throws -> T) throws -> T {
        guard var directory = root?.appendingPathComponent("ShareInbox", isDirectory: true) else { throw QueueError.unavailable }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true, attributes: [
            .protectionKey: FileProtectionType.complete
        ])
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? directory.setResourceValues(values)

        var coordinateError: NSError?
        var result: Result<T, Error>?
        NSFileCoordinator().coordinate(writingItemAt: directory, options: [], error: &coordinateError) { ready in
            result = Result { try body(ready) }
        }
        if let coordinateError { throw coordinateError }
        guard let result else { throw QueueError.unavailable }
        return try result.get()
    }

    private func entries(in directory: URL, removingExpired: Bool) throws -> [(item: Item, bytes: Int)] {
        let keys: [URLResourceKey] = [.creationDateKey, .fileSizeKey, .isRegularFileKey, .isSymbolicLinkKey]
        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: keys)
        let now = Date.now
        return try files.compactMap { url -> (Item, Int)? in
            guard let kind = Kind(rawValue: url.pathExtension),
                  let id = UUID(uuidString: url.deletingPathExtension().lastPathComponent) else { return nil }
            let info = try url.resourceValues(forKeys: Set(keys))
            guard info.isRegularFile == true, info.isSymbolicLink != true,
                  let date = info.creationDate, let size = info.fileSize else { return nil }
            guard size > 0, size <= kind.maximumBytes, now.timeIntervalSince(date) < Self.maximumAge else {
                if removingExpired { try FileManager.default.removeItem(at: url) }
                return nil
            }
            return (Item(id: id, kind: kind, date: date, url: url), size)
        }
        .sorted { $0.0.date < $1.0.date }
    }
}

/// An image item may be a file representation or a UIImage. Only actual pixels enter the inbox.
enum SharedImagePayload {
    /// Some providers serialize their UIImage representation as a binary keyed archive.
    /// Keep this path limited to a single secure-coded UIKit image and normalize it before use.
    static func normalizedProviderArchive(_ bytes: Data) throws -> Data {
        guard bytes.count <= ShareInbox.Kind.image.maximumBytes else { throw ShareInbox.QueueError.tooLarge }
        guard bytes.starts(with: "bplist00".utf8),
              let image = try? NSKeyedUnarchiver.unarchivedObject(ofClass: UIImage.self, from: bytes) else {
            throw ShareInbox.QueueError.unsupported
        }
        return try normalized(image)
    }

    static func normalized(_ bytes: Data) throws -> Data {
        guard let source = CGImageSourceCreateWithData(bytes as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              let identifier = CGImageSourceGetType(source),
              UTType(identifier as String)?.conforms(to: .image) == true,
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int,
              let height = properties[kCGImagePropertyPixelHeight] as? Int,
              width > 0, height > 0 else { throw ShareInbox.QueueError.unsupported }
        guard width <= 50_000_000 / height else { throw ShareInbox.QueueError.tooLarge }
        guard let thumbnail = CGImageSourceCreateThumbnailAtIndex(source, 0, [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 2_400
        ] as CFDictionary) else { throw ShareInbox.QueueError.unsupported }
        return try normalized(UIImage(cgImage: thumbnail))
    }

    static func normalized(_ image: UIImage) throws -> Data {
        let width = image.size.width * image.scale
        let height = image.size.height * image.scale
        guard width.isFinite, height.isFinite, width > 0, height > 0 else { throw ShareInbox.QueueError.unsupported }
        guard width <= 50_000_000 / height else { throw ShareInbox.QueueError.tooLarge }
        let factor = min(1, 2_400 / max(width, height))
        let size = CGSize(width: max(1, floor(width * factor)), height: max(1, floor(height * factor)))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        let bytes = UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: 0.9) { context in
            context.cgContext.setFillColor(UIColor.white.cgColor)
            context.fill(CGRect(origin: .zero, size: size))
            image.draw(in: CGRect(origin: .zero, size: size))
        }
        guard !bytes.isEmpty, bytes.count <= ShareInbox.Kind.image.maximumBytes else { throw ShareInbox.QueueError.tooLarge }
        return bytes
    }
}
