import Foundation
import PDFKit
import UniformTypeIdentifiers

struct StatementDocument: Identifiable {
    let id = UUID()
    let url: URL

    static let contentTypes: [UTType] = [.pdf, .commaSeparatedText] + [UTType(filenameExtension: "xlsx")].compactMap { $0 }

    static func accepts(_ url: URL) -> Bool {
        url.isFileURL && ["pdf", "csv", "xlsx"].contains(url.pathExtension.lowercased())
    }
}

enum StatementImportError: LocalizedError {
    case tooLarge
    case invalidSpreadsheet
    case message(String)

    var errorDescription: String? {
        switch self {
        case .tooLarge: return String(localized: "This statement is too large. Import a shorter date range.")
        case .invalidSpreadsheet: return String(localized: "This Excel file could not be read. Save it as CSV and try again.")
        case .message(let text): return text
        }
    }
}

/// Reads from Files and extracts statement content without writing to the ledger.
enum StatementImportService {
    enum Input {
        case text(String)
        case spreadsheet(StatementSpreadsheet)
        case passwordRequired
    }

    static func read(_ url: URL, password: String?) throws -> Input {
        let original = try readFile(at: url)
        switch url.pathExtension.lowercased() {
        case "pdf":
            return try readPDF(original, password: password)
        case "csv":
            return .spreadsheet(try StatementSpreadsheet.readCSV(original))
        case "xlsx":
            return .spreadsheet(try StatementSpreadsheet.readExcel(original))
        default:
            throw StatementImportError.message(String(localized: "Choose a PDF, CSV or XLSX file."))
        }
    }

    private static func readFile(at url: URL) throws -> Data {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }

        var coordinatingError: NSError?
        let coordinator = NSFileCoordinator()
        var result: Result<Data, Error>?
        coordinator.coordinate(readingItemAt: url, options: [], error: &coordinatingError) { readyURL in
            result = Result {
                let handle = try FileHandle(forReadingFrom: readyURL)
                defer { try? handle.close() }
                var data = Data()
                while let chunk = try handle.read(upToCount: 256 * 1024), !chunk.isEmpty {
                    data.append(chunk)
                    if data.count > 32 * 1024 * 1024 { throw StatementImportError.tooLarge }
                }
                return data
            }
        }
        guard coordinatingError == nil, let result else {
            throw StatementImportError.message(String(localized: "Could not open this file."))
        }
        return try result.get()
    }

    private static func readPDF(_ original: Data, password: String?) throws -> Input {
        guard let pdfDocument = PDFDocument(data: original) else {
            throw StatementImportError.message(String(localized: "Could not open this PDF."))
        }
        if pdfDocument.isLocked {
            guard let password, pdfDocument.unlock(withPassword: password) else { return .passwordRequired }
        }
        guard pdfDocument.pageCount <= 1_000 else { throw StatementImportError.tooLarge }
        var fullText = ""
        for i in 0..<pdfDocument.pageCount {
            if let page = pdfDocument.page(at: i), let pageText = page.string {
                fullText += pageText + "\n"
                if fullText.utf8.count > 4 * 1024 * 1024 { throw StatementImportError.tooLarge }
            }
        }
        guard !fullText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            throw StatementImportError.message(String(localized: "This PDF has no readable text. Use a bank export instead of a scan."))
        }
        return .text(separatingGluedAmounts(fullText))
    }

    /// PDFKit concatenates table columns without separators, so the amount
    /// and balance columns can arrive as one token. This puts each amount on
    /// its own line:
    /// - `395.0012,345.00` → `395.00` / `12,345.00`
    /// - `395.00₹12,345.00` → `395.00` / `₹12,345.00`
    ///
    /// Rupee amounts never have a third decimal, so a digit after `₹10.12`
    /// always starts the next column. Elsewhere a third decimal is kept:
    /// - `10.005`, `10.005.` at the end of a sentence stay whole
    /// - `10.0051,000.000` → `10.005` / `1,000.000`
    static func separatingGluedAmounts(_ text: String) -> String {
        splittingGluedNumberRuns(
            text.replacingOccurrences(of: #"((?:₹|Rs\.?\s*)[\d,]*\d\.\d{2})(?=\d)"#, with: "$1\n", options: .regularExpression)
        )
        // A run with one decimal point and a glued tail, like a date:
        // `395.0001/01/2026` → `395.00` / `01/01/2026`.
        .replacingOccurrences(of: #"(\.\d{2})(?=\d[,./]?\d)"#, with: "$1\n", options: .regularExpression)
        .replacingOccurrences(of: #"(\.\d{2,3})(?=[₹R])"#, with: "$1\n", options: .regularExpression)
    }

    private static let numberRun = try! NSRegularExpression(pattern: #"\d[\d,.]*\d"#)
    private static let amountPiece = [2, 3].map { decimals in
        try! NSRegularExpression(pattern: #"(?:0|[1-9]\d*|[1-9]\d{0,2}(?:,\d{2,3})*,\d{3})\.\d{\#(decimals)}"#)
    }

    /// Splits a run of digits holding two or more decimal points into whole
    /// amounts that all have two decimals, or else all have three. A run that
    /// splits neither way (a date like `31.12.2025`) is left alone.
    private static func splittingGluedNumberRuns(_ text: String) -> String {
        let result = NSMutableString(string: text)
        let runs = numberRun.matches(in: text, range: NSRange(location: 0, length: result.length))
        for run in runs.reversed() {
            let token = result.substring(with: run.range)
            guard token.filter({ $0 == "." }).count >= 2 else { continue }
            for piece in amountPiece {
                if let amounts = wholeAmounts(in: token, piece: piece) {
                    result.replaceCharacters(in: run.range, with: amounts.joined(separator: "\n"))
                    break
                }
            }
        }
        return result as String
    }

    /// The amounts `token` is made of, when every character belongs to one.
    private static func wholeAmounts(in token: String, piece: NSRegularExpression) -> [String]? {
        let ns = token as NSString
        var amounts: [String] = []
        var location = 0
        while location < ns.length {
            guard let match = piece.firstMatch(
                in: token,
                options: .anchored,
                range: NSRange(location: location, length: ns.length - location)
            ) else { return nil }
            amounts.append(ns.substring(with: match.range))
            location = NSMaxRange(match.range)
        }
        return amounts
    }
}
