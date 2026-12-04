import Foundation

class OnboardingViewModel: ObservableObject {
    @Published var currentStep = 0
    @Published var importResult: String?

    func completeOnboarding() {
        UserDefaults.standard.set(true, forKey: "hasCompletedOnboarding")
    }
}
