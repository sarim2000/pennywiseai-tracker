import Foundation
import PDFKit
import Shared

/// One statement-import pipeline for every entry point — the Settings picker,
/// onboarding, and PDFs handed to the app from outside (Files/Mail share →
/// PennyWise). Previously Settings and Onboarding each carried their own copy
/// of the extraction + regex + facade sequence.
enum StatementImportService {

    /// Extracts text from the PDF at [url] and runs it through the shared
    /// import pipeline. Returns a user-facing result message.
    /// Handles security-scoped URLs (needed for files arriving via
    /// "Open in PennyWise"; harmless for the in-app picker's copies).
    static func importPDF(at url: URL) -> String {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }

        guard let pdfDocument = PDFDocument(url: url) else {
            return "Could not open PDF file"
        }

        var fullText = ""
        for i in 0..<pdfDocument.pageCount {
            if let page = pdfDocument.page(at: i), let pageText = page.string {
                fullText += pageText + "\n"
            }
        }

        guard !fullText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return "No text found in PDF"
        }

        let snapshot = PennyWiseSharedFacade.companion.shared.importStatementTextAndLoadHome(
            statementText: separatingGluedAmounts(fullText)
        )
        if snapshot.lastImportParsed > 0 {
            return "\(snapshot.lastImportImported) transactions imported, \(snapshot.lastImportSkipped) skipped"
        } else if let error = snapshot.lastError {
            return error
        }
        return "No transactions found in this statement"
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
