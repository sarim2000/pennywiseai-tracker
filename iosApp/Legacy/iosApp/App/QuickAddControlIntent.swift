import AppIntents
import Combine

@MainActor
final class QuickAddControlRequests: ObservableObject {
    static let shared = QuickAddControlRequests()
    @Published private(set) var sequence = 0

    func request() { sequence &+= 1 }
}

@available(iOS 18.0, *)
struct OpenQuickAddControlIntent: OpenIntent {
    static let title: LocalizedStringResource = "Add transaction"
    static let openAppWhenRun = true

    @Parameter(title: "Screen")
    var target: Destination

    init() {
        target = .addTransaction
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        QuickAddControlRequests.shared.request()
        return .result()
    }

    enum Destination: String, AppEnum {
        case addTransaction

        static let typeDisplayRepresentation = TypeDisplayRepresentation(name: "PennyWise screen")
        static let caseDisplayRepresentations: [Destination: DisplayRepresentation] = [
            .addTransaction: DisplayRepresentation(title: "Add transaction")
        ]
    }
}
