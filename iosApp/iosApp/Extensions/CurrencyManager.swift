import Foundation
import Shared
import SwiftUI

@MainActor
final class CurrencyManager: ObservableObject {
    static let shared = CurrencyManager()

    @AppStorage("displayCurrency") var displayCurrency: String = "INR"
    @AppStorage("convertDisplayedTotals") var convertsTotals = true

    private init() {}

    var currencySymbol: String {
        CurrencyFormatter.symbol(for: displayCurrency)
    }

    func converter(using facade: PennyWiseSharedFacade) -> CurrencyConverter {
        if convertsTotals { return facade.currencyConverter(baseCurrency: displayCurrency) }
        return CurrencyConverter.companion.fromRates(baseCurrency: displayCurrency, rates: [])
    }
}
