import Foundation
import Shared
import zlib

struct StatementSpreadsheet {
    static let maximumRows = 20_000
    static let maximumColumns = 96

    let rows: [[String]]
    let isExcel: Bool

    var isPennyWiseExport: Bool {
        let headings = Set(rows.first?.map { $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() } ?? [])
        return !isExcel && headings.isSuperset(of: ["date", "time", "merchant", "category", "type", "amount"])
    }

    static func readCSV(_ data: Data) throws -> Self {
        guard var text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .utf16) else {
            throw StatementImportError.message(String(localized: "Save the CSV in UTF-8 and try again."))
        }
        if text.hasPrefix("\u{FEFF}") { text.removeFirst() }
        let delimiter = csvDelimiter(in: text)
        var rows: [[String]] = []
        var row: [String] = []
        var field = ""
        var quoted = false
        var quoteEnded = false

        func finishField() throws {
            guard row.count < maximumColumns, field.utf8.count <= 65_536 else { throw StatementImportError.tooLarge }
            row.append(field)
            field = ""
            quoteEnded = false
        }

        for char in text {
            if quoted {
                if char == "\"" {
                    quoted = false
                    quoteEnded = true
                } else {
                    field.append(char)
                }
            } else if quoteEnded && char == "\"" {
                field.append("\"")
                quoted = true
                quoteEnded = false
            } else if char == delimiter {
                try finishField()
            } else if char.isNewline {
                try finishField()
                guard rows.count < maximumRows else { throw StatementImportError.tooLarge }
                rows.append(row)
                row = []
            } else if char == "\"", field.isEmpty, !quoteEnded {
                quoted = true
            } else if quoteEnded {
                throw StatementImportError.message(String(localized: "A quoted CSV field could not be read."))
            } else {
                field.append(char)
            }
        }
        guard !quoted else { throw StatementImportError.message(String(localized: "A quoted CSV field is incomplete.")) }
        if !field.isEmpty || !row.isEmpty || quoteEnded {
            try finishField()
            guard rows.count < maximumRows else { throw StatementImportError.tooLarge }
            rows.append(row)
        }
        guard !rows.isEmpty else { throw StatementImportError.message(String(localized: "This file has no rows.")) }
        return Self(rows: rows, isExcel: false)
    }

    /// Count separators outside quotes across the first records, including files with a
    /// title above the header. Prefer a consistent field count, then the wider layout.
    private static func csvDelimiter(in text: String) -> Character {
        let options: [Character] = [",", ";", "\t"]
        var observations = [[Int]](repeating: [], count: options.count)
        var counts = [Int](repeating: 0, count: options.count)
        var quoted = false
        for char in text {
            if char == "\"" { quoted.toggle() }
            if quoted { continue }
            if char.isNewline {
                for index in options.indices { observations[index].append(counts[index]) }
                if observations[0].count == 20 { break }
                counts = [Int](repeating: 0, count: options.count)
            } else if let index = options.firstIndex(of: char) {
                counts[index] += 1
            }
        }
        var selected = options[0]
        var best = (frequency: 0, width: 0)
        for index in options.indices {
            let distribution = Dictionary(grouping: observations[index] + [counts[index]], by: { $0 })
            for (width, samples) in distribution where width > 0 {
                if (samples.count, width) > (best.frequency, best.width) {
                    best = (samples.count, width)
                    selected = options[index]
                }
            }
        }
        return selected
    }

    static func readExcel(_ data: Data) throws -> Self {
        let archive = try StatementZip(data)
        let workbook = try ExcelXML(data: archive.read("xl/workbook.xml"), part: .workbook)
        guard !workbook.uses1904Dates else {
            throw StatementImportError.message(String(localized: "This workbook uses 1904 dates. Save it as CSV and try again."))
        }
        let relationships = try ExcelXML(data: archive.read("xl/_rels/workbook.xml.rels"), part: .relationships)
        guard let relationship = workbook.firstSheet, let sheetPath = relationships.sheetPaths[relationship] else {
            throw StatementImportError.message(String(localized: "This workbook has no readable worksheet."))
        }
        let strings: [String]
        if archive.contains("xl/sharedStrings.xml") {
            strings = try ExcelXML(data: archive.read("xl/sharedStrings.xml"), part: .strings).strings
        } else {
            strings = []
        }
        let rows = try ExcelXML(data: archive.read(sheetPath), part: .worksheet(strings)).rows
        guard !rows.isEmpty else { throw StatementImportError.message(String(localized: "The first worksheet has no rows.")) }
        return Self(rows: rows, isExcel: true)
    }
}

