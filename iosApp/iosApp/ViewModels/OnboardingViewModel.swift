import Foundation

class OnboardingViewModel: ObservableObject {
    enum StatementResult {
        case imported(String)
        case fileUnavailable

        var message: String {
            switch self {
            case .imported(let summary): return summary
            case .fileUnavailable: return String(localized: "Could not open this file.")
            }
        }

        var didImport: Bool {
            if case .imported = self { return true }
            return false
        }
    }

    @Published var currentStep = 0
    @Published var importResult: StatementResult?

    func completeOnboarding() {
        UserDefaults.standard.set(true, forKey: "hasCompletedOnboarding")
    }
}
