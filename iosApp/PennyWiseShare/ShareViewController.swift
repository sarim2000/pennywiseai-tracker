import UIKit

/// A placeholder: it accepts shared text, links, files and images, and closes
/// without keeping them. The real flow hands them to the app's review through
/// the App Group inbox (plan M9.4).
@MainActor
final class ShareViewController: UIViewController {
    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        extensionContext?.completeRequest(returningItems: [], completionHandler: nil)
    }
}