struct StatementColumnMapping {
    enum DateStyle: String, CaseIterable {
        case iso = "Year-month-day"
        case dayFirst = "Day-month-year"
        case monthFirst = "Month-day-year"

        var title: String {
            switch self {
            case .iso: return String(localized: "Year-month-day")
            case .dayFirst: return String(localized: "Day-month-year")
            case .monthFirst: return String(localized: "Month-day-year")
            }
        }
    }

    enum Role: String, CaseIterable, Identifiable {
        case date = "Date", description = "Description", amount = "Amount", direction = "Type"
        case debit = "Debit", credit = "Credit", balance = "Balance", reference = "Reference"

        var id: Self { self }

        var title: String {
            switch self {
            case .date: return String(localized: "Date")
            case .description: return String(localized: "Description")
            case .amount: return String(localized: "Amount")
            case .direction: return String(localized: "Type")
            case .debit: return String(localized: "Debit (money out)")
            case .credit: return String(localized: "Credit (money in)")
            case .balance: return String(localized: "Balance")
            case .reference: return String(localized: "Reference")
            }
        }

        var headings: [String] {
            switch self {
            case .date: return ["date", "transaction date", "booking date", "posting date", "value date", "time"]
            case .description: return ["description", "merchant", "narration", "details", "particulars", "memo", "payee"]
            case .amount: return ["amount", "transaction amount", "total"]
            case .direction: return ["type", "direction", "debit/credit", "dr/cr"]
            case .debit: return ["debit", "withdrawal", "withdrawals", "money out", "debit amount"]
            case .credit: return ["credit", "deposit", "deposits", "money in", "credit amount"]
            case .balance: return ["balance", "balance after", "running balance", "closing balance"]
            case .reference: return ["reference", "reference no", "transaction id", "ref"]
            }
        }
    }

    var headerIndex = 0
    var columns: [Role: Int] = [:]
    var dateStyle: DateStyle = .iso
    var currency: String
    var accountKey: String?
    var positiveIsIncome = true
    var decimalComma = false

    init(rows: [[String]], currency: String) {
        self.currency = currency
        headerIndex = rows.prefix(20).firstIndex { row in
            let labels = row.map(Self.normalized)
            return Role.date.headings.contains(where: labels.contains) &&
                (Role.amount.headings + Role.debit.headings + Role.credit.headings).contains(where: labels.contains)
        } ?? 0
        if rows.indices.contains(headerIndex) { guessColumns(from: rows[headerIndex]) }
    }

    mutating func guessColumns(from row: [String]) {
        let labels = row.map(Self.normalized)
        columns = Dictionary(uniqueKeysWithValues: Role.allCases.compactMap { role in
            labels.firstIndex(where: { role.headings.contains($0) }).map { (role, $0) }
        })
    }

    var usesSplitAmounts: Bool { columns[.debit] != nil || columns[.credit] != nil }

    var isValid: Bool {
        columns[.date] != nil && (columns[.amount] != nil || usesSplitAmounts) && !currency.isEmpty
    }

    static func normalized(_ text: String) -> String {
        text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }
}

enum StatementSpreadsheetRows {
    struct Parsed {
        var rows: [SharedParsedStatementTransaction] = []
        var invalidRows: [Int] = []
    }

