import Foundation

/// A bounded, formatted view of the ledger. The extension has no Room dependency.
struct WidgetSnapshot: Codable, Equatable, Sendable {
    enum Kind: String, CaseIterable, Sendable {
        case budgets, recent, spending, goals, bills, challenge

        var identifier: String { "PennyWiseWidget." + rawValue }

        var destinationURL: URL { URL(string: "pennywise://widget/" + rawValue)! }

        init?(destinationURL: URL) {
            guard let components = URLComponents(url: destinationURL, resolvingAgainstBaseURL: false),
                  components.scheme == "pennywise", components.host == "widget",
                  components.user == nil, components.password == nil, components.port == nil,
                  components.query == nil, components.fragment == nil,
                  let kind = Self(rawValue: String(components.percentEncodedPath.dropFirst())),
                  components.percentEncodedPath == "/" + kind.rawValue else { return nil }
            self = kind
        }
    }

    struct Row: Codable, Equatable, Sendable {
        let title: String
        let amount: String
        var subtitle: String?
        var date: Date?
    }

    struct Summary: Codable, Equatable, Sendable {
        let rows: [Row]
        let expires: Date
    }

    let version: Int
    let generatedAt: Date
    let summaries: [String: Summary]

    init(generatedAt: Date, summaries: [String: Summary]) {
        version = 1
        self.generatedAt = generatedAt
        self.summaries = summaries
    }

    func summary(for kind: Kind, at date: Date) -> Summary? {
        guard version == 1, generatedAt <= date, let summary = summaries[kind.rawValue],
              date < summary.expires, summary.rows.count <= 3 else { return nil }
        return summary
    }
}

struct WidgetSnapshotStore {
    private let root: URL?
    private let fileName = "widget-snapshot-v1.json"

    init(root: URL? = ExtensionContainer.root) {
        self.root = root
    }

    func load() -> WidgetSnapshot? {
        guard let url = root?.appendingPathComponent(fileName),
              let size = try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= 32_768,
              let bytes = try? Data(contentsOf: url), bytes.count <= 32_768 else { return nil }
        return try? JSONDecoder().decode(WidgetSnapshot.self, from: bytes)
    }

    func write(_ snapshot: WidgetSnapshot) throws {
        guard let root else { return }
        let data = try JSONEncoder().encode(snapshot)
        guard data.count <= 32_768 else { throw CocoaError(.fileWriteUnknown) }
        try ExtensionContainer.writeProtected(data, to: root.appendingPathComponent(fileName))
    }

    @discardableResult
    func remove() -> Bool {
        guard let root else { return false }
        do {
            try FileManager.default.removeItem(at: root.appendingPathComponent(fileName))
            return true
        } catch {
            return false
        }
    }
}
