import Shared
import SwiftUI

struct CurrencyPickerScreen: View {
    @ObservedObject private var currencyManager = CurrencyManager.shared
    @State private var searchText = ""
    @Environment(\.dismiss) private var dismiss

    private var filteredCurrencies: [CurrencyInfo] {
        if searchText.isEmpty { return Self.currencies }
        let query = searchText.lowercased()
        return Self.currencies.filter {
            $0.code.lowercased().contains(query) ||
            $0.name.lowercased().contains(query) ||
            $0.localizedName.lowercased().contains(query) ||
            $0.symbol.lowercased().contains(query)
        }
    }

    var body: some View {
        List(filteredCurrencies) { currency in
            Button {
                currencyManager.displayCurrency = currency.code
                dismiss()
            } label: {
                HStack(spacing: AppSpacing.md) {
                    Text(currency.symbol)
                        .font(.title3)
                        .lineLimit(1)
                        .minimumScaleFactor(0.5)
                        .frame(width: 40)

                    VStack(alignment: .leading, spacing: AppSpacing.xs) {
                        Text(currency.code)
                            .font(AppTypography.body)
                            .foregroundStyle(.primary)
                        Text(currency.localizedName)
                            .font(AppTypography.caption)
                            .foregroundStyle(.secondary)
                    }

                    Spacer()

                    if currencyManager.displayCurrency == currency.code {
                        Image(systemName: "checkmark.circle.fill")
                            .foregroundStyle(ThemeManager.shared.accentColor)
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
        }
        .searchable(text: $searchText, prompt: "Search currencies")
        .navigationTitle("Currency")
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Currency Data

struct CurrencyInfo: Identifiable {
    var id: String { code }
    let code: String
    let name: String
    let symbol: String

    /// The currency's name in the app's language, falling back to the English one.
    var localizedName: String { Locale.current.localizedString(forCurrencyCode: code) ?? name }
}

extension CurrencyPickerScreen {
    static let currencies: [CurrencyInfo] = [
        CurrencyInfo(code: "INR", name: "Indian Rupee", symbol: "\u{20B9}"),
        CurrencyInfo(code: "USD", name: "US Dollar", symbol: "$"),
        CurrencyInfo(code: "EUR", name: "Euro", symbol: "\u{20AC}"),
        CurrencyInfo(code: "GBP", name: "British Pound", symbol: "\u{00A3}"),
        CurrencyInfo(code: "AED", name: "UAE Dirham", symbol: "AED"),
        CurrencyInfo(code: "SGD", name: "Singapore Dollar", symbol: "S$"),
        CurrencyInfo(code: "CAD", name: "Canadian Dollar", symbol: "C$"),
        CurrencyInfo(code: "AUD", name: "Australian Dollar", symbol: "A$"),
        CurrencyInfo(code: "JPY", name: "Japanese Yen", symbol: "\u{00A5}"),
        CurrencyInfo(code: "CNY", name: "Chinese Yuan", symbol: "\u{00A5}"),
        CurrencyInfo(code: "KRW", name: "South Korean Won", symbol: "\u{20A9}"),
        CurrencyInfo(code: "PKR", name: "Pakistani Rupee", symbol: "Rs"),
        CurrencyInfo(code: "NPR", name: "Nepalese Rupee", symbol: "\u{20A8}"),
        CurrencyInfo(code: "THB", name: "Thai Baht", symbol: "\u{0E3F}"),
        CurrencyInfo(code: "MYR", name: "Malaysian Ringgit", symbol: "RM"),
        CurrencyInfo(code: "KWD", name: "Kuwaiti Dinar", symbol: "KD"),
        CurrencyInfo(code: "BDT", name: "Bangladeshi Taka", symbol: "\u{09F3}"),
        CurrencyInfo(code: "LKR", name: "Sri Lankan Rupee", symbol: "Rs"),
        CurrencyInfo(code: "IDR", name: "Indonesian Rupiah", symbol: "Rp"),
        CurrencyInfo(code: "PHP", name: "Philippine Peso", symbol: "\u{20B1}"),
        CurrencyInfo(code: "VND", name: "Vietnamese Dong", symbol: "\u{20AB}"),
        CurrencyInfo(code: "SAR", name: "Saudi Riyal", symbol: "SAR"),
        CurrencyInfo(code: "QAR", name: "Qatari Riyal", symbol: "QAR"),
        CurrencyInfo(code: "OMR", name: "Omani Rial", symbol: "OMR"),
        CurrencyInfo(code: "BHD", name: "Bahraini Dinar", symbol: "BHD"),
        CurrencyInfo(code: "JOD", name: "Jordanian Dinar", symbol: "JOD"),
        CurrencyInfo(code: "IRR", name: "Iranian Rial", symbol: "IRR"),
        CurrencyInfo(code: "ZAR", name: "South African Rand", symbol: "R"),
        CurrencyInfo(code: "BRL", name: "Brazilian Real", symbol: "R$"),
        CurrencyInfo(code: "MXN", name: "Mexican Peso", symbol: "MX$"),
        CurrencyInfo(code: "CHF", name: "Swiss Franc", symbol: "CHF"),
        CurrencyInfo(code: "SEK", name: "Swedish Krona", symbol: "kr"),
        CurrencyInfo(code: "NOK", name: "Norwegian Krone", symbol: "kr"),
        CurrencyInfo(code: "DKK", name: "Danish Krone", symbol: "kr"),
        CurrencyInfo(code: "NZD", name: "New Zealand Dollar", symbol: "NZ$"),
        CurrencyInfo(code: "HKD", name: "Hong Kong Dollar", symbol: "HK$"),
        CurrencyInfo(code: "TWD", name: "Taiwan Dollar", symbol: "NT$"),
        CurrencyInfo(code: "TRY", name: "Turkish Lira", symbol: "\u{20BA}"),
        CurrencyInfo(code: "RUB", name: "Russian Ruble", symbol: "\u{20BD}"),
        CurrencyInfo(code: "PLN", name: "Polish Zloty", symbol: "z\u{0142}"),
        CurrencyInfo(code: "CZK", name: "Czech Koruna", symbol: "K\u{010D}"),
        CurrencyInfo(code: "HUF", name: "Hungarian Forint", symbol: "Ft"),
        CurrencyInfo(code: "EGP", name: "Egyptian Pound", symbol: "EGP"),
        CurrencyInfo(code: "KES", name: "Kenyan Shilling", symbol: "KSh"),
        CurrencyInfo(code: "TZS", name: "Tanzanian Shilling", symbol: "TZS"),
        CurrencyInfo(code: "MZN", name: "Mozambican Metical", symbol: "MT"),
        CurrencyInfo(code: "BYN", name: "Belarusian Ruble", symbol: "Br"),
        CurrencyInfo(code: "NGN", name: "Nigerian Naira", symbol: "\u{20A6}"),
        CurrencyInfo(code: "GHS", name: "Ghanaian Cedi", symbol: "GH\u{20B5}"),
        CurrencyInfo(code: "ETB", name: "Ethiopian Birr", symbol: "ETB"),
        CurrencyInfo(code: "ARS", name: "Argentine Peso", symbol: "AR$"),
        CurrencyInfo(code: "CLP", name: "Chilean Peso", symbol: "CL$"),
        CurrencyInfo(code: "UYU", name: "Uruguayan Peso", symbol: "$U"),
    ]
}

struct ExchangeRatesScreen: View {
    private let facade = PennyWiseSharedFacade.companion.shared

    @ObservedObject private var currencies = CurrencyManager.shared
    @State private var rates: [SharedRateQuote] = []
    @State private var loading = false
    @State private var problem: String?
    @State private var editingCurrency: String?

    var body: some View {
        List {
            Section {
                Toggle("Convert totals when a rate is available", isOn: $currencies.convertsTotals)
                Button("Refresh market rates") { Task { await refresh() } }
                    .disabled(loading)
                if loading { ProgressView() }
                Button("Set a manual rate") { editingCurrency = "" }
            } footer: {
                VStack(alignment: .leading, spacing: AppSpacing.xs) {
                    Text("Rates are requested using your display currency. Missing rates leave amounts in their original currencies. Cached rates may be older than today's market price.")
                    Link("Rates by ExchangeRate-API", destination: URL(string: "https://www.exchangerate-api.com")!)
                }
            }
            Section("Rates to \(currencies.displayCurrency)") {
                if rates.isEmpty {
                    Text("No saved exchange rates")
                        .foregroundStyle(.secondary)
                }
                ForEach(rates, id: \.currency) { rate in
                    VStack(alignment: .leading, spacing: AppSpacing.xs) {
                        let value = Decimal(rate.rateMicros) / 1_000_000
                        Text("1 \(rate.currency) = \(value.formatted(.number.precision(.fractionLength(0...6)))) \(currencies.displayCurrency)")
                            .font(AppTypography.body)
                        if rate.isManual {
                            Text("Manual rate").font(AppTypography.caption).foregroundStyle(.secondary)
                        } else if rate.expiresAtEpochMillis <= Date().epochMillis {
                            Text("Cached rate").font(AppTypography.caption).foregroundStyle(.secondary)
                        }
                    }
                    .swipeActions {
                        if rate.isManual {
                            Button("Remove", role: .destructive) { Task { await remove(rate.currency) } }
                        }
                        Button("Edit") { editingCurrency = rate.currency }.tint(.accentColor)
                    }
                }
            }
        }
        .navigationTitle("Exchange Rates")
        .task(id: currencies.displayCurrency) { await load() }
        .sheet(isPresented: Binding(get: { editingCurrency != nil }, set: { if !$0 { editingCurrency = nil } })) {
            NavigationStack {
                ManualExchangeRateForm(base: currencies.displayCurrency, initialRate: rates.first { $0.currency == editingCurrency }) { currency, rate in
                    let base = currencies.displayCurrency
                    let saved = await Task.detached(priority: .userInitiated) {
                        facade.saveManualExchangeRate(baseCurrency: base, currency: currency, rateMicros: rate)
                    }.value
                    if saved { await load() }
                    return saved
                }
            }
        }
        .alert("Exchange Rates", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
            Button("OK") { problem = nil }
        } message: {
            Text(problem ?? "")
        }
    }

    private func load() async {
        let base = currencies.displayCurrency
        let quotes = await Task.detached(priority: .userInitiated) {
            facade.exchangeRates(baseCurrency: base)
        }.value
        if base == currencies.displayCurrency { rates = quotes }
    }

    private func refresh() async {
        loading = true
        defer { loading = false }
        let base = currencies.displayCurrency
        do {
            let quotes = try await ExchangeRateFeed.load(base: base)
            let saved = await Task.detached(priority: .userInitiated) {
                facade.saveMarketExchangeRates(baseCurrency: base, quotes: quotes)
            }.value
            if !saved { throw ExchangeRateFeed.InvalidResponse() }
            await load()
        } catch {
            problem = String(localized: "Couldn't refresh rates. Any rates already on this device are still available.")
        }
    }

    private func remove(_ currency: String) async {
        let base = currencies.displayCurrency
        let removed = await Task.detached(priority: .userInitiated) {
            facade.removeManualExchangeRate(baseCurrency: base, currency: currency)
        }.value
        if removed { await load() }
        else { problem = String(localized: "Couldn't remove the manual rate.") }
    }
}

private struct ManualExchangeRateForm: View {
    let base: String
    let onSave: (String, Int64) async -> Bool
    @Environment(\.dismiss) private var dismiss
    @State private var currency: String
    @State private var rate: String
    @State private var saving = false
    @State private var failed = false

    init(base: String, initialRate: SharedRateQuote?, onSave: @escaping (String, Int64) async -> Bool) {
        self.base = base
        self.onSave = onSave
        _currency = State(initialValue: initialRate?.currency ?? CurrencyPickerScreen.currencies.first { $0.code != base }?.code ?? "USD")
        let initialValue = initialRate.map { (Decimal($0.rateMicros) / 1_000_000).formatted(.number.precision(.fractionLength(0...6)).grouping(.never)) }
        _rate = State(initialValue: initialValue ?? "")
    }

    private var micros: Int64? {
        ExchangeRateFeed.manualMicros(rate, locale: .current)
    }

    var body: some View {
        Form {
            Picker("Source currency", selection: $currency) {
                ForEach(CurrencyPickerScreen.currencies.filter { $0.code != base }) { info in
                    Text("\(info.code) · \(info.localizedName)").tag(info.code)
                }
            }
            TextField("\(base) per 1 \(currency)", text: $rate)
                .keyboardType(.decimalPad)
            if failed { Text("Couldn't save this rate.").foregroundStyle(.red) }
        }
        .navigationTitle("Manual Exchange Rate")
        .navigationBarTitleDisplayMode(.inline)
        .disabled(saving)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("Cancel") { dismiss() }.disabled(saving)
            }
            ToolbarItem(placement: .confirmationAction) {
                Button("Save") {
                    guard let micros else { return }
                    saving = true
                    Task {
                        let saved = await onSave(currency, micros)
                        saving = false
                        if saved { dismiss() } else { failed = true }
                    }
                }
                .disabled(saving || micros == nil)
            }
        }
    }
}

enum ExchangeRateFeed {
    struct InvalidResponse: Error {}

    private struct Payload: Decodable {
        let result: String
        let base_code: String
        let time_last_update_unix: Int64
        let time_next_update_unix: Int64
        let rates: [String: Decimal]
    }

    static func load(base: String) async throws -> [SharedRateQuote] {
        let url = URL(string: "https://open.er-api.com/v6/latest/")!.appendingPathComponent(base)
        var request = URLRequest(url: url, timeoutInterval: 20)
        request.setValue("PennyWise/1.0", forHTTPHeaderField: "User-Agent")
        let (data, response) = try await URLSession.shared.data(for: request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else { throw InvalidResponse() }
        let payload = try JSONDecoder().decode(Payload.self, from: data)
        guard payload.result == "success", payload.base_code == base,
              payload.time_last_update_unix > 0,
              payload.time_next_update_unix >= payload.time_last_update_unix,
              payload.time_next_update_unix <= Int64.max / 1_000 else { throw InvalidResponse() }
        return payload.rates.compactMap { currency, rate in
            guard currency != base, currency.range(of: "^[A-Z]{3}$", options: .regularExpression) != nil,
                  rate > 0, let rateMicros = micros(1 / rate) else { return nil }
            return SharedRateQuote(
                currency: currency, rateMicros: rateMicros,
                updatedAtEpochMillis: payload.time_last_update_unix * 1_000,
                expiresAtEpochMillis: payload.time_next_update_unix * 1_000,
                isManual: false
            )
        }
    }

    static func micros(_ value: Decimal) -> Int64? {
        guard !value.isNaN, value > 0, value <= 900_000 else { return nil }
        var scaled = value * 1_000_000
        var rounded = Decimal()
        NSDecimalRound(&rounded, &scaled, 0, .plain)
        guard rounded >= 1 else { return nil }
        return NSDecimalNumber(decimal: rounded).int64Value
    }

    static func manualMicros(_ text: String, locale: Locale) -> Int64? {
        let decimal = locale.decimalSeparator ?? "."
        let normalized = text.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: decimal, with: ".")
            .map { $0.wholeNumberValue.map(String.init) ?? String($0) }
            .joined()
        guard normalized.range(of: #"^(?:[0-9]+(?:\.[0-9]{1,6})?|\.[0-9]{1,6})$"#, options: .regularExpression) != nil,
              let value = Decimal(string: normalized, locale: Locale(identifier: "en_US_POSIX")) else { return nil }
        return micros(value)
    }
}