    static func exported(_ table: StatementSpreadsheet, defaultCurrency: String, timeZone: TimeZone = .current) -> Parsed {
        let headers = table.rows[0].map(StatementColumnMapping.normalized)
        let parseDate = StatementDateParser(style: .iso, timeZone: timeZone)
        var result = Parsed()
        for (index, row) in table.rows.enumerated().dropFirst() where !row.allSatisfy({ $0.clean == nil }) {
            let source = index + 1
            func cell(_ key: String) -> String? { row.cell(headers.firstIndex(of: key)) }
            let currency = cell("currency")?.uppercased() ?? defaultCurrency
            guard let date = cell("date").flatMap({ parseDate.date($0, time: cell("time"), excel: false) }),
                  let type = cell("type").flatMap({ transactionType($0) }),
                  let amount = cell("amount").flatMap({ exactMinor($0, currency: currency) }), amount > 0 else {
                result.invalidRows.append(source)
                continue
            }
            result.rows.append(makeRow(
                source: source, date: date, amount: amount, currency: currency, type: type,
                merchant: cell("merchant"), note: cell("description"), category: cell("category"),
                bank: cell("bank"), last4: cell("account").flatMap(exportedAccountSuffix),
                reference: cell("reference"),
                balance: cell("balance after").flatMap { exactMinor($0, currency: currency) },
                preservesCategory: true
            ))
        }
        return result
    }

    static func mapped(
        _ table: StatementSpreadsheet, mapping: StatementColumnMapping, account: SharedAccountItem?, timeZone: TimeZone = .current
    ) -> Parsed {
        let parseDate = StatementDateParser(style: mapping.dateStyle, timeZone: timeZone)
        let currency = account?.currency ?? mapping.currency
        let locale = Locale(identifier: mapping.decimalComma ? "de_DE" : "en_US")
        var result = Parsed()
        for (index, row) in table.rows.enumerated().dropFirst(mapping.headerIndex + 1) where !row.allSatisfy({ $0.clean == nil }) {
            let source = index + 1
            func cell(_ role: StatementColumnMapping.Role) -> String? { row.cell(mapping.columns[role]) }
            func amount(_ role: StatementColumnMapping.Role) -> Int64? {
                guard let value = cell(role) else { return 0 }
                let amount = value.hasPrefix("+") ? String(value.dropFirst()) : value
                return AmountFormatter.minorUnits(field: amount, currency: currency, locale: locale)
            }
            guard let date = cell(.date).flatMap({ parseDate.date($0, time: nil, excel: table.isExcel) }) else {
                result.invalidRows.append(source)
                continue
            }

            let signed: Int64
            let type: SharedTransactionType
            if mapping.usesSplitAmounts,
               let debit = amount(.debit), let credit = amount(.credit), (debit == 0) != (credit == 0) {
                signed = debit == 0 ? credit : debit
                type = debit == 0 ? .income : .expense
            } else if !mapping.usesSplitAmounts, let value = amount(.amount), value != 0 {
                signed = value
                if let direction = cell(.direction) {
                    guard let explicit = transactionType(direction, bankDirection: true) else {
                        result.invalidRows.append(source)
                        continue
                    }
                    type = explicit
                } else {
                    type = (value > 0) == mapping.positiveIsIncome ? .income : .expense
                }
            } else {
                result.invalidRows.append(source)
                continue
            }

            let description = cell(.description)
            result.rows.append(makeRow(
                source: source, date: date, amount: abs(signed), currency: currency, type: type,
                merchant: description, note: description, category: nil,
                bank: account?.bankName, last4: account?.accountLast4,
                reference: cell(.reference), balance: cell(.balance) == nil ? nil : amount(.balance),
                preservesCategory: false
            ))
        }
        return result
    }

    private static func makeRow(
        source: Int, date: StatementDateParser.ParsedDate, amount: Int64, currency: String, type: SharedTransactionType,
        merchant: String?, note: String?, category: String?, bank: String?, last4: String?,
        reference: String?, balance: Int64?, preservesCategory: Bool
    ) -> SharedParsedStatementTransaction {
        SharedParsedStatementTransaction(
            amountMinor: amount, transactionType: type, merchant: merchant,
            reference: reference, accountLast4: last4, bankName: bank,
            timestampEpochMillis: date.timestamp.epochMillis, rawText: "", currency: currency,
            category: category, note: note, balanceAfterMinor: balance.map { KotlinLong(value: $0) },
            sourceRow: KotlinInt(value: Int32(source)), usesLegacyPdfHash: false,
            preserveClassification: preservesCategory, ruleLocalTimestamp: date.ruleLocalTimestamp
        )
    }

    private static func exportedAccountSuffix(_ value: String) -> String? {
        // A description ending in four digits is not an account number or masked suffix.
        guard value.range(of: #"^(?:[0-9]{4,}|[Xx*•]+[ -]?[0-9]{4})$"#, options: .regularExpression) != nil else { return nil }
        return String(value.suffix(4))
    }

    private static func transactionType(_ value: String, bankDirection: Bool = false) -> SharedTransactionType? {
        switch value.lowercased() {
        case "income", "cr", "deposit", "money in", "received": return .income
        case "expense", "dr", "debit", "withdrawal", "money out", "paid": return .expense
        case "credit": return bankDirection ? .income : .credit
        case "credit card": return .credit
        case "transfer": return .transfer
        case "investment": return .investment
        default: return nil
        }
    }

    // Native CSV reflects the ledger's storage precision, including legacy fractional
    // zero-decimal currencies. Require an exact fit rather than rounding on import.
    private static func exactMinor(_ value: String, currency: String) -> Int64? {
        guard currency.utf8.count == 3, currency.utf8.allSatisfy({ (65...90).contains($0) }),
              value.count <= 25,
              value.range(of: #"^[+-]?[0-9]+(?:\.[0-9]+)?$"#, options: .regularExpression) != nil,
              let decimal = Decimal(string: value, locale: Locale(identifier: "en_US_POSIX")) else { return nil }
        var scaled = decimal * Decimal(MinorUnits.shared.factor(currency: currency))
        var rounded = Decimal()
        NSDecimalRound(&rounded, &scaled, 0, .plain)
        guard rounded == scaled, abs(rounded) < Decimal(1_000_000_000_000_000_000 as Int64) else { return nil }
        return Int64(NSDecimalNumber(decimal: rounded).stringValue)
    }
}

private struct StatementDateParser {
    struct ParsedDate {
        let timestamp: Date
        let ruleLocalTimestamp: String
    }

    let style: StatementColumnMapping.DateStyle
    let calendar: Calendar
    let formatters: [DateFormatter]
    let dateOnly: [DateFormatter]

    init(style: StatementColumnMapping.DateStyle, timeZone: TimeZone) {
        self.style = style
        var dayCalendar = Calendar(identifier: .gregorian)
        dayCalendar.timeZone = timeZone
        calendar = dayCalendar
        let layouts: [String]
        switch style {
        case .iso: layouts = ["yyyy-MM-dd", "yyyy/MM/dd"]
        case .dayFirst: layouts = ["dd/MM/yyyy", "dd-MM-yyyy", "dd.MM.yyyy", "dd MMM yyyy"]
        case .monthFirst: layouts = ["MM/dd/yyyy", "MM-dd-yyyy", "MMM dd yyyy"]
        }
        func makeFormatter(_ layout: String) -> DateFormatter {
            let formatter = DateFormatter()
            formatter.calendar = dayCalendar
            formatter.timeZone = dayCalendar.timeZone
            formatter.locale = Locale(identifier: "en_US_POSIX")
            formatter.dateFormat = layout
            formatter.isLenient = false
            return formatter
        }
        dateOnly = layouts.map(makeFormatter)
        formatters = layouts.flatMap { layout in
            [" HH:mm:ss", " HH:mm", "'T'HH:mm:ss"].map { makeFormatter(layout + $0) }
        }
    }

    func date(_ value: String, time: String?, excel: Bool) -> ParsedDate? {
        if excel, let serial = Double(value), serial >= 1, serial < 80_000 {
            let day = Int(serial)
            // Excel's day 60 never existed. Earlier serials have only one adjustment.
            guard day != 60,
                  let base = calendar.date(from: DateComponents(year: 1899, month: 12, day: day < 60 ? 31 : 30)),
                  let civil = calendar.date(byAdding: .day, value: day, to: base) else { return nil }
            let fraction = serial - Double(day)
            let seconds = Int(fraction * 86_400)
            guard let timestamp = calendar.date(byAdding: .second, value: seconds, to: civil) else { return nil }
            // The serial's clock is civil time even when that day has a DST transition.
            let sourceFraction = Decimal(string: value, locale: Locale(identifier: "en_US_POSIX")).map { $0 - Decimal(day) }
                ?? Decimal(fraction)
            let minute = min(1_439, NSDecimalNumber(decimal: sourceFraction * 1_440).intValue)
            let ruleTime = ruleTimestamp(for: civil, minuteOfDay: sourceFraction > 0 ? minute : nil)
            return ParsedDate(timestamp: timestamp, ruleLocalTimestamp: ruleTime)
        }
        let combined = time.map { "\(value) \($0)" } ?? value
        if let timestamp = formatters.lazy.compactMap({ $0.date(from: combined) }).first {
            let clock = calendar.dateComponents([.hour, .minute], from: timestamp)
            let minute = (clock.hour ?? 0) * 60 + (clock.minute ?? 0)
            return ParsedDate(timestamp: timestamp, ruleLocalTimestamp: ruleTimestamp(for: timestamp, minuteOfDay: minute))
        }
        guard time == nil, let timestamp = dateOnly.lazy.compactMap({ $0.date(from: value) }).first else { return nil }
        return ParsedDate(timestamp: timestamp, ruleLocalTimestamp: ruleTimestamp(for: timestamp, minuteOfDay: nil))
    }

    private func ruleTimestamp(for date: Date, minuteOfDay: Int?) -> String {
        let components = calendar.dateComponents([.year, .month, .day], from: date)
        let locale = Locale(identifier: "en_US_POSIX")
        let day = String(format: "%04d-%02d-%02d", locale: locale, components.year ?? 0, components.month ?? 0, components.day ?? 0)
        guard let minuteOfDay else { return day }
        return day + String(format: "T%02d:%02d", locale: locale, minuteOfDay / 60, minuteOfDay % 60)
    }
}

private extension Array where Element == String {
    func cell(_ index: Int?) -> String? {
        guard let index, indices.contains(index) else { return nil }
        return self[index].clean
    }
}

private extension String {
    var clean: String? {
        let trimmed = trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}

// XLSX needs only a handful of deflated XML parts. The ZIP directory gives
// sizes, flags, and offsets without following a file name outside the archive.
private struct StatementZip {
    private struct Entry {
        let offset: Int
        let compressedSize: Int
        let size: Int
        let method: UInt16
        let checksum: UInt32
    }

    private let data: Data
    private let entries: [String: Entry]
    private static let expansionLimit = 32 * 1024 * 1024

    init(_ data: Data) throws {
        self.data = data
        guard data.count >= 22,
              let end = stride(from: data.count - 22, through: max(0, data.count - 65_557), by: -1).first(where: {
                  data.uint32(at: $0) == 0x06054b50 && $0 + 22 + Int(data.uint16(at: $0 + 20)) == data.count
              }),
              data.uint16(at: end + 4) == 0, data.uint16(at: end + 6) == 0 else {
            throw StatementImportError.invalidSpreadsheet
        }
        let count = Int(data.uint16(at: end + 10))
        let directorySize = Int(data.uint32(at: end + 12))
        var offset = Int(data.uint32(at: end + 16))
        guard count < 10_000, offset + directorySize == end else { throw StatementImportError.invalidSpreadsheet }
        var collected: [String: Entry] = [:]
        var expanded = 0
        for _ in 0..<count {
            guard offset + 46 <= end, data.uint32(at: offset) == 0x02014b50 else {
                throw StatementImportError.invalidSpreadsheet
            }
            let length = Int(data.uint16(at: offset + 28))
            let extra = Int(data.uint16(at: offset + 30))
            let comment = Int(data.uint16(at: offset + 32))
            let next = offset + 46 + length + extra + comment
            guard next <= end else { throw StatementImportError.invalidSpreadsheet }
            let name = String(decoding: data[(offset + 46)..<(offset + 46 + length)], as: UTF8.self)
            if name == "xl/workbook.xml" || name == "xl/_rels/workbook.xml.rels" || name == "xl/sharedStrings.xml" ||
                (name.hasPrefix("xl/worksheets/") && name.hasSuffix(".xml")) {
                let size = Int(data.uint32(at: offset + 24))
                expanded += size
                guard expanded <= Self.expansionLimit else { throw StatementImportError.tooLarge }
                guard collected[name] == nil, data.uint16(at: offset + 8) & 1 == 0 else {
                    throw StatementImportError.invalidSpreadsheet
                }
                collected[name] = Entry(
                    offset: Int(data.uint32(at: offset + 42)), compressedSize: Int(data.uint32(at: offset + 20)),
                    size: size, method: data.uint16(at: offset + 10), checksum: data.uint32(at: offset + 16)
                )
            }
            offset = next
        }
        guard offset == end else { throw StatementImportError.invalidSpreadsheet }
        entries = collected
    }

    func contains(_ name: String) -> Bool { entries[name] != nil }

    func read(_ name: String) throws -> Data {
        guard let entry = entries[name], entry.offset + 30 <= data.count,
              data.uint32(at: entry.offset) == 0x04034b50,
              data.uint16(at: entry.offset + 8) == entry.method else {
            throw StatementImportError.invalidSpreadsheet
        }
        let start = entry.offset + 30 + Int(data.uint16(at: entry.offset + 26)) + Int(data.uint16(at: entry.offset + 28))
        guard start + entry.compressedSize <= data.count, entry.size > 0 else {
            throw StatementImportError.invalidSpreadsheet
        }
        let compressed = Data(data[start..<(start + entry.compressedSize)])
        let expanded: Data
        if entry.method == 0, entry.compressedSize == entry.size {
            expanded = compressed
        } else if entry.method == 8 {
            expanded = try inflateRaw(compressed, size: entry.size)
        } else {
            throw StatementImportError.invalidSpreadsheet
        }
        let checksum = expanded.withUnsafeBytes { bytes in
            crc32(0, bytes.bindMemory(to: Bytef.self).baseAddress, uInt(bytes.count))
        }
        guard checksum == entry.checksum else { throw StatementImportError.invalidSpreadsheet }
        return expanded
    }

    private func inflateRaw(_ input: Data, size: Int) throws -> Data {
        var stream = z_stream()
        guard inflateInit2_(&stream, -MAX_WBITS, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size)) == Z_OK else {
            throw StatementImportError.invalidSpreadsheet
        }
        defer { inflateEnd(&stream) }
        var output = Data(count: size)
        let status = input.withUnsafeBytes { source in
            output.withUnsafeMutableBytes { target in
                stream.next_in = UnsafeMutablePointer(mutating: source.bindMemory(to: Bytef.self).baseAddress)
                stream.avail_in = uInt(source.count)
                stream.next_out = target.bindMemory(to: Bytef.self).baseAddress
                stream.avail_out = uInt(target.count)
                return inflate(&stream, Z_FINISH)
            }
        }
        guard status == Z_STREAM_END, stream.total_out == size, stream.total_in == input.count else {
            throw StatementImportError.invalidSpreadsheet
        }
        return output
    }
}

private extension Data {
    func uint16(at index: Int) -> UInt16 { UInt16(self[index]) | (UInt16(self[index + 1]) << 8) }

    func uint32(at index: Int) -> UInt32 {
        UInt32(uint16(at: index)) | (UInt32(uint16(at: index + 2)) << 16)
    }
}

private final class ExcelXML: NSObject, XMLParserDelegate {
    enum Part {
        case workbook, relationships, strings, worksheet([String])
    }

    let part: Part
    var firstSheet: String?
    var uses1904Dates = false
    var sheetPaths: [String: String] = [:]
    var strings: [String] = []
    var rows: [[String]] = []
    private var row: [String]?
    private var rowIndex = 0
    private var column = 0
    private var cellType: String?
    private var value = ""
    private var capture = false
    private var limitReached = false
    private var phonetic = false

    init(data: Data, part: Part) throws {
        self.part = part
        super.init()
        // XLSX parts are UTF-8 and never need DTDs or external entities.
        guard let text = String(data: data, encoding: .utf8),
              !text.contains("\0"), text.range(of: "<!DOCTYPE", options: .caseInsensitive) == nil else {
            throw StatementImportError.invalidSpreadsheet
        }
        let parser = XMLParser(data: data)
        parser.delegate = self
        parser.shouldProcessNamespaces = true
        parser.shouldResolveExternalEntities = false
        guard parser.parse() else {
            throw limitReached ? StatementImportError.tooLarge : StatementImportError.invalidSpreadsheet
        }
    }

    func parser(
        _ parser: XMLParser, didStartElement elementName: String,
        namespaceURI: String?, qualifiedName qName: String?, attributes: [String: String]
    ) {
        switch part {
        case .workbook:
            if elementName == "workbookPr" {
                uses1904Dates = ["1", "true"].contains(attributes["date1904"]?.lowercased() ?? "")
            }
            if elementName == "sheet", firstSheet == nil {
                firstSheet = attributes.first { $0.key.hasSuffix(":id") }?.value
            }
        case .relationships:
            if elementName == "Relationship", let id = attributes["Id"], let target = attributes["Target"],
               attributes["TargetMode"] != "External" {
                let path = target.hasPrefix("/") ? String(target.dropFirst()) : "xl/" + target
                if path.hasPrefix("xl/worksheets/"), path.hasSuffix(".xml") { sheetPaths[id] = path }
            }
        case .strings:
            if elementName == "si" { value = "" }
            if elementName == "rPh" { phonetic = true }
            if elementName == "t" { capture = !phonetic }
        case .worksheet:
            switch elementName {
            case "row":
                row = []
                rowIndex = attributes["r"].flatMap(Int.init) ?? (rows.count + 1)
                column = 0
            case "c":
                cellType = attributes["t"]
                if let reference = attributes["r"] { column = Self.columnIndex(reference) }
                value = ""
            case "v", "t":
                capture = true
            default:
                break
            }
        }
    }

    func parser(
        _ parser: XMLParser, didEndElement elementName: String,
        namespaceURI: String?, qualifiedName qName: String?
    ) {
        switch part {
        case .strings:
            if elementName == "t" { capture = false }
            if elementName == "rPh" { phonetic = false }
            if elementName == "si" {
                guard strings.count < StatementSpreadsheet.maximumRows * 12 else {
                    limitReached = true
                    parser.abortParsing()
                    return
                }
                strings.append(value)
            }
        case .worksheet(let shared):
            switch elementName {
            case "v", "t":
                capture = false
            case "c":
                if cellType == "s", let index = Int(value), shared.indices.contains(index) { value = shared[index] }
                if var cells = row, column >= cells.count, column < StatementSpreadsheet.maximumColumns {
                    cells.append(contentsOf: repeatElement("", count: column - cells.count))
                    cells.append(value)
                    row = cells
                }
                column += 1
            case "row":
                if let row, row.contains(where: { !$0.isEmpty }) {
                    guard rowIndex > rows.count, rowIndex <= StatementSpreadsheet.maximumRows else {
                        limitReached = true
                        parser.abortParsing()
                        return
                    }
                    rows.append(contentsOf: repeatElement([], count: rowIndex - rows.count - 1))
                    rows.append(row)
                }
                row = nil
            default:
                break
            }
        default:
            break
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if capture {
            value += string
            if value.utf8.count > 65_536 {
                limitReached = true
                parser.abortParsing()
            }
        }
    }

    private static func columnIndex(_ reference: String) -> Int {
        var index = 0
        for byte in reference.utf8.prefix(while: { (65...90).contains($0) }) {
            index = index * 26 + Int(byte - 64)
            if index > StatementSpreadsheet.maximumColumns { break }
        }
        return index - 1
    }
}
